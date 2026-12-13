package com.verse.explorer.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.install.GameInstaller
import com.verse.explorer.core.install.InstallProgress
import com.verse.explorer.core.install.InstallStage
import com.verse.explorer.core.version.MinecraftVersion
import com.verse.explorer.core.version.VersionManager
import com.verse.explorer.core.version.VersionManifest
import com.verse.explorer.core.version.VersionType
import com.verse.explorer.core.resource.ResourceRepository
import com.verse.explorer.core.resource.ResourceVersion
import com.verse.explorer.app.download.DownloadCenter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

data class VersionsUiState(
    val isLoading: Boolean = false,
    val error: String? = null,
    val selectedTab: Int = 0,
    val searchQuery: String = ""
)

data class InstallState(
    val versionId: String = "",
    /** 实际安装的版本目录名（命名弹窗自定义，默认等于 versionId） */
    val installName: String = "",
    val stage: InstallStage = InstallStage.PREPARING,
    val message: String = "",
    val progress: Float = 0f,
    val currentFile: String = "",
    val isInstalling: Boolean = false,
    val isCompleted: Boolean = false,
    val isFailed: Boolean = false,
    val error: String? = null,
    val speed: Long = 0L,
    val downloaded: Long = 0L,
    val totalBytes: Long = 0L,
    /** 安装结果（完成/失败）是否已经提示过：只提示一次，重新进入页面不再弹 */
    val resultNotified: Boolean = false
)

class VersionsViewModel(application: Application) : AndroidViewModel(application) {

    /** 当前游戏目录：用户可能在使用中切换目录，不能在建 ViewModel 时缓存旧路径 */
    private val gameDir: File
        get() = GameConfig.getGameDir(getApplication())

    private val versionManager: VersionManager
        get() = VersionManager(gameDir)

    private val gameInstaller = GameInstaller(application)

    private val _uiState = MutableStateFlow(VersionsUiState())
    val uiState: StateFlow<VersionsUiState> = _uiState.asStateFlow()

    private val _remoteVersions = MutableStateFlow<List<MinecraftVersion>>(emptyList())
    val remoteVersions: StateFlow<List<MinecraftVersion>> = _remoteVersions.asStateFlow()

    private val _localVersions = MutableStateFlow<List<MinecraftVersion>>(emptyList())
    val localVersions: StateFlow<List<MinecraftVersion>> = _localVersions.asStateFlow()

    private val _releaseVersions = MutableStateFlow<List<MinecraftVersion>>(emptyList())
    val releaseVersions: StateFlow<List<MinecraftVersion>> = _releaseVersions.asStateFlow()

    private val _snapshotVersions = MutableStateFlow<List<MinecraftVersion>>(emptyList())
    val snapshotVersions: StateFlow<List<MinecraftVersion>> = _snapshotVersions.asStateFlow()

    private val _specialVersions = MutableStateFlow<List<MinecraftVersion>>(emptyList())
    val specialVersions: StateFlow<List<MinecraftVersion>> = _specialVersions.asStateFlow()

    private val _oldVersions = MutableStateFlow<List<MinecraftVersion>>(emptyList())
    val oldVersions: StateFlow<List<MinecraftVersion>> = _oldVersions.asStateFlow()

    private val _downloadingVersions = MutableStateFlow<Set<String>>(emptySet())
    val downloadingVersions: StateFlow<Set<String>> = _downloadingVersions.asStateFlow()

    private var installJob: Job? = null

    /** 本次安装开始前基础原版目录（versions/<version.id>）是否已存在——决定取消/失败时是否清理它 */
    private var installBaseDirExisted = false

    private val _installState = MutableStateFlow(InstallState())
    val installState: StateFlow<InstallState> = _installState.asStateFlow()

    init {
        loadLocalVersions()
        fetchRemoteVersions()
    }

    fun fetchRemoteVersions(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, error = null)

            try {
                val manifest = versionManager.fetchRemoteVersions(forceRefresh)
                _remoteVersions.value = manifest.versions

                val categorized = manifest.versions.map {
                    // 只在 Mojang 官方清单本身不是 release 时才改判：26.1.1 这种
                    // 恰好是 4 月 1 日发布的正式版被硬编码名单误塞进了愚人节栏
                    if (it.type != VersionType.RELEASE && isAprilFoolsId(it.id)) {
                        it.copy(type = VersionType.SPECIAL)
                    } else {
                        it
                    }
                }
                _releaseVersions.value = categorized.filter {
                    it.type == VersionType.RELEASE
                }
                _snapshotVersions.value = categorized.filter {
                    it.type == VersionType.SNAPSHOT
                }
                _specialVersions.value = categorized.filter {
                    it.type == VersionType.SPECIAL
                }
                _oldVersions.value = categorized.filter {
                    it.type == VersionType.OLD_ALPHA || it.type == VersionType.OLD_BETA
                }

                _uiState.value = _uiState.value.copy(isLoading = false)
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = "获取版本列表失败: ${e.message}"
                )
            }
        }
    }

    private fun isAprilFoolsId(id: String): Boolean {
        return when (id) {
            // 注意：26.1.1 是 2026-04-01 发布的正式版，不在此列（曾被误判成愚人节版）
            "26w14a", "25w14craftmine", "24w14potato",
            "23w13a_or_b", "22w13oneblockatatime", "20w14infinite",
            "3D Shareware v1.34", "15w14a", "1.RV-Pre1" -> true
            else -> false
        }
    }

    fun loadLocalVersions() {
        val local = versionManager.getLocalVersions()
        _localVersions.value = local
    }

    fun setSelectedTab(tab: Int) {
        _uiState.value = _uiState.value.copy(selectedTab = tab)
    }

    fun setSearchQuery(query: String) {
        _uiState.value = _uiState.value.copy(searchQuery = query)
    }

    fun installVersion(
        version: MinecraftVersion,
        installName: String = version.id,
        loaderType: String? = null,
        loaderVersion: String? = null,
        fabricApiVersion: ResourceVersion? = null
    ) {
        // 防重入（真机日志实锤过两次安装并发：两个 FCL 任务图 + 两个 :jvm 安装器
        // 互相踩踏后双双卡死）。上一个安装仍标记为进行中时，先取消并清理再重开。
        if (_installState.value.isInstalling && _installState.value.versionId.isNotBlank()) {
            cancelInstall()
        }
        gameInstaller.cancelled = false
        installJob = viewModelScope.launch {
            _downloadingVersions.value = _downloadingVersions.value + version.id
            _installState.value = InstallState(
                versionId = version.id,
                installName = installName,
                isInstalling = true
            )
            submitInstallMirrorTask(version, installName)
            // 记录安装前基础目录是否已存在：失败/取消时只清理本次新建的基础目录，
            // 复用的既有基础版本不能删（否则其他实例的 inheritsFrom 悬空）。
            val baseDirExisted = File(GameConfig.getVersionsDir(gameDir), version.id).exists()
            installBaseDirExisted = baseDirExisted

            fun cleanupFailedInstall() {
                cleanupVersion(installName.ifBlank { version.id })
                if (!baseDirExisted) cleanupVersion(version.id)
            }

            try {
                val success = gameInstaller.installVersion(version, installName, loaderType, loaderVersion) { progress ->
                    // 取消/关闭后忽略后台残留进度回调，避免弹窗二次弹出（一次性取消）
                    if (installJob?.isActive == true) {
                        _installState.value = InstallState(
                            versionId = version.id,
                            installName = installName,
                            stage = progress.stage,
                            message = progress.message,
                            progress = progress.progress,
                            currentFile = progress.currentFile,
                            isInstalling = progress.stage != InstallStage.COMPLETED && progress.stage != InstallStage.FAILED,
                            isCompleted = progress.stage == InstallStage.COMPLETED,
                            isFailed = progress.stage == InstallStage.FAILED,
                            error = if (progress.stage == InstallStage.FAILED) progress.message else null,
                            speed = progress.speed,
                            downloaded = progress.downloaded,
                            totalBytes = progress.totalBytes
                        )
                    }
                }

                if (success) {
                    // Fabric 加载器安装成功后，把用户勾选的 Fabric API 作为模组写进实例 mods 目录。
                    // API 是独立资源下载，失败不回滚已经装好的游戏版本。
                    var fabricApiError: String? = null
                    if (fabricApiVersion != null) {
                        _installState.value = InstallState(
                            versionId = version.id,
                            installName = installName,
                            stage = InstallStage.DOWNLOADING_VERSION,
                            message = "安装 Fabric API ${fabricApiVersion.versionNumber}...",
                            isInstalling = true
                        )
                        val apiResult = runCatching {
                            ResourceRepository(getApplication())
                                .downloadVersionForVersions(
                                    projectType = "mod",
                                    version = fabricApiVersion,
                                    targetVersionIds = listOf(installName.ifBlank { version.id }),
                                    skipIfModIdInstalled = true
                                )
                        }.getOrElse { Result.failure(it) }
                        if (apiResult.isFailure) {
                            fabricApiError = apiResult.exceptionOrNull()?.message
                        }
                    }
                    loadLocalVersions()
                    _installState.value = InstallState(
                        versionId = version.id,
                        installName = installName,
                        isInstalling = false,
                        isCompleted = true,
                        message = fabricApiError?.let { "Fabric API 下载失败：$it" } ?: ""
                    )
                } else {
                    // GameInstaller 内部失败走 FAILED 进度返回 false（不抛异常），同样要清理
                    cleanupFailedInstall()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                cleanupFailedInstall()
                _installState.value = InstallState()
                throw e
            } catch (e: com.verse.explorer.core.install.GameInstaller.CancelledInstallException) {
                cleanupFailedInstall()
                _installState.value = InstallState(
                    versionId = version.id,
                    installName = installName,
                    isInstalling = false,
                    message = "已取消下载"
                )
            } catch (e: Exception) {
                _installState.value = InstallState(
                    versionId = version.id,
                    isInstalling = false,
                    isFailed = true,
                    error = e.message
                )
            } finally {
                _downloadingVersions.value = _downloadingVersions.value - version.id
            }
        }
    }

    fun cancelInstall() {
        gameInstaller.cancel()
        installJob?.cancel()
        installJob = null
        val currentState = _installState.value
        if (currentState.versionId.isNotEmpty()) {
            // 删除实际安装目录（命名弹窗改名后 ≠ versionId）；
            // 基础原版目录仅在本次安装新建时一并删除（复用的既有基础不能删）
            cleanupVersion(currentState.installName.ifBlank { currentState.versionId })
            if (!installBaseDirExisted) cleanupVersion(currentState.versionId)
            _installState.value = InstallState()
            _downloadingVersions.value = _downloadingVersions.value - currentState.versionId
        }
    }

    /**
     * 安装失败/取消后的清理：走与「删除版本」相同的磁盘移除逻辑，
     * 保证半截目录不会残留并把版本名永久占住（下次重装会误报「版本已存在」）。
     */
    private fun cleanupVersion(versionId: String) {
        versionManager.removeVersionFromDisk(versionId)
    }

    /**
     * 版本安装镜像任务：把 installState 的整体进度映射成下载中心的一个独占条目，
     * 让下载小窗像模组下载一样展示版本安装（进度条 = 当前阶段进度，标题 = 当前阶段名）。
     * 小窗里取消任务会联动取消真实安装；安装结束（成功/失败/取消）条目自动移除。
     */
    private fun submitInstallMirrorTask(version: MinecraftVersion, installName: String) {
        val mirrorKey = "version-install:${installName.ifBlank { version.id }}"
        val name = installName.ifBlank { version.id }
        val route = "version_detail/${version.id}?type=${version.type.name.lowercase()}" +
            "&url=${java.net.URLEncoder.encode(version.url, "UTF-8")}"
        DownloadCenter.submit(
            key = mirrorKey,
            title = "安装版本 $name",
            exclusive = true,
            route = route,
            task = { onProgress, isCancelled ->
                try {
                    while (true) {
                        if (isCancelled()) break
                        val st = _installState.value
                        // 安装状态被重置（页面取消/异常清理）：镜像任务随之结束
                        if (st.versionId != version.id) break
                        // 总进度映射为固定总量上报（下载中心按 字节/总量 换算百分比）
                        onProgress(
                            (st.progress.coerceIn(0f, 1f) * 1_000_000f).toLong(),
                            1_000_000L,
                            st.speed
                        )
                        DownloadCenter.updateTitle(mirrorKey, installStageTitle(st, name))
                        when {
                            st.isCompleted -> return@submit true
                            st.isFailed -> return@submit false
                        }
                        kotlinx.coroutines.delay(300)
                    }
                    // 走到这里说明被取消（小窗取消或状态重置）：联动取消真实安装
                    cancelInstall()
                    false
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // 小窗取消任务时协程被直接取消，同样联动取消真实安装
                    cancelInstall()
                    throw e
                }
            }
        )
    }

    /** 安装阶段 → 小窗标题（与 InstallFlowCard 的阶段文案一致） */
    private fun installStageTitle(st: InstallState, name: String): String {
        val stage = when (st.stage) {
            InstallStage.PREPARING -> "准备安装"
            InstallStage.DOWNLOADING_VERSION -> "下载版本信息"
            InstallStage.DOWNLOADING_CLIENT -> "下载游戏客户端"
            InstallStage.DOWNLOADING_LIBRARIES -> "下载依赖库"
            InstallStage.DOWNLOADING_ASSETS -> "下载资源文件"
            InstallStage.EXTRACTING_NATIVES -> "解压原生库"
            InstallStage.COMPLETED -> "安装完成"
            InstallStage.FAILED -> "安装失败"
            else -> "正在安装"
        }
        return "$stage · $name"
    }

    fun downloadVersion(version: MinecraftVersion, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            _downloadingVersions.value = _downloadingVersions.value + version.id

            try {
                versionManager.downloadVersion(version)
                loadLocalVersions()
                onComplete(true)
                // 脚本插件 · onInstanceCreated：新实例已经落盘，此时改配置/记索引都来得及
                runCatching {
                    com.verse.explorer.app.plugin.PluginScriptRunner.runHook(
                        getApplication(),
                        com.verse.explorer.core.plugin.PluginHooks.INSTANCE_CREATED,
                        version.id
                    )
                }
            } catch (e: Exception) {
                onComplete(false)
            } finally {
                _downloadingVersions.value = _downloadingVersions.value - version.id
            }
        }
    }

    /**
     * 删除一个版本，返回是否成功。
     *
     * 只删用户选中的那一个版本，**不再连带删除它继承的基础版本**：
     * base（如 26.3）本身是可独立游玩的版本，而且连带删掉后再安装加载器版本时
     * 会被重新创建并重新下载 40MB 客户端 jar —— 用户看到的现象就是
     * 「删掉的版本又回来了」，还白等一次下载。
     */
    fun deleteVersion(versionId: String): Boolean {
        val ok = versionManager.removeVersionFromDisk(versionId)
        loadLocalVersions()
        return ok
    }


    fun resetInstallState() {
        _installState.value = InstallState()
    }

    /**
     * 标记安装结果已提示：结果弹窗只出现一次，
     * 否则重新进入安装页会立刻再弹一次（真机反馈「错误方式显示弹窗」）。
     */
    fun markInstallResultNotified() {
        val state = _installState.value
        if (state.resultNotified) return
        _installState.value = state.copy(resultNotified = true)
    }

    fun versionIdConflicts(name: String): Boolean {
        return versionManager.versionIdConflicts(name)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    companion object {
        @Volatile
        private var cached: VersionsViewModel? = null

        /**
         * 应用级共享实例：页签切换会销毁整页组合，
         * 若每次重建都新建状态容器，已加载的版本列表会丢失并重新联网加载，
         * 快速来回切换时表现为反复转圈、卡顿。共享同一实例后切回页面直接复用已有数据。
         */
        fun shared(application: Application): VersionsViewModel =
            cached ?: synchronized(this) {
                cached ?: VersionsViewModel(application).also { cached = it }
            }
    }
}
