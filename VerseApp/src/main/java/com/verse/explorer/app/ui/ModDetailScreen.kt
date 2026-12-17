package com.verse.explorer.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.widget.TextView
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.navigation.NavHostController
import com.verse.explorer.app.horizon.HorizonInstall
import com.verse.explorer.app.horizon.HorizonLauncher
import coil.compose.AsyncImage
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.app.VerseApplication
import com.verse.explorer.core.data.FavoritesRepository
import com.verse.explorer.core.data.SettingsRepository
import com.verse.explorer.app.download.DownloadCenter
import com.verse.explorer.app.download.DownloadCenterState
import com.verse.explorer.app.download.ModpackInstallSession
import com.verse.explorer.app.ui.components.GlassCard
import com.verse.explorer.app.ui.components.ModpackCompatWarningDialog
import com.verse.explorer.app.ui.components.ModpackInstallDialog
import com.verse.explorer.app.ui.components.ModpackInstallPhase
import com.verse.explorer.app.ui.components.ModpackInstallUiState
import com.verse.explorer.app.ui.components.NoInstalledVersionsDialog
import com.verse.explorer.app.ui.components.applyTaskEvent
import com.verse.explorer.app.ui.components.withFixedStageRows
import com.verse.explorer.app.ui.components.PcButton
import com.verse.explorer.app.ui.components.PcButtonVariant
import com.verse.explorer.app.ui.components.VerseAlertDialog
import com.verse.explorer.app.ui.components.VerseVersionItem
import com.verse.explorer.app.ui.components.InstallDependencyItem
import com.verse.explorer.app.ui.components.ResourceInstallDialog
import com.verse.explorer.app.ui.components.VersionNamingDialog
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.install.modpack.ModpackInstallCancelledException
import com.verse.explorer.core.install.modpack.ModpackInstaller
import com.verse.explorer.core.install.modpack.ModpackTaskEvent
import com.verse.explorer.core.resource.DependencyEdge
import com.verse.explorer.core.resource.DependencyGraph
import com.verse.explorer.core.resource.ModJarInspector
import com.verse.explorer.core.resource.ResourceDetail
import com.verse.explorer.core.resource.ResourceRepository
import com.verse.explorer.core.resource.McVersionGroups
import com.verse.explorer.core.resource.ResourceCompatibility
import com.verse.explorer.core.resource.ResourceTarget
import com.verse.explorer.core.resource.ResourceVersion
import com.verse.explorer.core.resource.VersionRecommender
import com.verse.explorer.core.util.FileUtils
import com.verse.explorer.core.version.MinecraftVersion
import com.verse.explorer.core.version.VersionManager
import com.verse.explorer.core.version.VersionType
import com.tungsten.fclcore.game.DefaultGameRepository
import com.tungsten.fclcore.task.Schedulers
import io.noties.markwon.Markwon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** 前置下载计划项（弹窗卡片与提交下载共用，避免名字/图标再查一遍） */
private data class DepPlanItem(
    val key: String,
    val version: ResourceVersion,
    val title: String,
    val iconUrl: String?,
    val filename: String,
    /** 要安装到的目标版本 id（按 MC 版本 + 加载器分组解析，对齐 ZL2 按目标版本挑选依赖） */
    val targetIds: List<String>
)

/** 下载完成卡片条目：本次装进去的资源（图标 + 名称 + 说明） */
private data class InstallCard(
    val title: String,
    val subtitle: String,
    val iconUrl: String?,
    val failed: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModDetailScreen(
    navController: NavHostController,
    projectId: String,
    projectType: String = "mod",
    source: String = "modrinth"
) {
    val context = LocalContext.current
    val repository = remember {
        ResourceRepository(context.applicationContext as Application)
    }
    // 详情标题汉化依赖翻译表（可能未经资源列表页直接进入详情）
    LaunchedEffect(Unit) {
        com.verse.explorer.app.data.ModTranslationMapper.init(context.applicationContext)
    }
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    var project by remember { mutableStateOf<ResourceDetail?>(null) }
    var versions by remember { mutableStateOf<List<ResourceVersion>>(emptyList()) }
    var versionsError by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var selectedVersion by remember { mutableStateOf<ResourceVersion?>(null) }
    // 用户是否亲手点过某个版本；点过之后就不再让自动预选覆盖他的选择
    var versionPickedByUser by remember(projectId, source) { mutableStateOf(false) }
    var retryCount by remember { mutableStateOf(0) }

    // 前置依赖：只取「当前选中的那个版本文件」自己声明的依赖。
    // 旧实现把整页所有版本的依赖摊平再按项目去重，
    // 结果把老版本/其他加载器版本才需要的前置也列了出来（用户反馈「推荐了并不需要的前置」）。
    val deps = remember(versions, selectedVersion) {
        val ver = selectedVersion
        if (ver != null) {
            ver.dependencies.filter { it.projectId.isNotBlank() }.distinctBy { it.projectId }
        } else {
            // 还没选版本（版本列表未到）时先空着，避免闪现别的版本的依赖
            emptyList()
        }
    }
    var depDetails by remember { mutableStateOf<Map<String, ResourceDetail>>(emptyMap()) }
    LaunchedEffect(deps) {
        val map = mutableMapOf<String, ResourceDetail>()
        deps.forEach { d ->
            if (d.projectId !in map) {
                runCatching { repository.getDetail(d.projectId, d.source) }
                    .onSuccess { map[d.projectId] = it }
            }
        }
        depDetails = map
    }

    var detailTab by remember { mutableStateOf("description") }
    var versionFilter by remember { mutableStateOf("") }
    // 版本栏顶部筛选
    var onlyRelease by remember { mutableStateOf(false) }
    var mcSearch by remember { mutableStateOf("") }
    // 版本标签分组方式：按大版本聚合、老版本折叠（渐进退化，见 computeVersionTabs）
    var versionGroupByDrop by remember { mutableStateOf(false) }
    var versionGroupFoldOld by remember { mutableStateOf(false) }
    var versionTabKeys by remember { mutableStateOf<List<String>>(emptyList()) }

    // 下载状态：下载任务全部提交到下载中心（应用级协程，退出页面不中断），
    // 本页只订阅队列展示进度
    val centerItems by DownloadCenter.items.collectAsState()
    var downloadText by remember { mutableStateOf("") }
    var downloadDone by remember { mutableStateOf(false) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    // 下载/安装结束后的结果弹窗：success + 提示文案（失败时带具体错误）
    var downloadResult by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    // 本页提交的下载 key 前缀（整合包 zip / 单资源 / 前置模组）
    val modpackKeyPrefix = "modpack:$projectId:"
    val resourceKeyPrefix = "resource:$projectType:"
    val depKeyPrefix = "dep:$projectId:"
    val hasRunningDownload = centerItems.any { item ->
        (item.key.startsWith(modpackKeyPrefix) || item.key.startsWith(resourceKeyPrefix) || item.key.startsWith(depKeyPrefix)) &&
            item.state == DownloadCenterState.RUNNING
    }
    // 安装阶段通过 ModpackInstallSession 承载（应用级会话，页面退出不丢）
    val modpackInstalling by ModpackInstallSession.installing.collectAsState()
    val downloading = hasRunningDownload || modpackInstalling

    // 安装对话框：左侧依赖清单 + 右侧游戏版本，确认后一起安装
    var showInstallDialog by remember { mutableStateOf(false) }
    var showNoVersionsWarning by remember { mutableStateOf(false) }
    var installDependencyItems by remember { mutableStateOf<List<InstallDependencyItem>>(emptyList()) }
    // 下载完成卡片：列出本次装进去的模组（图标 + 名称 + 文件名），替代原来的 Toast
    var resultCards by remember { mutableStateOf<List<InstallCard>>(emptyList()) }
    var installedVersions by remember { mutableStateOf<List<MinecraftVersion>>(emptyList()) }
    // 每个本地实例的「真实 MC 版本 + 加载器」（ModFilterResolver 读版本 json 解析），
    // 用于版本推荐、安装目标过滤与依赖挑选——对齐 ZL2 的 isVersionAdapt / isCompatibleWith
    var targetProfiles by remember { mutableStateOf<Map<String, ResourceTarget>>(emptyMap()) }
    // 选中的版本与任何已装实例都不兼容时的提示（不进入安装对话框）
    var blockedInstallMessage by remember { mutableStateOf<String?>(null) }

    fun profileOf(versionId: String): ResourceTarget {
        targetProfiles[versionId]?.let { return it }
        val filter = com.verse.explorer.app.game.ModFilterResolver.forVersion(context, versionId)
        return ResourceTarget(versionId, filter.mcVersion, filter.loaders.toSet())
    }

    // 版本推荐要用本地版本判断「适配当前版本」，进页面就加载，不等用户点安装
    LaunchedEffect(Unit) {
        if (installedVersions.isEmpty()) {
            val loaded = withContext(Dispatchers.IO) {
                VersionManager(GameConfig.getGameDir(context)).getLocalVersions()
            }
            installedVersions = loaded
            targetProfiles = withContext(Dispatchers.IO) {
                loaded.associate { v ->
                    val f = com.verse.explorer.app.game.ModFilterResolver.forVersion(context, v.id)
                    v.id to ResourceTarget(v.id, f.mcVersion, f.loaders.toSet())
                }
            }
        }
    }


    // ===== 整合包下载/安装弹窗状态（已提升为 ModpackInstallSession，可最小化后从小窗恢复） =====
    val modpackState by ModpackInstallSession.state.collectAsState()
    val minimizedKeys by DownloadCenter.minimizedKeys.collectAsState()
    /** 本页整合包详情的导航路由（小窗点击任务跳回） */
    val modpackRoute = "modpack_detail/$projectId?source=$source"

    /** 移动网络确认（开始下载前确认，避免无意消耗流量） */
    var showMobileDataConfirm by remember { mutableStateOf(false) }
    var pendingModpackInstall by remember { mutableStateOf<Pair<ResourceVersion, String?>?>(null) }

    var showModpackNamingDialog by remember { mutableStateOf(false) }
    /** 命名确认后待「兼容性提示」放行才真正开始下载安装（整合包为电脑制作） */
    var pendingCompatInstall by remember { mutableStateOf<Pair<ResourceVersion, String>?>(null) }
    var modpackConfirmName by remember { mutableStateOf<String?>(null) }

    // 从小窗「展开」跳回本页时恢复弹窗：最小化记录已被清除、安装链路仍在跑
    LaunchedEffect(minimizedKeys, modpackState.phase, modpackState.visible) {
        if (ModpackInstallSession.belongsTo(projectId) &&
            !modpackState.visible &&
            ModpackInstallSession.dialogKey?.let { it !in minimizedKeys } == true &&
            (modpackState.phase == ModpackInstallPhase.DOWNLOAD_FILE ||
                modpackState.phase == ModpackInstallPhase.INSTALLING)
        ) {
            ModpackInstallSession.showDialog()
        }
    }

    // 整合包文件下载进度（订阅下载中心条目，任务在应用级协程中执行）
    LaunchedEffect(centerItems, selectedVersion) {
        val item = centerItems.firstOrNull { it.key.startsWith(modpackKeyPrefix) } ?: return@LaunchedEffect
        if (modpackState.visible && modpackState.phase == ModpackInstallPhase.DOWNLOAD_FILE) {
            val percent = if (item.progress >= 0) "${(item.progress * 100).toInt()}%" else ""
            // 下载阶段同时展示已下载/总大小
            val sizeText = if (item.total > 0) {
                "${FileUtils.formatFileSize(item.downloaded)} / ${FileUtils.formatFileSize(item.total)}"
            } else ""
            val speedText = if (item.speed > 0) formatSpeed(item.speed) else ""
            ModpackInstallSession.syncDownloadProgress(
                progress = item.progress.coerceAtLeast(0f),
                speed = item.speed,
                text = listOf(percent, sizeText, speedText)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
            )
        }
    }

    // "待安装"整合包自动续接安装（沿用下载完成即安装的交互；页面重新进入也续接）
    LaunchedEffect(centerItems) {
        val ready = centerItems.firstOrNull {
            it.key.startsWith(modpackKeyPrefix) && it.state == DownloadCenterState.WAIT_INSTALL
        }
        if (ready != null) DownloadCenter.install(ready)
    }

    // 画廊大图
    var galleryView by remember { mutableStateOf<String?>(null) }

    /**
     * 构建「适用版本」标签：
     * 先用精确小版本分组，标签数仍 >= 9 时依次退化为
     * 「按 Drop 桶」→「精确 + 折叠远古版」→「Drop + 折叠远古版」，
     * 第一次得到少于 9 个标签就停下。
     *
     * 旧实现是「精确 > 9 就整体切到 major」，而 major 的 `versionToMajor()` 对 1.14 以前的版本
     * 直接返回 null —— 这些版本既没有标签、过滤时也永远匹配不上，表现为「有些版本被漏掉」。
     */
    fun computeVersionTabs(vers: List<ResourceVersion>) {
        val candidates = listOf(
            false to false, // 精确小版本（1.20.1 / 1.20.4 各自一项）
            true to false,  // 按 Drop 桶（1.20 / 26.2）
            false to true,  // 精确 + 远古版折叠
            true to true    // Drop + 远古版折叠
        )
        var groupedByDrop = false
        var foldOld = false
        var keys: List<String> = emptyList()
        for ((byDrop, fold) in candidates) {
            keys = vers.asSequence()
                .flatMap { it.gameVersions.asSequence() }
                .map { McVersionGroups.groupedName(it, byDrop, fold) }
                .distinct()
                .sortedWith(versionTabComparator())
                .toList()
            groupedByDrop = byDrop
            foldOld = fold
            if (keys.size < 9) break
        }
        versionGroupByDrop = groupedByDrop
        versionGroupFoldOld = foldOld
        versionTabKeys = keys
        VerseLogger.info(
            "版本标签: groupedByDrop=$groupedByDrop, foldOld=$foldOld, tabs=${keys.size} -> ${keys.take(12)}",
            "ModDetail"
        )
    }

    val fetchData = suspend {
        try {
            val proj = repository.getDetail(projectId, source)
            project = proj
            VerseLogger.info("Project loaded: ${proj.title} (id=$projectId, type=$projectType, source=$source)", "ModDetail")
            try {
                val vers = repository.getVersions(projectId, source)
                versions = vers
                versionsError = null
                selectedVersion = vers.firstOrNull()
                computeVersionTabs(vers)
                VerseLogger.info("Versions loaded: ${vers.size}, tabs: ${versionTabKeys.size}, depsTotal: ${vers.sumOf { it.dependencies.size }}, requiredDeps: ${vers.flatMap { it.dependencies }.count { it.type == "required" && it.projectId.isNotBlank() }}", "ModDetail")
            } catch (e: Exception) {
                // 版本列表失败要给用户可见反馈，不能静默显示"该筛选下暂无版本"
                versionsError = "版本列表加载失败: ${e.message}"
                VerseLogger.warn("Failed to load versions: ${e.message}\n${e.stackTraceToString()}", "ModDetail")
            }
            isLoading = false
        } catch (e: Exception) {
            val msg = e.message ?: "未知错误"
            VerseLogger.error("Detail load failed: $msg (projectId=$projectId, type=$projectType, source=$source, retry=$retryCount)", "ModDetail")
            error = "加载失败: $msg"
            isLoading = false
        }
    }

    LaunchedEffect(projectId, source, retryCount) {
        if (projectId.isBlank()) {
            error = "项目ID为空"
            isLoading = false
            return@LaunchedEffect
        }
        project = null
        versions = emptyList()
        versionsError = null
        selectedVersion = null
        versionPickedByUser = false
        downloadDone = false
        downloadError = null
        versionFilter = ""
        detailTab = "description"
        isLoading = true
        error = null
        scope.launch { fetchData() }
    }

    fun runModpackInstall(
        appContext: android.content.Context,
        file: File?,
        name: String?,
        ver: ResourceVersion?,
        iconFile: File?
    ) {
        if (file == null || !file.exists()) return
        // 安装链路整体迁入 ModpackInstallSession（页面退出后弹窗状态仍存活，
        // 并向下载中心提交独占镜像条目驱动小窗的总安装百分比）
        ModpackInstallSession.onFinished = { success, error ->
            Schedulers.androidUIThread().execute {
                if (success) {
                    downloadDone = true
                    downloadText = "整合包安装完成"
                } else {
                    downloadError = error ?: "整合包安装失败"
                    downloadText = downloadError ?: "整合包安装失败"
                }
            }
        }
        ModpackInstallSession.beginInstall(
            appContext = appContext,
            file = file,
            name = name,
            iconUrl = project?.iconUrl?.takeIf { it.isNotBlank() },
            zipCache = file,
            iconCache = iconFile
        )
    }

    /**
     * 整合包下载 + 安装（像下载版本一样弹出下载弹窗）：
     * 1. 整合包 .mrpack 文件提交到下载中心下载（应用级协程，退出页面不中断），
     *    弹窗第一阶段"下载整合包文件"订阅队列条目进度；
     *    下载完成后同步取整合包项目图标，供安装后作为版本图标；
     * 2. 下载完成后走安装链路（见 runModpackInstall），每个阶段以任务事件形式
     *    逐阶段展示在弹窗中；下载源由引擎（BMCLAPI）负责，不自研。
     *
     * @param name 版本名（命名弹窗确认值；为 null 时默认取整合包标题）
     */
    fun startModpackDownload(ver: ResourceVersion, name: String?, skipMobileCheck: Boolean = false) {
        if (downloading) return
        // 整合包下载是独占任务：任何下载进行中都不允许再开
        if (!DownloadCenter.canStart(exclusive = true)) {
            Toast.makeText(context, "有下载任务正在进行，完成后再下载整合包", Toast.LENGTH_SHORT).show()
            return
        }
        val itemKey = "$modpackKeyPrefix${ver.id}"
        // 同一整合包已在队列中：待安装则续接安装，下载中则恢复弹窗进度
        when (DownloadCenter.findByKey(itemKey)?.state) {
            DownloadCenterState.WAIT_INSTALL -> {
                DownloadCenter.findByKey(itemKey)?.let { DownloadCenter.install(it) }
                return
            }
            DownloadCenterState.RUNNING -> {
                ModpackInstallSession.beginDownloadPhase(
                    projectId = projectId,
                    route = modpackRoute,
                    title = project?.title ?: ver.versionNumber,
                    iconUrl = project?.iconUrl?.takeIf { it.isNotBlank() }
                )
                return
            }
            else -> {}
        }
        // 真正下发下载任务前确认移动网络，用户取消则不下发任何任务
        if (!skipMobileCheck && com.verse.explorer.core.util.NetworkUtils.isMobileDataConnected(context)) {
            pendingModpackInstall = ver to name
            showMobileDataConfirm = true
            return
        }
        downloadDone = false
        downloadError = null
        downloadText = "准备下载整合包..."
        ModpackInstallSession.beginDownloadPhase(
            projectId = projectId,
            route = modpackRoute,
            title = project?.title ?: ver.versionNumber,
            iconUrl = project?.iconUrl?.takeIf { it.isNotBlank() }
        )
        val appContext = context.applicationContext
        val runName = name ?: project?.title?.trim()?.takeIf { it.isNotBlank() }
        val zipRef = java.util.concurrent.atomic.AtomicReference<File?>(null)
        val iconRef = java.util.concurrent.atomic.AtomicReference<File?>(null)
        DownloadCenter.submit(
            key = itemKey,
            title = project?.title ?: ver.versionNumber,
            // 待安装动作：下载完成后（本页自动续接或重新进入本页时）执行安装
            installAction = Runnable { runModpackInstall(appContext, zipRef.get(), runName, ver, iconRef.get()) },
            cleanupAction = Runnable {
                runCatching { zipRef.get()?.delete() }
                runCatching { iconRef.get()?.delete() }
            },
            // 版本/整合包下载为独占任务：运行期间下载中心拒绝其他下载
            exclusive = true,
            route = modpackRoute,
            onComplete = { success, error ->
                Schedulers.androidUIThread().execute {
                    if (success) {
                        downloadText = "整合包下载完成"
                    } else {
                        downloadError = error ?: "整合包下载失败"
                        downloadText = downloadError ?: "整合包下载失败"
                        ModpackInstallSession.markDownloadFinished(
                            cancelled = error == "已取消",
                            error = error ?: "整合包下载失败"
                        )
                    }
                }
            },
            task = { onProgress, isCancelled ->
                val result = repository.downloadVersion("modpack", ver, isCancelled, onProgress)
                result.getOrNull()?.let { zipRef.set(it) }
                if (result.isSuccess) {
                    // 整合包项目图标：下载阶段取得，安装后作为版本图标（失败不影响安装）
                    val iconUrl = project?.iconUrl?.takeIf { it.isNotBlank() }
                    if (iconUrl != null) {
                        iconRef.set(
                            repository.downloadIcon(
                                url = iconUrl,
                                destFile = File(appContext.cacheDir, "modpack_icon_${ver.id}.png"),
                                isCancelled = isCancelled
                            )
                        )
                    }
                }
                result.isSuccess
            }
        )
    }

    /**
     * 开始整合包下载：移动网络确认在下发下载任务前完成（见 startModpackDownload）。
     */
    fun startModpackInstall(ver: ResourceVersion, name: String?) {
        startModpackDownload(ver, name)
    }

    /** 取消整合包下载/安装：下载中取消队列任务；安装中经会话取消安装器 */
    fun cancelModpackInstall() {
        val item = centerItems.firstOrNull { it.key.startsWith(modpackKeyPrefix) }
        if (item != null && item.state == DownloadCenterState.RUNNING) {
            DownloadCenter.cancel(item)
        } else {
            ModpackInstallSession.cancelInstall()
        }
    }

    /** 重试整合包下载/安装：先清理上次中断的半成品版本目录，真已装版本则重新命名 */
    fun retryModpackInstall() {
        val ver = selectedVersion ?: return
        val name = modpackConfirmName ?: project?.title?.trim()?.takeIf { it.isNotBlank() } ?: ver.versionNumber
        val gameDir = GameConfig.getGameDir(context.applicationContext)
        if (VersionManager(gameDir).versionIdConflicts(name)) {
            val repo = DefaultGameRepository(gameDir)
            runCatching { repo.refreshVersions() }
            if (repo.isModpack(name)) {
                // 真已装（安装完整落盘）：换名重装，重新走命名弹窗
                modpackConfirmName = null
                showModpackNamingDialog = true
                return
            }
            // 半成品版本目录（modpack.json 缺失）：清理后用旧名重试
            runCatching { repo.removeVersionFromDisk(name) }
        }
        startModpackInstall(ver, name)
    }

    /**
     * 版本对应的资源目录，与启动时的 runDir 语义一致（LaunchDirectoryPolicy）：
     * 版本隔离 → versions/&lt;id&gt;/&lt;folder&gt;；共享目录 → gameDir/&lt;folder&gt;。
     * 旧实现只看 versions/&lt;id&gt;，关闭隔离的实例会把「已安装」判成没装。
     */
    fun resourceDirOf(versionsDir: File, versionId: String, folder: String): File {
        val gameDir = GameConfig.getGameDir(context)
        val isolated = runCatching {
            val s = com.verse.explorer.core.data.VersionSettingsRepository(context)
                .getVersionSettings(versionId)
            s.usesGlobal || s.isolateGameDir
        }.getOrDefault(true)
        return if (isolated) File(File(versionsDir, versionId), folder) else File(gameDir, folder)
    }

    /** 判断目标版本的 folder 目录下是否已有同名（且同 SHA1，若已知）文件 */
    fun isFileInstalledInTargets(
        versionsDir: File,
        targetVersions: List<MinecraftVersion>,
        folder: String,
        fileName: String,
        sha1: String
    ): Boolean = targetVersions.any { tv ->
        val f = File(resourceDirOf(versionsDir, tv.id, folder), fileName)
        if (!f.isFile || f.length() == 0L) false
        else if (sha1.isBlank()) true
        else runCatching { FileUtils.calculateSha1(f).equals(sha1, ignoreCase = true) }.getOrDefault(false)
    }

    /**
     * 目标版本 mods 目录里已有的 ModID（归一化）。
     * 判定「前置是否已装」用 ModID 而不是文件名：同一模组换版本后文件名完全不同，
     * 按文件名判会把已装的判成没装，于是又装一份（用户反馈的重复安装）。
     */
    fun installedModIdsOf(targetVersions: List<MinecraftVersion>): Set<String> {
        val versionsDir = GameConfig.getVersionsDir(GameConfig.getGameDir(context))
        val out = HashSet<String>()
        targetVersions.forEach { tv ->
            out.addAll(
                com.verse.explorer.core.resource.ModJarInspector.installedModIds(
                    resourceDirOf(versionsDir, tv.id, "mods")
                )
            )
        }
        return out
    }

    /**
     * 依赖版本挑选：按目标实例的 MC 版本 + 加载器筛选最新版本（对齐 ZL2 `resolve` 的 `isCompatibleWith`）。
     * 没有适配版本返回 null（由 DependencyGraph 记解析失败），不再回退到任意版本——
     * 旧实现 `intersected.isEmpty() → list.firstOrNull()` 会把 1.16.5 / 1.12.2 的老版本前置装进 1.20.1。
     */
    fun pickCompatibleFor(
        list: List<ResourceVersion>,
        target: ResourceTarget,
        modOnly: Boolean = true
    ): ResourceVersion? = ResourceCompatibility.pickLatestCompatible(list, target, modOnly)

    /** 资源版本自身声明的适用环境，用于不兼容提示 */
    fun resourceEnvLabel(ver: ResourceVersion): String {
        val gv = ver.gameVersions.filter { it.isNotBlank() && it != McVersionGroups.UNKNOWN }
        val ld = ver.loaders.filter { it.isNotBlank() }
        return listOf(gv.joinToString("/").ifBlank { "未标注游戏版本" }, ld.joinToString("/"))
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }

    fun targetEnvLabel(t: ResourceTarget): String = listOf(
        t.mcVersion?.takeIf { it.isNotBlank() } ?: "未知 MC 版本",
        t.loaders.joinToString("/").ifBlank { "无加载器" }
    ).joinToString(" · ")

    /**
     * 解析安装对话框里的依赖清单。
     *
     * 依赖来源**只取当前选中的那个版本**自己的 dependencies。
     * 旧实现在该版本没有标注时回退到「整页聚合清单」，于是把别的版本才需要的前置也拉进来，
     * 用户看到的就是「所有版本的前置都被推荐了」——这里不再回退。
     *
     * 「已安装」判定：先用 SHA1→Modrinth project_id 精确匹配（slug 与 jar 内 ModID 常常不同名），
     * 再用 ModID 兜底（离线/查不到时仍能挡住大部分重复安装）。已装的项目默认不勾选。
     */
    suspend fun loadInstallDependencies(targetVersions: List<MinecraftVersion> = emptyList()): List<InstallDependencyItem> {
        if (projectType != "mod") return emptyList()
        val ver = selectedVersion ?: return emptyList()
        val edges = ver.dependencies
            .filter { it.projectId.isNotBlank() }
            .map { DependencyEdge(it.projectId, it.versionId, it.source.ifBlank { source }, it.type) }
        val groups = DependencyGraph.group(edges)
        val roots = groups.required + groups.optional
        if (roots.isEmpty()) return emptyList()

        // 目标版本：对话框里勾选的实例；未指定时用最近使用的那个（与默认勾选一致）
        val targets = targetVersions.ifEmpty {
            listOfNotNull(
                installedVersions.firstOrNull {
                    it.id == SettingsRepository.getCustomSetting("last_version")
                } ?: installedVersions.firstOrNull()
            )
        }
        val versionsDir = GameConfig.getVersionsDir(GameConfig.getGameDir(context))
        val installedProjectIds = HashSet<String>()
        val installedIds = HashSet<String>()
        targets.forEach { tv ->
            val modsDir = resourceDirOf(versionsDir, tv.id, "mods")
            runCatching {
                installedProjectIds.addAll(
                    com.verse.explorer.core.resource.InstalledModIndex.projectIds(modsDir)
                )
            }
            installedIds.addAll(
                com.verse.explorer.core.resource.ModJarInspector.installedModIds(modsDir)
            )
        }

        return roots.map { edge ->
            val info = depDetails[edge.projectId]
                ?: runCatching { repository.getDetail(edge.projectId, edge.source) }.getOrNull()
            val slugId = ModJarInspector.normalize(info?.slug.orEmpty())
            val titleId = ModJarInspector.normalize(info?.title.orEmpty())
            InstallDependencyItem(
                projectId = edge.projectId,
                source = edge.source,
                versionId = edge.versionId,
                type = edge.type,
                title = info?.title?.takeIf { it.isNotBlank() } ?: edge.projectId,
                summary = info?.description.orEmpty(),
                iconUrl = info?.iconUrl,
                downloads = info?.downloads ?: 0L,
                loaders = info?.loaders.orEmpty(),
                installed = edge.projectId in installedProjectIds ||
                    (slugId.isNotEmpty() && slugId in installedIds) ||
                    (titleId.isNotEmpty() && titleId in installedIds),
                available = info != null
            )
        }
    }

    /**
     * 把默认选中的文件版本对齐到目标实例的加载器。
     *
     * 原先 `selectedVersion = versions.firstOrNull()`：Modrinth 的版本列表按发布时间倒序，
     * 同一模组常有 Fabric / NeoForge 两套文件，第一条经常是 Fabric 的。装进 NeoForge 实例时
     * 就会按这个 Fabric 版本的依赖去下一个 `fabric-api`（1.6.6 反馈「下载 neo 模组，一键下载
     * 下了个 fabric api」）。这里按实例加载器挑第一个匹配的文件版本，没有匹配时保持原选择。
     *
     * 先按游戏版本 + 加载器过滤可下载版本，再让用户选。
     */
    fun alignSelectedVersionToLoader(versionId: String) {
        val filterLoaders = com.verse.explorer.app.game.ModFilterResolver
            .forVersion(context, versionId).loaders
        if (filterLoaders.isEmpty()) return
        val all = versions
        if (all.isEmpty()) return
        val current = selectedVersion
        val currentOk = current != null && current.loaders.any { it.lowercase() in filterLoaders }
        if (currentOk) return
        val matched = all.firstOrNull { v -> v.loaders.any { it.lowercase() in filterLoaders } }
        if (matched != null) {
            selectedVersion = matched
            VerseLogger.info(
                "版本自动切到加载器匹配项：${matched.versionNumber} " +
                    "loaders=${matched.loaders} (目标 $filterLoaders)",
                "ModDetail"
            )
        }
    }

    /**
     * 打开安装对话框：
     * 先把依赖项目信息解析好，再一次性展示「依赖清单 + 游戏版本选择」，
     * 确认后才开始下载，避免了「先下载本体、再事后问前置」的两段式交互。
     */
    fun beginInstall() {
        if (downloading) return
        // 版本/整合包下载期间禁止其他下载（独占规则）
        if (!DownloadCenter.canStart(exclusive = false)) {
            Toast.makeText(context, "版本/整合包下载中，暂时无法进行其他下载", Toast.LENGTH_SHORT).show()
            return
        }
        if (selectedVersion == null) return
        if (projectType == "modpack") {
            showModpackNamingDialog = true
            return
        }
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                VersionManager(GameConfig.getGameDir(context)).getLocalVersions()
            }
            installedVersions = loaded
            val profiles = withContext(Dispatchers.IO) {
                loaded.associate { v ->
                    val f = com.verse.explorer.app.game.ModFilterResolver.forVersion(context, v.id)
                    v.id to ResourceTarget(v.id, f.mcVersion, f.loaders.toSet())
                }
            }
            targetProfiles = profiles
            // Java 版一个都没装时，材质包/光影仍能装进 Rust 版，
            // 不该弹「先去装个游戏版本」的提示拦下来
            if (installedVersions.isEmpty() &&
                !HorizonInstall.supportsRustTarget(context, projectType)
            ) {
                showNoVersionsWarning = true
                return@launch
            }
            // 依赖清单是按 selectedVersion 算出来的，必须先把文件版本对齐到目标实例的加载器，
            // 否则 NeoForge 实例会把 Fabric 版本的前置（fabric-api）一起拉下来。
            // 对齐后再算一次依赖，避免用对齐前的版本清单（会带出上一版的前置）。
            val probeId = SettingsRepository.getCustomSetting("last_version")
                ?: installedVersions.firstOrNull()?.id
            if (probeId != null) alignSelectedVersionToLoader(probeId)

            // 目标实例必须与所选资源文件兼容（MC 版本 + 加载器），对齐 ZL2 isVersionAdapt：
            // 不兼容的实例不进入可选目标，避免 26.4 / 1.21.1 / Fabric 的模组装进 1.20.1-Forge
            val ver = selectedVersion
            val checkLoader = projectType == "mod"
            val compatibleTargets = if (ver == null) emptyList() else installedVersions.filter { tv ->
                val profile = profiles[tv.id] ?: profileOf(tv.id)
                ResourceCompatibility.isCompatible(ver, profile, checkLoader)
            }
            if (ver != null && compatibleTargets.isEmpty() &&
                !HorizonInstall.supportsRustTarget(context, projectType)
            ) {
                blockedInstallMessage =
                    "选中的版本「${ver.versionNumber.ifBlank { ver.name }}」适用环境：${resourceEnvLabel(ver)}。\n" +
                        "已安装的游戏版本里没有匹配的实例（需要相同的 MC 版本与加载器）。\n" +
                        "请先在版本列表选择适配当前实例的版本，或先安装对应的游戏版本。"
                return@launch
            }
            val targets = listOfNotNull(
                compatibleTargets.firstOrNull { it.id == probeId } ?: compatibleTargets.firstOrNull()
            )
            installDependencyItems = withContext(Dispatchers.IO) { loadInstallDependencies(targets) }
            showInstallDialog = true
        }
    }

    /** 把前置任务逐项提交到下载中心，全部结束后回调（已装成的条目 + 失败数） */
    fun submitDepDownloads(
        planned: List<DepPlanItem>,
        onAllDone: (installed: List<DepPlanItem>, failed: Int) -> Unit
    ) {
        val queued = AtomicInteger(0)
        val done = AtomicInteger(0)
        val failedKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        planned.forEach { item ->
            DownloadCenter.submit(
                key = item.key,
                title = item.filename,
                iconUrl = item.iconUrl,
                onComplete = { success, _ ->
                    Schedulers.androidUIThread().execute {
                        if (!success) failedKeys.add(item.key)
                        done.incrementAndGet()
                        if (done.get() >= queued.get()) {
                            onAllDone(
                                planned.filter { it.key !in failedKeys },
                                planned.count { it.key in failedKeys }
                            )
                        }
                    }
                },
                task = { onProgress, isCancelled ->
                    repository.downloadVersionForVersions(
                        "mod", item.version, item.targetIds, isCancelled, onProgress,
                        skipIfModIdInstalled = true
                    ).isSuccess
                }
            )
            queued.incrementAndGet()
        }
    }

    /**
     * 安装用户在对话框里勾选的依赖：
     * 递归展开前置的前置，去重后逐项提交到下载中心，各自独立进度。
     *
     * 依赖版本按「目标实例的 MC 版本 + 加载器」分组挑选，对齐 ZL2 `resolve`：
     * 对每个目标调 `isCompatibleWith` 取各自最新的适配版本；
     * 找不到适配版本记为解析失败，绝不拿不兼容的版本凑数。
     */
    fun submitSelectedDeps(
        selected: List<InstallDependencyItem>,
        targetVersions: List<MinecraftVersion>
    ) {
        if (selected.isEmpty() || targetVersions.isEmpty()) return
        val checkLoader = projectType == "mod"
        val profiles = targetVersions.associate { tv -> tv.id to profileOf(tv.id) }
        val versionsDir = GameConfig.getVersionsDir(GameConfig.getGameDir(context))
        scope.launch {
            // 解析依赖图要发网络请求，放到 IO；提交下载任务回到主线程
            val prepared = withContext(Dispatchers.IO) {
                // 同 MC 版本 + 同加载器的实例共用一个解析组，避免逐个实例重复请求版本列表
                val groups = targetVersions.groupBy { tv ->
                    profiles.getValue(tv.id).let { ResourceTarget("", it.mcVersion, ResourceCompatibility.normalizeLoaders(it.loaders)) }
                }
                val plannedByKey = LinkedHashMap<String, DepPlanItem>()
                var resolveFailed = 0
                var resolvedCount = 0

                groups.forEach { (targetKey, groupTargets) ->
                    // 整组实例都已装该项目时才跳过其依赖展开；只装了一部分时仍然展开，
                    // 下载阶段由 skipIfModIdInstalled 对已装的实例跳过复制
                    val installedSets = groupTargets.map { installedModIdsOf(listOf(it)) }
                    val allInstalledIds = installedSets.reduceOrNull { a, b -> a intersect b } ?: emptySet()
                    val plan = DependencyGraph.expand(
                        roots = selected.map {
                            DependencyEdge(it.projectId, it.versionId, it.source, it.type)
                        },
                        lookup = { pid, src -> repository.getVersions(pid, src) },
                        pick = { list ->
                            pickCompatibleFor(list, targetKey, modOnly = checkLoader)
                        },
                        // 递归出来的子依赖没有详情可查，用归一化后的项目 id 直接比对 ModID
                        isInstalled = { pid -> ModJarInspector.normalize(pid) in allInstalledIds }
                    )
                    resolveFailed += plan.failures.size
                    resolvedCount += plan.items.size

                    plan.items.forEach { pd ->
                        // 只装到还没装这个文件的实例上
                        val remainingIds = groupTargets
                            .filterNot { tv ->
                                isFileInstalledInTargets(versionsDir, listOf(tv), "mods", pd.fileName, pd.sha1)
                            }
                            .map { it.id }
                        if (remainingIds.isEmpty()) return@forEach

                        val info = depDetails[pd.projectId]
                            ?: runCatching { repository.getDetail(pd.projectId, pd.source) }.getOrNull()
                        // 同一依赖版本装到多个解析组时合并目标列表，避免重复任务
                        val key = "dep:$projectId:${pd.projectId}:${pd.version.id}"
                        val prev = plannedByKey[key]
                        plannedByKey[key] = if (prev != null) {
                            prev.copy(targetIds = (prev.targetIds + remainingIds).distinct())
                        } else {
                            DepPlanItem(
                                key = key,
                                version = pd.version,
                                title = info?.title?.takeIf { it.isNotBlank() } ?: pd.projectId,
                                iconUrl = info?.iconUrl,
                                filename = pd.fileName,
                                targetIds = remainingIds
                            )
                        }
                    }
                }
                Triple(plannedByKey.values.toList(), resolveFailed, resolvedCount)
            }
            val planned = prepared.first.filter { DownloadCenter.findByKey(it.key) == null }
            val resolveFailed = prepared.second
            val resolvedCount = prepared.third

            if (planned.isEmpty()) {
                val msg = when {
                    resolvedCount > 0 -> "前置模组均已安装，无需重复下载"
                    resolveFailed > 0 -> "前置模组解析失败：$resolveFailed 个（没有适配目标游戏版本的版本）"
                    else -> "没有需要安装的前置模组"
                }
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                return@launch
            }

            downloadText = "下载前置模组..."
            submitDepDownloads(planned) { installed, failed ->
                downloadText = ""
                val failedTotal = failed + resolveFailed
                resultCards = resultCards + installed.map {
                    InstallCard(it.title, it.filename, it.iconUrl)
                }
                downloadResult = when {
                    failedTotal > 0 -> false to "前置模组：成功 ${installed.size} 个，失败 $failedTotal 个"
                    else -> true to "已安装 ${installed.size} 个前置模组"
                }
            }
        }
    }

    /**
     * 安装到选中的多个版本：先装本体，成功后再装用户在对话框里勾选的依赖。
     * 全部提交到下载中心，页面退出不中断。
     */
    fun startDownloadForVersions(
        targetVersions: List<MinecraftVersion>,
        selectedDeps: List<InstallDependencyItem> = emptyList(),
        alsoHorizon: Boolean = false
    ) {
        val ver = selectedVersion ?: return
        if (targetVersions.isEmpty() && !alsoHorizon) return
        // 兜底校验：所选文件必须适配每个目标实例（MC 版本 + 加载器），不匹配直接拒绝，
        // 防止任何入口把 26.4 / 1.21.1 / 别的加载器的模组装进当前实例（对齐 ZL2 isVersionAdapt）
        val checkLoader = projectType == "mod"
        val badTarget = targetVersions.firstOrNull { tv ->
            !ResourceCompatibility.isCompatible(ver, profileOf(tv.id), checkLoader)
        }
        if (badTarget != null) {
            val profile = profileOf(badTarget.id)
            blockedInstallMessage =
                "「${ver.versionNumber.ifBlank { ver.name }}」适用环境：${resourceEnvLabel(ver)}，\n" +
                    "与目标版本 ${badTarget.id}（${targetEnvLabel(profile)}）不兼容，已取消安装。\n" +
                    "请在版本列表选择适配该实例的版本。"
            return
        }
        // 版本/整合包下载期间禁止其他下载（独占规则）
        if (!DownloadCenter.canStart(exclusive = false)) {
            Toast.makeText(context, "版本/整合包下载中，暂时无法进行其他下载", Toast.LENGTH_SHORT).show()
            return
        }
        val itemKey = "$resourceKeyPrefix${ver.id}"
        if (DownloadCenter.findByKey(itemKey) != null) {
            Toast.makeText(context, "该资源已在下载队列中", Toast.LENGTH_SHORT).show()
            return
        }
        downloadDone = false
        downloadError = null
        downloadText = "准备下载..."
        val appContext = context.applicationContext
        val primary = ver.primaryFile ?: ver.files.firstOrNull()
        // 「装到哪」在提交任务前算好，完成卡片与任务内部共用，避免两处文案不一致
        val destLabel = buildList {
            if (targetVersions.isNotEmpty()) add("${targetVersions.size} 个版本")
            if (alsoHorizon) add("Rust 版")
        }.joinToString("、")
        DownloadCenter.submit(
            key = itemKey,
            title = primary?.filename?.takeIf { it.isNotBlank() } ?: (project?.title ?: ver.versionNumber),
            iconUrl = project?.iconUrl,
            onComplete = { success, error ->
                Schedulers.androidUIThread().execute {
                    if (success) {
                        downloadDone = true
                        downloadText = ""
                        // 完成提示用卡片展示装了什么，不再弹 Toast
                        val primaryFile = ver.primaryFile ?: ver.files.firstOrNull()
                        resultCards = listOf(
                            InstallCard(
                                title = project?.title?.takeIf { it.isNotBlank() }
                                    ?: primaryFile?.filename ?: ver.versionNumber,
                                subtitle = buildString {
                                    append(primaryFile?.filename ?: ver.versionNumber)
                                    append(" · 已安装到 ")
                                    append(destLabel)
                                },
                                iconUrl = project?.iconUrl
                            )
                        )
                        downloadResult = true to "已安装到 $destLabel"
                        // Rust 版不会自动启用：不同资源类型的开关位置不一样，按类型给出对应提示
                        if (alsoHorizon) {
                            val horizonHint = when (projectType) {
                                "resourcepack" -> "已装到 Rust 版，进游戏后在「资源包」里启用"
                                "datapack" -> "已装到 Rust 版，进游戏后在「数据包」里启用"
                                "shader" -> "已装到 Rust 版，进游戏后在「视频设置 → 光影」里启用"
                                else -> "已装到 Rust 版"
                            }
                            Toast.makeText(context, horizonHint, Toast.LENGTH_LONG).show()
                        }
                        // 本体装完后接着装对话框里勾选的前置（含递归展开的前置的前置）
                        submitSelectedDeps(selectedDeps, targetVersions)
                    } else if (error != "已取消") {
                        downloadText = ""
                        downloadResult = false to (error ?: "下载失败")
                    }
                }
            },
            task = { onProgress, isCancelled ->
                var ok = true
                if (targetVersions.isNotEmpty()) {
                    ok = if (projectType == "world") {
                        // 地图是 zip 存档包：解压成 saves/<世界名>/level.dat，而不是原样复制 zip
                        repository.installWorldForVersions(
                            ver, targetVersions.map { it.id }, isCancelled, onProgress
                        ).isSuccess
                    } else {
                        repository.downloadVersionForVersions(
                            projectType, ver, targetVersions.map { it.id }, isCancelled, onProgress
                        ).isSuccess
                    }
                }
                // Rust 版没有 versions/<id>，落盘走家目录下的 resourcepacks/shaderpacks
                if (ok && alsoHorizon) {
                    val folder = HorizonInstall.folder(appContext, projectType)
                    ok = if (folder == null) {
                        false
                    } else {
                        repository.downloadVersionToFolders(
                            ver, listOf(folder), isCancelled, onProgress
                        ).isSuccess
                    }
                }
                ok
            }
        )
    }

    // 按当前筛选条件过滤版本：正式版勾选 + MC 版本搜索
    // 与分组同一套函数，保证「组里有的版本一定过滤得出来」
    val filteredVersions = remember(versions, versionFilter, versionGroupByDrop, versionGroupFoldOld, onlyRelease, mcSearch) {
        val q = mcSearch.trim()
        versions.filter { v ->
            val tabOk = versionFilter.isBlank() || v.gameVersions.any { gv ->
                McVersionGroups.groupedName(gv, versionGroupByDrop, versionGroupFoldOld) == versionFilter
            }
            val releaseOk = !onlyRelease || v.releaseType == "release"
            val searchOk = q.isEmpty() || v.gameVersions.any { it.contains(q, ignoreCase = true) }
            tabOk && releaseOk && searchOk
        }
    }


    // ===== 版本推荐=====
    // 当前本地版本：最近使用的那个，用于判断哪一组版本「适配当前版本」
    val currentLocalVersion = remember(installedVersions) {
        installedVersions.firstOrNull { it.id == SettingsRepository.getCustomSetting("last_version") }
            ?: installedVersions.firstOrNull()
    }
    // 适配判定用实例真实信息（ModFilterResolver：McVersionResolver + 版本 json 加载器），
    // 不用 last_version 的猜测值——旧代码的 mcVersionOf / loaderHint 在整合包实例上会判错，
    // 推荐组为空时默认停留在最新版本（26.4），一装就把别的 MC 版本的模组装进 1.20.1
    val currentProfile = currentLocalVersion?.let { targetProfiles[it.id] }
    val adaptGameVersion = remember(currentLocalVersion, currentProfile) {
        currentProfile?.mcVersion?.takeIf { it.isNotBlank() }
            ?: currentLocalVersion?.let { mcVersionOf(it) }
    }
    val adaptLoaders = remember(currentLocalVersion, currentProfile) {
        if (currentProfile != null) {
            currentProfile.loaders
        } else {
            currentLocalVersion?.loaderHint?.takeIf { it.isNotBlank() }?.let { setOf(it) } ?: emptySet()
        }
    }
    // 推荐组 = 与当前游戏版本 + 加载器完全匹配的版本
    val recommendation = remember(filteredVersions, adaptGameVersion, adaptLoaders) {
        VersionRecommender.recommend(filteredVersions, adaptGameVersion, adaptLoaders)
    }
    val versionGroups = recommendation.others
    // 默认全部折叠：进页面只看到分组头，不铺开一长串版本
    val expandedGroupKeys = remember(recommendation) {
        mutableStateMapOf<String, Boolean>().apply {
            versionGroups.forEach { group -> put(group.key, false) }
        }
    }
    // 推荐区同样默认折叠，选中版本由下面的预选逻辑负责
    var recommendedExpanded by remember(recommendation) { mutableStateOf(false) }

    // 进页面先替用户选好「推荐版本」里最新的那个，安装按钮直接可用；
    // 用户自己点过某个版本后不再跟随推荐变化
    val newestRecommendedId = recommendation.recommended?.versions?.firstOrNull()?.id
    LaunchedEffect(newestRecommendedId, versionPickedByUser) {
        if (versionPickedByUser) return@LaunchedEffect
        val newest = recommendation.recommended?.versions?.firstOrNull() ?: return@LaunchedEffect
        if (selectedVersion?.id != newest.id) selectedVersion = newest
    }

    val typeLabel = when (projectType) {
        "modpack" -> "整合包"
        "resourcepack" -> "资源包"
        "datapack" -> "数据包"
        "shader" -> "光影"
        "world" -> "地图"
        else -> "模组"
    }
    val sourceLabel = if (source == "curseforge") "CurseForge" else "Modrinth"

    /** 单个版本卡片（推荐区与分组内共用，避免两处渲染逻辑漂移） */
    @Composable
    fun VersionRow(
        version: ResourceVersion,
        modifier: Modifier = Modifier,
        dimmed: Boolean = false,
        /** 在分组容器内：不画自己的卡片底/边，由外层框统一包住 */
        flat: Boolean = false
    ) {
        val isSelected = selectedVersion?.id == version.id
        // 选中版本的下载进度来自下载中心条目（任务在应用级协程）
        val centerItem = if (isSelected) {
            centerItems.firstOrNull { it.key == "$resourceKeyPrefix${version.id}" }
        } else null
        VersionsDetailCard(
            version = version,
            isSelected = isSelected,
            onClick = {
                selectedVersion = version
                versionPickedByUser = true
                if (isSelected && !downloading) beginInstall()
            },
            selected = isSelected && !downloading && !downloadDone,
            downloading = centerItem?.state == DownloadCenterState.RUNNING,
            downloadProgress = centerItem?.progress?.coerceAtLeast(0f) ?: 0f,
            downloadText = centerItem?.let {
                buildString {
                    if (it.progress >= 0) append("${(it.progress * 100).toInt()}%")
                    if (it.speed > 0) {
                        if (isNotEmpty()) append(" · ")
                        append(formatSpeed(it.speed))
                    }
                }
            } ?: (if (isSelected) downloadText else ""),
            downloadDone = false,
            downloadError = null,
            onDownload = { beginInstall() },
            modifier = modifier,
            dimmed = dimmed,
            flat = flat
        )
    }

    /**
     * 分组容器里的版本行：少量直接顺序排；
     * 多时分组的展开高度封顶、内部自己滚，不会一个分组把整屏撑满。
     */
    @Composable
    fun GroupVersionRows(
        versions: List<ResourceVersion>,
        row: @Composable (ResourceVersion) -> Unit
    ) {
        if (versions.size <= 8) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                versions.forEach { row(it) }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(versions, key = { it.id }) { row(it) }
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            isLoading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    RoseLoader(
                        modifier = Modifier.size(32.dp),
                        size = 32.dp,
                        color = VerseColors.PcAccent
                    )
                }
            }
            error != null -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Outlined.CloudOff, null, Modifier.size(48.dp), VerseColors.PcTextMuted)
                        Text(error ?: "未知错误", color = VerseColors.PcTextSecondary, fontSize = 13.sp)
                        OutlinedButton(onClick = { retryCount++ }, shape = RoundedCornerShape(8.dp)) {
                            Text("重试", fontSize = 13.sp)
                        }
                    }
                }
            }
            project != null -> {
                val proj = project!!
                Column(modifier = Modifier.fillMaxSize()) {
                    // 顶栏只留返回与操作：图标/标题/简介已移入右栏信息卡，避免同一身份写两遍
                    var isFav by remember(proj.id) {
                        mutableStateOf(FavoritesRepository.isFavorite(context, proj.id, source))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { try { navController.popBackStack() } catch (_: Exception) {} },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                "返回",
                                tint = VerseColors.PcTextPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(typeLabel, color = VerseColors.PcTextMuted, fontSize = 11.sp)
                        Spacer(Modifier.weight(1f))
                        IconButton(
                            onClick = {
                                val url = proj.sourceUrl.ifBlank { null }
                                if (url != null) {
                                    try {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                    } catch (_: Exception) {
                                        Toast.makeText(context, "无可用浏览器", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    Toast.makeText(context, "该资源未提供源码链接", Toast.LENGTH_SHORT).show()
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Filled.OpenInNew,
                                "打开源",
                                tint = VerseColors.PcTextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(proj.title))
                                Toast.makeText(context, "已复制名称", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Filled.ContentCopy,
                                "复制名称",
                                tint = VerseColors.PcTextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    // ===== 两栏：左版本列表、右项目信息卡，都常驻 =====
                    Row(modifier = Modifier.fillMaxSize()) {
                        // —— 左栏：版本——
                        Column(modifier = Modifier.weight(6.5f).fillMaxHeight()) {
                            MdVersionFilterBar(
                                onlyRelease = onlyRelease,
                                onToggleRelease = { onlyRelease = !onlyRelease },
                                search = mcSearch,
                                onSearchChange = { mcSearch = it },
                                count = filteredVersions.size
                            )
                            HorizontalDivider(thickness = 1.dp, color = VerseColors.PcBorder)

                            if (recommendation.recommended == null && versionGroups.isEmpty()) {
                                MdVersionEmpty(
                                    text = when {
                                        versionsError != null -> versionsError ?: "版本列表加载失败"
                                        versions.isEmpty() -> "版本列表为空"
                                        else -> "该筛选下暂无版本"
                                    },
                                    isError = versionsError != null,
                                    onRetry = if (versionsError != null) {
                                        { retryCount++ }
                                    } else {
                                        null
                                    }
                                )
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    // 置顶推荐：最适合当前游戏版本 + 加载器的版本
                                    recommendation.recommended?.let { rec ->
                                        item(key = "recommended") {
                                            VersionGroupCard(
                                                accent = true,
                                                expanded = recommendedExpanded,
                                                header = {
                                                    RecommendedVersionHeader(
                                                        group = rec,
                                                        expanded = recommendedExpanded,
                                                        onToggle = { recommendedExpanded = !recommendedExpanded }
                                                    )
                                                }
                                            ) {
                                                GroupVersionRows(rec.versions) { version ->
                                                    VersionRow(version = version, flat = true)
                                                }
                                            }
                                        }
                                    }
                                    // 其余按「游戏版本 + 加载器」折叠分组：
                                    // 头 + 展开的版本装在同一个卡片里，
                                    // 展开区底色下沉一档，分组和版本才不会长得一样
                                    versionGroups.forEach { group ->
                                        item(key = "group-${group.key}") {
                                            val expanded = expandedGroupKeys[group.key] == true
                                            VersionGroupCard(
                                                accent = group.isAdapt,
                                                expanded = expanded,
                                                header = {
                                                    VersionGroupHeader(
                                                        group = group,
                                                        expanded = expanded,
                                                        onToggle = {
                                                            expandedGroupKeys[group.key] =
                                                                expandedGroupKeys[group.key] != true
                                                        }
                                                    )
                                                }
                                            ) {
                                                GroupVersionRows(group.versions) { version ->
                                                    VersionRow(version = version, flat = true)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // —— 右栏：项目信息卡——
                        MdInfoCard(
                            modifier = Modifier
                                .weight(3.5f)
                                .fillMaxHeight()
                                .padding(start = 6.dp, end = 12.dp, bottom = 10.dp),
                            project = proj,
                            title = com.verse.explorer.app.data.ModTranslationMapper.translateBySlug(proj.slug)
                                ?: proj.title.ifEmpty { projectId },
                            typeLabel = typeLabel,
                            sourceLabel = sourceLabel,
                            isFavorite = isFav,
                            onToggleFavorite = {
                                isFav = FavoritesRepository.toggle(context, proj)
                                Toast.makeText(
                                    context,
                                    if (isFav) "已收藏" else "已取消收藏",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            installLabel = if (selectedVersion == null) {
                                "安装"
                            } else {
                                "安装 ${selectedVersion?.versionNumber ?: ""}"
                            },
                            installEnabled = !downloading,
                            onInstall = { beginInstall() },
                            deps = deps,
                            depDetails = depDetails,
                            showDeps = projectType != "modpack" && projectType != "world",
                            onOpenDependency = { dep ->
                                try {
                                    navController.navigate("mod_detail/${dep.projectId}?source=${dep.source}")
                                } catch (_: Exception) {
                                }
                            },
                            onOpenGallery = { url -> galleryView = url }
                        )
                    }
                }
            }
        }

        if (showInstallDialog) {
            // 只列出与所选文件兼容的实例（MC 版本 + 加载器），对齐 ZL2 isVersionAdapt：
            // 旧实现列出所有实例，不兼容的实例也会被默认勾中，于是 26.4 的模组装进了 1.20.1
            val ver = selectedVersion
            val checkLoader = projectType == "mod"
            val compatibleVersions = installedVersions.filter { tv ->
                ver == null || ResourceCompatibility.isCompatible(ver, profileOf(tv.id), checkLoader)
            }
            // 带加载器的版本排前面（模组通常需要加载器），原版同样可选并在列表里标注；
            // 材质包/光影与加载器无关，顺序不变
            val installableVersions = if (projectType == "mod") {
                compatibleVersions.sortedByDescending { it.loaderHint != null }
            } else {
                compatibleVersions
            }
            // Rust 版在不在可选目标里：要求 Rust 版已安装，且这个资源类型引擎真能吃
            val rustTarget = HorizonInstall.supportsRustTarget(context, projectType)
            ResourceInstallDialog(
                title = buildString {
                    append("安装 ")
                    append(project?.title?.takeIf { it.isNotBlank() }
                        ?: selectedVersion?.versionNumber
                        ?: "资源")
                    selectedVersion?.versionNumber?.takeIf { it.isNotBlank() }?.let {
                        append(" · ")
                        append(it)
                    }
                },
                versions = installableVersions.map {
                    VerseVersionItem(
                        id = it.id,
                        typeLabel = if (projectType == "mod" && it.loaderHint == null) {
                            "原版（无加载器）"
                        } else when (it.type) {
                            VersionType.RELEASE -> "正式版"
                            VersionType.SNAPSHOT -> "快照版"
                            VersionType.OLD_ALPHA -> "旧版 Alpha"
                            VersionType.OLD_BETA -> "旧版 Beta"
                            else -> "特殊版本"
                        },
                        // 带加载器的版本显示加载器图标（fabric/forge/neoforge/quilt/optifine），
                        // 原版显示版本类型图标（正式版草方块 / 快照与特殊圆石 / 旧版 legacy）
                        iconAsset = it.loaderHint?.let { l -> "icons/loader_icon_$l.png" }
                            ?: when (it.type) {
                                VersionType.SPECIAL, VersionType.SNAPSHOT -> "icons/version_icon_cobblestone.png"
                                VersionType.OLD_ALPHA, VersionType.OLD_BETA -> "icons/version_icon_old.png"
                                else -> "icons/version_icon_grass.png"
                            },
                        iconBg = when (it.type) {
                            VersionType.SPECIAL, VersionType.SNAPSHOT -> VerseColors.PcOrange.copy(alpha = 0.15f)
                            VersionType.OLD_ALPHA, VersionType.OLD_BETA -> VerseColors.PcPurple.copy(alpha = 0.15f)
                            else -> VerseColors.PcGreen.copy(alpha = 0.15f)
                        }
                    )
                } + if (rustTarget) listOf(
                    // 合成条目，不对应 versions/ 下的目录：确认后由 startDownloadForVersions
                    // 单独落盘到 Rust 版家目录的 resourcepacks/shaderpacks
                    VerseVersionItem(
                        id = HorizonLauncher.VERSION_ID,
                        typeLabel = "Rust 版",
                        iconAsset = "icons/version_icon_grass.png",
                        iconBg = VerseColors.PcOrange.copy(alpha = 0.15f)
                    )
                ) else emptyList(),
                defaultSelectedId = installableVersions
                    .firstOrNull { it.id == SettingsRepository.getCustomSetting("last_version") }
                    ?.id
                    ?: installableVersions.firstOrNull()?.id
                    ?: if (rustTarget) HorizonLauncher.VERSION_ID else null,
                dependencies = installDependencyItems,
                // 点依赖条目 → 打开该前置自己的详情页
                onDependencyClick = { item ->
                    showInstallDialog = false
                    navController.navigate("mod_detail/${item.projectId}?source=${item.source}")
                },
                onDismiss = { showInstallDialog = false },
                onConfirm = { picked, pickedDeps ->
                    showInstallDialog = false
                    // Rust 条目不来自 installedVersions（它是合成条目），单独拆出来走家目录落盘
                    val toHorizon = picked.any { it.id == HorizonLauncher.VERSION_ID }
                    val targets = picked
                        .filter { it.id != HorizonLauncher.VERSION_ID }
                        .mapNotNull { item ->
                            installedVersions.find { v -> v.id == item.id }
                        }
                    if (targets.isNotEmpty() || toHorizon) {
                        startDownloadForVersions(targets, pickedDeps, alsoHorizon = toHorizon)
                    }
                }
            )
        }

        if (showNoVersionsWarning) {
            NoInstalledVersionsDialog(onDismiss = { showNoVersionsWarning = false })
        }

        blockedInstallMessage?.let { message ->
            VerseAlertDialog(
                title = "版本不兼容",
                message = message,
                confirmText = "知道了",
                dismissText = "关闭",
                onConfirm = { blockedInstallMessage = null },
                onDismiss = { blockedInstallMessage = null }
            )
        }
    }

    val viewUrl = galleryView
    if (viewUrl != null) {
        Dialog(onDismissRequest = { galleryView = null }) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(VerseColors.PcBgCard)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { galleryView = null },
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = viewUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().padding(8.dp)
                )
            }
        }
    }

    if (showModpackNamingDialog) {
        VersionNamingDialog(
            gameVersion = project?.title?.trim()?.takeIf { it.isNotBlank() }
                ?: selectedVersion?.versionNumber ?: "",
            selectedLoaderId = null,
            iconUrl = project?.iconUrl?.takeIf { it.isNotBlank() },
            conflictsWith = { VersionManager(GameConfig.getGameDir(context)).versionIdConflicts(it) },
            onDismiss = { showModpackNamingDialog = false },
            onConfirm = { name ->
                showModpackNamingDialog = false
                modpackConfirmName = name
                val ver = selectedVersion ?: return@VersionNamingDialog
                // 先过「整合包为电脑制作」的提示，确认后再下载安装
                pendingCompatInstall = ver to name
            }
        )
    }

    // ===== 整合包兼容性提示=====
    pendingCompatInstall?.let { (ver, name) ->
        ModpackCompatWarningDialog(
            onDismiss = { pendingCompatInstall = null },
            onConfirm = {
                pendingCompatInstall = null
                startModpackInstall(ver, name)
            }
        )
    }

    // 移动网络确认（下载大文件前先确认）
    if (showMobileDataConfirm) {
        VerseAlertDialog(
            title = "使用移动数据下载",
            message = "当前未连接 Wi-Fi，继续下载会消耗移动数据流量。",
            confirmText = "继续下载",
            onConfirm = {
                val pending = pendingModpackInstall
                showMobileDataConfirm = false
                pendingModpackInstall = null
                pending?.let { (ver, name) -> startModpackDownload(ver, name, skipMobileCheck = true) }
            },
            onDismiss = {
                showMobileDataConfirm = false
                pendingModpackInstall = null
            }
        )
    }

    // ===== 下载/安装结果弹窗（完成或失败 + 已装资源卡片）=====
    downloadResult?.let { (success, message) ->
        Dialog(onDismissRequest = {
            downloadResult = null
            resultCards = emptyList()
        }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = VerseColors.PcBgActive,
                modifier = Modifier.width(360.dp)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    (if (success) VerseColors.PcGreen else VerseColors.PcRed).copy(alpha = 0.15f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (success) Icons.Filled.CheckCircle else Icons.Filled.Error,
                                contentDescription = null,
                                tint = if (success) VerseColors.PcGreen else VerseColors.PcRed,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (success) "下载完成" else "下载失败",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = VerseColors.PcTextPrimary
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = message,
                        fontSize = 13.sp,
                        color = if (success) VerseColors.PcTextSecondary else VerseColors.PcRed
                    )
                    // 本次装进去的资源：按模组卡片列出（图标 + 名称 + 文件名），替代原来的 Toast
                    if (resultCards.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            resultCards.forEach { card ->
                                DependencyRow(
                                    title = card.title,
                                    iconUrl = card.iconUrl,
                                    badge = if (card.failed) "失败" else "已安装",
                                    badgeColor = if (card.failed) VerseColors.PcRed else VerseColors.PcGreen,
                                    meta = card.subtitle,
                                    onClick = {}
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        PcButton(
                            text = "知道了",
                            onClick = {
                                downloadResult = null
                                resultCards = emptyList()
                            },
                            variant = PcButtonVariant.PRIMARY
                        )
                    }
                }
            }
        }
    }

    // ===== 整合包下载/安装弹窗（对齐版本下载：分阶段任务流）=====
    // 弹窗状态在 ModpackInstallSession；最小化后可从下载小窗点回本页恢复
    val modpackMinimized = ModpackInstallSession.dialogKey?.let { it in minimizedKeys } == true
    if (modpackState.visible && ModpackInstallSession.belongsTo(projectId) && !modpackMinimized) {
        val modpackRunning = modpackState.phase == ModpackInstallPhase.DOWNLOAD_FILE ||
            modpackState.phase == ModpackInstallPhase.INSTALLING
        Dialog(onDismissRequest = {
            // 下载/安装进行中不允许直接关闭（与版本下载弹窗一致）
            if (!modpackRunning) ModpackInstallSession.closeDialog()
        }) {
            ModpackInstallDialog(
                state = modpackState,
                onCancel = { cancelModpackInstall() },
                onRetry = { retryModpackInstall() },
                onClose = { ModpackInstallSession.closeDialog() },
                onMinimize = {
                    // 最小化下载：弹窗收起，任务转入下载小窗，可随时点回恢复
                    ModpackInstallSession.dialogKey?.let { DownloadCenter.minimize(it) }
                }
            )
        }
    }
}

/**
 * 本地版本对应的 Minecraft 版本号。
 *
 * 优先用版本 json 的 inheritsFrom（Forge/Fabric 等加载器版本都指向原版版本），
 * 没有时从 id 里挑第一个合法版本号——`fabric-loader-0.15.11-1.20.1` 这种
 * 直接取正则首段会误命中 `0.15.11`，所以用 [McVersionGroups.isFormatFit] 逐段判断。
 */
private fun mcVersionOf(version: MinecraftVersion): String {
    version.inheritsFrom?.takeIf { it.isNotBlank() }?.let { return it }
    return version.id.split('-', '_', '+', ' ')
        .firstOrNull { McVersionGroups.isFormatFit(it) }
        ?: version.id
}
