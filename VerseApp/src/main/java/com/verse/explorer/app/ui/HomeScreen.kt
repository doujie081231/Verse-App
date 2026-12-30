package com.verse.explorer.app.ui

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.verse.explorer.core.data.SettingsRepository
import com.verse.explorer.app.launch.GameLaunchController
import com.verse.explorer.app.launch.LaunchPhase
import com.verse.explorer.app.player.PlayerSkinLoader
import com.verse.explorer.app.ui.components.AccountAvatar
import com.verse.explorer.app.ui.components.PcButton
import com.verse.explorer.app.ui.components.PcButtonVariant
import com.verse.explorer.app.ui.components.PcLaunchOverlay
import com.verse.explorer.app.ui.home.HomeAmbientParticles
import com.verse.explorer.app.ui.home.HomeGridStore
import com.verse.explorer.app.ui.home.HomeHubState
import com.verse.explorer.app.ui.home.HomeVersionActions
import com.verse.explorer.app.ui.home.HomeWidgets
import com.verse.explorer.app.ui.home.LocalHomeHub
import com.verse.explorer.app.ui.home.LocalHomeVersions
import com.verse.explorer.app.ui.home.LocalHomeVersionActions
import com.verse.explorer.app.ui.home.VerseHomeGrid
import com.verse.explorer.app.ui.home.VersionCardManager
import com.verse.explorer.app.horizon.HorizonLauncher
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.viewmodel.AccountsViewModel
import com.verse.explorer.cardgrid.state.rememberCardGridState
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.version.MinecraftVersion
import com.verse.explorer.core.version.VersionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 头像、版本选择与启动入口均为可控卡片，可拖动换位；
 * 头像支持放大缩小，版本选择与启动按钮尺寸固定。
 */
@Composable
fun HomeScreen(
    navController: NavHostController = rememberNavController(),
    onLaunchGame: (String?) -> Unit = {}
) {
    val context = LocalContext.current
    val launchController = remember { GameLaunchController(context) }
    val launchState by launchController.launchState.collectAsState()
    val scope = rememberCoroutineScope()

    var localVersions by remember { mutableStateOf<List<MinecraftVersion>>(emptyList()) }
    var selectedVersionId by remember { mutableStateOf<String?>(settingsLastVersion()) }
    var selectedAccount by remember { mutableStateOf<com.verse.explorer.core.account.Account?>(null) }
    var runningInstance by remember { mutableStateOf<RunningGame?>(null) }
    // 头像卡片形态：false 为 2D 头像，true 为 3D 模型（双击头像切换，持久化到主页偏好）
    var accountModelShown by remember { mutableStateOf(HomeGridStore.isAccountModelShown(context)) }

    // 启动流程状态 -> 运行中卡片
    LaunchedEffect(launchState.phase) {
        when (launchState.phase) {
            LaunchPhase.LAUNCHING -> {
                if (runningInstance == null && selectedVersionId != null) {
                    runningInstance = RunningGame(
                        versionId = selectedVersionId!!,
                        pid = android.os.Process.myPid(),
                        startTime = System.currentTimeMillis()
                    )
                }
            }
            LaunchPhase.IDLE, LaunchPhase.FAILED -> runningInstance = null
            else -> {}
        }
    }

    // 账户加载
    LaunchedEffect(Unit) {
        val vm = AccountsViewModel(context.applicationContext as android.app.Application)
        vm.loadAccounts()
        vm.selectedAccount.collect { selectedAccount = it }
    }

    // 2D 头像展示期间后台预加载皮肤与披风（对齐 ZL2 优先读本地皮肤），
    // 双击切 3D 模型时直接命中内存缓存，不再先闪默认史蒂夫模型
    LaunchedEffect(selectedAccount?.id, selectedAccount?.skinFile, selectedAccount?.skinUrl, selectedAccount?.type, selectedAccount?.uuid) {
        selectedAccount?.let { PlayerSkinLoader.preload(context, it) }
    }

    // 版本列表加载(返回主页时重新加载,并同步版本管理页修改的 last_version)
    LaunchedEffect(navController.currentBackStackEntry) {
        val route = navController.currentBackStackEntry?.destination?.route
        scope.launch {
            try {
                val vm = VersionManager(GameConfig.getGameDir(context))
                // 内部 datagen 版本（早期手机端自建派生包的产物）是 Java 版本，不能出现在任何列表里
                val versions = withContext(Dispatchers.IO) { vm.getLocalVersions() }
                    .filterNot { it.id == com.verse.explorer.app.horizon.HorizonDatagenVersion.VERSION_ID }
                // 主页版本选择器追加 Rust 版条目：只有准备好（引擎文件齐了）才出现，
                // 否则列表里会多出一条点进去又要下载的「假已安装」。
                // 判定是纯文件检查（HorizonPrep.isEngineReady），不加载引擎 so。
                val horizonReady = com.verse.explorer.app.horizon.HorizonPrep.isInstalled(context)
                val allVisible = if (horizonReady) {
                    versions + HorizonLauncher.syntheticVersion()
                } else {
                    versions
                }
                localVersions = allVisible
                // 从版本管理页返回后,重新读取最后选中版本
                if (route == Screen.Home.route) {
                    selectedVersionId = settingsLastVersion() ?: selectedVersionId
                }
                // 选中项必须仍在可见列表里：之前选了已清理的 datagen，会一直指着一个不存在的版本。
                // 命中不了就把 last_version 一并改写——否则脏 id（用户把游戏目录指错、或旧版本被删）
                // 会一直传进启动流程，表现为「点启动就报 Version 'xxx' does not exist」。
                if (selectedVersionId == null || allVisible.none { it.id == selectedVersionId }) {
                    selectedVersionId = allVisible.firstOrNull()?.id
                    selectedVersionId?.let {
                        com.verse.explorer.core.data.SettingsRepository.setCustomSetting("last_version", it)
                    }
                }
                // 卡片列表刷新;首次使用自动固定当前版本
                VersionCardManager.initialize(context)
                VersionCardManager.refresh(context, versions)
                if (!VersionCardManager.hasSeeded(context) && versions.isNotEmpty()) {
                    val seed = settingsLastVersion()?.takeIf { last -> versions.any { it.id == last } }
                        ?: versions.first().id
                    VersionCardManager.addCard(context, seed)
                    VersionCardManager.markSeeded(context)
                }
            } catch (e: Exception) {
                // 不能静默吞：版本列表加载失败时界面会显示空，必须留下可查的痕迹
                com.verse.explorer.app.ui.VerseLogger.error(
                    "首页版本列表加载失败: ${e.javaClass.simpleName}: ${e.message}", "Home"
                )
            }
        }
    }

    val selected = localVersions.find { it.id == selectedVersionId }
    val gridState = rememberCardGridState()

    /**
     * 启动前校验版本确实存在（对齐 FCL：找不到版本时提示，而不是把 id 塞给引擎换来
     * `Version 'xxx' does not exist in []` 这种不可读的崩溃）。
     */
    fun launchSafely(versionId: String?) {
        if (launchState.isLaunching) return
        if (versionId == null || localVersions.none { it.id == versionId }) {
            Toast.makeText(context, "没有可启动的版本，请先下载或重新选择版本", Toast.LENGTH_SHORT).show()
            runCatching { navController.navigate("installed_versions") }
            return
        }
        launchController.launchGame(versionId)
    }

    val homeActions = remember(localVersions, launchState.isLaunching, navController) {
        HomeVersionActions(
            onLaunch = { versionId -> launchSafely(versionId) },
            onOpenVersionSettings = { versionId ->
                // Rust 版没有 Java 版设置项，跳到「Rust 版」页签
                if (HorizonLauncher.isHorizonVersion(versionId)) {
                    navController.navigate(Screen.Resources.route)
                } else {
                    navController.navigate("version_settings/$versionId")
                }
            }
        )
    }

    // 创建窗口阶段的启动提示可被用户关闭；新一轮启动开始时恢复显示
    var launchOverlayDismissed by remember { mutableStateOf(false) }
    LaunchedEffect(launchState.isLaunching) {
        if (launchState.isLaunching) launchOverlayDismissed = false
    }

    val homeVersionList = remember(localVersions) {
        localVersions.map { v ->
            val name = if (HorizonLauncher.isHorizonVersion(v.id)) "Rust 版 26.3" else v.id
            v.id to name
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 个性化「主页氛围粒子」：只铺在主页卡片下方的空隙里，不拦截手势
        if (HomeWidgets.particlesEnabled) {
            HomeAmbientParticles(modifier = Modifier.fillMaxSize())
        }
        val hubState = HomeHubState(
            account = selectedAccount,
            currentVersion = selected,
            currentVersionId = selectedVersionId,
            launching = launchState.isLaunching,
            accountModelShown = accountModelShown,
            onGoAccounts = { navigateToTab(navController, Screen.Accounts.route) },
            onOpenVersions = { navController.navigate("installed_versions") },
            onLaunch = { launchSafely(selectedVersionId) },
            onToggleAccountModel = {
                if (selectedAccount != null) {
                    accountModelShown = !accountModelShown
                    HomeGridStore.setAccountModelShown(context, accountModelShown)
                }
            }
        )
        CompositionLocalProvider(
            LocalHomeVersionActions provides homeActions,
            LocalHomeVersions provides homeVersionList,
            LocalHomeHub provides hubState
        ) {
            HomePageContent(gridState = gridState)

            // 左下角品牌标识：样式取自 VersePC2 启动页标题（font-weight 800、-0.03em 字距，
            // 前半为主色文字、后半为「主色 → 次要色」的水平渐变）。
            // 纯文本无拖动/点击手势，不会挡住下面可拖动的卡片网格；
            // 唯一的例外是长按——重看首次使用引导（测试与演示用，不占界面空间）。
            VerseBrandMark(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 24.dp, bottom = 10.dp)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onLongPress = {
                                com.verse.explorer.app.ui.guide.VerseGuideProgress.reset(context)
                                com.verse.explorer.app.ui.guide.VerseGuideController.requestReplay()
                            }
                        )
                    }
            )
        }

        if (!launchOverlayDismissed &&
            (launchState.isLaunching || launchState.errors.isNotEmpty() || launchState.phase == LaunchPhase.FAILED)
        ) {
            PcLaunchOverlay(
                launchState = launchState,
                onDismiss = { launchOverlayDismissed = true },
                onRetry = {
                    // 重试前清掉已关闭标记，新一轮启动重新显示过程
                    launchOverlayDismissed = false
                    launchController.clearLaunchState()
                    launchSafely(selectedVersionId)
                },
                onFeedback = {
                    launchOverlayDismissed = true
                    runCatching { navController.navigate(Screen.Console.route) }
                }
            )
        }

        // 渲染器超出最高支持版本：先确认再启动（对齐 ZL2）
        val rendererLimit by launchController.rendererLimitDialog.collectAsState()
        rendererLimit?.let { limit ->
            androidx.compose.ui.window.Dialog(onDismissRequest = { launchController.rendererLimitCancel() }) {
                Surface(
                    modifier = Modifier.width(420.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = VerseColors.PcBgSecondary
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(
                            "渲染器版本警告",
                            color = VerseColors.PcTextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 17.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "当前渲染器「${limit.rendererName}」最高支持 MC ${limit.displayMax}，" +
                                "当前游戏版本 ${limit.version} 超出上限。\n\n" +
                                "继续使用可能导致着色器编译失败、渲染错误或游戏崩溃，是否仍要启动？",
                            color = VerseColors.PcTextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Spacer(Modifier.height(18.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            PcButton("取消", { launchController.rendererLimitCancel() }, variant = PcButtonVariant.SECONDARY)
                            Spacer(Modifier.width(10.dp))
                            PcButton("坚持使用", { launchController.rendererLimitContinue() }, variant = PcButtonVariant.PRIMARY)
                        }
                    }
                }
            }
        }

        // Vulkan 检测对话框：仅当所选渲染器/图形后端需要 Vulkan 时由启动流程弹出
        val vulkanGate by launchController.vulkanGateDialog.collectAsState()
        vulkanGate?.let { gate ->
            VulkanGateDialog(
                state = gate,
                onIgnore = launchController::vulkanGateIgnore,
                onDetect = launchController::vulkanGateDetect,
                onContinue = launchController::vulkanGateContinue,
                onCancel = launchController::vulkanGateCancel
            )
        }
    }
}

/**
 * 「Verse App」品牌标识：对应 VersePC2 的 `#splash-title` / `#splash-title-accent`。
 * 前半为常规主色，后半用水平渐变裁切到文字上（Compose 用 SpanStyle(brush=…) 实现）。
 */
@Composable
private fun VerseBrandMark(modifier: Modifier = Modifier) {
    val accent = Brush.horizontalGradient(
        colors = listOf(VerseColors.PcTextPrimary, VerseColors.PcTextMuted)
    )
    Text(
        text = buildAnnotatedString {
            withStyle(
                SpanStyle(
                    color = VerseColors.PcTextPrimary,
                    fontWeight = FontWeight.ExtraBold
                )
            ) { append("Verse ") }
            withStyle(
                SpanStyle(
                    brush = accent,
                    fontWeight = FontWeight.ExtraBold
                )
            ) { append("App") }
        },
        fontSize = 19.sp,
        letterSpacing = (-0.6).sp,
        modifier = modifier
    )
}

/**
 * Vulkan 启动前对话框（对齐 FCL）：
 * 询问是否检测 → 检测完成后展示能力报告 → 支持与否都可继续启动
 */
@Composable
private fun VulkanGateDialog(
    state: com.verse.explorer.app.launch.VulkanGateDialogState,
    onIgnore: () -> Unit,
    onDetect: () -> Unit,
    onContinue: () -> Unit,
    onCancel: () -> Unit
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = {
            when (state) {
                is com.verse.explorer.app.launch.VulkanGateDialogState.Ask -> onCancel()
                is com.verse.explorer.app.launch.VulkanGateDialogState.Report -> onCancel()
            }
        }
    ) {
        Surface(
            modifier = Modifier.width(440.dp),
            shape = RoundedCornerShape(16.dp),
            color = VerseColors.PcBgSecondary
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                when (state) {
                    is com.verse.explorer.app.launch.VulkanGateDialogState.Ask -> {
                        Text(
                            "Vulkan 支持检测",
                            color = VerseColors.PcTextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 17.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "当前选择的启动方式需要设备支持 Vulkan（Zink / Vulkan 图形后端）。\n" +
                                "是否检测本机的 Vulkan 支持情况？\n\n" +
                                "· 忽略：不检测，直接启动\n" +
                                "· 检测：完成后显示能力报告，可自行决定是否继续启动",
                            color = VerseColors.PcTextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        Spacer(Modifier.height(18.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            PcButton("忽略（直接启动）", onIgnore, variant = PcButtonVariant.SECONDARY)
                            Spacer(Modifier.width(10.dp))
                            PcButton("开始检测", onDetect, variant = PcButtonVariant.PRIMARY)
                        }
                    }
                    is com.verse.explorer.app.launch.VulkanGateDialogState.Report -> {
                        val caps = state.capabilities
                        Text(
                            "Vulkan 检测报告",
                            color = VerseColors.PcTextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 17.sp
                        )
                        Spacer(Modifier.height(10.dp))
                        Column(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                            if (caps == null) {
                                Text(
                                    "检测失败：无法初始化 Vulkan，设备可能不支持（仍可选择继续启动）",
                                    color = VerseColors.PcRed,
                                    fontSize = 13.sp
                                )
                            } else {
                                Text(
                                    if (state.supported) "结论：设备满足该版本 Vulkan 依赖，可以正常启动"
                                    else "结论：设备缺少必需项，Vulkan 渲染可能无法正常启动",
                                    color = if (state.supported) VerseColors.PcTextPrimary else VerseColors.PcRed,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(Modifier.height(8.dp))
                                Text("Vulkan 版本：${caps.versionString}", color = VerseColors.PcTextSecondary, fontSize = 13.sp)
                                Text(
                                    "驱动：" + if (caps.usedCustomDriver && state.useTurnip) "Turnip" else "系统驱动",
                                    color = VerseColors.PcTextSecondary,
                                    fontSize = 13.sp
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "扩展/功能：支持 ${caps.extensions.size} 项扩展",
                                    color = VerseColors.PcTextSecondary,
                                    fontSize = 13.sp
                                )
                                if (state.missingRequired.isNotEmpty()) {
                                    Spacer(Modifier.height(6.dp))
                                    Text("缺少必需项（影响 Vulkan 启动）：", color = VerseColors.PcRed, fontSize = 13.sp)
                                    state.missingRequired.forEach {
                                        Text("· $it", color = VerseColors.PcRed, fontSize = 12.sp)
                                    }
                                }
                                if (state.missingOptional.isNotEmpty()) {
                                    Spacer(Modifier.height(6.dp))
                                    Text("缺少可选项（不影响启动）：", color = VerseColors.PcTextSecondary, fontSize = 13.sp)
                                    state.missingOptional.forEach {
                                        Text("· $it", color = VerseColors.PcTextSecondary, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            PcButton("取消启动", onCancel, variant = PcButtonVariant.SECONDARY)
                            Spacer(Modifier.width(10.dp))
                            PcButton("继续启动", onContinue, variant = PcButtonVariant.LAUNCH)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SectionTitle(title: String) {
    Text(title, color = VerseColors.PcTextSecondary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
}

/** 运行中游戏实例 */
data class RunningGame(
    val versionId: String,
    val pid: Int,
    val startTime: Long
)

/**
 * 主页页面内容：整页均为可自定义排布的卡片网格，
 * 账户、当前版本、启动入口与已固定的版本全部是卡片组件。
 */
@Composable
private fun HomePageContent(
    gridState: com.verse.explorer.cardgrid.state.CardGridState
) {
    val homeScrollState = rememberScrollState()
    // 视口高度（滚动容器「外」测到的父约束高度）。
    // 原实现用滚动容器内部内容的 onSizeChanged 当屏幕高度传给网格，而网格高度又依赖这个值，
    // 结果是「内容高 → 边界变高 → 内容更高」，主页就被撑得能一直往下滑。
    var viewportHeightPx by remember { mutableStateOf(0f) }
    // 忽略刘海/全屏时状态栏隐藏，statusBars 内边距会归零导致内容贴到屏幕顶端；
    // 这里保留最小顶部留白，使全屏开关前后主页顶部的间距保持一致
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topPadding = if (statusBarTop < 24.dp) 24.dp else statusBarTop

    val density = androidx.compose.ui.platform.LocalDensity.current
    val topPaddingPx = with(density) { topPadding.toPx() }
    val contentPaddingPx = with(density) { 20.dp.toPx() } // 上下各 10dp
    val gridViewportPx = (viewportHeightPx - topPaddingPx - contentPaddingPx).coerceAtLeast(0f)

    // 主页是「卡片桌面」而不是列表：卡片没有超出一屏时不该能上下拖动。
    // 只有内容确实放不下（需要往下排卡片）时才启用滚动，拖拽自动滚动也因此仍可用。
    val canScroll = gridViewportPx > 0f && gridState.gridHeightPx() > gridViewportPx + 1f

    Column(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { viewportHeightPx = it.height.toFloat() }
            .padding(top = topPadding)
            .verticalScroll(homeScrollState, enabled = canScroll)
            .padding(horizontal = 24.dp, vertical = 10.dp)
    ) {
        VerseHomeGrid(
            state = gridState,
            outerScrollState = homeScrollState,
            modifier = Modifier.fillMaxWidth(),
            screenBoundsHeightPx = gridViewportPx
        )
        // 底部留出品牌标识（左下角 Verse App）的高度，避免卡片贴到它上面
        Spacer(Modifier.height(26.dp))
    }
}

/**
 * 头像:未登录显示虚线"添加账号"框;已登录显示皮肤头部。
 * 不内建点击手势:点按由账户卡片内容统一处理,长按拖拽由网格容器处理,
 * 内部任何手势消费都会让网格的长按会话失效。
 */
@Composable
internal fun HomeAvatar(
    account: com.verse.explorer.core.account.Account?,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(12.dp)
    val sizeModifier = modifier.fillMaxSize()
    if (account == null) {
        // 无账户:虚线框 + 十字 + 添加账号
        Box(
            modifier = sizeModifier
                .clip(shape)
                .background(Color(0x0BFFFFFF)),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = null,
                    tint = VerseColors.PcTextMuted,
                    modifier = Modifier.size(26.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text("添加账号", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = VerseColors.PcTextMuted)
            }
            // 虚线边框
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(shape)
                    .background(Color.Transparent)
                    .then(Modifier.border(2.5.dp, VerseColors.PcBorder, shape))
            )
        }
    } else {
        Box(
            modifier = sizeModifier.clip(shape)
        ) {
            AccountAvatar(account = account, modifier = Modifier.fillMaxSize(), shape = shape)
        }
    }
}

/**
 * 版本图标:优先整合包作者图标(安装时存 versions/<id>/modpack_icon.png),
 * 其次加载器图标(hint/名称),最后按版本类型回退(grass/cobblestone/old)
 */
@Composable
internal fun VersionIcon(
    version: MinecraftVersion,
    size: androidx.compose.ui.unit.Dp,
    iconKey: Int = 0
) {
    val context = LocalContext.current
    // 整合包作者图标(安装整合包时写入 versions/<id>/modpack_icon.png)；iconKey 变化（重设图标）时重新读取
    val packIconBitmap = remember(version.id, iconKey) {
        try {
            val packIcon = File(
                GameConfig.getVersionsDir(GameConfig.getGameDir(context)),
                version.id
            ).resolve("modpack_icon.png")
            if (packIcon.exists() && packIcon.length() > 0) {
                android.graphics.BitmapFactory.decodeFile(packIcon.absolutePath)?.asImageBitmap()
            } else null
        } catch (e: Exception) { null }
    }
    val lower = version.id.lowercase()
    val hint = version.loaderHint?.lowercase()
    val loaderAsset = hint?.let { h ->
        when (h) {
            "fabric" -> "icons/loader_icon_fabric.png"
            "quilt" -> "icons/loader_icon_quilt.png"
            "neoforge" -> "icons/loader_icon_neoforge.png"
            "forge" -> "icons/loader_icon_forge.png"
            "optifine" -> "icons/loader_icon_optifine.png"
            else -> null
        }
    } ?: when {
        lower.contains("fabric") -> "icons/loader_icon_fabric.png"
        lower.contains("quilt") -> "icons/loader_icon_quilt.png"
        lower.contains("neoforge") -> "icons/loader_icon_neoforge.png"
        lower.contains("forge") -> "icons/loader_icon_forge.png"
        lower.contains("optifine") -> "icons/loader_icon_optifine.png"
        else -> null
    }
    val iconAssetPath = loaderAsset ?: when (version.type) {
        com.verse.explorer.core.version.VersionType.SNAPSHOT -> "icons/version_icon_cobblestone.png"
        com.verse.explorer.core.version.VersionType.OLD_ALPHA,
        com.verse.explorer.core.version.VersionType.OLD_BETA -> "icons/version_icon_old.png"
        else -> "icons/version_icon_grass.png"
    }
    val iconBg = when (version.type) {
        com.verse.explorer.core.version.VersionType.SNAPSHOT -> VerseColors.PcOrange.copy(alpha = 0.15f)
        com.verse.explorer.core.version.VersionType.OLD_ALPHA,
        com.verse.explorer.core.version.VersionType.OLD_BETA -> VerseColors.PcPurple.copy(alpha = 0.15f)
        else -> VerseColors.PcGreen.copy(alpha = 0.15f)
    }
    // 共享缓存：主页卡片与列表行复用同一份解码结果
    val assetBitmap = remember(iconAssetPath) {
        com.verse.explorer.app.ui.components.AssetIconCache.get(context, iconAssetPath)
    }
    val iconBitmap = packIconBitmap ?: assetBitmap
    Box(
        modifier = Modifier.size(size).clip(RoundedCornerShape(6.dp)).background(iconBg),
        contentAlignment = Alignment.Center
    ) {
        if (iconBitmap != null) {
            Image(bitmap = iconBitmap, contentDescription = null, modifier = Modifier.size(size * 0.9f), contentScale = ContentScale.Fit)
        }
    }
}

/**
 * 加载器徽章(原版/Forge/Fabric/NeoForge/整合包等)。
 * 优先读取 json 解析出的加载器(loaderHint),否则按版本名推断
 */
@Composable
internal fun LoaderBadge(version: MinecraftVersion) {
    val hint = version.loaderHint?.lowercase()
    val (badge, color) = if (!hint.isNullOrBlank()) {
        when (hint) {
            "fabric" -> "Fabric" to VerseColors.ForgeColor
            "quilt" -> "Quilt" to VerseColors.PcAccent
            "neoforge" -> "NeoForge" to VerseColors.PcOrange
            "forge" -> "Forge" to VerseColors.PcOrange
            "optifine" -> "OptiFine" to VerseColors.PcYellow
            else -> "原版" to VerseColors.PcTextSecondary
        }
    } else {
        val lower = version.id.lowercase()
        when {
            lower.contains("fabric") -> "Fabric" to VerseColors.ForgeColor
            lower.contains("forge") -> "Forge" to VerseColors.PcOrange
            lower.contains("neoforge") -> "NeoForge" to VerseColors.PcOrange
            lower.contains("modpack") || lower.contains("整合") -> "整合包" to VerseColors.PcGreen
            else -> "原版" to VerseColors.PcTextSecondary
        }
    }
    Surface(shape = RoundedCornerShape(3.dp), color = color.copy(alpha = 0.15f)) {
        Text(
            text = badge,
            fontSize = 9.sp,
            color = color,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
        )
    }
}
