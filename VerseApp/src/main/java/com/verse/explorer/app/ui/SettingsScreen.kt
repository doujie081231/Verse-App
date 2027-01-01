package com.verse.explorer.app.ui

import android.content.Intent
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavHostController
import com.verse.explorer.app.R
import com.verse.explorer.app.BuildConfig
import com.verse.explorer.core.data.SettingsRepository
import com.verse.explorer.app.data.MousePointerSetting
import com.verse.explorer.app.data.UpdateChecker
import com.verse.explorer.app.util.MemoryLimits
import com.verse.explorer.app.data.VersePersonalization
import com.verse.explorer.app.ui.home.HomeWidget
import com.verse.explorer.app.ui.home.HomeWidgets
import com.verse.explorer.app.ui.components.PcButton
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.launcher.renderer.RendererManager
import com.verse.explorer.launcher.renderer.config.RendererConfigSpecs
import com.verse.explorer.launcher.renderer.RendererPluginManager
import java.io.File
import com.verse.explorer.app.ui.components.PcButtonVariant
import com.verse.explorer.app.ui.components.navButtonAvoid
import com.verse.explorer.app.ui.components.PcCard
import com.verse.explorer.app.ui.components.PcDropdownRow
import com.verse.explorer.app.ui.components.PcSwitchRow
import com.verse.explorer.app.ui.components.PcSliderRow
import com.verse.explorer.app.ui.components.PcTextInput
import com.verse.explorer.app.ui.components.PcTextInputRow
import com.verse.explorer.app.ui.components.UpdateDialog
import com.verse.explorer.app.ui.components.pcTextFieldColors
import com.verse.explorer.app.ui.theme.ActionMenuSide
import com.verse.explorer.app.ui.theme.ColorThemeType
import com.verse.explorer.app.ui.theme.DarkMode
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.ui.theme.paletteStyleLabel
import com.verse.explorer.app.ui.theme.paletteSwatch
import com.materialkolor.PaletteStyle
import com.tungsten.fcl.setting.MenuSetting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.kdt.pojavlaunch.Tools
import net.kdt.pojavlaunch.colorselector.ColorSelector
import net.kdt.pojavlaunch.prefs.LauncherPreferences

@Composable
fun SettingsScreen(navController: NavHostController) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val settingsRepo = SettingsRepository
    val maxSafeMemoryMb = remember { MemoryLimits.maxMemoryForSettings(context) }
    // 控制栏设置（windowScale 渲染比例等）持久化到 menu_setting.json；
    // 强制从磁盘重载，避免 :game 进程里改过的鼠标/分辨率设置被主进程旧内存覆盖
    MenuSetting.reload(context.filesDir)
    // 鼠标指针自定义图片与热点的持久化目录（幂等）
    MousePointerSetting.init(context.filesDir)
    // 左侧子页索引：0=启动设置 1=个性化 2=触控布局 3=控制设置 4=手柄设置 5=关于（原"其他"页已并入关于）
    // 过渡期间只组合一棵内容树：原先 AnimatedContent 会把新旧两棵重量级设置页
    // 同时留在组合树里测量/绘制，切页瞬间明显掉帧。
    var targetPage by remember { mutableIntStateOf(0) }
    var displayedPage by remember { mutableIntStateOf(0) }
    // 入场进度：1 = 刚切过去（新页尚未就位），0 = 静止。
    // 只做「新页滑入」这一段，不再先让旧页退场：
    // 旧的「退场 90ms → 换内容 → 入场 170ms」会在中间留一帧接近全透明的空画面
    // （alpha ≈ 0.12），观感就是先闪一下再卡一下；单段入场把总时长压到 180ms，
    // 换内容的同一帧就开始动，点下去立刻有反馈。
    val pageMotion = remember { Animatable(0f) }
    var pageDirection by remember { mutableIntStateOf(1) }

    LaunchedEffect(targetPage) {
        if (targetPage == displayedPage) return@LaunchedEffect
        pageDirection = if (targetPage > displayedPage) 1 else -1
        displayedPage = targetPage
        // 连点时动画直接从头重来，不会叠出半透明残影
        pageMotion.snapTo(1f)
        pageMotion.animateTo(0f, tween(180, easing = LinearOutSlowInEasing))
    }
    // 各子页各自的滚动位置：切走再切回来还停在原处，不会顶回最上面
    val pageScrollStates = remember { HashMap<Int, LazyListState>() }
    val pages = listOf("启动设置", "个性化", "触控布局", "控制设置", "手柄设置", "关于")
    var renderScale by remember { mutableIntStateOf((MenuSetting.windowScale * 100).toInt().coerceIn(25, 300)) }
    // 保留的原有状态变量
    var maxMemory by remember {
        mutableFloatStateOf(settingsRepo.getMaxMemory().coerceIn(256, maxSafeMemoryMb).toFloat())
    }
    var minMemory by remember { mutableFloatStateOf(settingsRepo.getMinMemory().toFloat()) }
    var gcType by remember { mutableStateOf(settingsRepo.getGcType()) }
    var customJvmArgs by remember { mutableStateOf(settingsRepo.getCustomJvmArgs()) }
    var renderer by remember { mutableStateOf(settingsRepo.getRenderer()) }
    var launchMethod by remember { mutableStateOf(settingsRepo.getLaunchMethod()) }
    var gameWidth by remember { mutableStateOf(settingsRepo.getGameWidth().toString()) }
    var gameHeight by remember { mutableStateOf(settingsRepo.getGameHeight().toString()) }
    var fullscreen by remember { mutableStateOf(settingsRepo.getFullscreen()) }
    var ignoreNotch by remember { mutableStateOf(DisplayNotch.ignoreNotch) }
    var downloadSource by remember { mutableStateOf(settingsRepo.getDownloadSource()) }
    var javaVersion by remember { mutableStateOf(settingsRepo.getJavaVersion()) }
    var language by remember { mutableStateOf(settingsRepo.getLanguage()) }
    var keepScreenOn by remember { mutableStateOf(settingsRepo.getKeepScreenOn()) }
    var showFps by remember { mutableStateOf(settingsRepo.getShowFps()) }
    var autoSetChinese by remember { mutableStateOf(settingsRepo.isAutoSetChinese()) }
    var debugMode by remember { mutableStateOf(settingsRepo.getDebugMode()) }
    var windowTitle by remember { mutableStateOf(settingsRepo.getWindowTitle()) }
    var launcherVisibility by remember { mutableStateOf(settingsRepo.getLauncherVisibility()) }
    var showSnapshots by remember { mutableStateOf(false) }
    // VerseX 渲染器：pipeline 缓存（M1）+ 整体开关（后续异步提交等接入）
    var versexRenderer by remember { mutableStateOf(settingsRepo.getVersexRenderer()) }
    var versexPipelineCache by remember { mutableStateOf(settingsRepo.getVersexPipelineCache()) }
    // 图形 API（default/opengl/vulkan，写 MC options.txt preferredGraphicsBackend）
    var graphicsBackend by remember { mutableStateOf(settingsRepo.getGraphicsBackend()) }
    // Vulkan 驱动器（true=系统驱动 / false=Turnip，UI 值转字符串驱动下拉）
    var vkDriver by remember { mutableStateOf(if (settingsRepo.getVkDriverSystem()) "system" else "turnip") }
    var notCheckGame by remember { mutableStateOf(settingsRepo.getNotCheckGame()) }
    var debugLog by remember { mutableStateOf(settingsRepo.getDebugLog()) }
    var requestMicPermission by remember { mutableStateOf(settingsRepo.getRequestMicPermission()) }
    var themeColor by remember { mutableStateOf(settingsRepo.getThemeColor()) }
    // 个性化：自定义强调色取色器 + 背景透明度 + 导入回调
    var showColorPicker by remember { mutableStateOf(false) }
    var previousAccent by remember { mutableStateOf<Color?>(null) }
    var bgOpacity by remember { mutableIntStateOf(VersePersonalization.backgroundOpacity) }
    // 背景模糊半径（0..40 Dp）/ 模糊类型 / 视频背景音量（改即存，与背景透明度一致）
    var bgBlur by remember { mutableIntStateOf(VersePersonalization.backgroundBlur) }
    var bgBlurType by remember { mutableStateOf(VersePersonalization.backgroundBlurType) }
    var bgVideoVolume by remember { mutableIntStateOf(VersePersonalization.videoVolume) }
    // 版本更新检查（关于页手动触发）
    var checkingUpdate by remember { mutableStateOf(false) }
    var aboutUpdateInfo by remember { mutableStateOf<UpdateChecker.UpdateInfo?>(null) }
    val scope = rememberCoroutineScope()

    // 渲染器插件：安装/卸载后回到页面时重扫，保证列表即时更新
    var pluginRevision by remember { mutableIntStateOf(0) }
    // 渲染器候选列表 = 内置（库存在）+ 已安装插件。
    // 提到页面级：只随 revision 重扫，不再因为「切回启动设置子页」重建 item 而重跑一遍磁盘扫描，
    // 切页时下拉不会先空一下再填回来。
    val rendererOptions by produceState(
        initialValue = emptyList<Pair<String, String>>(),
        context, pluginRevision
    ) {
        value = withContext(Dispatchers.IO) {
            RendererPluginManager.load(context, force = true)
            RendererManager.availableRenderers(context)
        }.map { cfg -> cfg.id to cfg.displayLabel() }
    }
    LaunchedEffect(rendererOptions) {
        if (rendererOptions.isNotEmpty() && rendererOptions.none { it.first == renderer }) {
            renderer = rendererOptions.first().first
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) pluginRevision++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val pluginApkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val rawName = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                    }
                    val name = rawName?.takeIf { it.endsWith(".apk", ignoreCase = true) } ?: "renderer_plugin.apk"
                    val dir = File(context.cacheDir, "plugin_import").apply { mkdirs() }
                    val file = File(dir, name)
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        file.outputStream().use { output -> input.copyTo(output) }
                    } ?: throw IllegalStateException("无法读取文件")
                    file
                }
            }
            result.onSuccess { file ->
                runCatching {
                    val apkUri = androidx.core.content.FileProvider.getUriForFile(
                        context, "${context.packageName}.fileprovider", file
                    )
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(apkUri, "application/vnd.android.package-archive")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }.onFailure {
                    Toast.makeText(context, "无法启动安装程序：${it.message}", Toast.LENGTH_LONG).show()
                }
            }.onFailure {
                Toast.makeText(context, "读取插件 APK 失败：${it.message}", Toast.LENGTH_LONG).show()
            }
            pluginRevision++
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val appContext = context.applicationContext
            scope.launch(Dispatchers.IO) {
                val ok = VersePersonalization.importImage(appContext, uri)
                withContext(Dispatchers.Main) {
                    if (ok) bgOpacity = VersePersonalization.backgroundOpacity
                    Toast.makeText(appContext, if (ok) "背景图片已导入" else "背景图片导入失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val appContext = context.applicationContext
            scope.launch(Dispatchers.IO) {
                val ok = VersePersonalization.importVideo(appContext, uri)
                withContext(Dispatchers.Main) {
                    if (ok) bgOpacity = VersePersonalization.backgroundOpacity
                    Toast.makeText(appContext, if (ok) "背景视频已导入" else "背景视频导入失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    // 加载动画表情包：GIF 动图/图片，导入到内部存储后替换玫瑰曲线加载动画
    val loaderPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val appContext = context.applicationContext
            scope.launch(Dispatchers.IO) {
                val ok = VersePersonalization.importLoaderImage(appContext, uri)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        appContext,
                        if (ok) "加载动画表情包已更换" else "表情包导入失败，请换一个文件重试",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    fun persistAll(silent: Boolean = false) {
        settingsRepo.apply {
            setMaxMemory(maxMemory.toInt().coerceIn(256, maxSafeMemoryMb))
            setMinMemory(minMemory.toInt().coerceIn(128, maxSafeMemoryMb))
            setGcType(gcType)
            setCustomJvmArgs(customJvmArgs)
            setRenderer(renderer)
            setLaunchMethod(launchMethod)
            setGameWidth(gameWidth.toIntOrNull() ?: 854)
            setGameHeight(gameHeight.toIntOrNull() ?: 480)
            setFullscreen(fullscreen)
            setIgnoreNotch(ignoreNotch)
            setDownloadSource(downloadSource)
            setJavaVersion(javaVersion)
            setLanguage(language)
            setKeepScreenOn(keepScreenOn)
            setShowFps(showFps)
            setAutoSetChinese(autoSetChinese)
            setDebugMode(debugMode)
            setWindowTitle(windowTitle)
            setLauncherVisibility(launcherVisibility)
            setThemeColor(themeColor)
        }
        val targetScale = renderScale.coerceIn(25, 300) / 100.0
        if (MenuSetting.windowScale != targetScale) {
            MenuSetting.windowScale = targetScale
            MenuSetting.notifyChange(MenuSetting.Key.WINDOW_SCALE)
        }
        if (!silent) Toast.makeText(context, "设置已保存", Toast.LENGTH_SHORT).show()
    }

    fun saveAll() = persistAll(silent = false)

    // 改动即自动保存（设置项实时持久化）：观察原先只在「保存设置」时提交的字段，
    // 300ms 防抖后落盘；离开页面时立即落盘，避免改完马上返回丢掉最后一项。
    LaunchedEffect(Unit) {
        var first = true
        snapshotFlow {
            listOf(
                maxMemory, minMemory, gcType, customJvmArgs, renderer, launchMethod,
                gameWidth, gameHeight, fullscreen, ignoreNotch, downloadSource, javaVersion,
                language, keepScreenOn, showFps, autoSetChinese, debugMode, windowTitle,
                launcherVisibility, themeColor, renderScale
            )
        }.collectLatest {
            if (first) {
                first = false
                return@collectLatest
            }
            delay(300)
            persistAll(silent = true)
        }
    }
    DisposableEffect(Unit) {
        onDispose { persistAll(silent = true) }
    }

    fun resetAll() {
        settingsRepo.resetToDefaults()
        maxMemory = minOf(2048, maxSafeMemoryMb).toFloat(); minMemory = 512f; gcType = "G1GC"
        customJvmArgs = ""; renderer = "nggl4es"; launchMethod = "pojav"
        gameWidth = "854"; gameHeight = "480"; fullscreen = false
        ignoreNotch = false
        DisplayNotch.updateIgnoreNotch(false)
        downloadSource = "bmclapi"; javaVersion = "17"
        language = "简体中文"; keepScreenOn = true; showFps = false
        autoSetChinese = true
        debugMode = false
        windowTitle = ""; launcherVisibility = "keep"
        graphicsBackend = "default"
        vkDriver = if (settingsRepo.getVkDriverSystem()) "system" else "turnip"
        showSnapshots = false; themeColor = "white"
        // 同步重置个性化内存态（背景文件 + 强调色 + 透明度）
        VerseColors.customAccent = null
        VerseColors.applySchemeAccents(primary = null, secondary = null, tertiary = null)
        SettingsRepository.setThemeAccent("")
        VersePersonalization.setStyle("none")
        VersePersonalization.setOpacity(95)
        VersePersonalization.applyBackgroundBlur(0)
        VersePersonalization.applyBackgroundBlurType("background")
        VersePersonalization.applyVideoVolume(0)
        // 主题与外观回默认：浅色黑白主题 / 跟随系统 / 菜单停靠左侧 / 全屏开
        VersePersonalization.applyColorTheme(ColorThemeType.LIGHT.name)
        VersePersonalization.applyThemeCustomColor(0xFF0000FF.toInt())
        VersePersonalization.applyPaletteStyle("TonalSpot")
        VersePersonalization.applyDarkMode(DarkMode.FOLLOW_SYSTEM.name)
        VersePersonalization.applyActionMenuSide(ActionMenuSide.START.name)
        VersePersonalization.applyLauncherFullScreen(true)
        VersePersonalization.clear(context, "image")
        VersePersonalization.clear(context, "video")
        VersePersonalization.clearLoaderImage()
        bgOpacity = 95
        bgBlur = 0
        bgBlurType = "background"
        bgVideoVolume = 0
    }

    // 根容器：左侧栏 + 内容区；顶层承载取色器全屏宿主（SideDialogView 从右侧滑入）
    Box(modifier = Modifier.fillMaxSize()) {
    Row(modifier = Modifier.fillMaxSize()) {
        // 左侧边栏：160dp 宽，PcBgSecondary 背景；子页较多时纵向可滚动，避免被挤出屏幕
        Column(
            modifier = Modifier
                .width(160.dp)
                .fillMaxHeight()
                .background(VerseColors.PcBgSecondary)
                .verticalScroll(rememberScrollState())
                .padding(top = 32.dp, start = 8.dp, end = 8.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            pages.forEachIndexed { index, label ->
                val selected = targetPage == index
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) VerseColors.PcAccent.copy(alpha = 0.1f) else Color.Transparent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                        .clickable { targetPage = index }
                ) {
                    Text(
                        label,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) VerseColors.PcAccent else VerseColors.PcTextMuted,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        }

        // 右侧内容区：PcBgPrimary 背景，卡片间间距 16dp
        // 子页切换：换内容 → 新页滑入 的单段过渡。
        // 位移/透明度都在 graphicsLayer 里按帧求值，只重绘图层、不重组内容树；
        // 同一时刻只有一棵设置页参与组合，避免双树同时测量/绘制造成的掉帧。
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .graphicsLayer {
                    val enter = pageMotion.value.coerceIn(0f, 1f)
                    // 方向由左侧索引决定：往下切从右侧轻推入，往上切从左侧轻推入
                    translationX = pageDirection * size.width * 0.03f * enter
                    alpha = 1f - enter * 0.25f
                }
        ) {
            // 各子页独立持有 item 状态（展开的菜单、输入焦点等），切页不互相串用；
            // 滚动位置按页存在 pageScrollStates 里，切回来仍停在原处
            val listState = remember(displayedPage) {
                pageScrollStates.getOrPut(displayedPage) { LazyListState() }
            }
            key(displayedPage) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .background(VerseColors.PcBgPrimary),
            contentPadding = PaddingValues(horizontal = 32.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Text(
                    pages[displayedPage],
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = VerseColors.PcTextPrimary
                )
            }

            when (displayedPage) {
                // 启动设置子页：合并原常规/视频/Java/启动器设置
                0 -> {
                    item {
                        PcCard(title = "启动选项") {
                            // 刘海屏开关放在本页最上方，避免用户需要滚动到卡片底部才能找到
                            PcSwitchRow(
                                "忽略刘海屏（全屏）",
                                "忽略屏幕刘海区域全屏显示；关闭时游戏画面避让刘海缩小",
                                ignoreNotch
                            ) { on ->
                                ignoreNotch = on
                                DisplayNotch.updateIgnoreNotch(on)
                                // 立即对当前窗口生效，不依赖 MainActivity 的 LaunchedEffect 重建
                                (context as? androidx.activity.ComponentActivity)?.let { activity ->
                                    com.verse.explorer.app.applyWindowDisplayMode(
                                        activity,
                                        VersePersonalization.launcherFullScreen,
                                        on
                                    )
                                }
                            }
                            // VerseX 渲染器暂不可用：功能开发中，开关置灰禁用（保留设置存储）
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "VerseX 渲染器",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = VerseColors.PcTextMuted
                                    )
                                    Text(
                                        "暂不可用",
                                        fontSize = 12.sp,
                                        color = VerseColors.PcTextMuted
                                    )
                                }
                                Switch(
                                    checked = versexRenderer,
                                    onCheckedChange = null,
                                    enabled = false,
                                    colors = SwitchDefaults.colors(
                                        checkedTrackColor = VerseColors.PcAccent.copy(alpha = 0.4f),
                                        uncheckedTrackColor = VerseColors.PcBgTertiary
                                    )
                                )
                            }
                            PcSwitchRow("VerseX Pipeline 缓存", "缓存已编译的渲染管线对象，消除世界加载/切场景编译卡顿", versexPipelineCache) { on ->
                                versexPipelineCache = on
                                settingsRepo.setVersexPipelineCache(on)
                            }
                            PcDropdownRow(
                                "图形 API",
                                graphicsBackend,
                                listOf(
                                    "default" to "自动（默认）",
                                    "opengl" to "OpenGL",
                                    "vulkan" to "Vulkan"
                                )
                            ) { graphicsBackend = it; settingsRepo.setGraphicsBackend(it) }
                            PcDropdownRow(
                                "Vulkan 驱动器",
                                vkDriver,
                                listOf(
                                    "system" to "系统驱动",
                                    "turnip" to "Turnip（Adreno 专用）"
                                )
                            ) {
                                vkDriver = it
                                settingsRepo.setVkDriverSystem(it == "system")
                            }
                            PcSwitchRow(
                                "不检查游戏完整性",
                                "跳过启动前的游戏文件完整性检查以加快启动",
                                notCheckGame
                            ) { notCheckGame = it; settingsRepo.setNotCheckGame(it) }
                            PcSwitchRow(
                                "输出调试日志",
                                "游戏内输出详细调试日志，便于排查问题",
                                debugLog
                            ) { debugLog = it; settingsRepo.setDebugLog(it) }
                            PcSwitchRow(
                                "请求麦克风权限",
                                "启动游戏时请求麦克风权限（用于语音聊天模组）",
                                requestMicPermission
                            ) { requestMicPermission = it; settingsRepo.setRequestMicPermission(it) }
                            PcSwitchRow("显示快照版本", "在版本列表中显示快照版本", showSnapshots) { showSnapshots = it }
                            PcDropdownRow(
                                "启动器可见性",
                                launcherVisibility,
                                listOf(
                                    "keep" to "始终可见",
                                    "hide" to "启动后隐藏",
                                    "close" to "启动后关闭"
                                )
                            ) { launcherVisibility = it }
                            Spacer(Modifier.height(8.dp))
                            PcTextInputRow("游戏窗口标题", windowTitle, "Minecraft") { windowTitle = it }
                            PcSwitchRow("保持屏幕常亮", "游戏运行时保持屏幕常亮", keepScreenOn) { keepScreenOn = it }
                            PcSwitchRow("显示 FPS", "运行时显示帧率信息", showFps) { showFps = it }
                            PcSwitchRow("自动设置为中文", "启动游戏时自动将游戏语言设置为简体中文", autoSetChinese) { autoSetChinese = it }
                            PcSwitchRow("全屏启动", "启动游戏时自动全屏", fullscreen) { fullscreen = it }
                            // 启动器全屏：隐藏系统栏并在启动器内铺满挖孔区（含左上角针孔屏）
                            PcSwitchRow(
                                "启动器全屏",
                                "启动器沉浸式全屏（隐藏状态栏与导航栏，并铺满刘海/挖孔区域）",
                                VersePersonalization.launcherFullScreen
                            ) { VersePersonalization.applyLauncherFullScreen(it) }

                            Spacer(Modifier.height(8.dp))
                            GameStorageSection()
                        }
                    }

                    item {
                        PcCard(title = "视频设置") {
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Text(
                                    "游戏分辨率",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = VerseColors.PcTextSecondary
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedTextField(
                                        value = gameWidth,
                                        onValueChange = { gameWidth = it },
                                        label = { Text("宽度", fontSize = 12.sp) },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.weight(1f),
                                        colors = pcTextFieldColors()
                                    )
                                    OutlinedTextField(
                                        value = gameHeight,
                                        onValueChange = { gameHeight = it },
                                        label = { Text("高度", fontSize = 12.sp) },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.weight(1f),
                                        colors = pcTextFieldColors()
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    val presets = listOf(
                                        "854x480" to "480p",
                                        "1280x720" to "720p",
                                        "1920x1080" to "1080p"
                                    )
                                    presets.forEach { (res, label) ->
                                        val w = res.split("x")[0]
                                        val h = res.split("x")[1]
                                        val active = gameWidth == w && gameHeight == h
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (active) VerseColors.PcAccent else VerseColors.PcBgTertiary,
                                            border = BorderStroke(
                                                1.dp,
                                                if (active) VerseColors.PcAccent else VerseColors.PcBorder
                                            ),
                                            modifier = Modifier.clickable {
                                                gameWidth = w; gameHeight = h
                                            }
                                        ) {
                                            Text(
                                                label,
                                                fontSize = 11.sp,
                                                color = if (active) VerseColors.PcAccentText else VerseColors.PcTextSecondary,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(12.dp))
                                // 调低降低渲染压力缓解卡顿；对应游戏内控制面板的「窗口比例」滑块）
                                Text(
                                    "渲染分辨率比例",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = VerseColors.PcTextSecondary
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(
                                        100 to "100%",
                                        85 to "85%",
                                        70 to "70%",
                                        55 to "55%"
                                    ).forEach { (v, label) ->
                                        val active = renderScale == v
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (active) VerseColors.PcAccent else VerseColors.PcBgTertiary,
                                            border = BorderStroke(
                                                1.dp,
                                                if (active) VerseColors.PcAccent else VerseColors.PcBorder
                                            ),
                                            modifier = Modifier.clickable { renderScale = v }
                                        ) {
                                            Text(
                                                label,
                                                fontSize = 11.sp,
                                                color = if (active) VerseColors.PcAccentText else VerseColors.PcTextSecondary,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                            Spacer(Modifier.height(8.dp))
                            // 渲染器列表在页面级统一扫描（见 rendererOptions），这里只负责展示
                            PcDropdownRow(
                                "渲染器",
                                renderer,
                                rendererOptions
                            ) { renderer = it }
                            // 可配置渲染器（目前是 MobileGlues）的参数入口。
                            // 反馈要求从「版本设置」挪到启动器设置——参数本来就存在全局层
                            // （RendererConfigStore.loadGlobal），放在这里是它真正生效的位置。
                            if (RendererConfigSpecs.of(renderer) != null) {
                                var showRendererConfig by remember { mutableStateOf(false) }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "渲染器配置",
                                            fontSize = 13.sp,
                                            color = VerseColors.PcTextPrimary
                                        )
                                        Text(
                                            "调整 ${rendererOptions.firstOrNull { it.first == renderer }?.second ?: renderer} 的驱动参数，下次启动生效",
                                            fontSize = 11.sp,
                                            color = VerseColors.PcTextMuted
                                        )
                                    }
                                    PcButton(
                                        "配置",
                                        onClick = { showRendererConfig = true },
                                        variant = PcButtonVariant.SECONDARY
                                    )
                                }
                                if (showRendererConfig) {
                                    RendererConfigDialog(
                                        rendererId = renderer,
                                        rendererName = rendererOptions.firstOrNull { it.first == renderer }?.second ?: renderer,
                                        versionId = null,
                                        onDismiss = { showRendererConfig = false }
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        pluginApkPicker.launch(arrayOf("application/vnd.android.package-archive"))
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "导入渲染器插件",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = VerseColors.PcTextPrimary
                                    )
                                    Text(
                                        "选择已下载的插件 APK 安装，安装完成后自动识别并出现在上方列表",
                                        fontSize = 11.sp,
                                        color = VerseColors.PcTextSecondary
                                    )
                                }
                                Text("导入", fontSize = 12.sp, color = VerseColors.PcAccent)
                            }
                        }
                    }

                    item {
                        PcCard(title = "Java 设置") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { navController.navigate(Screen.Java.route) }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Java 运行时管理",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = VerseColors.PcTextPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    "安装 / 默认版本",
                                    fontSize = 11.sp,
                                    color = VerseColors.PcTextMuted
                                )
                                Spacer(Modifier.width(6.dp))
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = VerseColors.PcTextMuted
                                )
                            }
                            androidx.compose.material3.HorizontalDivider(color = VerseColors.PcBorder, thickness = 1.dp)
                            Spacer(Modifier.height(6.dp))
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Text(
                                    "内存分配",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = VerseColors.PcTextSecondary
                                )
                                Spacer(Modifier.height(4.dp))
                                val shownMaxMb = maxMemory.toInt().coerceIn(256, maxSafeMemoryMb)
                                Text(
                                    "最大内存: ${formatMemoryMb(shownMaxMb)}（设备安全上限 ${formatMemoryMb(maxSafeMemoryMb)}）",
                                    fontSize = 11.sp,
                                    color = VerseColors.PcTextMuted
                                )
                                Slider(
                                    value = shownMaxMb.toFloat(),
                                    onValueChange = { maxMemory = it.coerceIn(256f, maxSafeMemoryMb.toFloat()) },
                                    valueRange = 256f..maxSafeMemoryMb.toFloat(),
                                    colors = SliderDefaults.colors(
                                        thumbColor = VerseColors.PcAccent,
                                        activeTrackColor = VerseColors.PcAccent,
                                        inactiveTrackColor = VerseColors.PcBgTertiary
                                    )
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("256MB", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                                    Text(
                                        formatMemoryMb(shownMaxMb),
                                        fontSize = 13.sp,
                                        color = VerseColors.PcAccent,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(formatMemoryMb(maxSafeMemoryMb), fontSize = 11.sp, color = VerseColors.PcTextMuted)
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            PcDropdownRow(
                                "Java 版本",
                                javaVersion,
                                listOf(
                                    "8" to "Java 8",
                                    "17" to "Java 17",
                                    "21" to "Java 21",
                                    "25" to "Java 25"
                                )
                            ) { javaVersion = it }
                            PcDropdownRow(
                                "GC 类型",
                                gcType,
                                listOf(
                                    "G1GC" to "G1GC",
                                    "ZGC" to "ZGC",
                                    "ParallelGC" to "ParallelGC"
                                )
                            ) { gcType = it }
                            Spacer(Modifier.height(8.dp))
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "JVM 参数",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = VerseColors.PcTextSecondary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    PcButton(
                                        text = "恢复默认",
                                        onClick = { customJvmArgs = "" },
                                        variant = PcButtonVariant.OUTLINE
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                PcTextInput(
                                    value = customJvmArgs,
                                    onValueChange = { customJvmArgs = it },
                                    placeholder = "-Xmx6G -Xms4G",
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    item {
                        PcCard(title = "启动方式") {
                            PcDropdownRow(
                                "启动方式",
                                launchMethod,
                                listOf(
                                    "pojav" to "Pojav",
                                    "boat" to "Boat"
                                )
                            ) { launchMethod = it }
                            PcDropdownRow(
                                "下载源",
                                downloadSource,
                                listOf(
                                    "bmclapi" to "BMCLAPI",
                                    "official" to "官方源",
                                    "mojang" to "Mojang"
                                )
                            ) { downloadSource = it }
                        }
                    }
                }

                // 个性化子页
                1 -> {
                    item {
                        PcCard(title = "主题外观") {
                            Text(
                                "主题颜色",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = VerseColors.PcTextSecondary
                            )
                            Spacer(Modifier.height(8.dp))
                            // 颜色主题多选：深色/浅色（黑白主题，行为不变）+ 七套命名色板 + 动态取色 + 自定义取色
                            val selection = VersePersonalization.colorTheme
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ThemeColorOption(
                                        label = "深色",
                                        color = VerseColors.PcTextPrimary,
                                        selected = selection == ColorThemeType.DARK.name
                                    ) { VersePersonalization.applyColorTheme(ColorThemeType.DARK.name) }
                                    ThemeColorOption(
                                        label = "浅色",
                                        color = VerseColors.PcBgPrimary,
                                        selected = selection == ColorThemeType.LIGHT.name
                                    ) { VersePersonalization.applyColorTheme(ColorThemeType.LIGHT.name) }
                                    ThemeColorOption(
                                        label = "动态取色",
                                        color = VerseColors.PcAccent,
                                        selected = selection == ColorThemeType.DYNAMIC.name
                                    ) { VersePersonalization.applyColorTheme(ColorThemeType.DYNAMIC.name) }
                                    ThemeColorOption(
                                        label = "自定义取色",
                                        color = Color(VersePersonalization.themeCustomColor),
                                        selected = selection == ColorThemeType.CUSTOM.name
                                    ) {
                                        VersePersonalization.applyColorTheme(ColorThemeType.CUSTOM.name)
                                        previousAccent = VerseColors.customAccent
                                        showColorPicker = true
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ThemeColorOption(
                                        label = "烬火",
                                        color = paletteSwatch(ColorThemeType.EMBERMIRE),
                                        selected = selection == ColorThemeType.EMBERMIRE.name
                                    ) { VersePersonalization.applyColorTheme(ColorThemeType.EMBERMIRE.name) }
                                    ThemeColorOption(
                                        label = "绯玫",
                                        color = paletteSwatch(ColorThemeType.VELVET_ROSE),
                                        selected = selection == ColorThemeType.VELVET_ROSE.name
                                    ) { VersePersonalization.applyColorTheme(ColorThemeType.VELVET_ROSE.name) }
                                    ThemeColorOption(
                                        label = "雾波",
                                        color = paletteSwatch(ColorThemeType.MISTWAVE),
                                        selected = selection == ColorThemeType.MISTWAVE.name
                                    ) { VersePersonalization.applyColorTheme(ColorThemeType.MISTWAVE.name) }
                                    ThemeColorOption(
                                        label = "冰川",
                                        color = paletteSwatch(ColorThemeType.GLACIER),
                                        selected = selection == ColorThemeType.GLACIER.name
                                    ) { VersePersonalization.applyColorTheme(ColorThemeType.GLACIER.name) }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ThemeColorOption(
                                        label = "翠野",
                                        color = paletteSwatch(ColorThemeType.VERDANT_FIELD),
                                        selected = selection == ColorThemeType.VERDANT_FIELD.name
                                    ) { VersePersonalization.applyColorTheme(ColorThemeType.VERDANT_FIELD.name) }
                                    ThemeColorOption(
                                        label = "都市灰",
                                        color = paletteSwatch(ColorThemeType.URBAN_ASH),
                                        selected = selection == ColorThemeType.URBAN_ASH.name
                                    ) { VersePersonalization.applyColorTheme(ColorThemeType.URBAN_ASH.name) }
                                    ThemeColorOption(
                                        label = "翠晨",
                                        color = paletteSwatch(ColorThemeType.VERDANT_DAWN),
                                        selected = selection == ColorThemeType.VERDANT_DAWN.name
                                    ) { VersePersonalization.applyColorTheme(ColorThemeType.VERDANT_DAWN.name) }
                                }
                            }
                            // 自定义取色：配色风格（PaletteStyle）选择
                            if (selection == ColorThemeType.CUSTOM.name) {
                                Spacer(Modifier.height(10.dp))
                                PcDropdownRow(
                                    "配色风格",
                                    VersePersonalization.paletteStyle,
                                    PaletteStyle.entries.map { it.name to paletteStyleLabel(it) }
                                ) { VersePersonalization.applyPaletteStyle(it) }
                            }
                            // 黑白主题下保留原有自定义强调色行为（取色器覆盖黑白主题强调色）
                            if (selection == ColorThemeType.DARK.name || selection == ColorThemeType.LIGHT.name) {
                                Spacer(Modifier.height(10.dp))
                                PcButton(
                                    text = "自定义强调色",
                                    onClick = {
                                        previousAccent = VerseColors.customAccent
                                        showColorPicker = true
                                    },
                                    variant = PcButtonVariant.OUTLINE
                                )
                                if (VerseColors.customAccent != null) {
                                    Spacer(Modifier.height(10.dp))
                                    PcButton(
                                        text = "恢复默认强调色",
                                        onClick = {
                                            VerseColors.customAccent = null
                                            SettingsRepository.setThemeAccent("")
                                        },
                                        variant = PcButtonVariant.OUTLINE
                                    )
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            // 主题明暗三态：深色 / 浅色 / 跟随系统
                            PcDropdownRow(
                                "主题明暗",
                                VersePersonalization.darkMode,
                                listOf(
                                    DarkMode.FOLLOW_SYSTEM.name to "跟随系统",
                                    DarkMode.ENABLE.name to "深色",
                                    DarkMode.DISABLE.name to "浅色"
                                )
                            ) { VersePersonalization.applyDarkMode(it) }
                        }
                    }

                    item {
                        PcCard(title = "界面效果") {
                            // 下载进度条动画：右侧常驻实时预览，点开展开全部样式
                            com.verse.explorer.app.ui.components.ProgressStylePicker()
                            // 页面切换动画：样式 + 速度倍率（下一次导航生效）
                            PcDropdownRow(
                                "页面切换动画",
                                VersePersonalization.pageAnimStyle,
                                PageAnimOptions
                            ) { VersePersonalization.applyPageAnimStyle(it) }
                            PcDropdownRow(
                                "页面切换速度",
                                PageAnimSpeedOptions.firstOrNull {
                                    it.first.toFloat() == VersePersonalization.pageAnimSpeed
                                }?.first ?: "1",
                                PageAnimSpeedOptions
                            ) { VersePersonalization.applyPageAnimSpeed(it.toFloat()) }
                            // 导航改成顶部横向条后，原来的「液态玻璃 / 图标下方文字 / 停靠侧」
                            // 三项设置已无实际作用，这里直接去掉，避免留下点了没反应的开关
                            Text(
                                "顶部导航：固定停靠在右上角，选中项显示名称。下载已并入「资源」，" +
                                    "左侧分类切换版本 / 整合包 / 模组 / 材质包 / 光影。",
                                fontSize = 11.sp,
                                color = VerseColors.PcTextMuted
                            )
                        }
                    }

                    item {
                        PcCard(title = "加载动画") {
                            val customLoader = VersePersonalization.loaderImagePath
                            // 预览容器：实时展示当前加载动画（玫瑰曲线 / 已上传的表情包）
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(168.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = VerseColors.PcBgSecondary,
                                border = BorderStroke(1.dp, VerseColors.PcBorder)
                            ) {
                                Box(modifier = Modifier.fillMaxSize()) {
                                    Text(
                                        text = "预览",
                                        fontSize = 11.sp,
                                        color = VerseColors.PcTextMuted,
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(10.dp)
                                    )
                                    RoseLoader(
                                        modifier = Modifier
                                            .align(Alignment.Center)
                                            .size(96.dp),
                                        size = 96.dp,
                                        color = VerseColors.PcAccent
                                    )
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = if (customLoader != null) "当前：自定义表情包" else "当前：玫瑰曲线",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = VerseColors.PcTextSecondary
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "可上传自己的表情包（GIF 动图 / 图片）替换玫瑰曲线加载动画；" +
                                    "启动检查、账号登录、进入游戏等位置的加载动画会同步生效。",
                                fontSize = 11.sp,
                                color = VerseColors.PcTextMuted
                            )
                            Spacer(Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                PcButton(
                                    text = if (customLoader != null) "更换表情包" else "上传表情包",
                                    onClick = { loaderPicker.launch("image/*") },
                                    variant = PcButtonVariant.OUTLINE,
                                    modifier = Modifier.weight(1f)
                                )
                                if (customLoader != null) {
                                    PcButton(
                                        text = "恢复玫瑰曲线",
                                        onClick = {
                                            VersePersonalization.clearLoaderImage()
                                            Toast.makeText(context, "已恢复玫瑰曲线加载动画", Toast.LENGTH_SHORT).show()
                                        },
                                        variant = PcButtonVariant.OUTLINE,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    item {
                        PcCard(title = "主页布局") {
                            Text(
                                "主页卡片支持长按拖动与缩放，位置会自动保存；排乱了可以在这里恢复默认布局",
                                fontSize = 12.sp,
                                color = VerseColors.PcTextMuted
                            )
                            Spacer(Modifier.height(10.dp))
                            PcButton(
                                text = "重置主页布局",
                                onClick = {
                                    com.verse.explorer.app.ui.home.HomeGridStore.requestReset(context)
                                    android.widget.Toast.makeText(
                                        context,
                                        "主页布局已重置为默认",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                },
                                variant = PcButtonVariant.OUTLINE
                            )
                        }
                    }

                    item {
                        PcCard(title = "主页组件") {
                            Text(
                                "可选的主页互动玩法组件，全部默认关闭；开启后出现在主页（多数为卡片，可拖动缩放），先都试一遍再取舍",
                                fontSize = 11.sp,
                                color = VerseColors.PcTextMuted
                            )
                            Spacer(Modifier.height(4.dp))
                            HomeWidget.groups.forEach { group ->
                                Text(
                                    text = group,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = VerseColors.PcAccent,
                                    modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                                )
                                HomeWidget.inGroup(group).forEach { widget ->
                                    PcSwitchRow(
                                        widget.title,
                                        widget.desc,
                                        HomeWidgets.isEnabled(widget)
                                    ) { on ->
                                        HomeWidgets.setEnabled(context, widget, on)
                                    }
                                }
                            }
                        }
                    }

                    item {
                        PcCard(title = "背景设置") {
                            Text(
                                "背景风格",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = VerseColors.PcTextSecondary
                            )
                            Spacer(Modifier.height(8.dp))
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                BackgroundStyleOption(
                                    "无背景",
                                    VersePersonalization.backgroundStyle == "none"
                                ) {
                                    VersePersonalization.setStyle("none")
                                }
                                BackgroundStyleOption(
                                    "图片背景",
                                    VersePersonalization.backgroundStyle == "image"
                                ) {
                                    if (VersePersonalization.backgroundImagePath == null) {
                                        imagePicker.launch("image/*")
                                    } else {
                                        VersePersonalization.setStyle("image")
                                    }
                                }
                                BackgroundStyleOption(
                                    "视频背景",
                                    VersePersonalization.backgroundStyle == "video"
                                ) {
                                    if (VersePersonalization.backgroundVideoPath == null) {
                                        videoPicker.launch("video/*")
                                    } else {
                                        VersePersonalization.setStyle("video")
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                PcButton(
                                    text = "导入图片",
                                    onClick = { imagePicker.launch("image/*") },
                                    variant = PcButtonVariant.OUTLINE,
                                    modifier = Modifier.weight(1f)
                                )
                                PcButton(
                                    text = "导入视频",
                                    onClick = { videoPicker.launch("video/*") },
                                    variant = PcButtonVariant.OUTLINE,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            // 背景透明度（0..100，实时生效并持久化）
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        "背景透明度",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = VerseColors.PcTextSecondary
                                    )
                                    Text(
                                        "${bgOpacity}%",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = VerseColors.PcAccent
                                    )
                                }
                                Slider(
                                    value = bgOpacity.toFloat(),
                                    onValueChange = {
                                        bgOpacity = it.toInt()
                                        VersePersonalization.setOpacity(bgOpacity)
                                    },
                                    valueRange = 0f..100f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = VerseColors.PcAccent,
                                        activeTrackColor = VerseColors.PcAccent,
                                        inactiveTrackColor = VerseColors.PcBgTertiary
                                    )
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("0%", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                                    Text("100%", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                                }
                            }
                            // 背景模糊半径（0..40 Dp，0=关闭），背景无效时禁用
                            val backgroundValid = VersePersonalization.backgroundValid
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        "背景模糊",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = VerseColors.PcTextSecondary
                                    )
                                    Text(
                                        "${bgBlur}Dp",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = VerseColors.PcAccent
                                    )
                                }
                                Slider(
                                    value = bgBlur.toFloat(),
                                    onValueChange = {
                                        bgBlur = it.toInt()
                                        VersePersonalization.applyBackgroundBlur(bgBlur)
                                    },
                                    valueRange = 0f..40f,
                                    enabled = backgroundValid,
                                    colors = SliderDefaults.colors(
                                        thumbColor = VerseColors.PcAccent,
                                        activeTrackColor = VerseColors.PcAccent,
                                        inactiveTrackColor = VerseColors.PcBgTertiary,
                                        disabledThumbColor = VerseColors.PcTextMuted,
                                        disabledActiveTrackColor = VerseColors.PcTextMuted
                                    )
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("0Dp", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                                    Text("40Dp", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                                }
                            }
                            // 模糊类型切换：背景模糊（整层模糊）/ 前景毛玻璃（卡片下模糊切片），背景无效时禁用
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                Text(
                                    "模糊类型",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = VerseColors.PcTextSecondary
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    PcButton(
                                        text = "背景模糊",
                                        onClick = {
                                            bgBlurType = "background"
                                            VersePersonalization.applyBackgroundBlurType("background")
                                        },
                                        variant = if (bgBlurType == "background") PcButtonVariant.PRIMARY else PcButtonVariant.SECONDARY,
                                        enabled = backgroundValid,
                                        modifier = Modifier.weight(1f)
                                    )
                                    PcButton(
                                        text = "前景毛玻璃",
                                        onClick = {
                                            bgBlurType = "foreground"
                                            VersePersonalization.applyBackgroundBlurType("foreground")
                                        },
                                        variant = if (bgBlurType == "foreground") PcButtonVariant.PRIMARY else PcButtonVariant.SECONDARY,
                                        enabled = backgroundValid,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            // 视频背景音量（0..100），仅背景为视频时提供
                            if (VersePersonalization.backgroundStyle == "video") {
                                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            "视频音量",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = VerseColors.PcTextSecondary
                                        )
                                        Text(
                                            "${bgVideoVolume}%",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = VerseColors.PcAccent
                                        )
                                    }
                                    Slider(
                                        value = bgVideoVolume.toFloat(),
                                        onValueChange = {
                                            bgVideoVolume = it.toInt()
                                            VersePersonalization.applyVideoVolume(bgVideoVolume)
                                        },
                                        valueRange = 0f..100f,
                                        colors = SliderDefaults.colors(
                                            thumbColor = VerseColors.PcAccent,
                                            activeTrackColor = VerseColors.PcAccent,
                                            inactiveTrackColor = VerseColors.PcBgTertiary
                                        )
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("0%", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                                        Text("100%", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            PcButton(
                                text = "移除背景",
                                onClick = {
                                    VersePersonalization.clear(context, "image")
                                    VersePersonalization.clear(context, "video")
                                    bgOpacity = VersePersonalization.backgroundOpacity
                                },
                                variant = PcButtonVariant.OUTLINE
                            )
                        }
                    }
                }

                2 -> {
                    item { ControlLayoutsContent() }
                }

                // 控制设置子页：鼠标 / 手势 / 陀螺仪 / 显示与菜单 / 手柄
                3 -> {
                    item { ControlSettingsContent(context) }
                }

                // 手柄设置子页：手柄按键绑定（游戏内 / 菜单内）
                4 -> {
                    item { GamepadSettingsContent() }
                }

                // 关于子页：通用（原"其他"页并入）+ 版本信息 + 致谢 + 开源协议
                5 -> {
                    // 插件注入的设置项 + 界面扩展总开关
                    item { PluginSettingsCard() }

                    item {
                        PcCard(title = "通用") {
                            PcSwitchRow("调试模式", "启用额外的调试信息和日志", debugMode) { debugMode = it }
                        }
                    }

                    item { AboutContent() }

                    item {
                        PcCard(title = "动效实验室") {
                            Column {
                                Text(
                                    text = "查看已接入的 UI 动效组件（骨架屏、模糊、彩带、拖拽排序、共享元素转场、Lottie）",
                                    fontSize = 11.sp,
                                    color = VerseColors.PcTextMuted
                                )
                                Spacer(Modifier.height(10.dp))
                                PcButton(
                                    text = "打开动效实验室",
                                    onClick = {
                                        com.verse.explorer.app.ui.lab.EffectsLabActivity.start(context)
                                    },
                                    variant = PcButtonVariant.OUTLINE,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    item {
                        PcCard(title = "版本更新") {
                            Column {
                                Text(
                                    text = "当前版本 v${BuildConfig.VERSION_NAME}",
                                    fontSize = 12.sp,
                                    color = VerseColors.PcTextSecondary
                                )
                                Spacer(Modifier.height(10.dp))
                                // 后台检查状态：AlarmManager 每 6 小时唤醒一次。国产 ROM 常限制后台，
                                // 未关闭电池优化时通知会被吞掉（反馈：只有打开应用才收到更新）
                                val powerManager = context.getSystemService(android.content.Context.POWER_SERVICE)
                                    as android.os.PowerManager
                                var batteryIgnored by remember {
                                    mutableStateOf(
                                        runCatching {
                                            powerManager.isIgnoringBatteryOptimizations(context.packageName)
                                        }.getOrDefault(false)
                                    )
                                }
                                Text(
                                    text = if (batteryIgnored) {
                                        "后台更新检查：已允许（每 6 小时一次）"
                                    } else {
                                        "后台更新检查可能被系统限制，建议点下方按钮允许后台运行"
                                    },
                                    fontSize = 11.sp,
                                    color = if (batteryIgnored) VerseColors.PcTextMuted else VerseColors.PcOrange
                                )
                                if (!batteryIgnored) {
                                    Spacer(Modifier.height(8.dp))
                                    PcButton(
                                        text = "允许后台检查",
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    android.content.Intent(
                                                        android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                                        android.net.Uri.parse("package:${context.packageName}")
                                                    )
                                                )
                                            }
                                            batteryIgnored = runCatching {
                                                powerManager.isIgnoringBatteryOptimizations(context.packageName)
                                            }.getOrDefault(false)
                                        },
                                        variant = PcButtonVariant.OUTLINE
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                                PcButton(
                                    text = if (checkingUpdate) "检查中..." else "检查更新",
                                    onClick = {
                                        if (!checkingUpdate) {
                                            scope.launch {
                                                // 迁移 ZL2 checkManually：手动检查只做短限速，
                                                // 且不受「忽略版本」影响，检测到新版必定弹窗
                                                if (UpdateChecker.isWithinRateLimit(context, UpdateChecker.MANUAL_INTERVAL_MS)) {
                                                    Toast.makeText(context, "检查过于频繁，请稍后再试", Toast.LENGTH_SHORT).show()
                                                    return@launch
                                                }
                                                checkingUpdate = true
                                                val info = UpdateChecker.check()
                                                UpdateChecker.updateLastCheckTime(context)
                                                checkingUpdate = false
                                                if (info != null) {
                                                    aboutUpdateInfo = info
                                                } else {
                                                    Toast.makeText(context, "当前已是最新版本", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    },
                                    enabled = !checkingUpdate,
                                    variant = PcButtonVariant.OUTLINE,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    item {
                        PcButton(
                            text = "恢复默认设置",
                            onClick = { resetAll() },
                            variant = PcButtonVariant.OUTLINE,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // 设置项改动即自动保存，无需滑到底部点保存（关于页为纯展示信息）
            if (displayedPage != 5) item {
                Text(
                    "设置改动会自动保存",
                    fontSize = 11.sp,
                    color = VerseColors.PcTextMuted,
                    modifier = Modifier.fillMaxWidth().padding(end = 4.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.End
                )
            }

            item { Spacer(Modifier.height(20.dp)) }
        }   // LazyColumn 内容
            }   // key(displayedPage)
        }       // 右侧内容区 Box
    }           // 左右分栏 Row

        aboutUpdateInfo?.let { info ->
            UpdateDialog(
                versionName = "v${info.versionName}",
                releaseDate = info.releaseDate,
                items = info.changelog,
                onIgnore = { aboutUpdateInfo = null },
                onOpenGitHub = {
                    runCatching {
                        // 只用远端下发的安装包直链（浏览器点击即开始下载），不打开 Release 页面
                        com.verse.explorer.app.util.IntentHelper.openUrl(
                            context,
                            info.downloadUrl
                                ?: com.verse.explorer.app.data.UpdateChecker.DEFAULT_CLOUD_DRIVE_URL
                        )
                    }
                },
                onOpenPan = {
                    runCatching {
                        // 网盘链接优先用远端配置下发（ZL2 cloud_drive），未配置时回退默认夸克链接
                        com.verse.explorer.app.util.IntentHelper.openUrl(
                            context,
                            info.cloudDriveUrl
                                ?: com.verse.explorer.app.data.UpdateChecker.DEFAULT_CLOUD_DRIVE_URL
                        )
                    }
                }
            )
        }

        if (showColorPicker) {
            ColorPickerOverlay(
                // 自定义取色主题：初始值取自定义种子色；黑白主题：初始值取当前强调色
                initialArgb = when (VersePersonalization.colorTheme) {
                    ColorThemeType.CUSTOM.name -> VersePersonalization.themeCustomColor
                    else -> (VerseColors.customAccent ?: Color.White).toArgb()
                },
                onCancel = {
                    VerseColors.customAccent = previousAccent
                    showColorPicker = false
                },
                onConfirm = { argb ->
                    // 自定义取色主题：写入种子色（驱动 materialkolor 配色方案）；黑白主题：覆盖强调色
                    if (VersePersonalization.colorTheme == ColorThemeType.CUSTOM.name) {
                        VersePersonalization.applyThemeCustomColor(argb)
                    }
                    SettingsRepository.setThemeAccent(String.format("%08X", argb))
                    showColorPicker = false
                }
            )
        }
    }
}

/**
 * 游戏目录所在位置与迁移入口。
 *
 * 老版本把游戏目录放在应用私有目录（/data/user/0/<包名>/files/VerseExplorerX），
 * 文件管理器完全看不到；这里让用户一键搬到 Android/data/<包名>/files/VerseExplorerX，
 * 那里 MT 管理器之类的工具能直接进。迁移只复制、不删源，随时可以再切回来。
 */
@androidx.compose.runtime.Composable
private fun GameStorageSection() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    var currentDir by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(
            com.verse.explorer.core.config.GameConfig.getGameDir(context)
        )
    }
    var migrating by androidx.compose.runtime.mutableStateOf(false)
    var progress by androidx.compose.runtime.mutableStateOf<com.verse.explorer.core.config.GameDirMigrator.Progress?>(null)
    var message by androidx.compose.runtime.mutableStateOf<String?>(null)

    val externalRoot = androidx.compose.runtime.remember {
        com.verse.explorer.core.config.GameConfig.getExternalGameDir(context).absolutePath
    }
    val isExternal = currentDir.absolutePath.startsWith(externalRoot)

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(
            "游戏目录",
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = VerseColors.PcTextPrimary
        )
        Spacer(Modifier.height(2.dp))
        Text(
            currentDir.absolutePath,
            fontSize = 11.sp,
            color = VerseColors.PcTextMuted,
            lineHeight = 15.sp
        )
        Spacer(Modifier.height(4.dp))
        Text(
            if (isExternal) {
                "位于应用专属外部目录，MT 管理器等工具可直接进入，可自行放入 mod、取出存档"
            } else {
                "位于应用私有目录，文件管理器看不到。迁移到可访问目录后即可直接管理文件"
            },
            fontSize = 11.sp,
            color = VerseColors.PcTextMuted,
            lineHeight = 15.sp
        )

        val p = progress
        if (migrating && p != null) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(VerseColors.PcBgTertiary)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(p.percent / 100f)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(VerseColors.PcAccent)
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "${p.percent}% · ${p.copiedFiles}/${p.totalFiles} 个文件 · ${p.currentName}",
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "迁移期间请保持前台，游戏目录较大时需要几分钟",
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted
            )
        }

        message?.let { text ->
            Spacer(Modifier.height(6.dp))
            Text(text, fontSize = 11.sp, color = VerseColors.PcTextSecondary, lineHeight = 15.sp)
        }

        if (!isExternal) {
            Spacer(Modifier.height(10.dp))
            PcButton(
                text = if (migrating) "迁移中…" else "迁移到可访问目录",
                onClick = {
                    if (migrating) return@PcButton
                    val from = currentDir
                    val target = java.io.File(externalRoot)
                    migrating = true
                    message = null
                    progress = null
                    scope.launch {
                        val result = com.verse.explorer.core.config.GameDirMigrator.migrate(
                            from = from,
                            to = target,
                            isCancelled = { false },
                            onProgress = { snapshot ->
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    progress = snapshot
                                }
                            }
                        )
                        migrating = false
                        result.onSuccess { r ->
                            // 迁移完成后再切指针：中途失败时不会把用户导到一个空目录
                            com.verse.explorer.core.config.GameConfig.setActiveDirPath(
                                context, target.absolutePath
                            )
                            currentDir = target
                            message = "已迁移 ${r.copiedFiles} 个文件（${r.copiedBytes / 1024 / 1024} MB），" +
                                "跳过 ${r.skippedFiles} 个已存在文件。旧目录仍保留在 ${from.absolutePath}，" +
                                "确认新目录能正常启动后再自行删除。下次启动游戏生效。"
                        }.onFailure {
                            message = "迁移失败：${it.message}（原目录未做任何修改）"
                        }
                    }
                },
                variant = PcButtonVariant.PRIMARY
            )
        } else {
            Spacer(Modifier.height(10.dp))
            PcButton(
                text = "切回应用私有目录",
                onClick = {
                    // 新装用户的内置默认目录本身就在外部（getDefaultGameDir 会优先外部），
                    // 只清空 active path 再 getGameDir 会又落回外部，表现为“切了没反应”。
                    // 这里显式把私有目录写成当前激活目录。
                    val internal = com.verse.explorer.core.config.GameConfig.getInternalGameDir(context)
                    runCatching { internal.mkdirs() }
                    com.verse.explorer.core.config.GameConfig.setActiveDirPath(
                        context, internal.absolutePath
                    )
                    currentDir = com.verse.explorer.core.config.GameConfig.getGameDir(context)
                    message = "已切回应用私有目录 ${internal.absolutePath}，下次启动游戏生效。"
                },
                variant = PcButtonVariant.OUTLINE
            )
        }
    }
}


/** 内存大小展示：整 GB 显示 GB，否则显示 MB 或一位小数的 GB */
private fun formatMemoryMb(mb: Int): String = when {
    mb >= 1024 && mb % 1024 == 0 -> "${mb / 1024}GB"
    mb >= 1024 -> "%.1fGB".format(mb / 1024f)
    else -> "${mb}MB"
}
