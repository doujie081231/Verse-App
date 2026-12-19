package com.verse.explorer.app.ui

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.verse.explorer.app.data.AnnouncementRepository
import com.verse.explorer.app.data.AppLaunchGate
import com.verse.explorer.app.data.MonthlySponsors
import com.verse.explorer.app.data.SponsorsRepository
import com.verse.explorer.app.data.UpdateChecker
import com.verse.explorer.app.data.VersePersonalization
import com.verse.explorer.app.plugin.PluginContributions
import com.verse.explorer.app.plugin.PluginSlot
import com.verse.explorer.app.ui.components.AnnouncementDialog
import com.verse.explorer.app.ui.components.ModpackImportFlow
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.app.ui.components.SponsorStarMapDialog
import com.verse.explorer.app.ui.components.SponsorStarNoticeDialog
import com.verse.explorer.app.ui.components.UpdateDialog
import com.verse.explorer.app.ui.guide.GuideAnchorRegistry
import com.verse.explorer.app.ui.guide.GuideAnchors
import com.verse.explorer.app.ui.guide.LocalGuideAnchors
import com.verse.explorer.app.ui.guide.VerseGuideController
import com.verse.explorer.app.ui.guide.VerseGuideOverlay
import com.verse.explorer.app.ui.guide.VerseGuideProgress
import com.verse.explorer.app.ui.guide.guideAnchor
import com.verse.explorer.app.ui.guide.verseHomeGuideSteps
import com.verse.explorer.app.ui.home.EnvelopeIntroGate
import com.verse.explorer.app.ui.home.EnvelopeIntroOverlay
import com.verse.explorer.app.ui.theme.VerseColors
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import soup.compose.material.motion.animation.rememberSlideDistance

sealed class Screen(
    val route: String,
    val title: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector = icon
) {
    object Home : Screen("home", "主页", Icons.Outlined.Home, Icons.Filled.Home)
    object Resources : Screen("resources", "资源", Icons.Outlined.Widgets, Icons.Filled.Widgets)
    object Versions : Screen("versions", "下载", Icons.Outlined.Download, Icons.Filled.Download)
    object Mods : Screen("mods", "模组", Icons.Outlined.Extension, Icons.Filled.Extension)
    object Modpacks : Screen("modpacks", "整合包", Icons.Outlined.Inventory2, Icons.Filled.Inventory2)
    object ResourcePacks : Screen("resourcepacks", "材质包", Icons.Outlined.Palette, Icons.Filled.Palette)
    object Shaders : Screen("shaders", "光影", Icons.Outlined.Flare, Icons.Filled.Flare)
    object Lan : Screen("lan", "联机", Icons.Outlined.Wifi, Icons.Filled.Wifi)
    object Plugins : Screen("plugins", "插件", Icons.Outlined.Extension, Icons.Filled.Extension)
    object Accounts : Screen("accounts", "账户", Icons.Outlined.Person, Icons.Filled.Person)
    object Settings : Screen("settings", "设置", Icons.Outlined.Settings, Icons.Filled.Settings)
    object Java : Screen("java", "Java", Icons.Outlined.Code, Icons.Filled.Code)
    object Console : Screen("console", "问题反馈", Icons.Outlined.Feedback, Icons.Filled.Feedback)
}

internal data class NavItem(
    val screen: Screen? = null,
    val icon: ImageVector,
    val label: String,
    val isSubmenuToggle: Boolean = false,
    val submenuItems: List<Screen> = emptyList(),
    /**
     * 非空表示这是插件贡献的入口：点了不是切 NavHost 路由，
     * 而是打开插件的页面容器（独立页面，返回即回宿主）。
     */
    val plugin: PluginSlot? = null
) {
    val route: String get() = screen?.route.orEmpty()
}

// 顶部横向导航：下载并入「资源」，模组/整合包/资源包/地图/光影改为资源中心的左侧分类；
// 插件中心（原「传输」位置）放一级入口，横向排开不至于挤满屏宽
internal val mainNavItems = listOf(
    NavItem(screen = Screen.Home, icon = Icons.Outlined.Home, label = "主页"),
    NavItem(screen = Screen.Resources, icon = Icons.Outlined.Widgets, label = "资源"),
    NavItem(screen = Screen.Lan, icon = Icons.Outlined.Wifi, label = "联机"),
    NavItem(screen = Screen.Plugins, icon = Icons.Outlined.Extension, label = "插件"),
    NavItem(screen = Screen.Accounts, icon = Icons.Outlined.Person, label = "账户"),
    NavItem(screen = Screen.Settings, icon = Icons.Outlined.Settings, label = "设置"),
    // 问题反馈：改横向导航时漏掉了，加回（原先挂在侧边栏底部的 footer 项）
    NavItem(screen = Screen.Console, icon = Icons.Outlined.Feedback, label = "反馈")
)

internal val footerNavItem = NavItem(
    screen = Screen.Console,
    icon = Icons.Outlined.Feedback,
    label = "问题反馈"
)

private val allSidebarRoutes = mainNavItems
    .mapNotNull { it.screen?.route }
    .plus(footerNavItem.screen!!.route)
    .toSet()

@Composable
fun MainScreen(
    jreReady: Boolean = false,
    onLaunchGame: (String?) -> Unit = {},
    shareImportUri: Uri? = null,
    onShareImportHandled: () -> Unit = {}
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: Screen.Home.route

    if (!jreReady) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(VerseColors.PcBgPrimary),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RoseLoader(
    color = VerseColors.PcAccent
)
                Spacer(modifier = Modifier.height(16.dp))
                Text("正在初始化Java运行环境...", color = VerseColors.PcTextSecondary, fontSize = 14.sp)
                Text("首次解压JRE,请稍候", color = VerseColors.PcTextMuted, fontSize = 12.sp)
            }
        }
        return
    }

    val context = LocalContext.current

    // 插件贡献的界面入口。读的是已安装插件的清单 + 用户授予的权限；
    // 安装/卸载后会自动重读（见 PluginContributions.invalidate）
    val contributions = PluginContributions.rememberPluginContributions(context)
    val navItems = remember(contributions) {
        if (contributions.nav.isEmpty()) {
            mainNavItems
        } else {
            mainNavItems + contributions.nav.map { slot ->
                NavItem(icon = slot.icon, label = slot.title, plugin = slot)
            }
        }
    }

    val showSidebar = currentRoute in allSidebarRoutes

    // 首次使用引导：锚点注册表挂在主页内容之上，遮罩画在导航栏与下载浮层之上
    val guideRegistry = remember { GuideAnchorRegistry() }
    val guideContext = LocalContext.current
    var guideVisible by remember { mutableStateOf(!VerseGuideProgress.isPlayed(guideContext)) }
    // 长按品牌标识重看：控制器 tick 一变就重新拉起引导
    val guideReplayTick = VerseGuideController.replayTick
    LaunchedEffect(guideReplayTick) {
        if (guideReplayTick > 0) guideVisible = true
    }

    // 启动弹窗统一调度：更新 > 公告 > 上月星图提醒 > 信封，同一次启动最多只弹一个，
    // 避免多个弹窗叠在一起；其中星图提醒与信封不参与首次打开（首开已有协议确认与新手引导），
    // 第二次打开起才弹，并且各自每个自然月只弹一次。
    var updateInfo by remember { mutableStateOf<UpdateChecker.UpdateInfo?>(null) }
    var notice by remember { mutableStateOf<AnnouncementRepository.Notice?>(null) }
    var sponsorsReport by remember { mutableStateOf<MonthlySponsors?>(null) }
    var starNoticeVisible by remember { mutableStateOf(false) }
    var starMapVisible by remember { mutableStateOf(false) }
    // 冷启动信封：每月弹一次，是否出现由下面的统一调度决定
    var envelopeVisible by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        // 打开次数与协议/引导状态：决定展示型弹窗（星图提醒、信封）能不能出现
        val openCount = AppLaunchGate.openCount(context)
        val agreementAccepted = isAgreementAccepted()

        coroutineScope {
            // 三个启动检查并行拉取，展示时按优先级取第一个命中的
            val updateDeferred = async {
                if (UpdateChecker.isWithinRateLimit(context, UpdateChecker.STARTUP_INTERVAL_MS)) {
                    null
                } else {
                    val info = UpdateChecker.check()
                    UpdateChecker.updateLastCheckTime(context)
                    // 启动检查会跳过用户已忽略的版本
                    if (info != null && UpdateChecker.ignoredVersion(context) >= info.versionCode) {
                        null
                    } else {
                        info
                    }
                }
            }
            val noticeDeferred = async { AnnouncementRepository.fetchPending(context) }
            val sponsorsDeferred = async { SponsorsRepository.load(context) }

            // 1. 版本更新最紧急，命中就只弹更新
            val update = updateDeferred.await()
            if (update != null) {
                updateInfo = update
                return@coroutineScope
            }

            // 2. 其次是公告
            val pendingNotice = noticeDeferred.await()
            if (pendingNotice != null) {
                notice = pendingNotice
                return@coroutineScope
            }

            val data = sponsorsDeferred.await()

            // 3. 上月赞助结算提醒：同一结算月只提醒一次（首次打开 / 引导未结束 / 未同意协议时不弹）
            if (data != null && AppLaunchGate.shouldShowStarReport(
                    openCount = openCount,
                    agreementAccepted = agreementAccepted,
                    guideVisible = guideVisible,
                    reportMonth = data.lastMonth.month,
                    sponsorCount = data.lastMonth.list.size,
                    lastShownMonth = SponsorsRepository.lastReportMonth(context)
                )
            ) {
                sponsorsReport = data
                starNoticeVisible = true
                return@coroutineScope
            }

            // 4. 信封：每个自然月弹一次；前面已有弹窗命中时不标记，留到下一次打开再出现
            val month = SponsorsRepository.currentMonth()
            if (AppLaunchGate.shouldShowEnvelope(
                    openCount = openCount,
                    agreementAccepted = agreementAccepted,
                    guideVisible = guideVisible,
                    consumedInProcess = EnvelopeIntroGate.consumed,
                    lastShownMonth = SponsorsRepository.lastEnvelopeMonth(context),
                    currentMonth = month
                )
            ) {
                SponsorsRepository.markEnvelopeShown(context, month)
                envelopeVisible = true
            }
        }
    }
    updateInfo?.let { info ->
        UpdateDialog(
            versionName = "v${info.versionName}",
            releaseDate = info.releaseDate,
            items = info.changelog,
            onIgnore = {
                UpdateChecker.setIgnoredVersion(context, info.versionCode)
                updateInfo = null
            },
            onOpenGitHub = {
                runCatching {
                    // 只用远端下发的安装包直链（浏览器点击即开始下载），不打开 Release 页面
                    com.verse.explorer.app.util.IntentHelper.openUrl(
                        context,
                        info.downloadUrl ?: UpdateChecker.DEFAULT_CLOUD_DRIVE_URL
                    )
                }
            },
            onOpenPan = {
                runCatching {
                    // 网盘链接优先用远端配置下发，未配置时回退默认夸克链接
                    com.verse.explorer.app.util.IntentHelper.openUrl(
                        context,
                        info.cloudDriveUrl ?: UpdateChecker.DEFAULT_CLOUD_DRIVE_URL
                    )
                }
            }
        )
    }

    // 公告：后台发布、24 小时内有效、确认过的不再弹（拉取与优先级在启动调度里）
    notice?.let { n ->
        AnnouncementDialog(
            notice = n,
            onConfirm = {
                // 点「知道了」或按返回键都算看过：记账后同一条永不再弹
                AnnouncementRepository.acknowledge(context, n.id)
                notice = null
            }
        )
    }

    // 上月赞助结算：消息弹窗点「查看星图」再进全屏星图——名单不再堆在弹窗里，星图才是主展示面
    sponsorsReport?.let { data ->
        val month = data.lastMonth.month
        if (starNoticeVisible) {
            SponsorStarNoticeDialog(
                month = month,
                count = data.lastMonth.list.size,
                onView = {
                    // 点「查看」即算已读：星图看过就不再重复提醒
                    SponsorsRepository.markReportShown(context, month)
                    starNoticeVisible = false
                    starMapVisible = true
                },
                onSupport = {
                    SponsorsRepository.markReportShown(context, month)
                    starNoticeVisible = false
                    runCatching {
                        com.verse.explorer.app.util.IntentHelper.openUrl(context, SponsorsRepository.SUPPORT_URL)
                    }
                },
                onDismiss = {
                    SponsorsRepository.markReportShown(context, month)
                    starNoticeVisible = false
                }
            )
        }
        if (starMapVisible) {
            SponsorStarMapDialog(
                monthly = data,
                onSupportClick = {
                    runCatching {
                        com.verse.explorer.app.util.IntentHelper.openUrl(context, SponsorsRepository.SUPPORT_URL)
                    }
                },
                onDismiss = { starMapVisible = false }
            )
        }
    }

    // Material 动效库的 SharedAxis 滑动距离（组合层解析一次，过渡 lambda 内不可调用组合函数）
    val navSlideDistance = rememberSlideDistance()

    // 启用自定义背景时叠加 scrim 遮罩保证前景内容可读性(仅自定义背景时生效)；
    // 不透明度语义作用于卡片容器色：不透明度越低卡片遮蔽越弱，scrim 相应增强，
    // 不透明度接近 100% 时卡片自身足够遮挡，scrim 趋近于零
    val customBgActive = VersePersonalization.backgroundStyle != "none"
    val customBgScrimAlpha =
        0.60f * (100 - VersePersonalization.backgroundOpacity) / 100f

    CompositionLocalProvider(LocalGuideAnchors provides guideRegistry) {
    Box(modifier = Modifier.fillMaxSize()) {
        // 采样源层:自定义背景 + 页面内容
        Box(modifier = Modifier.fillMaxSize()) {
        // 背景:自定义背景(渐变/图片)
        AppBackground(Modifier.fillMaxSize())
        // 玻璃半透明遮罩(保证前景内容可读性,自定义背景时随不透明度减弱)
        Box(modifier = Modifier.fillMaxSize().background(
            if (customBgActive) VerseColors.PcGlassBg.copy(alpha = customBgScrimAlpha)
            else VerseColors.PcGlassBg
        )) {
        NavHost(
                    navController = navController,
            startDestination = Screen.Home.route,
            // 刘海避让由根容器统一按黑边处理，这里不再二次内缩。
            // 页面正常铺满：导航条覆盖在最上层，由各页标题行自己让出右侧空间
            // （navButtonAvoid），而不是把整页往下推
            modifier = Modifier.fillMaxSize(),
            enterTransition = {
                navEnterTransition(
                    detail = targetState.destination.route in detailRoutes,
                    pop = false,
                    slideDistance = navSlideDistance
                )
            },
            exitTransition = {
                navExitTransition(
                    detail = initialState.destination.route in detailRoutes,
                    pop = false,
                    slideDistance = navSlideDistance
                )
            },
            popEnterTransition = {
                navEnterTransition(
                    detail = targetState.destination.route in detailRoutes,
                    pop = true,
                    slideDistance = navSlideDistance
                )
            },
            popExitTransition = {
                navExitTransition(
                    detail = initialState.destination.route in detailRoutes,
                    pop = true,
                    slideDistance = navSlideDistance
                )
            }
        ) {
            composable(Screen.Home.route) { HomeScreen(navController, onLaunchGame) }
            composable(Screen.Resources.route) { ResourcesScreen(navController) }
            composable(Screen.Versions.route) { VersionsScreen(navController) }
            composable(Screen.Mods.route) { ModsScreen(navController) }
            composable(Screen.Modpacks.route) { ModpacksScreen(navController) }
            composable(Screen.ResourcePacks.route) { ResourcePacksScreen(navController) }
            composable(Screen.Shaders.route) { ShadersScreen(navController) }
            composable(Screen.Settings.route) { SettingsScreen(navController) }
            composable(Screen.Accounts.route) { AccountsScreen(navController) }
            composable("skin_library") { SkinLibraryScreen(navController) }
            composable(Screen.Lan.route) { LanScreen(navController) }
            composable(Screen.Plugins.route) { PluginsScreen(navController) }
            composable(Screen.Java.route) { JavaScreen(navController) }
            composable(Screen.Console.route) { ConsoleScreen(navController) }
            composable("installed_versions") {
                InstalledVersionsScreen(navController = navController)
            }
            composable("version_settings/{versionId}") { backStackEntry ->
                val versionId = backStackEntry.arguments?.getString("versionId") ?: ""
                VersionSettingsScreen(versionId = versionId, navController = navController)
            }
            composable("installed_mods/{versionId}") { backStackEntry ->
                val versionId = backStackEntry.arguments?.getString("versionId") ?: ""
                InstalledModsScreen(versionId = versionId, navController = navController)
            }
            composable("version_detail/{versionId}?type={versionType}&url={versionUrl}") { backStackEntry ->
                val versionId = backStackEntry.arguments?.getString("versionId") ?: ""
                val versionType = backStackEntry.arguments?.getString("versionType") ?: "release"
                val versionUrl = backStackEntry.arguments?.getString("versionUrl") ?: ""
                VersionDetailScreen(versionId, versionType, versionUrl, navController)
            }
            composable("mod_detail/{projectId}?source={source}") { backStackEntry ->
                val projectId = backStackEntry.arguments?.getString("projectId") ?: ""
                val source = backStackEntry.arguments?.getString("source") ?: "modrinth"
                ModDetailScreen(navController, projectId, "mod", source)
            }
            composable("modpack_detail/{projectId}?source={source}") { backStackEntry ->
                val projectId = backStackEntry.arguments?.getString("projectId") ?: ""
                val source = backStackEntry.arguments?.getString("source") ?: "modrinth"
                ModDetailScreen(navController, projectId, "modpack", source)
            }
            composable("resourcepack_detail/{projectId}?source={source}") { backStackEntry ->
                val projectId = backStackEntry.arguments?.getString("projectId") ?: ""
                val source = backStackEntry.arguments?.getString("source") ?: "modrinth"
                ModDetailScreen(navController, projectId, "resourcepack", source)
            }
            composable("shader_detail/{projectId}?source={source}") { backStackEntry ->
                val projectId = backStackEntry.arguments?.getString("projectId") ?: ""
                val source = backStackEntry.arguments?.getString("source") ?: "modrinth"
                ModDetailScreen(navController, projectId, "shader", source)
            }
            composable("world_detail/{projectId}?source={source}") { backStackEntry ->
                val projectId = backStackEntry.arguments?.getString("projectId") ?: ""
                val source = backStackEntry.arguments?.getString("source") ?: "curseforge"
                ModDetailScreen(navController, projectId, "world", source)
            }
            composable("datapack_detail/{projectId}?source={source}") { backStackEntry ->
                val projectId = backStackEntry.arguments?.getString("projectId") ?: ""
                val source = backStackEntry.arguments?.getString("source") ?: "modrinth"
                ModDetailScreen(navController, projectId, "datapack", source)
            }
        }
        }
        }

        // 顶部横向导航：固定右上角
        if (showSidebar) {
            TopNavBar(
                items = navItems,
                currentRoute = currentRoute,
                onSelect = { item ->
                    val plugin = item.plugin
                    if (plugin != null) {
                        // 插件入口：打开独立页面容器，宿主路由保持不变
                        plugin.open(context)
                    } else {
                        item.screen?.let { navigateToTab(navController, it.route) }
                    }
                },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 6.dp, end = 10.dp)
                    .guideAnchor(GuideAnchors.Nav)
            )
        }
        // 挂在导航外层:无论当前处于哪个页面,分享导入弹窗都能弹出
        ModpackImportFlow(
            importSource = shareImportUri,
            onHandled = onShareImportHandled
        )
        // 协议门：首次使用与协议更新后强制确认，覆盖整个界面（不可取消）
        AgreementGate()

        // 全局下载浮层:底部总进度条 + 可展开任务面板，任意页面可见；
        // 点任务卡片可跳回任务所属页面（版本/整合包下载弹窗支持最小化-恢复）
        DownloadDock(navController = navController)

        // 信封：月度弹窗之一，由启动弹窗调度决定是否出现；盖在导航栏与引导之上，
        // 点击信封抽出信纸，再点一次收起并淡出
        if (envelopeVisible) {
            EnvelopeIntroOverlay(
                onDismiss = {
                    EnvelopeIntroGate.consumed = true
                    envelopeVisible = false
                }
            )
        }

        // 首次使用引导：从主页开始，之后沿顶部导航逐个页面讲解（每一步自己切页）。
        // 因此显示条件不再限定在主页，只要求「引导还在」且「没有更新弹窗抢焦点」。
        if (guideVisible && updateInfo == null) {
            VerseGuideOverlay(
                steps = verseHomeGuideSteps,
                onFinish = {
                    guideVisible = false
                    VerseGuideProgress.markPlayed(guideContext)
                    // 讲解停在最后一个页面（反馈），结束时送回主页
                    navigateToTab(navController, Screen.Home.route)
                },
                onNavigate = { route -> navigateToTab(navController, route) }
            )
        }
    }
    }
}

/**
 * 页签切换策略：保留起始页签在栈底，各页签只保存/恢复自己的状态。
 *
 * 旧实现是 `popUpTo(0) { inclusive = true }`，会把整个返回栈（含当前页）弹空再导航，
 * 每次都新建 NavBackStackEntry：页面组合、ViewModel、滚动位置、已加载数据全部重来，
 * 表现为切页时闪一下再重新加载；点当前页签时更是把同一页拆掉重建一次，
 * 看着像「又进了一次」。
 *
 * 现在的做法接近 Material 底部导航的标准范式：
 * - 已在目标页签时直接返回，不再导航；
 * - `popUpTo(起始页)` + `saveState` 只弹出上层页签并暂存，`restoreState` 让再次
 *   切回时直接复用上一次的组合与滚动位置；
 * - `launchSingleTop` 保证不会叠加同 route 的多个 entry。
 *
 * 返回键行为仍可预期：任意页签按返回会回到主页，再按一次才退出。
 */
internal fun navigateToTab(navController: NavHostController, route: String) {
    val current = navController.currentBackStackEntry?.destination?.route
    if (current == route) return
    // 主页是起始页，始终位于栈底：直接弹回并暂存上层页状态。
    // 从内容页（如主页头像进入账户）叠在主页之上时，显式弹回可确保一定回到主页。
    if (route == Screen.Home.route &&
        navController.popBackStack(Screen.Home.route, inclusive = false, saveState = true)
    ) {
        return
    }
    navController.navigate(route) {
        popUpTo(navController.graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}
