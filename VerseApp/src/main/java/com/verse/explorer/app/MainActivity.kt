package com.verse.explorer.app

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.ArchCompatibility
import com.verse.explorer.app.ui.ArchMismatchScreen
import com.verse.explorer.app.ui.AGREEMENT_VERSION
import com.verse.explorer.app.ui.DisplayNotch
import com.verse.explorer.app.ui.MainScreen
import com.verse.explorer.app.ui.RuntimeSetupScreen
import com.verse.explorer.app.ui.VerseLogger
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.app.ui.onboarding.AgreementScreen
import com.verse.explorer.app.ui.onboarding.IntroScreen
import com.verse.explorer.core.data.SettingsRepository
import com.verse.explorer.app.data.VersePersonalization
import com.verse.explorer.app.ui.components.effects.VerseMotionProvider
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.ui.theme.VerseExplorerTheme

class MainActivity : ComponentActivity() {

    private companion object {
        const val REQUEST_POST_NOTIFICATIONS = 0x5646

        /**
         * 引导事件版本：控制「开场动画 + 协议页」这两个整屏页面要不要重走一遍。
         *
         * 每次想让所有已安装用户再看一次这两页（例如改了动画、换了协议正文），
         * 就把这个数字 +1。老用户升级时 SharedPreferences 里记录的还是旧值，
         * 于是会像全新安装一样重新过一遍；同意后写入新值，之后不再打扰。
         *
         * 注意与 [com.verse.explorer.app.ui.AGREEMENT_VERSION] 的区别：
         * 那个只控制主界面上的协议确认弹窗，管不到开场动画。
         */
        const val ONBOARDING_EVENT = 1
        const val PREF_ONBOARDING_EVENT = "onboardingEvent"
    }

    val jreReady = mutableStateOf(false)

    /** 外部分享导入的整合包 Uri（微信等 ACTION_SEND → ModpackImportFlow） */
    val shareImportUri = mutableStateOf<android.net.Uri?>(null)

    private val eulaAgreed = mutableStateOf(false)
    private val permissionGranted = mutableStateOf(false)
    /** 打包架构与设备 ABI 是否匹配：不匹配时整屏停在架构错误页，不进入解压/引导流程 */
    private val archMismatch = !ArchCompatibility.isCompatible()
    /** 运行时检查完成标志（MainLaunchCoordinator 读写） */
    internal val setupComplete = mutableStateOf(false)
    /** 启动页状态检查完成标志（MainLaunchCoordinator 读写） */
    internal val stateChecked = mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.values.all { it }
        if (allGranted || hasStoragePermission(this)) {
            permissionGranted.value = true
        }
    }

    private val launchCoordinator = MainLaunchCoordinator(this)

    /** 通知权限：已授权则直接后台检查一次版本；未授权则请求，授权回调里再检查 */
    private fun requestUpdateNotificationPermission() {
        val notifier = com.verse.explorer.app.update.UpdateNotifier
        if (notifier.hasPermission(this)) {
            Thread {
                runCatching { notifier.checkAndNotify(this) }
            }.start()
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                androidx.core.app.ActivityCompat.requestPermissions(
                    this,
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                    REQUEST_POST_NOTIFICATIONS
                )
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_POST_NOTIFICATIONS) {
            Thread {
                runCatching { com.verse.explorer.app.update.UpdateNotifier.checkAndNotify(this) }
            }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 冷启动（分享点开应用未运行）：处理 ACTION_SEND 整合包
        handleShareIntent(intent) { uri -> shareImportUri.value = uri }

        // 写入启动标记日志，确认 MainActivity.onCreate 被执行
        try {
            (applicationContext as? com.verse.explorer.app.VerseApplication)?.writeBootLog("MainActivity.onCreate started")
        } catch (_: Throwable) {}

        // 记录打开次数：展示型弹窗（星图提醒 / 信封）首次打开不弹，第二次打开起才弹
        runCatching { com.verse.explorer.app.data.AppLaunchGate.recordOpen(this) }

        // 通知权限（Android 13+ 需运行时授权）：授权后立刻做一次版本检查，
        // 有新版本就发通知；之后由 UpdateNotifier 的 6 小时定时任务接管
        requestUpdateNotificationPermission()

        // 横屏允许正反两个方向（设备翻转后界面跟随旋转，不锁定单一朝向）
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 启动器部分屏幕全屏/忽略刘海：按设置组合应用窗口显示模式（设置变更即时生效）
        applyWindowDisplayMode(
            this,
            SettingsRepository.getLauncherFullScreen(),
            SettingsRepository.getIgnoreNotch()
        )

        val prefs = getSharedPreferences("launcher", MODE_PRIVATE)
        val agreedBefore = prefs.getBoolean("isAgree", false)
        // 覆盖安装的用户 prefs 是保留的，isAgree 仍是 true。这里再看「引导事件版本」：
        // 记录值落后于当前值，说明本次事件的开场动画 + 协议页还没看过，要求重走一遍。
        // 全新安装 agreedBefore=false，本来就会走引导，不受影响。
        val onboardingPending = agreedBefore &&
                prefs.getInt(PREF_ONBOARDING_EVENT, 0) < ONBOARDING_EVENT
        eulaAgreed.value = agreedBefore && !onboardingPending
        permissionGranted.value = hasStoragePermission(this)

        if (!archMismatch && eulaAgreed.value && permissionGranted.value) {
            launchCoordinator.checkRuntimeAsync()
        }

        // 脚本插件 · onAppStart。
        // 只在冷启动跑（savedInstanceState == null）：横屏翻转会重建 Activity，
        // 不判断的话每次转屏都会重跑一遍脚本。延迟 2.5 秒避开冷启动高峰，
        // 整段包 runCatching —— 脚本写错绝不能让启动器起不来。
        if (savedInstanceState == null && eulaAgreed.value && !archMismatch) {
            window.decorView.postDelayed({
                runCatching {
                    com.verse.explorer.app.plugin.PluginScriptRunner.runHook(
                        applicationContext,
                        com.verse.explorer.core.plugin.PluginHooks.APP_START
                    )
                }
            }, 2500)
        }

        setContent {
            // 观察全屏/刘海设置与协议同意状态：变更即时应用到窗口。
            // 协议页未同意时强制沉浸全屏（首次启动第一屏，留状态栏会像弹窗），
            // 同意后按用户的全屏设置恢复。
            LaunchedEffect(
                VersePersonalization.launcherFullScreen,
                DisplayNotch.ignoreNotch,
                eulaAgreed.value
            ) {
                if (!eulaAgreed.value) {
                    applyEulaImmersive(this@MainActivity, SettingsRepository.getIgnoreNotch())
                } else {
                    applyWindowDisplayMode(
                        this@MainActivity,
                        VersePersonalization.launcherFullScreen,
                        DisplayNotch.ignoreNotch
                    )
                }
            }
            // 启动时应用已保存的个性化设置（颜色主题/深浅三态/背景等由主题层响应式读取）+ 自定义强调色
            LaunchedEffect(Unit) {
                DisplayNotch.load()
                VersePersonalization.load(applicationContext)
                VerseColors.customAccent = SettingsRepository.getThemeAccent()
                    .takeIf { it.isNotEmpty() }
                    ?.let { Color(android.graphics.Color.parseColor("#$it")) }
            }
            VerseExplorerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color.Black
                ) {
                    VerseMotionProvider {
                    // 刘海避让：targetSdk 35 起系统强制 edge-to-edge，layoutInDisplayCutoutMode
                    // 会被系统覆盖成延伸模式（Android 15 起强制 edge-to-edge），
                    // 只在窗口层设置 NEVER 已经不再生效 —— 关闭「忽略刘海」后画面依旧铺满挖孔区。
                    // 因此改为在内容容器上让出 displayCutout 安全区：
                    //   · 忽略刘海 或 启动器全屏 → 不加内边距，画面铺满（含左上角针孔区）；
                    //   · 其余情况 → 加 displayCutout 内边距，内容整体避让。
                    // 系统若在低版本上仍执行了窗口避让，此时 inset 为 0，不会二次内缩。
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                // 协议页占满整屏（含挖孔区）；启动器全屏时也铺满挖孔区
                                if (DisplayNotch.ignoreNotch || VersePersonalization.launcherFullScreen || !eulaAgreed.value) Modifier
                                else Modifier.windowInsetsPadding(WindowInsets.displayCutout)
                            )
                    ) {
                    // 开场动画只跑一次：rememberSaveable 保证翻转屏幕（横屏 SENSOR_LANDSCAPE
                    // 允许 180° 掉头重建 Activity）时不会从第一帧重播
                    var introFinished by rememberSaveable { mutableStateOf(false) }
                    val showIntro = !eulaAgreed.value && !introFinished
                    val showEula = !eulaAgreed.value
                    val showPermission = eulaAgreed.value && !permissionGranted.value
                    val showSetup = eulaAgreed.value && permissionGranted.value && stateChecked.value && !setupComplete.value
                    val showMain = eulaAgreed.value && permissionGranted.value && stateChecked.value && setupComplete.value
                    val showLoading = eulaAgreed.value && permissionGranted.value && !stateChecked.value

                    // 协议同意 / 权限授予后自动触发运行时检查。
                    // 必须同时盯 eulaAgreed：老用户重走引导事件时，onCreate 里因为协议「未同意」
                    // 跳过了检查，同意那一刻若没人再触发，就会永远卡在「正在检查运行环境」。
                    LaunchedEffect(eulaAgreed.value, permissionGranted.value) {
                        if (!archMismatch && eulaAgreed.value && permissionGranted.value && !stateChecked.value) {
                            launchCoordinator.checkRuntimeAsync()
                        }
                    }

                    // 权限页显示期间轮询核对：部分机型授权后 isExternalStorageManager()
                    // 会延迟若干秒才变为 true，轮询可让用户无需手动重进应用即可进入主界面
                    LaunchedEffect(showPermission) {
                        if (!showPermission) return@LaunchedEffect
                        repeat(20) {
                            kotlinx.coroutines.delay(800)
                            if (hasStoragePermission(this@MainActivity)) {
                                permissionGranted.value = true
                                return@LaunchedEffect
                            }
                        }
                    }

                    // 首启链路的阶段。用枚举 + AnimatedContent，而不是一串 if + return@Box：
                    // 原来的写法是硬切，一帧内整屏换掉，观感上就是「闪一下」。
                    val stage = when {
                        // 架构不匹配最优先：后面所有初始化（解压运行时、引导）都不走
                        archMismatch -> OnboardingStage.ArchMismatch
                        showIntro -> OnboardingStage.Intro
                        showEula -> OnboardingStage.Agreement
                        showPermission -> OnboardingStage.Permission
                        showSetup -> OnboardingStage.Setup
                        showLoading -> OnboardingStage.Loading
                        else -> OnboardingStage.Main
                    }

                    AnimatedContent(
                        targetState = stage,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            // 新页淡入并轻微上浮，旧页纯淡出。不用左右滑动：这几张页都铺满整屏，
                            // 滑动会露出后面的黑底；淡入比淡出慢一点，视觉上是「叠上来」
                            (fadeIn(animationSpec = tween(280, delayMillis = 90)) +
                                slideInVertically(
                                    animationSpec = tween(360, easing = FastOutSlowInEasing),
                                    initialOffsetY = { it / 26 }
                                )).togetherWith(fadeOut(animationSpec = tween(170)))
                        },
                        label = "onboarding"
                    ) { current ->
                        when (current) {
                            OnboardingStage.ArchMismatch -> ArchMismatchScreen(onExit = { finishAffinity() })

                            OnboardingStage.Intro -> IntroScreen(onContinue = { introFinished = true })

                            OnboardingStage.Agreement -> AgreementScreen(
                                onAgree = {
                                    prefs.edit()
                                        .putBoolean("isAgree", true)
                                        // 记下本次引导事件已完成，下次启动不再重播开场动画
                                        .putInt(PREF_ONBOARDING_EVENT, ONBOARDING_EVENT)
                                        .apply()
                                    // 同时写入协议版本：MainScreen 里的 AgreementGate 是按版本号
                                    // 判断「协议更新后重新确认」的，只写 isAgree 会让首次启动连弹两次协议页
                                    SettingsRepository.setAgreedAgreementVersion(AGREEMENT_VERSION)
                                    eulaAgreed.value = true
                                },
                                onDisagree = { finish() }
                            )

                            OnboardingStage.Permission -> PermissionRequestDialog(
                                onRequest = { requestStoragePermissionCompat(this@MainActivity, permissionLauncher) },
                                onRecheck = { permissionGranted.value = hasStoragePermission(this@MainActivity) },
                                onCancel = { finish() }
                            )

                            OnboardingStage.Setup -> RuntimeSetupScreen(
                                onSetupComplete = {
                                    setupComplete.value = true
                                    jreReady.value = true
                                }
                            )

                            OnboardingStage.Loading -> Box(
                                modifier = Modifier.fillMaxSize().background(VerseColors.PcBgPrimary),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    RoseLoader(modifier = Modifier.size(40.dp), size = 40.dp)
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Text(
                                        "正在检查运行环境...",
                                        color = VerseColors.PcTextSecondary,
                                        fontSize = 14.sp
                                    )
                                }
                            }

                            OnboardingStage.Main -> {
                                try {
                                    (applicationContext as? com.verse.explorer.app.VerseApplication)
                                        ?.writeBootLog("Showing MainScreen")
                                } catch (_: Throwable) {}
                                MainScreen(
                                    jreReady = jreReady.value,
                                    onLaunchGame = { versionId ->
                                        launchCoordinator.launchGame(versionId)
                                    },
                                    shareImportUri = shareImportUri.value,
                                    onShareImportHandled = { shareImportUri.value = null }
                                )
                            }
                        }
                    }
                    }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // singleTask 热启动：分享/打开方式到达时更新待导入 Uri
        handleShareIntent(intent) { uri -> shareImportUri.value = uri }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 部分 ROM 在切回前台/下拉通知栏后会重新显示系统栏，重新获得焦点时再沉浸一次
        if (hasFocus) {
            if (!eulaAgreed.value) {
                applyEulaImmersive(this, SettingsRepository.getIgnoreNotch())
            } else {
                applyWindowDisplayMode(
                    this,
                    VersePersonalization.launcherFullScreen,
                    DisplayNotch.ignoreNotch
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        // 恢复前台时重申窗口显示模式（系统栏可能已被系统重置）
        if (!eulaAgreed.value) {
            applyEulaImmersive(this, SettingsRepository.getIgnoreNotch())
        } else {
            applyWindowDisplayMode(
                this,
                VersePersonalization.launcherFullScreen,
                DisplayNotch.ignoreNotch
            )
        }

        // 每次回到前台都重新核对存储权限：部分机型从授权页返回后 AppOps 状态更新有延迟，
        // 只在「未完成初始化」时检查会让已授权的用户一直卡在权限页
        if (eulaAgreed.value) {
            val hasPerm = hasStoragePermission(this)
            if (hasPerm != permissionGranted.value) {
                permissionGranted.value = hasPerm
                VerseLogger.info("Permission state changed: $hasPerm", "MainActivity")
            }
        }
    }
}

/** 首启链路的阶段；仅用于动画过渡的目标状态，业务判定仍在 LaunchedEffect / 状态变量里 */
private enum class OnboardingStage { ArchMismatch, Intro, Agreement, Permission, Setup, Loading, Main }
