package com.verse.explorer.app.ui.game

import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.ArrayList
import java.util.concurrent.CountDownLatch
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.verse.explorer.app.R
import com.verse.explorer.core.data.SettingsRepository
import com.verse.explorer.core.data.version.VersionJsonResolver
import com.verse.explorer.app.domain.model.launch.GameLaunchParams
import com.verse.explorer.app.game.GameLaunchOrchestrator
import com.verse.explorer.app.game.GameLogManager
import com.verse.explorer.app.game.JavaRuntimeDetector
import com.verse.explorer.app.ui.DisplayNotch
import com.verse.explorer.app.game.NativesDeployer
import com.verse.explorer.app.game.TouchControllerProxy
import com.verse.explorer.app.terracotta.TerracottaController
import com.verse.explorer.app.ui.VerseLogger
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.launcher.bridge.CallbackBridge
import com.tungsten.fcl.control.view.LogWindow
import com.tungsten.fcl.game.sdl.SdlBridge
import com.tungsten.fcl.setting.MenuSetting
import com.tungsten.fclauncher.bridge.FCLBridge
import com.tungsten.fclauncher.bridge.FCLBridgeCallback
import kotlinx.coroutines.CancellationException
import net.kdt.pojavlaunch.MinecraftGLSurface
import net.kdt.pojavlaunch.Tools
import net.kdt.pojavlaunch.customcontrols.ControlLayout
import net.kdt.pojavlaunch.customcontrols.CustomControls
import net.kdt.pojavlaunch.customcontrols.keyboard.LwjglCharSender
import net.kdt.pojavlaunch.customcontrols.keyboard.TouchCharInput
import net.kdt.pojavlaunch.customcontrols.mouse.GyroControl
import net.kdt.pojavlaunch.customcontrols.mouse.Touchpad
import net.kdt.pojavlaunch.prefs.LauncherPreferences

class GameActivity : ComponentActivity(), FCLBridgeCallback, TextureView.SurfaceTextureListener {

    private val logManager = GameLogManager(this)
    private val versionResolver = VersionJsonResolver { logManager.appendStatusLog(it) }
    private val nativesDeployer = NativesDeployer(this) { logManager.appendStatusLog(it) }
    private val statusOverlay = GameStatusOverlay(this, logManager)
    private val javaDetector = JavaRuntimeDetector(
        this, { logManager.appendStatusLog(it) }, statusOverlay, versionResolver
    )
    internal val inputHandler = GameInputHandler(
        { orchestrator.fclBridge },
        this,
        { hitResultType },
        captureViewProvider = { touchOverlay },
        menuVisibleProvider = { inGameControl?.isOverlayVisible() == true }
    )

    /** 手柄摇杆软件映射：直通开关关闭时由它把摇杆转成 WASD / 视角 */
    private val gamepadSticks by lazy { GamepadStickHandler(inputHandler) }
    /** 软件映射路径的手柄按键/扳机（ZL2 GamepadMap 默认键位），直通开启时不介入 */
    private val gamepadButtons by lazy { GamepadButtonHandler(inputHandler) }
    private lateinit var orchestrator: GameLaunchOrchestrator
    internal lateinit var textureView: TextureView
    private var surface: Surface? = null
    private var graphicOutputShown = false

    // 输入是否已安全启用：仅由真实首帧信号（onSurfaceTextureUpdated 第2帧 / atlas-blocks 日志）置位；
    // 置位前不得触碰 CallbackBridge JNI（游戏 JVM 未完成原生库加载时初始化原生类会崩溃）。
    private var inputReady = false
    private var surfaceUpdateCount = 0

    /** 是否已把游戏会话从「加载中」切成正式游戏态（只上报一次） */
    private var gameModeReported = false

    private var hitResultType = FCLBridge.HIT_RESULT_TYPE_UNKNOWN

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        TerracottaController.handleVpnPrepareResult(this, result.resultCode)
    }

    /** 联机对话框打开期间吞掉触摸，避免透传给游戏输入 */
    internal var multiplayerDialogOpen = false

    var touchOverlay: FrameLayout? = null
    var controlLayout: ControlLayout? = null

    /** 版本安装了 TouchController 模组：触摸交给模组自身处理，内置触控布局不挂载 */
    private var touchProxyEnabled = false
    /** Android 指针 id → 代理指针 id */
    private val proxyPointerIds = android.util.SparseIntArray()
    private var nextProxyPointerId = 1

    var gyroControl: GyroControl? = null

    var touchCharInput: TouchCharInput? = null

    var logWindow: LogWindow? = null

    var cursorView: android.widget.ImageView? = null

    // 当前指针形状（由游戏侧 glfwSetCursor 上报），决定绘制哪张指针图片
    @Volatile
    private var currentCursorShape: com.verse.explorer.app.data.MousePointerSetting.Shape =
        com.verse.explorer.app.data.MousePointerSetting.Shape.ARROW

    fun applyCursorStyle() {
        val view = cursorView ?: return
        // 指针尺寸按 mouseSize(dp) 等比换算像素（不再二次放大），与参照实现的尺寸语义一致
        val size = (MenuSetting.mouseSize * resources.displayMetrics.density).toInt()
        view.layoutParams = FrameLayout.LayoutParams(
            if (size > 0) size else 1,
            if (size > 0) size else 1
        )
        // 自定义指针图片优先，否则回退到对应形状的内置图片
        val shape = currentCursorShape
        val bitmap = com.verse.explorer.app.data.MousePointerSetting.loadBitmap(shape)
        if (bitmap != null) {
            view.setImageBitmap(bitmap)
        } else {
            view.setImageResource(shape.defaultRes)
        }
    }

    val currentBridge: FCLBridge?
        get() = if (::orchestrator.isInitialized) orchestrator.fclBridge else null

    internal var inGameControl: InGameControlOverlay? = null

    /** 快捷栏触控层：物品栏缩放滑条 > 0 时生效（见 HotbarOverlayView） */
    private var hotbarOverlay: HotbarOverlayView? = null

    /**
     * SDL 的方向请求一律忽略、始终锁定横屏。
     *
     * MC 26.3 RenderPearl 初始化时会先创建一个 320x480 的隐藏工具窗口，SDL 的
     * SDLActivity.setOrientation() 按该窗口 w<h 请求 SENSOR_PORTRAIT，直接把整个
     * Activity 转成竖屏（真机 dumpsys：requestedOrientation=SENSOR_PORTRAIT、
     * 窗口 1280x2800）。FCL 的 JVMActivity 同样覆写此方法并强制 sensorLandscape，
     * 这里直接对齐。
     */
    override fun setRequestedOrientation(requestedOrientation: Int) {
        super.setRequestedOrientation(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 游戏固定横屏：sensorLandscape 在系统「旋转锁定」/部分 OEM 上仍会保持竖屏
        // （真机实测 display rotation=0、窗口 1280x2800 → MC 呈竖屏）。
        // 显式锁定 LANDSCAPE，绕开旋转锁，保证窗口 2800x1280。
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

        try {
            if (SettingsRepository.getRequestMicPermission() &&
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 1001)
            }

            val versionId = intent.getStringExtra("versionId")
            val gameDirPath = intent.getStringExtra("gameDir")
            val javaHome = intent.getStringExtra("javaHome")

            val javaVersion = intent.getIntExtra("javaVersion", 0)
            val maxMemory = intent.getIntExtra("maxMemory", 2048)
            val minMemory = intent.getIntExtra("minMemory", 512)
            val gcType = intent.getStringExtra("gcType") ?: "G1GC"
            val customJvmArgs = intent.getStringExtra("customJvmArgs") ?: ""
            val gameWidth = intent.getIntExtra("width", 854)
            val gameHeight = intent.getIntExtra("height", 480)
            val renderer = intent.getStringExtra("renderer") ?: "gl4es"
            val launchMethod = intent.getStringExtra("launchMethod") ?: "pojav"
            val username = intent.getStringExtra("username") ?: "Player"
            val uuid = intent.getStringExtra("uuid") ?: "00000000000000000000000000000000"
            val isMultiplayer = intent.getBooleanExtra("multiplayerMode", false)
            val accessToken = intent.getStringExtra("accessToken") ?: "0"
            val userType = intent.getStringExtra("userType") ?: "mojang"
            val authlibServerUrl = intent.getStringExtra("authlibServerUrl")
            val authlibPrefetchedMeta = intent.getStringExtra("authlibPrefetchedMeta")

            VerseLogger.info("GameActivity.onCreate: intent 参数", "GameActivity")
            VerseLogger.info("  versionId=$versionId, gameDir=$gameDirPath", "GameActivity")
            VerseLogger.info("  javaHome=$javaHome, javaVersion=$javaVersion", "GameActivity")
            VerseLogger.info("  renderer=$renderer, launchMethod=$launchMethod", "GameActivity")
            VerseLogger.info("  memory=$minMemory~$maxMemory M, gc=$gcType", "GameActivity")
            VerseLogger.info("  window=$gameWidth x $gameHeight, multiplayer=$isMultiplayer", "GameActivity")
            VerseLogger.info("  username=$username, userType=$userType", "GameActivity")
            VerseLogger.info("  customJvmArgs=$customJvmArgs", "GameActivity")

            // 真实 MC 版本号：版本 id 是整合包名（"Fabulously Optimized"）时解析不出 26.x，
            // 会让 Vulkan 环境注入等按版本门控的逻辑全部失效
            val mcVersion = if (versionId != null && gameDirPath != null) {
                com.verse.explorer.app.game.McVersionResolver.resolve(
                    java.io.File(gameDirPath), versionId
                )
            } else null

            if (versionId == null || gameDirPath == null) {
                Toast.makeText(this, "启动参数错误", Toast.LENGTH_LONG).show()
                finish()
                return
            }

            // TouchController 模组：在 Java 虚拟机启动前启动控制代理并写入套接字环境变量，
            // 模组启动后即可与启动器建立连接（坐标转发在内置触控布局挂载前完成配置）
            val versionSettings = com.verse.explorer.core.data.VersionSettingsRepository(this)
                .getVersionSettings(versionId)
            touchProxyEnabled = TouchControllerProxy.isModPresent(
                gameDir = gameDirPath,
                versionId = versionId,
                isolateGameDir = versionSettings.isolateGameDir
            )
            if (touchProxyEnabled) {
                VerseLogger.info("检测到 TouchController 模组，启用模组触控代理", "Touch")
                TouchControllerProxy.start()
            }

            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            // 常亮 + 满频 + 最高刷新率：厂商游戏空间识别游戏、给到游戏调度的依据之一
            com.verse.explorer.app.game.GameWindow.apply(this)
            setupImmersiveMode()

            MenuSetting.init(getFilesDir())
            // 游戏 Activity 运行在 :game 独立进程：加载个性化设置，启动状态遮罩里的加载动画才能读到自定义表情包
            com.verse.explorer.app.data.VersePersonalization.load(applicationContext)
            // 系统级游戏模式：启动阶段先登记为「游戏中（加载）」，首帧就绪后再转正式游戏态。
            // 关掉开关则完全不上报，退回系统默认调度。
            if (MenuSetting.isGameMode) {
                com.verse.explorer.app.game.GameModeController.reportGameplay(this, loading = true)
            }
            com.verse.explorer.app.data.MousePointerSetting.init(getFilesDir())
            // 游戏侧通过 glfwSetCursor 上报指针形状，据此切换绘制用的指针图片
            org.lwjgl.glfw.CallbackBridge.setCursorShapeListener { glfwShape ->
                val shape = com.verse.explorer.app.data.MousePointerSetting.Shape.fromGlfw(glfwShape)
                    ?: com.verse.explorer.app.data.MousePointerSetting.Shape.ARROW
                if (shape != currentCursorShape) {
                    currentCursorShape = shape
                    runOnUiThread { applyCursorStyle() }
                }
            }

            TerracottaController.vpnPrepareLauncher = { _, intent ->
                vpnPermissionLauncher.launch(intent)
            }

            textureView = TextureView(this).apply {
                surfaceTextureListener = this@GameActivity
                setKeepScreenOn(true)
            }
            // 刘海避让：关闭「忽略刘海（全屏）」时游戏容器让出 displayCutout 区
            // （横屏左侧打孔，TextureView 由 FrameLayout 容器 padding 压缩，Surface 同步缩小）
            val gameRoot = FrameLayout(this)
            if (!SettingsRepository.getIgnoreNotch()) {
                gameRoot.setPadding(DisplayNotch.cutoutLeft(this), 0, 0, 0)
            } else if (android.os.Build.VERSION.SDK_INT >= 28) {
                // 忽略刘海：窗口延伸进刘海区（横屏左右打孔必须 ALWAYS，SHORT_EDGES 只管竖屏端部）
                window.attributes.layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            gameRoot.addView(textureView, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
            setContentView(gameRoot)
            installImeCloseWatcher()

            val overlayView = statusOverlay.createOverlay()
            addContentView(overlayView, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            ))

            logManager.initGameLog(gameDirPath, versionId, javaVersion, launchMethod)

            // 启动前刷新已安装渲染器插件，保证版本设置里的插件标识可解析
            com.verse.explorer.launcher.renderer.RendererPluginManager.load(this)

            orchestrator = GameLaunchOrchestrator(
                activity = this,
                bridgeCallback = this,
                nativesDeployer = nativesDeployer,
                logManager = logManager,
                javaDetector = javaDetector,
                statusOverlay = statusOverlay,
                inputHandler = inputHandler
            )
            logManager.javaHomeProvider = { orchestrator.javaHome }

            orchestrator.configure(
                GameLaunchParams(
                    versionId = versionId,
                    gameDirPath = gameDirPath,
                    javaHome = javaHome,
                    javaVersion = javaVersion,
                    maxMemory = maxMemory,
                    minMemory = minMemory,
                    gcType = gcType,
                    customJvmArgs = customJvmArgs,
                    gameWidth = gameWidth,
                    gameHeight = gameHeight,
                    renderer = renderer,
                    launchMethod = launchMethod,
                    username = username,
                    uuid = uuid,
                    isMultiplayer = isMultiplayer,
                    accessToken = accessToken,
                    userType = userType,
                    authlibServerUrl = authlibServerUrl,
                    authlibPrefetchedMeta = authlibPrefetchedMeta,
                    mcVersion = mcVersion
                )
            )

            orchestrator.startLaunch()
            // 首帧信号到达前保留启动卡片（JVM 启动后显示「正在等待游戏画面出现」，可手动关闭）；
            // 不再按 6 秒超时自动隐藏，避免黑屏期间玩家看不到任何状态。
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            VerseLogger.error("GameActivity onCreate failed: ${e.message}\n${e.stackTraceToString()}")
            if (!isFinishing && !isDestroyed) {
                AlertDialog.Builder(this)
                    .setTitle("启动失败")
                    .setMessage("${e.javaClass.simpleName}\n${e.message}")
                    .setCancelable(false)
                    .setPositiveButton("确定") { dialog, _ -> dialog.dismiss() }
                    .setOnDismissListener { finish() }
                    .show()
            }
        }
    }

    private fun setupImmersiveMode() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )
    }

    /**
     * SDL 通过 JNI 调用此方法显示错误对话框（MC 26.3+ RenderPearl 初始化失败时
     * 调 SDL_ShowSimpleMessageBox）。方法名/签名由 libSDL3.so 硬编码解析，
     */
    fun messageboxShowMessageBox(
        flags: Int,
        title: String?,
        message: String?,
        buttonFlags: IntArray?,
        buttonIds: IntArray?,
        buttonTexts: Array<String>?,
        colors: IntArray?
    ): Int {
        val ids = buttonIds ?: intArrayOf(0)
        val texts = buttonTexts ?: arrayOf("OK")
        if (ids.isEmpty()) return -1
        val selection = intArrayOf(-1)
        val latch = CountDownLatch(1)
        runOnUiThread {
            try {
                val builder = AlertDialog.Builder(this).setCancelable(false)
                if (title != null) builder.setTitle(title)
                val extraButtons = ArrayList<Button>()
                if (ids.size > 3) {
                    val customView = LinearLayout(this)
                    customView.orientation = LinearLayout.VERTICAL
                    if (message != null) {
                        val messageScroll = ScrollView(this)
                        val messageView = TextView(this)
                        messageView.text = message
                        messageScroll.addView(messageView)
                        customView.addView(messageScroll)
                    }
                    for (i in 3 until ids.size) {
                        val button = Button(this)
                        button.text = texts[i]
                        customView.addView(button)
                        extraButtons.add(button)
                    }
                    builder.setView(customView)
                } else if (message != null) {
                    builder.setMessage(message)
                }
                val slotCount = minOf(ids.size, 3)
                for (i in 0 until slotCount) {
                    val id = ids[i]
                    val listener = DialogInterface.OnClickListener { dialog, _ ->
                        selection[0] = id
                        dialog.dismiss()
                    }
                    if (i == slotCount - 1) {
                        builder.setPositiveButton(texts[i], listener)
                    } else if (i == 0 && slotCount == 3) {
                        builder.setNeutralButton(texts[i], listener)
                    } else {
                        builder.setNegativeButton(texts[i], listener)
                    }
                }
                val dialog = builder.create()
                dialog.setOnDismissListener { latch.countDown() }
                for (i in 3 until ids.size) {
                    val id = ids[i]
                    extraButtons[i - 3].setOnClickListener {
                        selection[0] = id
                        dialog.dismiss()
                    }
                }
                dialog.show()
            } catch (e: Throwable) {
                Log.e("GameActivity", "Failed to show SDL message box", e)
                latch.countDown()
            }
        }
        try {
            latch.await()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return selection[0]
    }

    override fun onResume() {
        super.onResume()
        setupImmersiveMode()
    }

    override fun onPause() {
        super.onPause()
        // 手柄断开/切后台：别把 Shift、Space、鼠标键卡在按下状态
        runCatching { gamepadButtons.releaseAll() }
        runCatching { gamepadSticks.releaseAll() }
        if (inputReady && inputHandler.isGrabbing()) {
            inputHandler.onKeyDown(KeyEvent.KEYCODE_ESCAPE, null)
            inputHandler.onKeyUp(KeyEvent.KEYCODE_ESCAPE, null)
        }
    }

    internal fun stopGame() {
        if (::orchestrator.isInitialized) {
            orchestrator.stopGame()
        }
    }

    override fun onDestroy() {
        net.kdt.pojavlaunch.MainActivity.hostHandler = null
        // 结束游戏会话，让系统退出游戏模式（恢复普通调度/通知策略）
        if (MenuSetting.isGameMode) {
            com.verse.explorer.app.game.GameModeController.reportExit(this)
        }
        try {
            TerracottaController.setWaiting(this, true)
        } catch (e: Throwable) {
            VerseLogger.error("Terracotta setWaiting failed: ${e.message}")
        }
        stopGame()
        try {
            if (::orchestrator.isInitialized) {
                orchestrator.release()
            }
        } catch (e: Throwable) {
            VerseLogger.error("orchestrator.release() failed: ${e.message}")
        }
        // 仅当输入已安全启用过才复位：类从未初始化时调用会触发首次 loadLibrary（见 inputReady 注释）。
        if (inputReady) {
            CallbackBridge.nativeSetInputReady(false)
            CallbackBridge.setFCLBridge(null)
        }
        if (touchProxyEnabled) {
            TouchControllerProxy.clearPointers()
        }
        VerseLogger.close()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) setupImmersiveMode()
        // 指针捕获仅用于实体鼠标模式的相对移动。触屏模式下捕获会把触摸屏事件
        // 以相对形式送进 OnCapturedPointerListener（Android 14+ 行为），与触摸的
        // 绝对坐标流互相抢光标，导致可见箭头与实际点击位置错开（2.4.40 根因）
        if (hasFocus && (MenuSetting.isPhysicalMouseMode || hasPhysicalMouse())) {
            touchOverlay?.requestPointerCapture()
        } else if (!hasFocus) {
            // 失焦时释放指针捕获并复位实体鼠标按键状态，避免回到游戏后按键粘住/捕获错乱
            touchOverlay?.releasePointerCapture()
            inputHandler.resetMouseButtons()
        }
    }

    /** 是否连接了实体鼠标（与 ZL2 PhysicalMouseChecker 一致） */
    private fun hasPhysicalMouse(): Boolean =
        android.view.InputDevice.getDeviceIds().any { id ->
            android.view.InputDevice.getDevice(id)?.let {
                it.sources and android.view.InputDevice.SOURCE_MOUSE ==
                    android.view.InputDevice.SOURCE_MOUSE
            } == true
        }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (graphicOutputShown) {
            // 逐指针投递目标维护：新手势清空，其余事件清理已消亡的指针。
            // 放在所有提前 return 的分支之前，避免面板/快捷输入接管期间漏清理、
            // 指针 id 复用时旧目标被新手指误命中。
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                syntheticPointerTargets.clear()
            } else if (syntheticPointerTargets.isNotEmpty()) {
                val live = HashSet<Int>(ev.pointerCount)
                for (i in 0 until ev.pointerCount) live.add(ev.getPointerId(i))
                syntheticPointerTargets.keys.retainAll(live)
            }
            // 「禁用触摸输入」：只保留鼠标/键盘/手柄。蓝牙 HID 鼠标在部分 ROM 上会同时
            // 产生触摸事件，勾选此项后触摸屏事件整块丢弃，从源头消除重复点击。
            if (MenuSetting.isDisableTouchInput && !inputHandler.isMouseEvent(ev) &&
                ev.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE
            ) {
                return true
            }
            // 记录输入来源：实体鼠标和手指之间切换时，驱动「鼠标操作时隐藏」的控件组
            // （对齐 ZL2 的 switchControlLayer(WhenMouse / None)）
            if (inputHandler.isMouseEvent(ev) || ev.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
                controlLayout?.noteInputSource(CustomControls.ControlGroupData.INPUT_MOUSE)
            } else if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                controlLayout?.noteInputSource(CustomControls.ControlGroupData.INPUT_TOUCH)
            }
            if (multiplayerDialogOpen) {
                // 联机对话框打开时不把触摸透传给游戏
                return true
            }
            // 菜单悬浮球优先：命中时只把该指针合成单指事件交给球并消费，
            // 其余指针照常走下面的游戏触控 / 虚拟按键分发（参考 ZL2 的指针占用）。
            if (inGameControl?.handleMenuBallTouch(ev) == true) return true
            if (isTouchOnQuickInput(ev)) {
                // 快捷输入框可见时让 EditText 正常接收焦点与键盘
                return super.dispatchTouchEvent(ev)
            }
            // 双指下滑演示遮罩 / 控制面板可见：事件交给覆盖层视图处理（按钮可点击、手势可响应）
            if (inGameControl?.isOverlayVisible() == true) {
                return super.dispatchTouchEvent(ev)
            }
            // 实体鼠标：按键/滚轮/hover 统一交给输入层处理（参考 ZL2 的鼠标事件分发，
            // 不再依赖「实体鼠标控制」开关；否则鼠标只能移动虚拟光标，左右键无效）
            if (inputHandler.isMouseEvent(ev)) {
                if (inputHandler.handlePhysicalMouseEvent(ev)) return true
            }
            // TouchController 模组：把游戏区触摸按比例转发给模组，由模组处理虚拟按键
            if (touchProxyEnabled) {
                forwardTouchToProxy(ev)
            }
            // 手机触屏走普通 touch 事件（pointer capture 不影响触摸源）：
            //   · 虚拟按钮（方向键/功能键）→ 手动转发 touchOverlay（ControlLayout/ControlButton 消费）；
            //     手指抬起绝不判 tap（修复滑动误触点击 → 视角跳转，2.1.22）。
            //   · 双指下滑检测必须排除按钮指针：左手按键 + 右手滑动不会误触手势（2.1.21）。
            val buttonPointerIds = resolveButtonPointerIds(ev)
            // 启用悬浮球后双指下滑停用，不再跟踪手势（两条唤出通道互斥）
            // trackMultiTouch 对同手势后续 MOVE 持续返回 true 用于消费事件，
            // 但 fireSwipe 只能在刚刚达到阈值那一次调用，否则每个 MOVE 都会切换一次面板状态
            val gameControl = inGameControl
            if (!MenuSetting.showMenuBall &&
                gameControl != null && gameControl.trackMultiTouch(ev, buttonPointerIds)
            ) {
                if (gameControl.consumeSwipeTrigger()) {
                    VerseLogger.debug("TOUCH consumed by 2-finger swipe", "Control")
                    gameControl.fireSwipe()
                }
                return true
            }
            // 按钮拖动/对话框交互依赖 Android 原生触摸捕获——仅编辑模式整包交给覆盖层，
            // 由布局的 ViewGroup 目标链处理拖动与属性编辑。
            if (controlLayout?.getModifiable() == true) {
                touchOverlay?.dispatchTouchEvent(ev)
                return true
            }
            // 虚拟按钮指针统一走逐指针投递（见 dispatchButtonPointersSeparately）：
            // 不依赖覆盖层的 ViewGroup 目标链，手指落点顺序与同时按键数量互不影响。
            if (buttonPointerIds.isNotEmpty()) {
                dispatchButtonPointersSeparately(ev, buttonPointerIds)
            }
            diagDispatch(ev, buttonPointerIds, buttonPointerIds)
            // 快捷栏触控层：虚拟按钮优先，其余落在快捷栏矩形内的指针由它接管（点按/滑动切槽位）。
            // 接管的指针既不进游戏触控（否则会同时转视角），也不参与双指下滑手势。
            val hotbarPointerIds = hotbarOverlay?.handleTouch(ev, buttonPointerIds) ?: emptySet()
            val consumedIds = if (hotbarPointerIds.isEmpty()) buttonPointerIds
                else buttonPointerIds + hotbarPointerIds
            if (consumedIds.size < ev.pointerCount) {
                if (inputHandler.isGrabbing() && MenuSetting.isDisableLeftTouch) {
                    val mainIndex = (0 until ev.pointerCount)
                        .firstOrNull { ev.getPointerId(it) !in consumedIds } ?: 0
                    if (ev.getX(mainIndex) <= resources.displayMetrics.widthPixels / 2f) {
                        inputHandler.invalidateGrabBaseline()
                        return true
                    }
                }
                inputHandler.handleTouchEvent(ev, consumedIds)
            } else {
                // 全部指针都被虚拟按钮/快捷栏接管：游戏触控这一段没有事件，基线必须失效，
                // 否则手指离开按钮的第一帧按整段位移算 delta → 视角猛跳
                inputHandler.invalidateGrabBaseline()
            }
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    /**
     * 把触摸事件转发给 TouchController 模组：坐标按游戏画面尺寸归一化，
     * 指针 id 在启动器与模组之间保持独立映射，抬手/取消时释放对应指针。
     */
    private fun forwardTouchToProxy(ev: MotionEvent) {
        val width = textureView.width.coerceAtLeast(1).toFloat()
        val height = textureView.height.coerceAtLeast(1).toFloat()
        val originX = textureView.x
        val originY = textureView.y

        fun addPointer(index: Int) {
            val androidId = ev.getPointerId(index)
            var proxyId = proxyPointerIds.get(androidId, -1)
            if (proxyId == -1) {
                proxyId = nextProxyPointerId++
                proxyPointerIds.put(androidId, proxyId)
            }
            TouchControllerProxy.addPointer(
                proxyId,
                (ev.getX(index) - originX) / width,
                (ev.getY(index) - originY) / height
            )
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> addPointer(0)
            MotionEvent.ACTION_POINTER_DOWN -> addPointer(ev.actionIndex)
            MotionEvent.ACTION_MOVE -> for (i in 0 until ev.pointerCount) addPointer(i)
            MotionEvent.ACTION_POINTER_UP -> {
                val androidId = ev.getPointerId(ev.actionIndex)
                val proxyId = proxyPointerIds.get(androidId, -1)
                if (proxyId != -1) {
                    TouchControllerProxy.removePointer(proxyId)
                    proxyPointerIds.delete(androidId)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                for (i in 0 until proxyPointerIds.size()) {
                    TouchControllerProxy.removePointer(proxyPointerIds.valueAt(i))
                }
                proxyPointerIds.clear()
            }
        }
    }

    /** 分流诊断日志节流（MOVE 采样，仅 logcat） */
    private var lastDispatchDiagTime = 0L

    /** 分流诊断：按钮跳过 / 是否进入 inputHandler / 左触控拦截（定位滑动跳屏根因） */
    private fun diagDispatch(ev: MotionEvent, btnIdx: Set<Int>, skip: Set<Int>) {
        val now = System.currentTimeMillis()
        val isMove = ev.actionMasked == MotionEvent.ACTION_MOVE
        if (isMove && now - lastDispatchDiagTime < 150) return
        lastDispatchDiagTime = now
        val grabbing = inputHandler.isGrabbing()
        val disableLeft = MenuSetting.isDisableLeftTouch
        val toInput = skip.size < ev.pointerCount
        val mainIdx = (0 until ev.pointerCount).firstOrNull { ev.getPointerId(it) !in skip } ?: -1
        val mainX = if (mainIdx >= 0) ev.getX(mainIdx).toInt() else -1
        val leftSkip = toInput && grabbing && disableLeft && mainX <= resources.displayMetrics.widthPixels / 2
        VerseLogger.debug("disp btn=$btnIdx skip=$skip cnt=${ev.pointerCount} toInput=$toInput grab=$grabbing leftDisable=$disableLeft mainX=$mainX leftSkip=$leftSkip", "TouchDiag")
    }

    /** 返回落在虚拟按钮上的指针 index 集合（逐指针判定，支持多指） */
    private fun virtualControlPointerIndexes(ev: MotionEvent): Set<Int> {
        val hit = mutableSetOf<Int>()
        for (i in 0 until ev.pointerCount) {
            // 用窗口坐标（getX/getY）与按钮位置（同为窗口坐标）判定；
            // getRawX 是屏幕坐标，横屏刘海设备窗口未延伸进刘海区时两坐标系
            // 相差刘海宽度，命中判定整体偏移导致按键指针漏捕获（按键失灵）
            if (findControlViewAt(ev.getX(i), ev.getY(i)) != null) hit.add(i)
        }
        return hit
    }

    /** 找到坐标点（窗口坐标）命中的可见虚拟按钮/摇杆视图；未命中返回 null */
    private fun findControlViewAt(x: Float, y: Float): View? {
        val layout = controlLayout ?: return null
        val buttons = runCatching { layout.getButtonChildren() }.getOrNull() ?: return null
        // 倒序与 ViewGroup 的 z-order 派发一致：后添加的子按钮（如已展开的抽屉子键）优先命中
        for (index in buttons.indices.reversed()) {
            val v = buttons[index].getControlView() ?: continue
            if (v.visibility != View.VISIBLE) continue
            if (x >= v.x && x <= v.x + v.width && y >= v.y && y <= v.y + v.height) return v
        }
        return null
    }

    /** DOWN 时被虚拟按钮捕获的指针 id；抬起/取消后移除 */
    private val capturedButtonPointerIds = mutableSetOf<Int>()

    /** 逐指针合成流当前投递的目标控件（pointerId → 视图）；抬手/取消后移除 */
    private val syntheticPointerTargets = mutableMapOf<Int, View>()

    /**
     * 逐指针投递按钮事件：为每根按钮指单独维护一条 DOWN → MOVE → UP 的单指事件流，
     * 直接投递给按下时命中的控件（按钮/摇杆），不再经过 ControlLayout 的 ViewGroup 分发。
     *
     * 为什么不能把合成的单指事件交给 ViewGroup 分发：ViewGroup 的触摸目标链由
     * ACTION_DOWN 重置、按 pointer id（合成事件的 id 恒为 0）登记。同时按多个按键时，
     * 后按下的键的合成 DOWN 会清掉先按下的键的 target，先按下的键收不到抬起（粘键），
     * 后按下的键被别的指针的抬手事件提前释放（断触）。
     * 直接投递后每根手指只影响自己的控件，落点顺序与同时按键数量互不影响。
     */
    private fun dispatchButtonPointersSeparately(ev: MotionEvent, pointerIds: Set<Int>) {
        val layout = controlLayout ?: return
        val actionMasked = ev.actionMasked
        if (actionMasked == MotionEvent.ACTION_DOWN) {
            // 新手势开始：清掉上一手势可能残留的目标
            syntheticPointerTargets.clear()
        }
        if (actionMasked == MotionEvent.ACTION_CANCEL) {
            for ((id, target) in syntheticPointerTargets.toList()) {
                sendSyntheticPointer(layout, target, id, MotionEvent.ACTION_CANCEL, 0f, 0f, ev)
            }
            syntheticPointerTargets.clear()
            return
        }
        val actionIndexId = runCatching { ev.getPointerId(ev.actionIndex) }.getOrDefault(-1)
        for (i in 0 until ev.pointerCount) {
            val id = ev.getPointerId(i)
            if (id !in pointerIds) continue
            val x = ev.getX(i)
            val y = ev.getY(i)
            var target = syntheticPointerTargets[id]
            if (target == null) {
                // 只在指针按下那一刻建立目标（捕获记录已保证落点在按钮上）
                val isDown = actionMasked == MotionEvent.ACTION_DOWN ||
                    (actionMasked == MotionEvent.ACTION_POINTER_DOWN && id == actionIndexId)
                if (!isDown) continue
                target = findControlViewAt(x, y) ?: continue
                syntheticPointerTargets[id] = target
                sendSyntheticPointer(layout, target, id, MotionEvent.ACTION_DOWN, x, y, ev)
                continue
            }
            val action = when (actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                    if (id == actionIndexId) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
                else -> MotionEvent.ACTION_MOVE
            }
            sendSyntheticPointer(layout, target, id, action, x, y, ev)
            if (action == MotionEvent.ACTION_UP) {
                syntheticPointerTargets.remove(id)
                // 兜底释放摇杆方向（控件自身已处理时再次调用为无操作）
                layout.releaseJoystickKeys(id)
            }
        }
        if (syntheticPointerTargets.isNotEmpty()) {
            // 自愈：清理已经消亡的指针
            val live = HashSet<Int>(ev.pointerCount)
            for (i in 0 until ev.pointerCount) live.add(ev.getPointerId(i))
            syntheticPointerTargets.keys.retainAll(live)
        }
    }

    /**
     * 把窗口坐标的触点转换成目标控件局部坐标，构造单指事件直接投递给控件。
     * 事件指针 id 恒为 0，真实指针 id 通过 ControlLayout.setSyntheticPointerId 透传
     * （摇杆/按钮靠它区分不同手指的合成流）。
     */
    private fun sendSyntheticPointer(
        layout: ControlLayout,
        target: View,
        pointerId: Int,
        action: Int,
        windowX: Float,
        windowY: Float,
        ev: MotionEvent
    ) {
        val loc = IntArray(2)
        layout.getLocationInWindow(loc)
        val localX = windowX - loc[0] - target.x
        val localY = windowY - loc[1] - target.y
        val synthetic = MotionEvent.obtain(
            ev.downTime, ev.eventTime, action, localX, localY, ev.metaState
        )
        layout.setSyntheticPointerId(pointerId)
        try {
            runCatching { target.dispatchTouchEvent(synthetic) }
        } finally {
            layout.setSyntheticPointerId(-1)
            synthetic.recycle()
        }
    }

    /**
     * 计算本次事件中属于虚拟按钮的指针 id 集合，并维护捕获记录。
     * 指针按下时落在按钮上即被捕获，此后无论滑到哪里（坐标命中早已失效），
     * 其 MOVE/UP 都必须继续送进 ControlLayout，按钮才能在抬手时释放按键；
     * 同时这些指针不会进入游戏触控，也不会参与双指下滑手势判定。
     */
    private fun resolveButtonPointerIds(ev: MotionEvent): Set<Int> {
        // 自愈：清理指向已消亡指针的陈旧捕获记录（如覆盖层接管期间漏掉收尾）
        capturedButtonPointerIds.retainAll { id ->
            (0 until ev.pointerCount).any { ev.getPointerId(it) == id }
        }
        val hitIndexes = virtualControlPointerIndexes(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN ->
                if (0 in hitIndexes) capturedButtonPointerIds.add(ev.getPointerId(0))
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = ev.actionIndex
                if (idx in hitIndexes) capturedButtonPointerIds.add(ev.getPointerId(idx))
            }
            else -> {}
        }
        // 指针角色只在按下时锁定：滑动视角的手指经过按钮上方时不能被临时判成按钮指针，
        // 否则该指针会被排除出游戏触控，表现为鼠标/视角滑到按钮上就卡住不动。
        val ids = mutableSetOf<Int>()
        ids.addAll(capturedButtonPointerIds)
        when (ev.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> capturedButtonPointerIds.clear()
            MotionEvent.ACTION_POINTER_UP ->
                capturedButtonPointerIds.remove(ev.getPointerId(ev.actionIndex))
        }
        return ids
    }

    private fun isTouchOnQuickInput(ev: MotionEvent): Boolean {
        val input = touchCharInput ?: return false
        if (input.visibility != View.VISIBLE) return false
        val location = IntArray(2)
        input.getLocationOnScreen(location)
        return ev.rawX >= location[0] && ev.rawX <= location[0] + input.width &&
            ev.rawY >= location[1] && ev.rawY <= location[1] + input.height
    }

    // ===================== 软键盘收起检测 =====================

    private var lastImeVisible = false

    /**
     * 监听软键盘可见性：输入法被手势/系统收起按钮隐藏时（不经过返回键，onKeyPreIme 收不到），
     * 及时结束游戏内快捷输入状态，避免「键盘关掉了还能打字」。
     * IME 从可见变为不可见后延迟 100ms 再确认窗口仍有焦点，
     * 避免弹窗失焦或切换界面瞬间的 insets 抖动误关输入状态；
     * 确认后调用 TouchCharInput.disableActiveInput()（隐藏输入框、清焦点、复位活动状态）。
     */
    private fun installImeCloseWatcher() {
        val decor = window.decorView
        decor.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                val imeVisible = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    decor.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                } else {
                    val r = Rect()
                    decor.getWindowVisibleDisplayFrame(r)
                    val rootHeight = decor.rootView.height
                    rootHeight > 0 && rootHeight - r.bottom > rootHeight / 4
                }
                if (lastImeVisible && !imeVisible) {
                    decor.postDelayed({
                        if (window.decorView.hasWindowFocus() && TouchCharInput.isActive()) {
                            TouchCharInput.disableActiveInput()
                            VerseLogger.info("软键盘已收起，结束游戏内输入", "Input")
                        }
                    }, 100)
                }
                lastImeVisible = imeVisible
            }
        })
    }

    override fun onLog(log: String) {
        VerseLogger.info(log.replace("\n", ""), "Minecraft")
        logWindow?.appendLog(log)
        // 兜底：部分版本日志不含 atlas/blocks，但仍以 Surface 首帧渲染为准（见 onSurfaceTextureUpdated）。
        if (!inputReady && log.contains("atlas/blocks")) {
            inputReady = true
            graphicOutputShown = true
            runOnUiThread { onGraphicOutput() }
        }
    }

    override fun onExit(code: Int) {
        orchestrator.handleGameExit(code)
    }

    /**
     * 手柄按键走 GLFW direct gamepad 通道：游戏 glfwInit 成功开启后由 native 回调
     * CallbackBridge.onDirectInputEnable 置位 sGamepadDirectInput，此时把按键写进
     * 手柄共享缓冲交给游戏原生识别，不再当作键盘事件下发（否则同一次按下会被
     * 键盘与手柄两条路各处理一遍）。
     * 未开启时返回 false，保持原有键盘映射路径不变。
     */
    private fun consumeGamepadKey(event: android.view.KeyEvent): Boolean {
        if (!org.lwjgl.glfw.CallbackBridge.sGamepadDirectInput) return false
        val src = event.source
        val fromGamepad = (src and android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD ||
            (src and android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK
        if (!fromGamepad) return false
        com.tungsten.fcl.game.sdl.handleGamepadKeyEvent(event)
        return true
    }

    /** 手柄摇杆/扳机/十字键轴：同样是 GLFW direct gamepad 通道，开启后交给游戏原生处理 */
    private fun consumeGamepadMotion(event: android.view.MotionEvent): Boolean {
        if (!org.lwjgl.glfw.CallbackBridge.sGamepadDirectInput) return false
        if ((event.source and android.view.InputDevice.SOURCE_JOYSTICK) != android.view.InputDevice.SOURCE_JOYSTICK) {
            return false
        }
        if (event.action != android.view.MotionEvent.ACTION_MOVE) return false
        com.tungsten.fcl.game.sdl.handleGamepadMotionEvent(event)
        return true
    }

    /**
     * 外接键盘事件在进入视图层级之前接管（与 FCL 的 JVMActivity.dispatchKeyEvent 同构）。
     *
     * 为什么不能只靠 onKeyDown：游戏容器里有可聚焦的 Compose 浮层与 TouchCharInput，
     * Android 会先问聚焦视图，ESC / F1-F12 / Shift 这些键会被它们消费掉，onKeyDown 收不到；
     * dispatchKeyEvent 是唯一能保证「先拿到」的位置。
     * 软键盘事件与返回键仍走原有链路，输入法弹出时（touchCharInput 可用）不拦截。
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val soft = (event.flags and android.view.KeyEvent.FLAG_SOFT_KEYBOARD) ==
            android.view.KeyEvent.FLAG_SOFT_KEYBOARD
        // 软键盘事件交回视图/输入法，不进游戏
        if (soft) return super.dispatchKeyEvent(event)

        // 手柄 ABXY/十字键/Start：直通关闭时按 ZL2 默认键位映射成键鼠
        if (!org.lwjgl.glfw.CallbackBridge.sGamepadDirectInput &&
            gamepadButtons.isGamepadSource(event) &&
            gamepadButtons.handleKey(event, inGame = inputHandler.isGrabbing())
        ) {
            return true
        }

        // 物理键盘：不再用 touchCharInput.isEnabled 做整体拦截。之前一旦游戏内输入框
        // 处于开启状态，所有物理键（含 ESC）都被丢给视图层，游戏收不到 → 用户反馈
        // 「键鼠 ESC 按了没反应，只能用虚拟按键」。FCL 也是无条件下发给游戏。
        if (inputHandler.handleHardwareKeyEvent(event)) return true

        // 返回键（含部分 ROM 把键盘 ESC 映射成 BACK 的情况）：在 Activity 层直接给游戏
        // 发一对 ESC 呼出暂停菜单。不能只写在 onKeyDown —— 可聚焦的 Compose 浮层、
        // 输入框以及 Android 13+ 的预测性返回都可能先把 BACK 消费掉，onKeyDown 收不到。
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK &&
            !isMouseBackEvent(event) &&
            !TouchCharInput.isActive()
        ) {
            if (event.action == android.view.KeyEvent.ACTION_UP && event.repeatCount == 0) {
                inputHandler.onKeyDown(android.view.KeyEvent.KEYCODE_ESCAPE, null)
                inputHandler.onKeyUp(android.view.KeyEvent.KEYCODE_ESCAPE, null)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** 部分 ROM 把鼠标右键转成 BACK：这类事件要按鼠标右键走，不能当返回键发 ESC */
    private fun isMouseBackEvent(event: android.view.KeyEvent): Boolean {
        if (event.device == null) return false
        val src = event.source
        return (src and android.view.InputDevice.SOURCE_MOUSE_RELATIVE) ==
            android.view.InputDevice.SOURCE_MOUSE_RELATIVE ||
            (src and android.view.InputDevice.SOURCE_MOUSE) == android.view.InputDevice.SOURCE_MOUSE
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        // 手柄按键：驱动「手柄操作时隐藏」的控件组（触摸/鼠标事件会切回去）
        event?.let {
            val src = it.source
            if (src and android.view.InputDevice.SOURCE_GAMEPAD == android.view.InputDevice.SOURCE_GAMEPAD ||
                src and android.view.InputDevice.SOURCE_JOYSTICK == android.view.InputDevice.SOURCE_JOYSTICK
            ) {
                controlLayout?.noteInputSource(CustomControls.ControlGroupData.INPUT_GAMEPAD)
            }
        }
        if (event != null && consumeGamepadKey(event)) return true
        if (inputHandler.onKeyDown(keyCode, event)) return true
        // 游戏内返回键 = 给游戏发一对 ESC（呼出暂停菜单），不退出界面；
        // 软键盘开启时返回键交给字符输入视图收起键盘
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK && !TouchCharInput.isActive()) {
            if (event?.action != android.view.KeyEvent.ACTION_UP) return true
            inputHandler.onKeyDown(android.view.KeyEvent.KEYCODE_ESCAPE, null)
            inputHandler.onKeyUp(android.view.KeyEvent.KEYCODE_ESCAPE, null)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (event != null && consumeGamepadKey(event)) return true
        if (inputHandler.onKeyUp(keyCode, event)) return true
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK && !TouchCharInput.isActive()) return true
        return super.onKeyUp(keyCode, event)
    }

    /** 外接键鼠兜底：物理鼠标 hover/按钮/滚轮在 Activity 层统一接入，避免被视图拦截 */
    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        // 鼠标 hover / 手柄摇杆都会走 generic motion：据此记录最后输入来源
        val src = event.source
        if (src and android.view.InputDevice.SOURCE_MOUSE == android.view.InputDevice.SOURCE_MOUSE) {
            controlLayout?.noteInputSource(CustomControls.ControlGroupData.INPUT_MOUSE)
        } else if (src and android.view.InputDevice.SOURCE_GAMEPAD == android.view.InputDevice.SOURCE_GAMEPAD ||
            src and android.view.InputDevice.SOURCE_JOYSTICK == android.view.InputDevice.SOURCE_JOYSTICK
        ) {
            controlLayout?.noteInputSource(CustomControls.ControlGroupData.INPUT_GAMEPAD)
        }
        if (consumeGamepadMotion(event)) return true
        // 直通关闭时用手柄摇杆软件映射（左摇杆 WASD、右摇杆视角），
        // 否则摇杆事件会被整块丢弃，玩家看到的就是"摇杆没反应"
        if (!org.lwjgl.glfw.CallbackBridge.sGamepadDirectInput) {
            // 扳机（LT/RT）→ 鼠标右/左键，与 ZL2 默认映射一致
            if (gamepadButtons.handleMotion(event)) return true
            if (gamepadSticks.handle(event)) return true
        }
        if (inputHandler.handleGenericMotion(event)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onCursorModeChange(mode: Int) {
        inputHandler.setCursorMode(mode)
        // 进入 GUI 态时把逻辑光标复位到屏幕中心（MC 默认鼠标在窗口中心），
        // 避免可见圆点与游戏实际鼠标位置错开（SLIDE 相对移动模式会放大该错位）
        if (mode == FCLBridge.CursorEnabled) {
            inputHandler.centerCursor()
        }
        cursorView?.visibility = if (mode == FCLBridge.CursorEnabled) View.VISIBLE else View.GONE
    }

    override fun onHitResultTypeChange(type: Int) {
        hitResultType = type
    }

    private var simulatedKeyboardDialog: android.app.Dialog? = null

    /** 打开模拟键盘：纯 View 面板（补全 F1-F12 / 符号 / 方向键，可按住组合） */
    fun showSimulatedKeyboard() {
        if (simulatedKeyboardDialog?.isShowing == true) return
        val dialog = android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        val view = createSimulatedKeyboardView(
            context = this,
            onKey = { code, pressed -> inputHandler.sendVirtualKey(code, pressed) },
            onChar = { ch -> inputHandler.sendVirtualChar(ch) },
            onClose = { runCatching { dialog.dismiss() } }
        )
        dialog.setContentView(view)
        dialog.window?.setLayout(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        )
        dialog.setOnDismissListener { simulatedKeyboardDialog = null }
        runCatching { dialog.show() }.onFailure {
            VerseLogger.error("模拟键盘打开失败: ${it.message}", "Control")
            simulatedKeyboardDialog = null
        }
        simulatedKeyboardDialog = dialog.takeIf { it.isShowing }
    }

    fun onGraphicOutput() {
        VerseLogger.debug("onGraphicOutput fired, surface=${textureView?.width}x${textureView?.height}", "Input")
        statusOverlay.hide()
        // 首帧就绪：把游戏会话从「加载中」切到正式游戏态，系统据此保持游戏模式
        if (MenuSetting.isGameMode && !gameModeReported) {
            gameModeReported = true
            com.verse.explorer.app.game.GameModeController.reportGameplay(this, loading = false)
            com.verse.explorer.app.game.GameModeController.logCurrentMode(this)
        }
        // 此处无需重复推送；isInputReady 打开后再推送会触发 GLFW WindowSize 回调，可能干扰渲染循环。
        // textureView?.let { CallbackBridge.sendUpdateWindowSize(it.width, it.height) }
        CallbackBridge.nativeSetInputReady(true)
        setupTouchControls()
        mountInGameControlOverlay()
        // MC 启动必先进主菜单（GUI 态），但光标模式回调仅在变化时触发——
        // 主动按 GUI 态初始化一次：显示箭头光标并归中（否则主菜单拖动无可见光标）
        onCursorModeChange(FCLBridge.CursorEnabled)
        logWindow?.let {
            it.setVisibility(MenuSetting.isShowLog || MenuSetting.isAutoShowLog)
            if (!MenuSetting.isShowLog && MenuSetting.isAutoShowLog) {
                it.setVisibility(false)
            }
        }
    }

    /**
     * 输入经 org.lwjgl.glfw.CallbackBridge 直达游戏 GLFW 窗口。
     */
    private fun setupTouchControls() {
        if (touchOverlay != null) return
        // 安装了 TouchController 模组时由模组绘制自己的触控界面，内置布局不再挂载，
        // 避免两套控件互相遮挡、重复响应
        if (touchProxyEnabled && TouchControllerProxy.isRunning()) {
            VerseLogger.info("TouchController 模组接管触控，跳过内置触控布局", "Touch")
            return
        }
        try {
            Tools.init(this)
            LauncherPreferences.init(this)
            // 依赖 org.lwjgl.glfw.CallbackBridge.physicalWidth/Height（ControlData.getControlLayoutVariables）。
            // 未设置时 bottom = 0 - height 为负，方向键（▲◀▶▼）被定位到屏幕外不可见。
            org.lwjgl.glfw.CallbackBridge.physicalHeight = resources.displayMetrics.heightPixels
            org.lwjgl.glfw.CallbackBridge.physicalWidth = resources.displayMetrics.widthPixels

            val surface = MinecraftGLSurface(this)
            surface.id = R.id.main_game_render_view

            val layout = ControlLayout(this)
            layout.setModifiable(false)
            // 仓库布局（如基岩版触控）的 pointerFollow 视角按钮：GUI 态拖动移动光标
            layout.setPointerFollowMoveListener { dx, dy -> inputHandler.movePointerBy(dx, dy) }
            controlLayout = layout

            val jsonPath = Tools.CTRLMAP_PATH + "/Default.json"
            val defaultFile = java.io.File(jsonPath)
            // 官方布局含 Keyboard/GUI/PRI/SEC/Mouse/Debug/Chat/Tab/3rd/▲◀▶▼/Inv/◇/⬛ 共 16 键。一次性标记，之后保留用户自定义布局。
            val pojavMark = java.io.File(Tools.CTRLMAP_PATH, ".pojav_default_v1")
            if (!defaultFile.exists() || !pojavMark.exists()) {
                runCatching {
                    assets.open("game/default_controls.json").use { input ->
                        defaultFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    pojavMark.writeText("pojav-default-v1")
                    VerseLogger.info("已部署官方触控布局（16 键）到 $jsonPath", "Touch")
                }.onFailure {
                    VerseLogger.warn("部署官方布局失败，回退 CustomControls 生成: ${it.message}", "Touch")
                    if (!defaultFile.exists()) {
                        CustomControls(this).save(jsonPath)
                    }
                }
            }

            // Default.json 部署后不再跟随 APK 更新（避免覆盖用户调整），新增默认按键
            // 只能靠一次性迁移补进已存在的布局。ESC 放在左上角，是暂停/退出界面的主入口。
            val escMark = java.io.File(Tools.CTRLMAP_PATH, ".verse_esc_v1")
            if (!escMark.exists()) {
                runCatching {
                    if (com.verse.explorer.app.game.DefaultLayoutMigrator.ensureEscButton(defaultFile)) {
                        VerseLogger.info("默认触控布局已补上 ESC 键", "Touch")
                    }
                    escMark.writeText("esc-v1")
                }.onFailure { VerseLogger.warn("补 ESC 键失败: ${it.message}", "Touch") }
            }

            // 默认布局优先级：版本级指定 > 控制面板「设为默认」> 部署的官方 Default.json
            val versionLayout = com.verse.explorer.core.data.VersionSettingsRepository(this)
                .getVersionSettings(intent.getStringExtra("versionId") ?: "")
                .takeIf { !it.usesGlobal && it.controller.isNotBlank() }
                ?.let { java.io.File(Tools.CTRLMAP_PATH, it.controller + ".json") }
                ?.takeIf { it.exists() }
            val loadPath = versionLayout?.absolutePath
                ?: LauncherPreferences.PREF_DEFAULTCTRL_PATH
                ?: jsonPath
            // 自动吸附的缩放折算必须在首次加载前写入，保证布局一次加载到位，
            // 不再在控制面板挂载时二次 loadLayout（摇杆库在 attach 后 100ms 内
            // 重载布局会让其内部回调拿到空父容器而崩溃）
            if (MenuSetting.isAutoFit) {
                LauncherPreferences.PREF_BUTTONSIZE =
                    (100 - MenuSetting.autoFitDist * 3).coerceIn(70, 100).toFloat()
            }
            layout.loadLayout(loadPath)

            // 触摸分发：手机触屏走普通 touch 事件（Activity dispatchTouchEvent 手动分流，
            // 滑动转视角由指针捕获（captured pointer，isGrabbing 时）驱动。
            val touchpad = Touchpad(this, null)
            org.lwjgl.glfw.CallbackBridge.addGrabListener(touchpad)

            // 启动器控制设置持久化的陀螺仪项同步到运行时偏好（GyroControl 构造时即读取平滑窗口）
            LauncherPreferences.PREF_GYRO_INVERT_X = MenuSetting.isInvertGyroscope
            LauncherPreferences.PREF_GYRO_INVERT_Y = MenuSetting.isInvertGyroscope
            LauncherPreferences.PREF_GYRO_SENSITIVITY = MenuSetting.gyroFactor()
            LauncherPreferences.PREF_GYRO_SAMPLE_RATE = MenuSetting.gyroscopeSampleRate
            LauncherPreferences.PREF_GYRO_SMOOTHING = MenuSetting.isGyroscopeSmoothing
            LauncherPreferences.PREF_GYRO_SMOOTHING_WINDOW = MenuSetting.gyroscopeSmoothingWindow
            val gyro = GyroControl(this)
            gyroControl = gyro
            if (MenuSetting.isEnableGyroscope) {
                gyro.enable()
            }

            val charInput = TouchCharInput(this).apply {
                setCharacterSender(LwjglCharSender())
                visibility = View.GONE
            }
            touchCharInput = charInput
            //「Mouse」特殊按钮在 Verse 未实现虚拟鼠标模式，仅在 GUI 态显示光标，不重复接线
            net.kdt.pojavlaunch.MainActivity.hostHandler = { action ->
                runOnUiThread {
                    if (action == "keyboard") showQuickInput()
                }
            }

            val logWin = LogWindow(this)
            logWindow = logWin

            val cursor = android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_mouse_cursor)
                // 图形必须填满视图：默认 FIT_CENTER 会四周留白，导致箭头尖端偏离视图 (0,0) 热点
                scaleType = android.widget.ImageView.ScaleType.FIT_XY
                visibility = View.GONE
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            cursorView = cursor

            val density = resources.displayMetrics.density

            val overlay = FrameLayout(this)
            // 指针捕获只对「已获得焦点的可聚焦视图」生效：不设可聚焦/不请求焦点时
            // requestPointerCapture 不会真正捕获，鼠标相对位移就收不到，视角无法转动
            overlay.isFocusable = true
            overlay.isFocusableInTouchMode = true
            overlay.addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            overlay.addView(touchpad, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // 快捷栏（物品栏）触控层：叠在游戏画面之上、虚拟按钮之下——
            // 与自定义布局的按钮重叠时按钮优先，其余区域点按/滑动切换快捷栏槽位
            val hotbar = HotbarOverlayView(this)
            hotbarOverlay = hotbar
            overlay.addView(hotbar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            overlay.addView(layout, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            overlay.addView(logWin, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (200 * density).toInt(),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = (40 * density).toInt() })
            overlay.addView(charInput, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = (16 * density).toInt() })
            overlay.addView(cursor, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            this.addContentView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            touchOverlay = overlay
            // 挂载后请求焦点，配合 onWindowFocusChanged 申请指针捕获（顺序与 FCL 一致）
            overlay.requestFocus()
            // 挂载后再应用指针尺寸：addView 传入的 LayoutParams 会覆盖先前设置的值，
            // 若提前设置会导致 ImageView 按图片原始像素（大图）渲染成巨大光标
            applyCursorStyle()

            // 指针捕获（相对移动）接 inputHandler；hover/按钮/滚轮由 Activity 层
            // dispatchGenericMotionEvent 统一分发，避免双份处理
            overlay.setOnCapturedPointerListener { _, ev -> inputHandler.handleCapturedPointer(ev) }

            // 指针热点（百分比）对齐逻辑光标位置，再叠加用户设置的偏移量。
            // 尺寸必须与 applyCursorStyle() 设置的视图尺寸一致（mouseSize*density），
            // 旧实现按 2 倍尺寸算热点，指针图形相对真实点击点整体偏移（官网 1.8.3 反馈：
            // 光标在右、取到的物品在左）；对齐 ZL2 mouseFixedPosition 的 sizePx 用法。
            inputHandler.cursorMoveListener = { x, y ->
                cursorView?.let {
                    val size = MenuSetting.mouseSize * density
                    val hp = com.verse.explorer.app.data.MousePointerSetting.hotspot(currentCursorShape)
                    it.x = x - size * hp[0] / 100f + MenuSetting.mouseOffsetX * density
                    it.y = y - size * hp[1] / 100f + MenuSetting.mouseOffsetY * density
                }
            }

            // GUI 态触摸坐标 → MC 鼠标坐标的精确映射：
            // 刘海避让给 gameRoot 加 padding 后 TextureView 整体右移，画面与窗口坐标错开；
            // 渲染分辨率按百分比缩放时，窗口坐标空间小于屏幕，触摸坐标必须同步乘以比例，
            // 否则改分辨率后点击位置与画面错位。
            // 实际缓冲尺寸统一取 GameSurfaceSize（启动/OnSurfaceChanged/分辨率滑条都会更新），
            // 不再用 displayMetrics 临时估算，避免与真实 framebuffer 尺寸不一致导致
            // 鼠标落点偏移、屏幕部分区域移不动。
            inputHandler.pointerMapper = { x, y ->
                val tv = textureView
                val st = tv?.surfaceTexture
                if (tv == null || st == null || st.isReleased || tv.width <= 0 || tv.height <= 0) {
                    null
                } else {
                    val loc = IntArray(2)
                    tv.getLocationInWindow(loc)
                    val renderWidth = if (GameSurfaceSize.renderWidth > 0) {
                        GameSurfaceSize.renderWidth
                    } else {
                        val metrics = resources.displayMetrics
                        if (FCLBridge.FORCE_RESOLUTION) {
                            FCLBridge.FORCE_RESOLUTION_WIDTH
                        } else {
                            MenuSetting.resolveRenderSize(metrics.widthPixels, metrics.heightPixels).first
                        }
                    }
                    val renderHeight = if (GameSurfaceSize.renderHeight > 0) {
                        GameSurfaceSize.renderHeight
                    } else {
                        val metrics = resources.displayMetrics
                        if (FCLBridge.FORCE_RESOLUTION) {
                            FCLBridge.FORCE_RESOLUTION_HEIGHT
                        } else {
                            MenuSetting.resolveRenderSize(metrics.widthPixels, metrics.heightPixels).second
                        }
                    }
                    val scaleX = renderWidth.toFloat() / tv.width
                    val scaleY = renderHeight.toFloat() / tv.height
                    Pair(
                        ((x - loc[0]) * scaleX).toInt().coerceIn(0, renderWidth),
                        ((y - loc[1]) * scaleY).toInt().coerceIn(0, renderHeight)
                    )
                }
            }

            layout.setControlVisible(true)
            // 挂载后按当前物理鼠标模式与抓取状态同步一次指针捕获（JVM 早于 UI 就绪的抓取态）
            inputHandler.syncCapturedPointer()
            VerseLogger.info("触控覆盖层已挂载: layout=${layout.mLayoutFileName}, buttons=${layout.getButtonChildren().size}", "Touch")
        } catch (t: Throwable) {
            VerseLogger.error("触控覆盖层挂载失败: ${t.message}", "Touch")
        }
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        VerseLogger.info("Surface texture available: ${width}x${height}")
        val s = Surface(surfaceTexture)
        surface = s
        // 游戏已经在跑（旋转/切前后台导致 Surface 重建）：按 FCL JVMActivity.onSurfaceTextureAvailable
        // 的 isRunning 分支重连，不能当成首次创建——否则会重复走启动流程或干脆把 JVM 弄崩。
        if (::orchestrator.isInitialized && orchestrator.isGameRunning) {
            runCatching {
                val bridge = currentBridge
                bridge?.setSurfaceDestroyed(false)
                bridge?.setSurfaceTexture(surfaceTexture)
                // FCL: CallbackBridge.setupBridgeWindow(nativeSurface)
                org.lwjgl.glfw.CallbackBridge.setupBridgeWindow(s)
                val resolved = MenuSetting.resolveRenderSize(width, height)
                surfaceTexture.setDefaultBufferSize(resolved.first, resolved.second)
                GameSurfaceSize.update(resolved.first, resolved.second)
                org.lwjgl.glfw.CallbackBridge.windowWidth = resolved.first
                org.lwjgl.glfw.CallbackBridge.windowHeight = resolved.second
                // SDL 渲染路径重新绑定 Surface（26.3+）
                SdlBridge.prepareSurface(this, s, textureView.parent as ViewGroup)
                orchestrator.onSurfaceChanged(width, height)
                orchestrator.onSurfaceReattached()
                VerseLogger.info("Surface 重建完成，已重连渲染输出（JVM 未重启）")
            }.onFailure { VerseLogger.error("Surface 重连失败: ${it.message}") }
            return
        }
        if (::orchestrator.isInitialized) {
            orchestrator.onSurfaceCreated(s, surfaceTexture)
            orchestrator.onSurfaceChanged(width, height)
        }
        // 尺寸与 SDL 窗口宽高必须在 prepareSurface 之前落地：prepareSurface 内部会
        // externalInitialize → SDLSurface.surfaceChanged，SDL 侧用它作为窗口尺寸；
        // 此时若 CallbackBridge.windowWidth/Height 仍为 0，SDL 会按 0x0 建窗口与 GL surface。
        // 与 FCL JVMActivity.onSurfaceTextureAvailable 同序（先 setDefaultBufferSize +
        // windowWidth/Height，再 prepareSurface）。
        val resolvedSize = MenuSetting.resolveRenderSize(width, height)
        var sdlWidth = resolvedSize.first
        var sdlHeight = resolvedSize.second
        if (FCLBridge.FORCE_RESOLUTION) {
            sdlWidth = FCLBridge.FORCE_RESOLUTION_WIDTH
            sdlHeight = FCLBridge.FORCE_RESOLUTION_HEIGHT
        }
        surfaceTexture.setDefaultBufferSize(sdlWidth, sdlHeight)
        GameSurfaceSize.update(sdlWidth, sdlHeight)
        org.lwjgl.glfw.CallbackBridge.windowWidth = sdlWidth
        org.lwjgl.glfw.CallbackBridge.windowHeight = sdlHeight
        // MC 26.3+ 走 SDL 渲染路径：Surface 就绪即注册到 SdlBridge，
        // 供游戏 JVM 内 notifyLauncher(ACTION_INIT_LAUNCHER_INTEGRATION) 完成 SDL3 绑定。
        // (ViewGroup) textureView.getParent()）：SDLActivity.externalInitialize 把它
        // 存为 mLayout，游戏内启用相对鼠标时 SDLControllerManager 对 mLayout 调
        // requestPointerCapture()，传 null 会在进世界时 NPE → JVM abort
        SdlBridge.prepareSurface(this, s, textureView.parent as ViewGroup)
    }

    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        VerseLogger.info("Surface texture size changed: ${width}x${height}")
        if (::orchestrator.isInitialized) {
            orchestrator.onSurfaceChanged(width, height)
            // 尺寸变化时同步 setDefaultBufferSize + pushEventWindow，保证窗口缩放不产生错位黑块
            val resolvedSize = MenuSetting.resolveRenderSize(width, height)
            var winWidth = resolvedSize.first
            var winHeight = resolvedSize.second
            if (FCLBridge.FORCE_RESOLUTION) {
                winWidth = FCLBridge.FORCE_RESOLUTION_WIDTH
                winHeight = FCLBridge.FORCE_RESOLUTION_HEIGHT
            }
            val bridge = orchestrator.fclBridge
            if (bridge != null) {
                surfaceTexture.setDefaultBufferSize(winWidth, winHeight)
                GameSurfaceSize.update(winWidth, winHeight)
                // pushEventWindow 依赖游戏 JVM 侧 org.lwjgl.glfw.CallbackBridge；只在游戏已运行
                // （execute 完成、类已成功初始化）后推送，execute 前调用会污染类状态导致启动失败。
                if (graphicOutputShown) {
                    runCatching {
                        bridge.pushEventWindow(winWidth, winHeight)
                    }
                }
            }
            // SDL 渲染路径同步窗口尺寸（MC 26.3+）；surfaceChanged 内部按 SdlBridge 启用态自行跳过
            val sdlSurface = org.libsdl.app.SDLActivity.getSDLSurface()
            if (sdlSurface != null && SdlBridge.sdlEnabled) {
                runCatching {
                    // 屏幕旋转同步：横屏锁定后 display.rotation 可能晚于 Surface 就绪才生效，
                    // 尺寸变化时再补一次，避免 SDL 仍按竖屏自然方向计算窗口
                    org.libsdl.app.SDLActivity.nativeSetNaturalOrientation(
                        org.libsdl.app.SDLActivity.getNaturalOrientation()
                    )
                    org.libsdl.app.SDLActivity.onNativeRotationChanged(
                        org.libsdl.app.SDLActivity.getCurrentRotation()
                    )
                    sdlSurface.surfaceChanged()
                    sdlSurface.nativeResize(winWidth, winHeight)
                }
            }
        }
    }

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        VerseLogger.info("Surface texture destroyed（保持 JVM 运行，等 Surface 重建后重连）")
        if (::orchestrator.isInitialized) {
            orchestrator.onSurfaceLost()
        }
        // FCL JVMActivity.onSurfaceTextureDestroyed：setSurfaceDestroyed(true) + SDL surfaceDestroyed()
        runCatching { org.libsdl.app.SDLActivity.getSDLSurface()?.surfaceDestroyed() }
        SdlBridge.unregisterSurface(surface)
        surface?.release()
        surface = null
        return true
    }

    /**
     * 旋转/尺寸变化后补发一次窗口尺寸。
     *
     * 与 FCL JVMActivity.onConfigurationChanged / onPostResume 完全一致：系统只会在
     * 尺寸真的变了时回调 onSurfaceTextureSizeChanged，180° 翻转这类「尺寸不变但显示方向变了」
     * 不会触发，native 侧仍按旧旋转交换缓冲 → SDL/EGL abort（真机崩溃就是退出码 6）。
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        repostSurfaceSize("onConfigurationChanged")
    }

    override fun onPostResume() {
        super.onPostResume()
        repostSurfaceSize("onPostResume")
    }

    private fun repostSurfaceSize(reason: String) {
        if (!::textureView.isInitialized) return
        val st = textureView.surfaceTexture ?: return
        textureView.post {
            VerseLogger.info("补发 Surface 尺寸（$reason）: ${textureView.width}x${textureView.height}")
            onSurfaceTextureSizeChanged(st, textureView.width, textureView.height)
        }
    }

    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) {
        // 此时 JVM 窗口已建立、开始出画面，才隐藏覆盖层并启用输入。
        // 跳过第一帧避免初始空帧误触发，从第二帧起判定。
        // 仅当 inputReady 未置位时处理：6 秒兜底只挂 UI 不置位，真实首帧到达后仍会补发输入启用。
        if (!inputReady) {
            surfaceUpdateCount++
            if (surfaceUpdateCount >= 2) {
                inputReady = true
                graphicOutputShown = true
                onGraphicOutput()
            }
        }
    }
}
