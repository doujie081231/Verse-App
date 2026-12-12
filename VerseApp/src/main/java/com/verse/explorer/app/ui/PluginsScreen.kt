package com.verse.explorer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.verse.explorer.app.plugin.InstalledPluginInfo
import com.verse.explorer.app.plugin.PluginPackageManager
import com.verse.explorer.app.plugin.PluginPackageManager.InstalledPagePlugin
import com.verse.explorer.app.plugin.PluginStore
import com.verse.explorer.app.ui.components.GlassCard
import com.verse.explorer.app.ui.components.PcButton
import com.verse.explorer.app.ui.components.PcButtonVariant
import com.verse.explorer.app.ui.components.PcCompactFilterBar
import com.verse.explorer.app.ui.components.PcCompactSearchField
import com.verse.explorer.app.ui.components.PcTabGroup
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.app.ui.components.effects.verseItemAppear
import com.verse.explorer.app.ui.components.navButtonAvoid
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.viewmodel.FeaturedInstallUiState
import com.verse.explorer.app.viewmodel.FeaturedUiState
import com.verse.explorer.app.viewmodel.LocalInstallUiState
import com.verse.explorer.app.viewmodel.NetworkDiagnosticsState
import com.verse.explorer.app.viewmodel.PluginCenterUiState
import com.verse.explorer.app.viewmodel.PluginCenterViewModel
import com.verse.explorer.app.viewmodel.PluginInstallUiState
import com.verse.explorer.app.viewmodel.PluginSourceTab
import com.verse.explorer.core.plugin.PluginAsset
import com.verse.explorer.core.plugin.PluginIndexEntry
import com.verse.explorer.core.plugin.PluginHttp
import com.verse.explorer.core.plugin.PluginKind
import com.verse.explorer.core.plugin.PluginRelease
import com.verse.explorer.core.plugin.PluginRepo

/**
 * 插件中心。
 *
 * 定位是「发现 + 直装」而不是应用商店：
 *  - 列表来自 GitHub 搜索（约定 topic: verse-plugin），没有官方索引服务；
 *  - 安装包直接来自作者仓库的 Releases，官方既不转存也不代理；
 *  - 装之前在本地校验包名 / 签名 / 架构 / SHA-256，再交给系统安装器让用户确认。
 *
 * 换句话说，这个页面对「插件有没有害」不做背书，只保证「装的时候你看见的是什么」，
 * 以及「我们从哪拿的、能不能回查」。
 */
@Composable
fun PluginsScreen(navController: NavHostController) {
    val context = LocalContext.current
    val viewModel: PluginCenterViewModel = viewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val install by viewModel.installState.collectAsStateWithLifecycle()
    val featured by viewModel.featuredState.collectAsStateWithLifecycle()
    val featuredInstall by viewModel.featuredInstall.collectAsStateWithLifecycle()
    val localInstall by viewModel.localInstall.collectAsStateWithLifecycle()
    val diag by viewModel.diagnostics.collectAsStateWithLifecycle()

    // 本地 zip 选择：插件开发者 / 自建插件的唯一安装入口，不依赖搜索与索引
    val zipPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> viewModel.installFromUri(uri) }

    var showTokenDialog by remember { mutableStateOf(false) }
    var showRepoDialog by remember { mutableStateOf(false) }
    var pendingUninstall by remember { mutableStateOf<InstalledPagePlugin?>(null) }

    // 从系统安装器 / 插件页面返回时刷新列表，并补记这次安装的来源
    LifecycleResumeEffect(Unit) {
        viewModel.onResumed()
        onPauseOrDispose { }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp)
                .padding(top = 6.dp)
        ) {
            // 顶栏一行放完：数据源切换 + 三个操作入口。
            // 原来是「标签页 / 筛选条 / 计数行 / 提示条」四层叠着，横屏下光顶部就吃掉 ~180dp
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navButtonAvoid(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PcTabGroup(
                    tabs = listOf("精选市场", "GitHub 社区"),
                    selectedIndex = if (state.tab == PluginSourceTab.FEATURED) 0 else 1,
                    onSelected = { index ->
                        viewModel.switchTab(
                            if (index == 0) PluginSourceTab.FEATURED else PluginSourceTab.GITHUB
                        )
                    },
                    compact = true,
                    // 插件中心按黑白灰走：主题强调色只留给按钮/危险操作，不参与导航控件
                    monochrome = true
                )
                Spacer(Modifier.weight(1f))
                IconActionButton(
                    icon = Icons.Outlined.Refresh,
                    description = "刷新",
                    enabled = !state.loading && !featured.loading,
                    onClick = {
                        if (state.tab == PluginSourceTab.FEATURED) {
                            viewModel.loadFeatured(force = true)
                        } else {
                            viewModel.refresh()
                        }
                    }
                )
                IconActionButton(
                    icon = Icons.Outlined.Info,
                    description = "网络自检",
                    enabled = true,
                    onClick = { viewModel.openDiagnostics() }
                )
                IconActionButton(
                    icon = Icons.Outlined.Add,
                    description = "从仓库安装",
                    enabled = true,
                    onClick = { showRepoDialog = true }
                )
                IconActionButton(
                    icon = Icons.Outlined.Key,
                    description = "GitHub Token",
                    enabled = true,
                    onClick = { showTokenDialog = true }
                )
            }

            // 搜索只属于 GitHub 社区，精选市场是本地索引，不需要搜索框
            if (state.tab == PluginSourceTab.GITHUB) {
                Spacer(Modifier.height(6.dp))
                PcCompactSearchField(
                    value = state.query,
                    onValueChange = viewModel::onQueryChange,
                    placeholder = "搜索插件（仓库名 / 描述 / 作者）",
                    onSearch = viewModel::submitSearch,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(Modifier.height(6.dp))

            val searching = state.tab == PluginSourceTab.GITHUB && state.loading
            val indexLoading = state.tab == PluginSourceTab.FEATURED && featured.loading
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = when {
                        state.tab == PluginSourceTab.FEATURED ->
                            "${featured.entries.size} 个可选 · ${featured.sourceLabel}"
                        else -> "共 ${state.totalCount} 个 · ${PluginHttp.channelLabel()}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = VerseColors.PcTextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (searching || indexLoading) {
                        RoseLoader(
                            modifier = Modifier.size(13.dp),
                            size = 13.dp,
                            color = VerseColors.PcAccent
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    if (state.tab == PluginSourceTab.FEATURED) {
                        Text(
                            text = if (featured.showAllPlatforms) "只看安卓可用" else "显示 PC 插件",
                            fontSize = 11.sp,
                            // 这是「切换过滤」而不是主操作，用文字色 + 下划线表达可点，不上主题色
                            color = VerseColors.PcTextPrimary,
                            textDecoration = TextDecoration.Underline,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { viewModel.toggleShowAllPlatforms() }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    } else if (state.installed.isNotEmpty() || state.pagePlugins.isNotEmpty()) {
                        Text(
                            text = "已装 ${state.installed.size + state.pagePlugins.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = VerseColors.PcTextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            val noticeText = if (state.tab == PluginSourceTab.FEATURED) featured.notice else state.notice
            if (noticeText != null) {
                Spacer(Modifier.height(4.dp))
                NoticeBar(noticeText)
            }

            Spacer(Modifier.height(6.dp))

            if (state.tab == PluginSourceTab.FEATURED) {
                if (featured.error != null && featured.entries.isEmpty()) {
                    ErrorCard(
                        message = featured.error ?: "索引不可用",
                        onRetry = { viewModel.loadFeatured(force = true) }
                    )
                } else {
                    FeaturedList(
                        state = state,
                        featured = featured,
                        onInstall = viewModel::openFeatured,
                        onOpenPage = viewModel::openPagePlugin,
                        onRequestUninstall = { pendingUninstall = it },
                        onOpenAppDetails = viewModel::openAppDetails
                    )
                }
            } else if (state.error != null && state.repos.isEmpty()) {
                ErrorCard(
                    message = state.error ?: "未知错误",
                    onRetry = viewModel::refresh,
                    onInstallByName = { showRepoDialog = true }
                )
            } else {
                PluginList(
                    state = state,
                    onRepoClick = viewModel::openRepo,
                    onOpenDetails = viewModel::openAppDetails,
                    onOpenPage = viewModel::openPagePlugin,
                    onRequestUninstall = { pendingUninstall = it },
                    onLoadMore = viewModel::loadMore
                )
            }
        }
    }

    if (install.visible) {
        PluginInstallDialog(
            state = install,
            onDismiss = viewModel::closeDetail,
            onSelect = viewModel::selectAsset,
            onDownload = viewModel::downloadSelected,
            onInstall = viewModel::installReady,
            onOpenBrowser = { viewModel.openRepoInBrowser(install.repo) },
            onClearError = viewModel::clearInstallError
        )
    }

    if (featuredInstall.visible) {
        FeaturedInstallDialog(
            state = featuredInstall,
            installed = state.pagePlugins.firstOrNull { it.id == featuredInstall.installedPluginId },
            onDismiss = viewModel::dismissFeaturedInstall,
            onInstall = viewModel::installFeatured,
            onConfirmPermissions = viewModel::confirmFeaturedPermissions,
            onOpen = viewModel::openPagePlugin
        )
    }

    pendingUninstall?.let { plugin ->
        ConfirmUninstallDialog(
            plugin = plugin,
            onDismiss = { pendingUninstall = null },
            onConfirm = {
                viewModel.uninstallPagePlugin(plugin)
                pendingUninstall = null
            }
        )
    }

    if (state.needDisclosure) {
        PluginDisclosureDialog(
            onAccept = viewModel::acceptDisclosure,
            onDismiss = { viewModel.acceptDisclosure() }
        )
    }

    if (showRepoDialog) {
        AddRepoDialog(
            onDismiss = { showRepoDialog = false },
            onConfirm = { value ->
                showRepoDialog = false
                viewModel.openRepoByName(value)
            },
            onPickFile = {
                showRepoDialog = false
                // 不同 ROM 对 zip 的 mime 识别不一致，直接放开 */* 让用户自己选
                runCatching { zipPicker.launch(arrayOf("*/*")) }
            }
        )
    }

    if (localInstall.visible) {
        LocalInstallDialog(
            state = localInstall,
            onDismiss = viewModel::dismissLocalInstall,
            onConfirm = viewModel::confirmLocalPermissions,
            onOpen = {
                viewModel.dismissLocalInstall()
                viewModel.refreshPagePlugins()
            }
        )
    }

    if (showTokenDialog) {
        GitHubTokenDialog(
            initial = PluginStore.token(context).orEmpty(),
            currentMasked = PluginStore.maskedToken(context),
            onDismiss = { showTokenDialog = false },
            onSave = { value ->
                PluginStore.setToken(context, value)
                showTokenDialog = false
                viewModel.refresh()
            }
        )
    }

    if (diag.visible) {
        NetworkDiagnosticsDialog(
            state = diag,
            onRetry = viewModel::runDiagnostics,
            onDismiss = viewModel::closeDiagnostics
        )
    }
}

// ------------------------------------------------------------------ 列表

@Composable
private fun ColumnScope.PluginList(
    state: PluginCenterUiState,
    onRepoClick: (PluginRepo) -> Unit,
    onOpenDetails: (String) -> Unit,
    onOpenPage: (InstalledPagePlugin, String?) -> Unit,
    onRequestUninstall: (InstalledPagePlugin) -> Unit,
    onLoadMore: () -> Unit
) {
    val listState = rememberLazyListState()

    val reachedBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 2
        }
    }
    LaunchedEffect(reachedBottom, state.hasMore, state.loading) {
        if (reachedBottom && state.hasMore && !state.loading) onLoadMore()
    }

    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(bottom = 8.dp)
    ) {
        installedSection(
            state = state,
            onOpenAppDetails = onOpenDetails,
            onOpenPage = { plugin -> onOpenPage(plugin, null) },
            onRequestUninstall = onRequestUninstall
        )

        item(key = "online_header") {
            // 不能一律写「GitHub 暂不可达」——大多数时候是「GitHub 上没人打这个标签」，
            // 跟网络无关，写错了会把用户引去查网络
            SectionHeader(title = "可安装")
        }

        itemsIndexed(state.repos, key = { _, it -> it.id.ifBlank { it.hashCode().toString() } }) { index, repo ->
            val installedVersions = remember(repo.id, state.installed) {
                state.installed.filter { it.source?.repoFullName.equals(repo.id, ignoreCase = true) }
            }
            Box(Modifier.verseItemAppear(index)) {
                PluginRepoRow(
                    repo = repo,
                    installedLabel = installedVersions.firstOrNull()?.let { "已装 ${it.versionText}" },
                    onClick = { onRepoClick(repo) }
                )
            }
        }

        if (state.loading && state.repos.isNotEmpty()) {
            item(key = "loading_more") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    RoseLoader(modifier = Modifier.size(22.dp), size = 22.dp, color = VerseColors.PcAccent)
                }
            }
        }

        if (state.repos.isEmpty() && !state.loading) {
            item(key = "empty") {
                EmptyHint(
                    text = "没有找到插件。搜索的是 GitHub 仓库，收录规则是作者给仓库打上 verse-plugin 标签；" +
                        "也可以直接搜作者名或插件名试试。"
                )
            }
        }

        if (state.hasMore && !state.loading) {
            item(key = "load_more") {
                TextButton(
                    onClick = onLoadMore,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("加载更多", fontSize = 12.sp, color = VerseColors.PcAccent)
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = VerseColors.PcTextMuted,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp)
    )
}

@Composable
private fun PluginRepoRow(
    repo: PluginRepo,
    installedLabel: String?,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = VerseColors.PcBgCard,
        border = BorderStroke(1.dp, VerseColors.PcBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = repo.repoName,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = VerseColors.PcTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (installedLabel != null) {
                        Spacer(Modifier.width(6.dp))
                        RowBadge(installedLabel, VerseColors.PcGreen)
                    }
                    if (repo.isArchived) {
                        Spacer(Modifier.width(6.dp))
                        RowBadge("已归档", VerseColors.PcOrange)
                    }
                }
                if (repo.descText.isNotBlank()) {
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = repo.descText,
                        fontSize = 11.sp,
                        color = VerseColors.PcTextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 15.sp
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = buildString {
                        append("★ ")
                        append(repo.starCount)
                        append(" · ")
                        append(repo.ownerLogin)
                        if (repo.activityText.isNotEmpty()) {
                            append(" · ")
                            append(repo.activityText)
                        }
                    },
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = VerseColors.PcTextMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/**
 * 行内小徽标：9sp 底色块，用于「已装」「已归档」这类状态，不额外占一行。
 *
 * 一律走灰阶：彩色徽标（绿=已装、橙=已归档）会和这一版的纯黑白列表打架，
 * 状态本身已经有文字说明，不需要再靠颜色区分。
 */
@Composable
private fun RowBadge(text: String, color: Color = VerseColors.PcTextSecondary) {
    Text(
        text = text,
        fontSize = 9.sp,
        color = color,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(VerseColors.PcBgTertiary)
            .padding(horizontal = 5.dp, vertical = 1.dp)
    )
}

@Composable
private fun InstalledPluginRow(item: InstalledPluginInfo, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = VerseColors.PcBgCard,
        border = BorderStroke(1.dp, VerseColors.PcBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp, horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Outlined.CheckCircle,
                contentDescription = null,
                tint = VerseColors.PcGreen,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.label,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = VerseColors.PcTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(item.versionText)
                        append(" · ")
                        append(item.kindText)
                        if (item.rendererName.isNotBlank()) {
                            append(" · ")
                            append(item.rendererName)
                        }
                    },
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.source?.let { "来自 ${it.repoFullName} ${it.releaseTag}" }
                        ?: "侧载安装（非插件中心）",
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                Icons.Outlined.Settings,
                contentDescription = "应用详情",
                tint = VerseColors.PcTextMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun NoticeBar(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(VerseColors.PcBgActive)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Outlined.Info,
            contentDescription = null,
            tint = VerseColors.PcTextMuted,
            modifier = Modifier.size(13.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            fontSize = 11.sp,
            color = VerseColors.PcTextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ErrorCard(
    message: String,
    onRetry: () -> Unit,
    onInstallByName: (() -> Unit)? = null
) {
    // 「连不上」这三个字对用户没有信息量，不同成因的处置方式完全不同：
    // 断网要换网络、配额要填 Token、被掐断要重试或绕开搜索。这里按成因给下一步。
    val hint = remember(message) { errorHint(message) }
    GlassCard(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = VerseColors.PcRed,
                modifier = Modifier.size(34.dp)
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = message,
                fontSize = 12.sp,
                color = VerseColors.PcTextSecondary,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis
            )
            if (hint != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = hint,
                    fontSize = 11.sp,
                    color = VerseColors.PcTextMuted,
                    lineHeight = 17.sp,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PcButton(
                    text = "重试",
                    onClick = onRetry,
                    variant = PcButtonVariant.SECONDARY,
                    icon = Icons.Outlined.Refresh
                )
                if (onInstallByName != null) {
                    // 搜索是唯一会经过 /search 端点的请求，按名安装走的是 /repos 与 ungh，
                    // 两条链路完全独立 —— 搜索被拦的时候这条路仍然通
                    PcButton(
                        text = "按名安装",
                        onClick = onInstallByName,
                        variant = PcButtonVariant.PRIMARY,
                        icon = Icons.Outlined.Add
                    )
                }
            }
        }
    }
}

/** 按报错文本给一条可执行的下一步，认不出来就不给（别编） */
private fun errorHint(message: String): String? = when {
    message.contains("配额") || message.contains("Token 无效") ->
        "配额按出口 IP 算，公共网络里很容易被同网段的人用完。填一个自己的 GitHub Token 可得每分钟 30 次。"
    message.contains("连接被中断") ->
        "域名是通的（网络自检能过），但搜索结果传到一半被掐断了。重试有机会成功；也可以走「按名安装」，那条路不经过搜索接口。"
    message.contains("超时") ->
        "这次连连接都没建起来。切一下网络（Wi-Fi ↔ 蜂窝）通常立刻就好。"
    message.contains("证书") || message.contains("TLS") ->
        "TLS 握手失败，多半是公共 Wi-Fi 的登录页拦截。换网络或用移动数据再试。"
    else -> null
}

@Composable
private fun EmptyHint(text: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            Icons.Outlined.Extension,
            contentDescription = null,
            tint = VerseColors.PcTextMuted,
            modifier = Modifier.size(30.dp)
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = text,
            fontSize = 11.sp,
            color = VerseColors.PcTextMuted,
            lineHeight = 17.sp
        )
    }
}

@Composable
private fun IconActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val tint = if (enabled) VerseColors.PcTextSecondary else VerseColors.PcTextMuted
    GlassCard(
        modifier = Modifier
            .size(40.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick
            ),
        shape = RoundedCornerShape(8.dp)
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(18.dp))
        }
    }
}

// ------------------------------------------------------------- 安装弹窗

/**
 * 详情 / 安装弹窗。
 *
 * 状态是单向流转的：选版本 → 下载 → 校验结果 → 确认安装。
 * 每一步都把「马上要装的是什么」摊开，用户不必靠信任来点按钮。
 */
@Composable
private fun PluginInstallDialog(
    state: PluginInstallUiState,
    onDismiss: () -> Unit,
    onSelect: (PluginRelease, PluginAsset) -> Unit,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onOpenBrowser: () -> Unit,
    onClearError: () -> Unit
) {
    PluginDialogFrame(onDismiss = onDismiss) {
        // 标题区（固定，不随内容滚动）
        Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.repo?.repoName ?: "插件",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VerseColors.PcTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = state.repo?.id.orEmpty(),
                        fontSize = 10.sp,
                        color = VerseColors.PcTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TextButton(onClick = onOpenBrowser) {
                    Icon(
                        Icons.Outlined.OpenInNew,
                        contentDescription = null,
                        tint = VerseColors.PcTextSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("仓库", fontSize = 11.sp, color = VerseColors.PcTextSecondary)
                }
            }

            if (state.repo != null) {
                Text(
                    text = state.repo.descText,
                    fontSize = 11.sp,
                    color = VerseColors.PcTextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 16.sp
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        // 主体（可滚动）：版本列表 / 进度 / 校验明细 / 错误，全部在这里滚，
        // 不再把底部按钮挤出可视区
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 10.dp)
        ) {
            when {
                state.loadingReleases -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 26.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            RoseLoader(
                                modifier = Modifier.size(26.dp),
                                size = 26.dp,
                                color = VerseColors.PcAccent
                            )
                            Spacer(Modifier.height(8.dp))
                            Text("正在读取版本列表…", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                        }
                    }
                }

                state.releases.isEmpty() -> {
                    Text(
                        text = state.error ?: "该仓库没有可用的 APK 版本",
                        fontSize = 11.sp,
                        color = VerseColors.PcTextMuted,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 18.dp)
                    )
                }

                else -> {
                    // 版本最多 10 个、每个几个资产，直接铺进外层滚动容器，不再嵌 LazyColumn
                    // （嵌套滚动容器在 Compose 里会因为「无限高度约束」直接崩）
                    state.releases.forEach { release ->
                        Text(
                            text = "${release.tag}　${release.dateText}" +
                                if (release.isPrerelease) "　预发布" else "",
                            fontSize = 10.sp,
                            color = if (release.isPrerelease) VerseColors.PcOrange else VerseColors.PcTextMuted,
                            modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp)
                        )
                        release.installableAssets.forEach { asset ->
                            AssetRow(
                                asset = asset,
                                selected = state.selectedAsset?.url == asset.url,
                                onClick = { onSelect(release, asset) }
                            )
                            Spacer(Modifier.height(3.dp))
                        }
                    }
                }
            }

            if (state.downloading) {
                Spacer(Modifier.height(6.dp))
                if (state.progress >= 0f) {
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = VerseColors.PcAccent,
                        trackColor = VerseColors.PcBgActive
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = VerseColors.PcAccent,
                        trackColor = VerseColors.PcBgActive
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = state.progressText,
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
            }

            val inspection = state.inspection
            if (inspection != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "校验通过 · 即将安装",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = VerseColors.PcGreen,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
                Spacer(Modifier.height(4.dp))
                Column(modifier = Modifier.padding(horizontal = 6.dp)) {
                    InfoLine("包名", inspection.packageName)
                    InfoLine("版本", "${inspection.versionText} (${inspection.versionCode})")
                    InfoLine("类型", "${inspection.kindText} · targetSdk ${inspection.targetSdk}")
                    InfoLine("大小", inspection.sizeText)
                    InfoLine("签名", inspection.signerShort)
                    if (state.sha256.isNotBlank()) {
                        InfoLine("SHA-256", state.sha256.take(32) + "…")
                    }
                }
                inspection.abiWarning?.let { warning ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = warning,
                        fontSize = 10.sp,
                        color = VerseColors.PcOrange,
                        lineHeight = 14.sp,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    )
                }
            }

            state.error?.let { error ->
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp)
                        .clickable(onClick = onClearError),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = VerseColors.PcRed,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = error,
                        fontSize = 10.sp,
                        color = VerseColors.PcRed,
                        lineHeight = 14.sp
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        DialogFooter {
            TextButton(onClick = onDismiss) {
                Text("关闭", fontSize = 12.sp, color = VerseColors.PcTextSecondary)
            }
            Spacer(Modifier.width(6.dp))
            when {
                state.downloading -> {
                    PcButton(
                        text = "下载中…",
                        onClick = {},
                        enabled = false,
                        variant = PcButtonVariant.PRIMARY,
                        icon = Icons.Outlined.CloudDownload
                    )
                }
                state.readyFile != null -> {
                    PcButton(
                        text = "确认安装",
                        onClick = onInstall,
                        variant = PcButtonVariant.PRIMARY,
                        icon = Icons.Outlined.CloudDownload
                    )
                }
                else -> {
                    PcButton(
                        text = "下载并校验",
                        onClick = onDownload,
                        enabled = state.selectedAsset != null,
                        variant = PcButtonVariant.PRIMARY,
                        icon = Icons.Outlined.CloudDownload
                    )
                }
            }
        }
    }
}

@Composable
private fun AssetRow(asset: PluginAsset, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(7.dp),
        color = if (selected) VerseColors.PcBgActive else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, VerseColors.PcAccent) else null
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Outlined.Extension,
                contentDescription = null,
                tint = if (selected) VerseColors.PcAccent else VerseColors.PcTextMuted,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = asset.fileName,
                fontSize = 11.sp,
                color = if (selected) VerseColors.PcTextPrimary else VerseColors.PcTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = asset.sizeText,
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted
            )
        }
    }
}

@Composable
private fun PluginDialogFrame(
    onDismiss: () -> Unit,
    contentWidth: Dp = 520.dp,
    widthFraction: Float = 0.92f,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        // 关掉平台默认宽度：默认宽度会随内容一起被压扁，横屏下正文挤成一条
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            // 高度按「可用高度」算，不写死 560dp。横屏手机可用高度只有 360dp 左右，
            // 写死会让内容撑出屏幕 —— 底部按钮被顶到屏幕外，看起来就是「内容被挤下去」。
            Surface(
                modifier = Modifier
                    .width(minOf(contentWidth, this.maxWidth * widthFraction))
                    .heightIn(max = this.maxHeight * 0.9f),
                shape = RoundedCornerShape(14.dp),
                color = VerseColors.PcBgSecondary,
                border = BorderStroke(1.dp, VerseColors.PcBorder)
            ) {
                Column(modifier = Modifier.fillMaxWidth(), content = content)
            }
        }
    }
}

/** 弹窗底部动作区：固定在弹窗底边，不参与滚动 */
@Composable
private fun DialogFooter(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 10.dp, top = 6.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
        content = content
    )
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(
            text = label,
            fontSize = 10.sp,
            color = VerseColors.PcTextMuted,
            modifier = Modifier.width(52.dp)
        )
        Text(
            text = value,
            fontSize = 10.sp,
            color = VerseColors.PcTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

// ------------------------------------------------------------- 风险说明

@Composable
private fun PluginDisclosureDialog(onAccept: () -> Unit, onDismiss: () -> Unit) {
    PluginDialogFrame(onDismiss = onDismiss, contentWidth = 560.dp) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 18.dp)
        ) {
            Text(
                text = "插件来自第三方",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = VerseColors.PcTextPrimary
            )
            Spacer(Modifier.height(10.dp))
            DisclosureItem("这个列表不是商店", "内容来自官方索引（托管在国内可访问的地址）和 GitHub 公开仓库。收录不等于审核，我们不为插件质量背书。")
            DisclosureItem("两种插件，风险不一样", "页面插件是 zip 包里的 html，跑在隔离的容器里，只用得到主题、本地存储、提示这些接口，不需要安装权限；APK 插件是完整应用，权限等同于它自己申请的那些。")
            DisclosureItem("安装包不走我们的服务器", "包直接从作者给的地址下载（GitHub 走加速镜像），我们不转存、也不记录你装了什么。")
            DisclosureItem("装之前会验三件事", "是不是插件包、包名/签名是否冲突、文件 SHA-256 是否与索引给的一致。这能挡住文件被替换，挡不住插件本身有坏心思。")
            DisclosureItem("只装你信得过的人", "页面插件随时可以在本页卸载；APK 插件要去系统设置卸载。第三方代码跑起来之后，我们管不到它内部做了什么。")
            Spacer(Modifier.height(8.dp))
        }
        DialogFooter {
            TextButton(onClick = onDismiss) {
                Text("关闭", fontSize = 12.sp, color = VerseColors.PcTextSecondary)
            }
            Spacer(Modifier.width(8.dp))
            PcButton(
                text = "我已知晓",
                onClick = onAccept,
                variant = PcButtonVariant.PRIMARY
            )
        }
    }
}

@Composable
private fun DisclosureItem(title: String, body: String) {
    Column(modifier = Modifier.padding(bottom = 9.dp)) {
        Text(
            text = title,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = VerseColors.PcTextPrimary
        )
        Text(
            text = body,
            fontSize = 11.sp,
            color = VerseColors.PcTextSecondary,
            lineHeight = 16.sp
        )
    }
}

// ------------------------------------------------------------- Token 设置

/**
 * 可选的自带 GitHub Token。
 *
 * 不填也能用，只是匿名配额低（Search 10 次/分钟、其余 60 次/小时，且按出口 IP 计，
 * 运营商 NAT 下很多设备共享一个 IP）。填了之后是 30 次/分钟 + 5000 次/小时。
 * Token 只写在本机 SharedPreferences，只发给 api.github.com，不进日志、不上传。
 */
@Composable
private fun GitHubTokenDialog(
    initial: String,
    currentMasked: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var value by remember { mutableStateOf(initial) }
    PluginDialogFrame(onDismiss = onDismiss) {
        // 键盘弹出后可用高度会变小，正文放在滚动区里才不会被压出可视范围
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 18.dp)
        ) {
            Text(
                text = "GitHub Token（可选）",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = VerseColors.PcTextPrimary
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "不填也能用，但匿名配额很低：搜索 10 次/分钟、读取版本 60 次/小时，" +
                    "而且按出口 IP 计算 —— 手机网络下很多设备共用同一个 IP，很容易撞上限。" +
                    "填入自己的 Token 后是搜索 30 次/分钟、5000 次/小时。",
                fontSize = 11.sp,
                color = VerseColors.PcTextSecondary,
                lineHeight = 16.sp
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Token 只保存在本机，只发给 api.github.com（不走镜像），不进日志、不上传任何服务器。",
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted,
                lineHeight = 15.sp
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.trim() },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("ghp_… / github_pat_…", fontSize = 11.sp) },
                visualTransformation = PasswordVisualTransformation()
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "当前：$currentMasked",
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted
            )
            Spacer(Modifier.height(6.dp))
        }
        DialogFooter {
            if (initial.isNotEmpty()) {
                TextButton(onClick = { onSave("") }) {
                    Text("清除", fontSize = 12.sp, color = VerseColors.PcRed)
                }
            }
            TextButton(onClick = onDismiss) {
                Text("取消", fontSize = 12.sp, color = VerseColors.PcTextSecondary)
            }
            Spacer(Modifier.width(6.dp))
            PcButton(
                text = "保存",
                onClick = { onSave(value) },
                variant = PcButtonVariant.PRIMARY
            )
        }
    }
}

// --------------------------------------------------------- 数据源切换

/**
 * 两个数据源要说清区别，否则用户会以为「GitHub 搜不到 = 没有插件」：
 *  - 精选：官方索引（托管在 Gitee，手机能打开），有人维护、带 sha256；
 *  - GitHub：社区搜索，靠 topic 收录，镜像加速后也能用，但内容未经整理。
 */
// ------------------------------------------------------------ 已安装区

private fun LazyListScope.installedSection(
    state: PluginCenterUiState,
    onOpenAppDetails: (String) -> Unit,
    onOpenPage: (InstalledPagePlugin) -> Unit,
    onRequestUninstall: (InstalledPagePlugin) -> Unit
) {
    val scanning = state.installedScanning || state.pageScanning
    if (state.installed.isEmpty() && state.pagePlugins.isEmpty() && !scanning) return

    item(key = "installed_header") {
        SectionHeader(
            title = if (scanning) {
                "已安装（扫描中）"
            } else {
                "已安装 ${state.installed.size + state.pagePlugins.size}"
            }
        )
    }
    itemsIndexed(state.pagePlugins, key = { _, it -> "page_${it.id}" }) { index, plugin ->
        Box(Modifier.verseItemAppear(index)) {
            InstalledPageRow(
                plugin = plugin,
                onOpen = { onOpenPage(plugin) },
                onUninstall = { onRequestUninstall(plugin) }
            )
        }
    }
    itemsIndexed(state.installed, key = { _, it -> "inst_${it.packageName}" }) { index, item ->
        Box(Modifier.verseItemAppear(index)) {
            InstalledPluginRow(item, onClick = { onOpenAppDetails(item.packageName) })
        }
    }
    item(key = "installed_gap") { Spacer(Modifier.height(6.dp)) }
}

@Composable
private fun InstalledPageRow(
    plugin: InstalledPagePlugin,
    onOpen: () -> Unit,
    onUninstall: () -> Unit
) {
    val context = LocalContext.current
    // 纯脚本包没有页面，「打开」对它没有意义 —— 改成「运行」手动触发一次
    val scriptOnly = plugin.pages.isEmpty() && plugin.hasScript
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = VerseColors.PcBgCard,
        border = BorderStroke(1.dp, VerseColors.PcBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp, horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Outlined.Extension,
                contentDescription = null,
                tint = VerseColors.PcAccent,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = plugin.name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = VerseColors.PcTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = plugin.summary,
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(onClick = onUninstall) {
                Text("卸载", fontSize = 11.sp, color = VerseColors.PcTextMuted)
            }
            PcButton(
                text = if (scriptOnly) "运行" else "打开",
                onClick = {
                    if (scriptOnly) {
                        com.verse.explorer.app.plugin.PluginScriptRunner.runManual(context, plugin.id)
                        android.widget.Toast.makeText(
                            context,
                            "已触发「${plugin.name}」，结果看插件自己写的日志",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        onOpen()
                    }
                },
                variant = PcButtonVariant.SECONDARY
            )
        }
    }
}

// ------------------------------------------------------------ 精选列表

@Composable
private fun ColumnScope.FeaturedList(
    state: PluginCenterUiState,
    featured: FeaturedUiState,
    onInstall: (PluginIndexEntry) -> Unit,
    onOpenPage: (InstalledPagePlugin, String?) -> Unit,
    onRequestUninstall: (InstalledPagePlugin) -> Unit,
    onOpenAppDetails: (String) -> Unit
) {
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(bottom = 8.dp)
    ) {
        installedSection(
            state = state,
            onOpenAppDetails = onOpenAppDetails,
            onOpenPage = { plugin -> onOpenPage(plugin, null) },
            onRequestUninstall = onRequestUninstall
        )

        item(key = "featured_header") { SectionHeader("精选插件") }

        itemsIndexed(featured.entries, key = { _, it -> "feat_${it.pluginId}" }) { index, entry ->
            val installedLabel = remember(entry.pluginId, state.pagePlugins, state.installed) {
                state.pagePlugins.firstOrNull { it.id == entry.pluginId }?.let { "已装 ${it.versionText}" }
                    ?: state.installed.firstOrNull {
                        it.source?.repoFullName.equals("index:${entry.pluginId}", ignoreCase = true)
                    }?.let { "已装" }
            }
            Box(Modifier.verseItemAppear(index)) {
                FeaturedRow(
                    entry = entry,
                    installedLabel = installedLabel,
                    onClick = { onInstall(entry) }
                )
            }
        }

        if (featured.entries.isEmpty() && !featured.loading) {
            item(key = "featured_empty") {
                EmptyHint(
                    text = "索引里还没有安卓插件。作者把 zip 包和条目提交到索引仓库就会被收录；" +
                        "你也可以切到 GitHub 社区看看。"
                )
            }
        }

        item(key = "featured_foot") {
            Text(
                text = "插件由作者自行分发，我们只维护目录与 sha256 校验值，不转存安装包。",
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted,
                lineHeight = 15.sp,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun FeaturedRow(
    entry: PluginIndexEntry,
    installedLabel: String?,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = VerseColors.PcBgCard,
        border = BorderStroke(1.dp, VerseColors.PcBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = entry.title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = VerseColors.PcTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(6.dp))
                    KindBadge(entry.kind.label)
                    if (installedLabel != null) {
                        Spacer(Modifier.width(6.dp))
                        RowBadge(installedLabel, VerseColors.PcGreen)
                    }
                    if (entry.isBuiltinSample) {
                        Spacer(Modifier.width(6.dp))
                        RowBadge("内置", VerseColors.PcTextSecondary)
                    }
                }
                if (entry.descText.isNotEmpty()) {
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = entry.descText,
                        fontSize = 11.sp,
                        color = VerseColors.PcTextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 15.sp
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${entry.ver} · ${entry.authorText} · ${entry.sizeText}" +
                        if (entry.platforms == null) " · 平台未标注" else "",
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = VerseColors.PcTextMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun KindBadge(text: String) {
    Text(
        text = text,
        fontSize = 9.sp,
        color = VerseColors.PcTextSecondary,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(VerseColors.PcBgActive)
            .padding(horizontal = 5.dp, vertical = 1.dp)
    )
}

// -------------------------------------------------------- 精选安装弹窗

@Composable
private fun FeaturedInstallDialog(
    state: FeaturedInstallUiState,
    installed: InstalledPagePlugin?,
    onDismiss: () -> Unit,
    onInstall: () -> Unit,
    onConfirmPermissions: () -> Unit,
    onOpen: (InstalledPagePlugin) -> Unit
) {
    val entry = state.entry ?: return
    PluginDialogFrame(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = VerseColors.PcTextPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                KindBadge(entry.kind.label)
            }
            Text(
                text = "${entry.pluginId} · ${entry.ver}",
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted
            )
            if (entry.descText.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = entry.descText,
                    fontSize = 11.sp,
                    color = VerseColors.PcTextSecondary,
                    lineHeight = 16.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.height(10.dp))
            InfoLine("类型", if (entry.kind == PluginKind.PAGE) "页面插件（zip，不申请系统权限）" else entry.kind.label)
            InfoLine("大小", entry.sizeText)
            InfoLine("作者", entry.authorText)
            if (entry.sha.isNotEmpty()) InfoLine("SHA-256", entry.sha.take(24) + "…")
            InfoLine("来源", if (entry.isBuiltinSample) "随启动器内置" else entry.download.substringAfter("//").take(46))

            if (state.busy || state.progressText.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                if (state.progress >= 0f && !state.done) {
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = VerseColors.PcAccent,
                        trackColor = VerseColors.PcBgActive
                    )
                } else if (!state.done) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = VerseColors.PcAccent,
                        trackColor = VerseColors.PcBgActive
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(state.progressText, fontSize = 10.sp, color = VerseColors.PcTextMuted)
            }

            state.error?.let { error ->
                Spacer(Modifier.height(8.dp))
                Text(error, fontSize = 10.sp, color = VerseColors.PcRed, lineHeight = 14.sp)
            }

            // 权限确认：包已经下载好、也解析过了，但插件申请了额外能力，
            // 必须由用户点头才写进授权表（运行期只认授权表）
            if (state.awaitingPermission) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "这个插件申请了额外能力",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = VerseColors.PcOrange
                )
                Spacer(Modifier.height(4.dp))
                state.permissions.forEach { perm ->
                    Text(
                        text = "· ${PluginPackageManager.permissionLabel(perm)}",
                        fontSize = 11.sp,
                        color = VerseColors.PcTextSecondary,
                        lineHeight = 16.sp
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "能力由启动器裁决：插件改自己清单也提不了权，随时可以卸载。",
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    lineHeight = 14.sp
                )
            }

            if (state.done && entry.kind == PluginKind.PAGE) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "装好了，点「打开」就能用；不需要「安装未知应用」权限，随时可以在这里卸载。",
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    lineHeight = 14.sp
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        DialogFooter {
            TextButton(onClick = onDismiss) {
                Text("关闭", fontSize = 12.sp, color = VerseColors.PcTextSecondary)
            }
            Spacer(Modifier.width(6.dp))
            when {
                state.done && installed != null -> {
                    PcButton(
                        text = "打开",
                        onClick = {
                            onOpen(installed)
                            onDismiss()
                        },
                        variant = PcButtonVariant.PRIMARY
                    )
                }
                state.awaitingPermission -> {
                    PcButton(
                        text = "同意并安装",
                        onClick = onConfirmPermissions,
                        variant = PcButtonVariant.PRIMARY
                    )
                }
                state.busy -> {
                    PcButton(
                        text = "处理中…",
                        onClick = {},
                        enabled = false,
                        variant = PcButtonVariant.PRIMARY
                    )
                }
                !state.done -> {
                    PcButton(
                        text = "安装",
                        onClick = onInstall,
                        variant = PcButtonVariant.PRIMARY,
                        icon = Icons.Outlined.CloudDownload
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmUninstallDialog(
    plugin: InstalledPagePlugin,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    PluginDialogFrame(onDismiss = onDismiss, contentWidth = 440.dp) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 18.dp)
        ) {
            Text(
                text = "卸载 ${plugin.name}？",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = VerseColors.PcTextPrimary
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "只删除插件自己的文件和它保存的本地数据，不影响游戏和其他插件。",
                fontSize = 11.sp,
                color = VerseColors.PcTextSecondary,
                lineHeight = 16.sp
            )
            Spacer(Modifier.height(8.dp))
        }
        DialogFooter {
            TextButton(onClick = onDismiss) {
                Text("取消", fontSize = 12.sp, color = VerseColors.PcTextSecondary)
            }
            Spacer(Modifier.width(6.dp))
            PcButton(
                text = "卸载",
                onClick = onConfirm,
                variant = PcButtonVariant.PRIMARY
            )
        }
    }
}

// ------------------------------------------------------- 直接按仓库安装

/**
 * 开放安装入口：不经过索引、也不要求作者打过 topic。
 *
 * 和 DeepSeek Harness 的 `dsh plugin add github:owner/repo` 是同一件事 ——
 * 谁把仓库地址发给你，你粘进来就能看它的 Releases 并安装。
 * 安全边界不变：包仍然要过本地的解析与校验，页面插件仍然要过权限确认。
 */
/**
 * 网络自检面板。
 *
 * 存在的理由只有一个：把「连不上」这句无能的话拆成四条可验证的结论。
 * 用户拿着这张表就能判断是自己网络、镜像挂了，还是配额被打光 —— 不用再猜。
 */
@Composable
private fun NetworkDiagnosticsDialog(
    state: NetworkDiagnosticsState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    PluginDialogFrame(onDismiss = onDismiss, contentWidth = 480.dp) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 18.dp)
        ) {
            Text(
                text = "网络自检",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = VerseColors.PcTextPrimary
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "逐条直测每个通道，只发很小的请求，不消耗搜索配额。" +
                    "哪条写着「不通」，就是那条路在你当前网络下过不去。",
                fontSize = 11.sp,
                color = VerseColors.PcTextSecondary,
                lineHeight = 16.sp
            )
            Spacer(Modifier.height(12.dp))

            if (state.running) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RoseLoader(
                        modifier = Modifier.size(13.dp),
                        size = 13.dp,
                        color = VerseColors.PcAccent
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "正在测四条通道…",
                        fontSize = 11.sp,
                        color = VerseColors.PcTextSecondary
                    )
                }
            } else {
                state.rows.forEach { row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = row.label,
                                fontSize = 12.sp,
                                fontWeight = if (row.ok) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (row.ok) VerseColors.PcTextPrimary else VerseColors.PcTextMuted,
                                maxLines = 1
                            )
                            Text(
                                text = row.detail,
                                fontSize = 10.sp,
                                color = VerseColors.PcTextMuted,
                                lineHeight = 14.sp
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (row.ok) "通" else "不通",
                            fontSize = 11.sp,
                            color = if (row.ok) VerseColors.PcTextPrimary else VerseColors.PcTextMuted
                        )
                    }
                }
                if (state.summary.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = state.summary,
                        fontSize = 11.sp,
                        color = VerseColors.PcTextSecondary,
                        lineHeight = 16.sp
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        DialogFooter {
            TextButton(onClick = onDismiss) {
                Text("关闭", fontSize = 12.sp, color = VerseColors.PcTextSecondary)
            }
            Spacer(Modifier.width(6.dp))
            PcButton(
                text = if (state.running) "检测中" else "重新检测",
                onClick = onRetry,
                enabled = !state.running,
                variant = PcButtonVariant.PRIMARY
            )
        }
    }
}

@Composable
private fun LocalInstallDialog(
    state: LocalInstallUiState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onOpen: () -> Unit
) {
    PluginDialogFrame(onDismiss = onDismiss, contentWidth = 460.dp) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 18.dp)
        ) {
            Text(
                text = when {
                    state.done -> "已安装"
                    state.awaitingPermission -> "确认权限"
                    else -> "本地插件包"
                },
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = VerseColors.PcTextPrimary
            )
            Spacer(Modifier.height(6.dp))

            if (state.name.isNotBlank()) {
                Text(state.name, fontSize = 13.sp, color = VerseColors.PcTextPrimary)
                Text(
                    text = buildString {
                        append("v").append(state.version.ifBlank { "-" })
                        if (state.author.isNotBlank()) append(" · ").append(state.author)
                        append(" · ")
                        if (state.pageCount == 0 && state.hooks.isNotEmpty()) {
                            append("脚本插件（${state.hooks.size} 个钩子）")
                        } else {
                            append(state.pageCount).append(" 个页面")
                            if (state.hooks.isNotEmpty()) append(" + ${state.hooks.size} 个钩子")
                        }
                    },
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted
                )
                // 钩子必须单独告知：它意味着「你没打开插件，它也会自己跑」
                if (state.hooks.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "会自动运行：" + state.hooks.joinToString(" / "),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = VerseColors.PcOrange,
                        lineHeight = 16.sp
                    )
                    Text(
                        text = "这些时点即使你没打开它，它也会跑一遍。脚本没有界面，" +
                            "只能读写它自己目录下的记录；出错只写日志，不会影响启动。",
                        fontSize = 10.sp,
                        color = VerseColors.PcTextMuted,
                        lineHeight = 14.sp
                    )
                }
            } else if (!state.done) {
                Text(
                    text = state.progressText.ifBlank { "正在校验插件包…" },
                    fontSize = 11.sp,
                    color = VerseColors.PcTextSecondary
                )
            }

            state.error?.let { error ->
                Spacer(Modifier.height(8.dp))
                Text(error, fontSize = 11.sp, color = VerseColors.PcRed, lineHeight = 16.sp)
            }

            if (state.awaitingPermission) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "这个插件申请了额外能力",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = VerseColors.PcOrange
                )
                Spacer(Modifier.height(4.dp))
                state.permissions.forEach { perm ->
                    val sensitive = PluginPackageManager.isSensitive(perm)
                    Text(
                        text = "· " + PluginPackageManager.permissionLabel(perm) +
                            if (sensitive) "（会改变界面或读取数据）" else "",
                        fontSize = 11.sp,
                        color = if (sensitive) VerseColors.PcTextPrimary else VerseColors.PcTextSecondary,
                        lineHeight = 16.sp
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "能力由启动器裁决：插件改自己清单也提不了权，随时可以卸载。",
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    lineHeight = 14.sp
                )
            }

            if (state.done) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "装好了。页面插件可在「已安装」里打开；声明了扩展点的插件，" +
                        "入口会出现在顶栏、资源中心或设置页。",
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    lineHeight = 14.sp
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        DialogFooter {
            TextButton(onClick = if (state.done) onOpen else onDismiss) {
                Text(
                    text = if (state.done) "看看已安装" else "取消",
                    fontSize = 12.sp,
                    color = VerseColors.PcTextSecondary
                )
            }
            Spacer(Modifier.width(6.dp))
            when {
                state.done -> PcButton(
                    text = "好",
                    onClick = onDismiss,
                    variant = PcButtonVariant.PRIMARY
                )
                state.awaitingPermission -> PcButton(
                    text = "同意并安装",
                    onClick = onConfirm,
                    variant = PcButtonVariant.PRIMARY
                )
                state.busy -> PcButton(
                    text = "处理中…",
                    onClick = {},
                    enabled = false,
                    variant = PcButtonVariant.PRIMARY
                )
                else -> PcButton(
                    text = "关闭",
                    onClick = onDismiss,
                    variant = PcButtonVariant.OUTLINE
                )
            }
        }
    }
}

@Composable
private fun AddRepoDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    onPickFile: () -> Unit = {}
) {
    var value by remember { mutableStateOf("") }
    PluginDialogFrame(onDismiss = onDismiss, contentWidth = 480.dp) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 18.dp)
        ) {
            Text(
                text = "从仓库安装",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = VerseColors.PcTextPrimary
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "输入 owner/repo 或仓库地址，直接读它的 Releases。" +
                    "不需要作者打 topic，也不需要经过索引。",
                fontSize = 11.sp,
                color = VerseColors.PcTextSecondary,
                lineHeight = 16.sp
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.trim() },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("owner/repo", fontSize = 11.sp) },
                placeholder = { Text("MobileGL-Dev/MobileGlues-plugin", fontSize = 11.sp) }
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "或者，安装一个已经在本机上的插件包（.zip）。" +
                    "这条路不经过网络，也不经过索引 —— 自己写的插件可以先这样跑起来。",
                fontSize = 11.sp,
                color = VerseColors.PcTextMuted,
                lineHeight = 16.sp
            )
            Spacer(Modifier.height(6.dp))
            PcButton(
                text = "选择本地 zip 安装",
                onClick = onPickFile,
                variant = PcButtonVariant.OUTLINE,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
        }
        DialogFooter {
            TextButton(onClick = onDismiss) {
                Text("取消", fontSize = 12.sp, color = VerseColors.PcTextSecondary)
            }
            Spacer(Modifier.width(6.dp))
            PcButton(
                text = "查看",
                onClick = { onConfirm(value) },
                enabled = value.isNotBlank(),
                variant = PcButtonVariant.PRIMARY
            )
        }
    }
}
