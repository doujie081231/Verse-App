package com.verse.explorer.app.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.verse.explorer.app.plugin.ApkInspection
import com.verse.explorer.app.plugin.PluginPackageManager.InstalledPagePlugin
import com.verse.explorer.app.plugin.InstalledPluginInfo
import com.verse.explorer.app.plugin.InstalledPlugins
import com.verse.explorer.app.plugin.PluginApkInspector
import com.verse.explorer.app.plugin.PluginContributions
import com.verse.explorer.app.plugin.PluginInstaller
import com.verse.explorer.app.plugin.PluginPackageManager
import com.verse.explorer.app.plugin.PluginStore
import com.verse.explorer.core.plugin.GitHubPluginApi
import com.verse.explorer.core.plugin.PluginApiException
import com.verse.explorer.core.plugin.PluginAsset
import com.verse.explorer.core.plugin.PluginHttp
import com.verse.explorer.core.plugin.PluginIndexApi
import com.verse.explorer.core.plugin.PluginIndexEntry
import com.verse.explorer.core.plugin.PluginKind
import com.verse.explorer.core.plugin.PluginRelease
import com.verse.explorer.core.plugin.PluginRepo
import com.verse.explorer.core.plugin.PluginSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 插件页的两个数据源：精选（官方索引，走 Gitee，手机可达）/ GitHub（社区搜索） */
enum class PluginSourceTab(val label: String) {
    FEATURED("精选"),
    GITHUB("GitHub")
}

/** 列表页状态 */
data class PluginCenterUiState(
    val tab: PluginSourceTab = PluginSourceTab.FEATURED,
    val query: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    /** 网络失败但仍有离线内容可看时的软提示（界面用灰色条，不占满屏） */
    val notice: String? = null,
    val repos: List<PluginRepo> = emptyList(),
    val totalCount: Int = 0,
    val page: Int = 1,
    val hasMore: Boolean = false,
    val loadedFromDiskCache: Boolean = false,
    val installed: List<InstalledPluginInfo> = emptyList(),
    val installedScanning: Boolean = true,
    /** 页面插件（zip 包）：不需要安装 APK 权限，装上即可打开 */
    val pagePlugins: List<InstalledPagePlugin> = emptyList(),
    val pageScanning: Boolean = true,
    /** 首次进入时的第三方插件风险说明，只弹一次 */
    val needDisclosure: Boolean = false
)

/** 精选市场状态 */
data class FeaturedUiState(
    val loading: Boolean = true,
    val entries: List<PluginIndexEntry> = emptyList(),
    val error: String? = null,
    val notice: String? = null,
    /** 是否把「未标注平台 / PC 专用」的条目也列出来 */
    val showAllPlatforms: Boolean = false,
    val sourceLabel: String = "内置清单",
    val pcOnlyCount: Int = 0
)

/** 精选条目的安装过程 */
data class FeaturedInstallUiState(
    val visible: Boolean = false,
    val entry: PluginIndexEntry? = null,
    val busy: Boolean = false,
    val progress: Float = -1f,
    val progressText: String = "",
    /** 包已下载、但插件申请了额外权限：停在确认这一步，等用户点头 */
    val awaitingPermission: Boolean = false,
    val permissions: List<String> = emptyList(),
    val pendingFile: File? = null,
    /** 装完之后置 true：页面插件直接给「打开」，APK 插件提示去系统安装器 */
    val done: Boolean = false,
    val installedPluginId: String = "",
    val error: String? = null
)

/**
 * 本地 zip 安装的状态。
 *
 * 与市场安装分开一套，是因为市场那套的每一条进度都绑着 `PluginIndexEntry`
 * （下载地址、版本、sha），本地包没有这些；硬塞进去会得到一堆假字段。
 */
data class LocalInstallUiState(
    val visible: Boolean = false,
    val busy: Boolean = false,
    val name: String = "",
    val version: String = "",
    val author: String = "",
    val pageCount: Int = 0,
    val permissions: List<String> = emptyList(),
    val awaitingPermission: Boolean = false,
    val pendingFile: File? = null,
    val installedId: String = "",
    val done: Boolean = false,
    val error: String? = null,
    val progressText: String = "",
    /**
     * 这个包声明了哪些脚本钩子。
     *
     * 必须在安装前摆给用户看：钩子意味着「你没打开它，它也会在启动前后自己跑一遍」，
     * 藏在权限列表里不足以说明这一点。
     */
    val hooks: List<String> = emptyList()
)

/** 详情 / 安装弹窗状态 */
data class PluginInstallUiState(    val visible: Boolean = false,
    val repo: PluginRepo? = null,
    val loadingReleases: Boolean = false,
    val releases: List<PluginRelease> = emptyList(),
    val selectedAsset: PluginAsset? = null,
    val selectedTag: String = "",
    val downloading: Boolean = false,
    /** 0..1，总量未知时为 -1 */
    val progress: Float = -1f,
    val progressText: String = "",
    val inspection: ApkInspection? = null,
    val sha256: String = "",
    val readyFile: File? = null,
    val error: String? = null
)

/** 网络自检面板状态 */
data class NetworkDiagnosticsState(
    val visible: Boolean = false,
    val running: Boolean = false,
    val rows: List<PluginHttp.ProbeResult> = emptyList(),
    val summary: String = ""
)

/**
 * 插件中心的全部状态与动作。
 *
 * 数据只有两个来源：GitHub（直连）和本地（内置种子 / 上次成功的列表 / 已安装扫描）。
 * 没有任何官方中转 —— 官网不参与索引、不代理下载、不收集安装记录。
 */
class PluginCenterViewModel(application: Application) : AndroidViewModel(application) {

    private val context get() = getApplication<Application>()

    private val gson = Gson()

    private val _uiState = MutableStateFlow(PluginCenterUiState())
    val uiState: StateFlow<PluginCenterUiState> = _uiState.asStateFlow()

    private val _installState = MutableStateFlow(PluginInstallUiState())
    val installState: StateFlow<PluginInstallUiState> = _installState.asStateFlow()

    private val _featuredState = MutableStateFlow(FeaturedUiState())
    val featuredState: StateFlow<FeaturedUiState> = _featuredState.asStateFlow()

    private val _featuredInstall = MutableStateFlow(FeaturedInstallUiState())
    val featuredInstall: StateFlow<FeaturedInstallUiState> = _featuredInstall.asStateFlow()

    private val _localInstall = MutableStateFlow(LocalInstallUiState())
    val localInstall: StateFlow<LocalInstallUiState> = _localInstall.asStateFlow()

    /** 已启动系统安装器、等待回到前台确认结果的安装 */
    private var pendingInstall: PendingInstall? = null

    private data class PendingInstall(
        val inspection: ApkInspection,
        val repoFullName: String,
        val releaseTag: String,
        val assetName: String,
        val sha256: String
    )

    init {
        _uiState.value = _uiState.value.copy(needDisclosure = !PluginStore.disclosureAccepted(context))
        refreshInstalled()
        refreshPagePlugins()
        // 精选页不铺任何本地条目：列表里有什么，就是远端索引里真有什么。
        // 之前先垫一份内置示例，导致「索引挂了」和「索引里就一个示例」长得一模一样。
        loadFeatured(force = false)
    }

    // ------------------------------------------------------- 精选（官方索引）

    fun switchTab(tab: PluginSourceTab) {
        if (_uiState.value.tab == tab) return
        _uiState.value = _uiState.value.copy(tab = tab)
        // GitHub 那一页是「按需搜索」，切过去才发请求；精选页初始化时已经拉过
        if (tab == PluginSourceTab.GITHUB && _uiState.value.repos.isEmpty() && !_uiState.value.loading) {
            primeOfflineList()
            search(page = 1, reset = true)
        }
    }

    fun loadFeatured(force: Boolean = false) {
        val current = _featuredState.value
        if (current.loading && !force) return
        _featuredState.value = current.copy(loading = true, error = null, notice = null)

        viewModelScope.launch {
            try {
                val result = PluginIndexApi.fetch(force)
                val merged = mergeFeatured(result.entries)
                val pcOnly = _featuredState.value.pcOnlyCount
                _featuredState.value = _featuredState.value.copy(
                    loading = false,
                    entries = merged,
                    error = null,
                    sourceLabel = "官方索引",
                    notice = when {
                        result.fromCache -> "显示的是 30 分钟内拉到的索引"
                        // 索引拉到了，但一条安卓可用的都没有 —— 这时候不解释，
                        // 用户看到「1 个可选」只会认为索引坏了
                        pcOnly > 0 && merged.isEmpty() ->
                            "官方索引里 $pcOnly 个插件都标注为 PC 专用，安卓插件请到 GitHub 社区查看"
                        else -> null
                    }
                )
            } catch (e: Exception) {
                _featuredState.value = _featuredState.value.copy(
                    loading = false,
                    entries = emptyList(),
                    // 不再有「内置条目兜底」这回事：拉不到就是拉不到，直说原因，
                    // 否则用户会以为索引里本来就只有随包那一个示例
                    error = "索引拉取失败：${e.message ?: "网络错误"}",
                    notice = null,
                    sourceLabel = "索引"
                )
            }
        }
    }

    fun toggleShowAllPlatforms() {
        _featuredState.value = _featuredState.value.copy(
            showAllPlatforms = !_featuredState.value.showAllPlatforms
        )
    }

    // ------------------------------------------------------- 网络自检

    private val _diagnostics = MutableStateFlow(NetworkDiagnosticsState())
    val diagnostics: StateFlow<NetworkDiagnosticsState> = _diagnostics.asStateFlow()

    fun openDiagnostics() {
        _diagnostics.value = _diagnostics.value.copy(visible = true)
        runDiagnostics()
    }

    fun closeDiagnostics() {
        _diagnostics.value = _diagnostics.value.copy(visible = false)
    }

    /**
     * 实测每条通道。
     *
     * 这件事必须能在 App 里做：用户说「连不上」时，「你手机网络的问题」和
     * 「公共镜像全挂了」是两种完全不同的结论，只有实测能分开。
     */
    fun runDiagnostics() {
        if (_diagnostics.value.running) return
        _diagnostics.value = _diagnostics.value.copy(running = true, rows = emptyList(), summary = "")
        viewModelScope.launch {
            val rows = runCatching { PluginHttp.probe() }.getOrElse { emptyList() }
            val okCount = rows.count { it.ok }
            val summary = when {
                rows.isEmpty() -> "自检没跑起来，点「重新检测」再试一次"
                okCount == 0 ->
                    "四条路全不通：这台设备现在到不了 GitHub，也不是镜像的问题。请先确认普通网页能打开，再重新检测"
                okCount < rows.size -> "$okCount/${rows.size} 条路可用，插件会优先走可用的那几条"
                else -> "四条路全通，搜索和下载都应该正常"
            }
            _diagnostics.value = _diagnostics.value.copy(
                running = false,
                rows = rows,
                summary = summary
            )
        }
    }

    /** 远端索引去重 + 按平台过滤；没有内置条目参与合并 */
    private fun mergeFeatured(remote: List<PluginIndexEntry>): List<PluginIndexEntry> {
        val map = LinkedHashMap<String, PluginIndexEntry>()
        remote.forEach { map[it.pluginId] = it }
        val all = map.values.toList()
        _featuredState.value = _featuredState.value.copy(
            pcOnlyCount = all.count { it.isPcOnly }
        )
        return if (_featuredState.value.showAllPlatforms) all else all.filterNot { it.isPcOnly }
    }

    fun openFeatured(entry: PluginIndexEntry) {
        _featuredInstall.value = FeaturedInstallUiState(visible = true, entry = entry)
    }

    fun dismissFeaturedInstall() {
        _featuredInstall.value.pendingFile?.let { runCatching { it.delete() } }
        _featuredInstall.value = FeaturedInstallUiState()
    }

    /**
     * 精选条目的安装。两条分支：
     *  - 页面插件（zip）：本地解包，装到应用私有目录，不申请任何系统权限；
     *  - APK 插件：下载校验后交给系统安装器，让用户在系统界面里确认权限。
     */
    fun installFeatured() {
        val state = _featuredInstall.value
        val entry = state.entry ?: return
        if (state.busy) return

        _featuredInstall.value = state.copy(busy = true, error = null, progress = 0f, progressText = "正在下载…")

        viewModelScope.launch {
            try {
                val file = PluginPackageManager.download(context, entry) { done, total ->
                    _featuredInstall.value = _featuredInstall.value.copy(
                        progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f,
                        progressText = if (total > 0) {
                            "${done / 1024 / 1024} / ${total / 1024 / 1024} MB"
                        } else {
                            "${done / 1024 / 1024} MB"
                        }
                    )
                }

                if (entry.kind == PluginKind.APK || entry.kind == PluginKind.RENDERER) {
                    installApkFromIndex(file, entry)
                    return@launch
                }

                _featuredInstall.value = _featuredInstall.value.copy(progressText = "正在校验插件包…")
                val info = PluginPackageManager.peek(context, file)
                val existing = PluginPackageManager.grants(context, info.id)
                val need = info.permissions.filterNot { it in existing }
                if (need.isNotEmpty()) {
                    // 不静默授予：把「它要什么」摊开，用户点确认才写进授权表
                    _featuredInstall.value = _featuredInstall.value.copy(
                        busy = false,
                        awaitingPermission = true,
                        permissions = need,
                        pendingFile = file,
                        progressText = "已下载，等待确认权限"
                    )
                    return@launch
                }

                val installed = PluginPackageManager.installZip(
                    context = context,
                    zip = file,
                    sourceUrl = entry.download.ifBlank { entry.pluginId },
                    granted = existing
                )
                refreshPagePlugins()
                _featuredInstall.value = _featuredInstall.value.copy(
                    busy = false,
                    progress = 1f,
                    progressText = "已安装",
                    done = true,
                    installedPluginId = installed.id
                )
            } catch (e: Exception) {
                _featuredInstall.value = _featuredInstall.value.copy(
                    busy = false,
                    progress = -1f,
                    progressText = "",
                    error = e.message ?: "安装失败"
                )
            }
        }
    }

    /** APK 分支：解析校验 + 交给系统安装器。哈希与解析都是磁盘 IO，必须离开主线程 */
    private suspend fun installApkFromIndex(file: File, entry: PluginIndexEntry) = withContext(Dispatchers.IO) {
        val inspection = PluginApkInspector.inspect(context, file)
            ?: run {
                file.delete()
                throw IllegalStateException("无法解析这个 APK，文件可能已损坏")
            }
        val blocked = PluginApkInspector.blockingReason(context, inspection)
        if (blocked != null) {
            file.delete()
            throw IllegalStateException(blocked)
        }
        val sha = PluginHttp.sha256(file)
        val failure = PluginInstaller.install(context, file)
        if (failure != null) throw IllegalStateException(failure)

        pendingInstall = PendingInstall(
            inspection = inspection,
            repoFullName = "index:${entry.pluginId}",
            releaseTag = entry.ver,
            assetName = file.name,
            sha256 = sha
        )
        _featuredInstall.value = _featuredInstall.value.copy(
            busy = false,
            progress = 1f,
            progressText = "已交给系统安装器，请在系统界面确认",
            done = true
        )
    }

    /** 用户确认授予插件申请的权限：写授权表 + 落盘安装 */
    fun confirmFeaturedPermissions() {
        val state = _featuredInstall.value
        val file = state.pendingFile ?: return
        val entry = state.entry ?: return
        if (state.busy) return

        _featuredInstall.value = state.copy(busy = true, awaitingPermission = false, error = null)

        viewModelScope.launch {
            try {
                val granted = state.permissions.toSet() + PluginPackageManager.grants(context, entry.pluginId)
                val installed = PluginPackageManager.installZip(
                    context = context,
                    zip = file,
                    sourceUrl = entry.download.ifBlank { entry.pluginId },
                    granted = granted
                )
                refreshPagePlugins()
                _featuredInstall.value = _featuredInstall.value.copy(
                    busy = false,
                    progress = 1f,
                    progressText = "已安装",
                    done = true,
                    pendingFile = null,
                    installedPluginId = installed.id
                )
            } catch (e: Exception) {
                _featuredInstall.value = _featuredInstall.value.copy(
                    busy = false,
                    progress = -1f,
                    progressText = "",
                    pendingFile = null,
                    error = e.message ?: "安装失败"
                )
            }
        }
    }

    // --------------------------------------------------------- 页面插件

    fun refreshPagePlugins() {
        // 每次重扫都让扩展点失效重算：安装、卸载、换授权都从这里过，
        // 界面上的插件入口（顶栏/资源分类/设置项）才能真正跟着变
        PluginContributions.invalidate()
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(pageScanning = true)
            val list = PluginPackageManager.scanAsync(context)
            _uiState.value = _uiState.value.copy(pagePlugins = list, pageScanning = false)
        }
    }

    fun openPagePlugin(plugin: InstalledPagePlugin, pageId: String? = null) {
        runCatching {
            context.startActivity(
                com.verse.explorer.app.plugin.PluginPageActivity.intent(context, plugin, pageId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            _uiState.value = _uiState.value.copy(notice = "打开插件页面失败：${it.message}")
        }
    }

    fun uninstallPagePlugin(plugin: InstalledPagePlugin) {
        viewModelScope.launch {
            PluginPackageManager.uninstall(context, plugin.id)
            refreshPagePlugins()
        }
    }

    // ------------------------------------------------------------ 已安装

    fun refreshInstalled() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(installedScanning = true)
            val list = InstalledPlugins.scanAsync(context)
            _uiState.value = _uiState.value.copy(installed = list, installedScanning = false)
        }
    }

    /** 安装器回来后刷新：既刷新已安装列表，也补记安装来源 */
    fun onResumed() {
        viewModelScope.launch {
            val installed = InstalledPlugins.scanAsync(context)
            val pending = pendingInstall
            if (pending != null) {
                val hit = installed.any { it.packageName == pending.inspection.packageName }
                if (hit) {
                    PluginInstaller.recordSource(
                        context = context,
                        inspection = pending.inspection,
                        repoFullName = pending.repoFullName,
                        releaseTag = pending.releaseTag,
                        assetName = pending.assetName,
                        sha256 = pending.sha256
                    )
                }
                // 没装上（用户取消）就丢弃这条待记记录，不留脏数据
                pendingInstall = null
                _installState.value = PluginInstallUiState()
            }
            _uiState.value = _uiState.value.copy(installed = installed, installedScanning = false)
            refreshPagePlugins()
        }
    }

    fun acceptDisclosure() {
        PluginStore.acceptDisclosure(context)
        _uiState.value = _uiState.value.copy(needDisclosure = false)
    }

    // -------------------------------------------------------------- 搜索

    fun onQueryChange(value: String) {
        _uiState.value = _uiState.value.copy(query = value)
    }

    fun submitSearch() {
        search(page = 1, reset = true)
    }

    fun refresh() {
        GitHubPluginApi.invalidate()
        search(page = 1, reset = true)
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.loading || !state.hasMore) return
        search(page = state.page + 1, reset = false)
    }

    /**
     * 进页面先把上次成功搜到的列表铺上，避免空屏。
     *
     * 只认本地缓存（用户自己上次真的拉到过的数据），不掺任何随包内置的条目 ——
     * 内置条目会让人分不清「网络挂了」和「市场里就这几条」。
     */
    private fun primeOfflineList() {
        val cached = PluginStore.readSearchCache(context)?.let { parseCache(it) }
        if (cached != null && cached.items.isNotEmpty()) {
            _uiState.value = _uiState.value.copy(
                repos = cached.items,
                totalCount = cached.totalCount,
                loadedFromDiskCache = true
            )
        }
    }

    private fun search(page: Int, reset: Boolean) {
        val current = _uiState.value
        if (current.loading) return
        _uiState.value = current.copy(loading = true, error = null, notice = null)

        viewModelScope.launch {
            try {
                val result = GitHubPluginApi.search(
                    query = _uiState.value.query,
                    page = page,
                    token = PluginStore.token(context)
                )
                val existing = if (reset) emptyList() else _uiState.value.repos
                val merged = LinkedHashMap<String, PluginRepo>()
                existing.forEach { merged[it.id.lowercase()] = it }
                result.items.forEach { merged[it.id.lowercase()] = it }
                val list = merged.values.toList()

                // 无论结果是否为空都要落地缓存：兼容链一次要发 2~3 个请求，
                // 不缓存的话每次切回这个页签都会重打一遍匿名配额
                if (reset) {
                    PluginStore.saveSearchCache(context, gson.toJson(result.copy(items = list)))
                }

                _uiState.value = _uiState.value.copy(
                    loading = false,
                    repos = list,
                    totalCount = maxOf(result.totalCount, list.size),
                    page = page,
                    hasMore = result.items.isNotEmpty() && list.size < result.totalCount,
                    loadedFromDiskCache = false,
                    notice = when {
                        // 空列表 ≠ 断网：把「没有仓库打标签」和「网络失败」分开说，
                        // 否则用户只会得到「GitHub 访问不了」这一个结论
                        list.isEmpty() ->
                            "这个关键词在 GitHub 上没有搜到带插件的仓库；网络是通的，可以换个词，或用右上角「+」直接粘仓库地址"
                        result.fallbackQuery != null ->
                            "还没有仓库打 verse-plugin 标签，已按「${result.fallbackQuery}」检索到 ${list.size} 个社区仓库（非官方收录，安装前自行判断）"
                        result.fromCache -> "显示的是本地缓存，下拉可重新拉取"
                        else -> null
                    }
                )
            } catch (e: Exception) {
                handleSearchFailure(e)
            }
        }
    }

    private fun handleSearchFailure(e: Exception) {
        val message = e.message ?: e.javaClass.simpleName
        val state = _uiState.value
        val hasContent = state.repos.isNotEmpty()
        val fromCache = PluginStore.readSearchCache(context)?.let { parseCache(it) }

        _uiState.value = state.copy(
            loading = false,
            // 有内容可看时不整屏报错，只挂一条提示；否则才让错误占满列表区
            error = if (hasContent) null else message,
            notice = when {
                !hasContent -> null
                fromCache != null && fromCache.items.isNotEmpty() -> "GitHub 暂时不可达，正在显示上次缓存的列表"
                else -> "刷新失败：$message"
            },
            repos = if (hasContent) state.repos else fromCache?.items.orEmpty(),
            totalCount = if (hasContent) state.totalCount else fromCache?.totalCount ?: 0,
            loadedFromDiskCache = !hasContent && fromCache != null
        )
    }

    private fun parseCache(json: String): PluginSearchResult? =
        runCatching { gson.fromJson(json, PluginSearchResult::class.java) }.getOrNull()

    // ------------------------------------------------------- 详情 / 安装

    fun openRepo(repo: PluginRepo) {
        _installState.value = PluginInstallUiState(visible = true, repo = repo, loadingReleases = true)
        viewModelScope.launch {
            try {
                val releases = GitHubPluginApi.releases(repo.id, PluginStore.token(context))
                val first = releases.firstOrNull()
                val asset = first?.installableAssets?.firstOrNull()
                _installState.value = _installState.value.copy(
                    loadingReleases = false,
                    releases = releases,
                    selectedAsset = asset,
                    selectedTag = first?.tag.orEmpty(),
                    error = if (releases.isEmpty()) "该仓库没有发布可安装的包（APK 或页面插件 zip）" else null
                )
            } catch (e: PluginApiException) {
                _installState.value = _installState.value.copy(
                    loadingReleases = false,
                    error = e.message
                )
            } catch (e: Exception) {
                _installState.value = _installState.value.copy(
                    loadingReleases = false,
                    error = e.message ?: "加载版本失败"
                )
            }
        }
    }

    /**
     * 按仓库名直接打开（开放安装入口）。
     * 这就是「不依赖索引也能装」的那条路：任何人把仓库地址发给你，粘进来就能装，
     * 收录与否、有没有打 topic 都不影响。
     */
    fun openRepoByName(input: String) {
        val cleaned = input.trim()
            .removePrefix("github:")
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .trim('/')
            .removeSuffix(".git")
        if (!GitHubPluginApi.isValidRepoName(cleaned)) {
            _installState.value = PluginInstallUiState(
                visible = true,
                error = "仓库名要写成 owner/repo（例如 MobileGL-Dev/MobileGlues-plugin）"
            )
            return
        }
        openRepo(PluginRepo(fullName = cleaned))
    }

    fun selectAsset(release: PluginRelease, asset: PluginAsset) {        _installState.value = _installState.value.copy(
            selectedAsset = asset,
            selectedTag = release.tag,
            error = null,
            inspection = null,
            readyFile = null,
            sha256 = ""
        )
    }

    fun closeDetail() {
        _installState.value = PluginInstallUiState()
    }

    /** 下载 + 校验；成功后停在「确认信息」这一步，等用户点安装 */
    fun downloadSelected() {
        val state = _installState.value
        val asset = state.selectedAsset ?: return
        if (state.downloading) return

        _installState.value = state.copy(
            downloading = true,
            error = null,
            progress = 0f,
            progressText = "正在连接 GitHub…",
            inspection = null,
            readyFile = null
        )

        viewModelScope.launch {
            try {
                // 页面插件（zip）走「解析 → 权限确认 → 落盘」，不走系统安装器
                if (asset.isZip) {
                    installZipAsset(asset)
                    return@launch
                }

                val (file, inspection) = PluginInstaller.download(context, asset) { done, total ->
                    val text = if (total > 0) {
                        "${formatMb(done)} / ${formatMb(total)} MB"
                    } else {
                        "${formatMb(done)} MB"
                    }
                    _installState.value = _installState.value.copy(
                        progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f,
                        progressText = text
                    )
                }
                val sha = PluginInstaller.sha256(file)
                _installState.value = _installState.value.copy(
                    downloading = false,
                    progress = 1f,
                    progressText = "已下载并校验",
                    inspection = inspection,
                    sha256 = sha,
                    readyFile = file
                )
            } catch (e: Exception) {
                _installState.value = _installState.value.copy(
                    downloading = false,
                    progress = -1f,
                    progressText = "",
                    error = e.message ?: "下载失败"
                )
            }
        }
    }

    /** GitHub 资产里的 zip：下载后解析，权限没给过的交给确认弹窗 */
    private suspend fun installZipAsset(asset: PluginAsset) = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "plugin_download").apply { mkdirs() }
        val file = GitHubPluginApi.downloadAsset(asset, dir, PluginStore.token(context)) { done, total ->
            _installState.value = _installState.value.copy(
                progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f,
                progressText = if (total > 0) {
                    "${formatMb(done)} / ${formatMb(total)} MB"
                } else {
                    "${formatMb(done)} MB"
                }
            )
        }

        val info = PluginPackageManager.peek(context, file)
        val existing = PluginPackageManager.grants(context, info.id)
        val need = info.permissions.filterNot { it in existing }
        val synthetic = PluginIndexEntry(
            id = info.id,
            name = info.name,
            version = info.version,
            author = info.author,
            description = info.description,
            downloadUrl = asset.url,
            type = "page"
        )

        if (need.isNotEmpty()) {
            _featuredInstall.value = FeaturedInstallUiState(
                visible = true,
                entry = synthetic,
                awaitingPermission = true,
                permissions = need,
                pendingFile = file,
                progressText = "已下载，等待确认权限"
            )
            _installState.value = PluginInstallUiState()
            return@withContext
        }

        val installed = PluginPackageManager.installZip(context, file, asset.url, existing)
        _installState.value = PluginInstallUiState()
        _uiState.value = _uiState.value.copy(notice = "已安装页面插件：${installed.name}，在上方「已安装」里打开")
        refreshPagePlugins()
    }

    /** 交给系统安装器；结果等 onResumed 回来再确认 */
    fun installReady() {
        val state = _installState.value
        val file = state.readyFile ?: return
        val inspection = state.inspection ?: return
        val repo = state.repo ?: return
        val asset = state.selectedAsset ?: return

        val failure = PluginInstaller.install(context, file)
        if (failure != null) {
            _installState.value = state.copy(error = failure)
            return
        }

        pendingInstall = PendingInstall(
            inspection = inspection,
            repoFullName = repo.id,
            releaseTag = state.selectedTag,
            assetName = asset.fileName,
            sha256 = state.sha256
        )
        _installState.value = state.copy(
            error = null,
            progressText = "已交给系统安装器，请在系统界面确认安装"
        )
    }

    fun openRepoInBrowser(repo: PluginRepo?) {
        val url = repo?.htmlUrl ?: return
        if (!PluginInstaller.openUrl(context, url)) {
            _installState.value = _installState.value.copy(error = "无法打开浏览器")
        }
    }

    fun openAppDetails(packageName: String) {
        PluginInstaller.openAppDetails(context, packageName)
    }

    fun clearInstallError() {
        _installState.value = _installState.value.copy(error = null)
    }

    private fun formatMb(bytes: Long): String = (bytes / 1024 / 1024).toString()

    override fun onCleared() {
        super.onCleared()
        viewModelScope.launch(Dispatchers.IO) { PluginInstaller.clearCache(context) }
    }

    /** 给界面一次性读取用：内置清单的收录口径说明 */
    fun topicHint(): String = "verse-plugin"

    // ------------------------------------------------ 本地 zip 安装

    /**
     * 从设备上的 zip 直接装。
     *
     * 为什么必须有这条路：插件市场依赖搜索和索引，两者都可能因为网络、
     * 配额、索引还没收录而不可用。没有本地安装，插件开发者连自己写的包都跑不起来，
     * 用户也永远只能装「别人已经发布到索引里」的东西。
     *
     * 与市场安装走完全相同的校验（路径穿越、包体上限、清单、入口存在性），
     * 唯一区别是来源不可信 —— 所以结果里记录的来源是 `local:<id>`。
     */
    fun installFromUri(uri: Uri?) {
        if (uri == null) return
        _localInstall.value = LocalInstallUiState(visible = true, busy = true, progressText = "正在读取文件…")

        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val dir = File(context.cacheDir, "plugin_local").apply { mkdirs() }
                    dir.listFiles()?.forEach { runCatching { it.delete() } }
                    val dest = File(dir, "local-${System.currentTimeMillis()}.zip")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { out -> input.copyTo(out, 64 * 1024) }
                    } ?: throw IllegalStateException("无法读取所选文件")
                    if (dest.length() > MAX_LOCAL_ZIP_BYTES) {
                        dest.delete()
                        throw IllegalStateException("文件超过 64 MB，不像是插件包")
                    }
                    dest
                }

                val info = PluginPackageManager.peek(context, file)
                val existing = PluginPackageManager.grants(context, info.id)
                val need = info.permissions.filterNot { it in existing }

                if (need.isNotEmpty()) {
                    _localInstall.value = LocalInstallUiState(
                        visible = true,
                        name = info.name,
                        version = info.version,
                        author = info.author,
                        pageCount = info.pages.size,
                        permissions = need,
                        awaitingPermission = true,
                        pendingFile = file,
                        progressText = "等待确认权限",
                        hooks = info.hooks
                    )
                    return@launch
                }

                finishLocalInstall(file, info.id, info.name, existing)
            } catch (e: Exception) {
                _localInstall.value = _localInstall.value.copy(
                    busy = false,
                    error = e.message ?: "安装失败"
                )
            }
        }
    }

    fun confirmLocalPermissions() {
        val state = _localInstall.value
        val file = state.pendingFile ?: return
        if (state.busy) return
        _localInstall.value = state.copy(busy = true, awaitingPermission = false, error = null)
        viewModelScope.launch {
            try {
                val id = PluginPackageManager.peek(context, file).id
                val granted = state.permissions.toSet() + PluginPackageManager.grants(context, id)
                finishLocalInstall(file, id, state.name, granted)
            } catch (e: Exception) {
                _localInstall.value = _localInstall.value.copy(
                    busy = false,
                    pendingFile = null,
                    error = e.message ?: "安装失败"
                )
            }
        }
    }

    fun dismissLocalInstall() {
        _localInstall.value = LocalInstallUiState()
    }

    private suspend fun finishLocalInstall(
        file: File,
        id: String,
        name: String,
        granted: Set<String>
    ) {
        val installed = PluginPackageManager.installZip(
            context = context,
            zip = file,
            sourceUrl = "local:$id",
            granted = granted
        )
        refreshPagePlugins()
        _localInstall.value = LocalInstallUiState(
            visible = true,
            name = name.ifBlank { installed.name },
            version = installed.version,
            author = installed.author,
            pageCount = installed.pages.size,
            done = true,
            installedId = installed.id,
            progressText = "已安装"
        )
    }

    private companion object {
        /** 本地安装的包体上限，与解包总量上限一致（64 MB） */
        const val MAX_LOCAL_ZIP_BYTES = 64L * 1024 * 1024
    }
}
