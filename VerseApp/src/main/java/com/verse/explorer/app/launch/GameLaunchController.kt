package com.verse.explorer.app.launch

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.util.Log
import com.verse.explorer.app.VerseApplication
import com.verse.explorer.core.data.SettingsRepository
import com.verse.explorer.core.data.VersionSettingsRepository
import com.verse.explorer.app.device.VulkanCapabilities
import com.verse.explorer.app.device.VulkanCheckManager
import com.verse.explorer.app.device.VulkanEnsureResult
import com.verse.explorer.app.device.normalizeMcVersion
import com.verse.explorer.app.device.supportFor
import com.verse.explorer.app.ui.VerseLogger
import com.verse.explorer.app.ui.game.GameActivity
import com.verse.explorer.app.util.MemoryLimits
import com.verse.explorer.launcher.renderer.RendererManager
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.java.JavaRuntime
import com.verse.explorer.core.java.JavaRuntimeManager
import com.verse.explorer.core.java.JavaVersion
import com.verse.explorer.core.version.VersionManager
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class LaunchStep(
    val name: String,
    val status: String,
    val icon: String
)

enum class LaunchPhase {
    IDLE, PREPARING, ACCOUNT_CHECK, VERSION_CHECK,
    JAVA_CHECK, FILE_CHECK, BUILD_ARGS, LAUNCHING, FAILED
}

data class LaunchState(
    val phase: LaunchPhase = LaunchPhase.IDLE,
    val steps: List<LaunchStep> = emptyList(),
    val currentStepIndex: Int = -1,
    val message: String = "点击启动开始游戏",
    val isLaunching: Boolean = false,
    val errors: List<String> = emptyList()
)

/**
 * Vulkan 启动前对话框状态（仅当所选渲染器/图形后端需要 Vulkan 时出现）
 * 先询问是否检测，检测完成后弹报告，无论支持与否都允许继续启动
 */
sealed interface VulkanGateDialogState {
    /** 询问用户是否检测设备 Vulkan 支持情况（可忽略并直接启动） */
    data object Ask : VulkanGateDialogState

    /** 检测结果报告 */
    data class Report(
        val capabilities: VulkanCapabilities?,
        val useTurnip: Boolean,
        val supported: Boolean,
        val missingRequired: List<String>,
        val missingOptional: List<String>
    ) : VulkanGateDialogState
}

/** 用户对 Vulkan 对话框的选择 */
enum class VulkanGateDecision { IGNORE, DETECT, CONTINUE, CANCEL }

/** 渲染器超出最高支持版本时的确认对话框（对齐 参考实现 的 UnsupportedRenderer 弹窗） */
data class RendererLimitDialogState(
    val rendererName: String,
    val version: String,
    val displayMax: String
)

class GameLaunchController(private val context: Context) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val settingsRepo = SettingsRepository
    private val gameDir = GameConfig.getGameDir(context)
    private val versionManager = VersionManager(gameDir)

    private val _launchState = MutableStateFlow(LaunchState())
    val launchState: StateFlow<LaunchState> = _launchState.asStateFlow()

    /** 清除上一次启动留下的失败状态（失败弹窗点「重试」时先复位） */
    fun clearLaunchState() {
        if (_launchState.value.isLaunching) return
        _launchState.value = LaunchState()
    }

    private val _vulkanGateDialog = MutableStateFlow<VulkanGateDialogState?>(null)
    /** 启动流程挂起等待的 Vulkan 对话框；非空时 UI 应展示对应对话框 */
    val vulkanGateDialog: StateFlow<VulkanGateDialogState?> = _vulkanGateDialog.asStateFlow()

    private var vulkanDecision: CompletableDeferred<VulkanGateDecision>? = null

    private val _rendererLimitDialog = MutableStateFlow<RendererLimitDialogState?>(null)
    /** 渲染器超出支持上限时挂起等待用户确认的弹窗；非空时 UI 应展示 */
    val rendererLimitDialog: StateFlow<RendererLimitDialogState?> = _rendererLimitDialog.asStateFlow()

    private var rendererLimitDecision: CompletableDeferred<Boolean>? = null

    /** UI：无视风险继续启动 */
    fun rendererLimitContinue() {
        rendererLimitDecision?.complete(true)
    }

    /** UI：取消启动 */
    fun rendererLimitCancel() {
        rendererLimitDecision?.complete(false)
    }

    /** UI：忽略检测，直接启动 */
    fun vulkanGateIgnore() {
        vulkanDecision?.complete(VulkanGateDecision.IGNORE)
    }

    /** UI：开始检测 */
    fun vulkanGateDetect() {
        vulkanDecision?.complete(VulkanGateDecision.DETECT)
    }

    /** UI：看过报告后继续启动 */
    fun vulkanGateContinue() {
        vulkanDecision?.complete(VulkanGateDecision.CONTINUE)
    }

    /** UI：取消启动 */
    fun vulkanGateCancel() {
        vulkanDecision?.complete(VulkanGateDecision.CANCEL)
    }

    fun launchGame(versionId: String?, multiplayerArgs: Map<String, String>? = null) {
        if (_launchState.value.isLaunching) return
        // Rust 版（Horizon）不经过 JVM 管线
        if (com.verse.explorer.app.horizon.HorizonLauncher.isHorizonVersion(versionId)) {
            runCatching { com.verse.explorer.app.horizon.HorizonLauncher.start(context) }
                .onFailure { com.verse.explorer.app.ui.VerseLogger.error("Rust 版启动失败: ${it.message}", "LaunchController") }
            return
        }

        scope.launch {
            _launchState.value = LaunchState(
                phase = LaunchPhase.PREPARING,
                isLaunching = true,
                message = "正在准备启动..."
            )
            VerseLogger.info("开始启动游戏流程", "LaunchController")

            try {
                val phaseSteps = launchCheck(versionId) ?: return@launch
                val (account, version, bestRuntime, javaVersion, javaHome, steps) = phaseSteps

                // 资源文件（assets objects）不完整时直接拦住：半成品实例能起，但没贴图、
                // 没标题背景、语言列表为空（只剩英文），用户只会认为「游戏坏了」。
                val assetIssue = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        com.verse.explorer.core.launch.DependencyChecker(context)
                            .checkAssets(version.id)
                            .firstOrNull { it.status == com.verse.explorer.core.launch.CheckStatus.MISSING }
                    }.getOrNull()
                }
                if (assetIssue != null) {
                    _launchState.value = LaunchState(
                        phase = LaunchPhase.FAILED,
                        isLaunching = false,
                        message = "资源文件不完整",
                        errors = listOf(
                            "${assetIssue.name}：${assetIssue.message}",
                            "这个版本没有安装完，请到「下载 → 已安装版本」里重新安装或补全该版本"
                        )
                    )
                    VerseLogger.info("资源文件不完整，阻止启动: ${assetIssue.name}", "LaunchController")
                    return@launch
                }

                // 库文件缺失/损坏先自动补齐（启动前做一次库完整性检查）：
                // 加载器版本常出现「实例目录在、装载器 jar 没下全」的情况，直接启动会
                // ClassNotFoundException: net.fabricmc.loader.impl.launch.knot.KnotClient
                // （真机反馈 1.21.11 Fabric 秒崩）。补不齐再拦，避免带病启动。
                val libIssues = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        com.verse.explorer.core.launch.DependencyChecker(context)
                            .checkLibraries(version.id)
                            .flatMap { it.subItems }
                            .filter {
                                it.status == com.verse.explorer.core.launch.CheckStatus.MISSING ||
                                    it.status == com.verse.explorer.core.launch.CheckStatus.CORRUPTED
                            }
                    }.getOrDefault(emptyList())
                }
                if (libIssues.isNotEmpty()) {
                    _launchState.value = LaunchState(
                        phase = LaunchPhase.PREPARING,
                        isLaunching = true,
                        message = "正在补全缺失的库文件 (0/${libIssues.size})..."
                    )
                    VerseLogger.info("启动前补全库文件: ${libIssues.size} 个", "LaunchController")
                    val client = com.verse.explorer.core.download.SmartDownloadClient(context)
                    val failed = java.util.concurrent.ConcurrentLinkedQueue<String>()
                    val completed = java.util.concurrent.atomic.AtomicInteger(0)
                    val totalLibs = libIssues.size
                    withContext(kotlinx.coroutines.Dispatchers.IO) {
                        // 对齐 参考实现 批量下载：串行补全 50+ 个小 jar 会让每个文件都等一轮
                        // 连接/重试，整段拖到数分钟；改为文件级并发，完成后回报进度。
                        val semaphore = kotlinx.coroutines.sync.Semaphore(64)
                        kotlinx.coroutines.coroutineScope {
                            libIssues.forEach { item ->
                                launch(kotlinx.coroutines.Dispatchers.IO) {
                                    semaphore.withPermit {
                                        val url = item.downloadUrl.takeIf { it.isNotBlank() } ?: item.mirrorUrl
                                        val path = item.filePath
                                        if (url.isBlank() || path.isNullOrBlank()) {
                                            failed.add("${item.name}（清单里没有下载地址）")
                                        } else {
                                            val r = runCatching {
                                                client.download(
                                                    originalUrl = url,
                                                    targetFile = java.io.File(path),
                                                    // 空白 sha1 不能当哈希用（BMCLAPI/BMCLAPI 清单 清单里是 ""），
                                                    // 否则下载完必然判校验失败、删文件、报错
                                                    expectedSha1 = item.expectedSha1?.takeIf { it.isNotBlank() }
                                                )
                                            }.getOrNull()
                                            if (r == null || r.isFailure) {
                                                val reason = r?.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                                                    ?: if (r == null) "下载客户端异常" else "未知错误"
                                                failed.add("${item.name}（$reason）")
                                                VerseLogger.warn(
                                                    "库下载失败 ${item.name}: $reason <- $url",
                                                    "LaunchController"
                                                )
                                            }
                                        }
                                        val done = completed.incrementAndGet()
                                        _launchState.value = LaunchState(
                                            phase = LaunchPhase.PREPARING,
                                            isLaunching = true,
                                            message = "正在补全缺失的库文件 ($done/$totalLibs)..."
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (failed.isNotEmpty()) {
                        _launchState.value = LaunchState(
                            phase = LaunchPhase.FAILED,
                            isLaunching = false,
                            message = "库文件补全失败",
                            errors = listOf(
                                "以下库文件无法下载：${failed.take(5).joinToString("、")}" +
                                    if (failed.size > 5) " 等 ${failed.size} 个" else "",
                                "镜像与原始地址均已尝试。可换网络后重试，或到「下载 → 已安装版本」里重新安装该版本"
                            )
                        )
                        VerseLogger.warn("库文件补全失败: ${failed.size} 个", "LaunchController")
                        return@launch
                    }
                    VerseLogger.info("库文件补全完成，继续启动", "LaunchController")
                }

                val verSettings = VersionSettingsRepository(context).getVersionSettings(version.id)
                val verIndependent = !verSettings.usesGlobal

                val requestedMaxMemory = if (verIndependent && !verSettings.autoMemory && verSettings.maxMemory > 0) {
                    verSettings.maxMemory
                } else {
                    resolveLaunchMaxMemory(settingsRepo.getMaxMemory(), settingsRepo.getMinMemory())
                }
                // 按设备总内存为系统预留一部分，内存设置不能超过安全上限
                // （把 12GB 等上限直接当 -Xmx 发给 JVM，世界生成时会把整机内存吃满被系统直接杀掉进程）
                val safeMaxMemory = MemoryLimits.maxMemoryForSettings(context)
                val maxMemory = requestedMaxMemory.coerceAtMost(safeMaxMemory)
                if (requestedMaxMemory > safeMaxMemory) {
                    VerseLogger.warn(
                        "最大内存 ${requestedMaxMemory}M 超过设备安全上限 ${safeMaxMemory}M，已按 ${maxMemory}M 启动（为系统预留内存）",
                        "LaunchController"
                    )
                }
                val minMemory = (if (verIndependent && !verSettings.autoMemory && verSettings.minMemory > 0) {
                    verSettings.minMemory
                } else {
                    settingsRepo.getMinMemory()
                }).coerceAtMost(maxMemory)
                val gcType = settingsRepo.getGcType()
                val renderer = resolveRendererForVersion(
                    resolveMinecraftVersionForJudgement(version.id),
                    if (verIndependent && verSettings.renderer.isNotBlank()) verSettings.renderer
                    else settingsRepo.getRenderer()
                )
                // 可配置渲染器（MobileGlues）：启动前把界面上的选择写进驱动读取的配置。
                // 失败只记日志，不能因为配置写不进去就把启动拦下来。
                runCatching {
                    com.verse.explorer.launcher.renderer.config.RendererConfigSupport
                        .writeLaunchConfig(context, renderer, version.id)
                }.onFailure {
                    VerseLogger.warn("渲染器配置写入失败: ${it.message}", "LaunchController")
                }
                val customJvmArgs = if (verIndependent) verSettings.javaArgs else settingsRepo.getCustomJvmArgs()
                val launchMethod = settingsRepo.getLaunchMethod()
                VerseLogger.info(
                    "Java:$javaVersion Mem:${maxMemory}M GC:$gcType Renderer:$renderer " +
                        "VerSetting:${if (verIndependent) "independent" else "global"}",
                    "LaunchController"
                )

                steps[steps.lastIndex] = LaunchStep("构建参数", "完成", "check")
                val finalSteps = steps + LaunchStep("启动游戏", "准备中...", "play")

                _launchState.value = _launchState.value.copy(
                    phase = LaunchPhase.LAUNCHING,
                    steps = finalSteps,
                    currentStepIndex = finalSteps.lastIndex,
                    message = "正在启动 Minecraft..."
                )

                val intent = Intent(context, GameActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra("javaHome", javaHome.absolutePath)
                    putExtra("javaVersion", javaVersion)
                    putExtra("versionId", version.id)
                    putExtra("gameDir", gameDir.absolutePath)
                    putExtra("assetsDir", GameConfig.getAssetsDir(gameDir).absolutePath)
                    putExtra("librariesDir", GameConfig.getLibrariesDir(gameDir).absolutePath)
                    putExtra("nativesDir", GameConfig.getNativesDir(gameDir).absolutePath)
                    putExtra("maxMemory", maxMemory)
                    putExtra("minMemory", minMemory)
                    putExtra("gcType", gcType)
                    putExtra("customJvmArgs", customJvmArgs)
                    putExtra("width", settingsRepo.getGameWidth())
                    putExtra("height", settingsRepo.getGameHeight())
                    putExtra("renderer", renderer)
                    putExtra("launchMethod", launchMethod)
                    putExtra("username", account.username)
                    putExtra("TERRACOTTA_PLAYER", account.username)
                    putExtra("uuid", account.uuid)
                    putExtra("accessToken", if (account.type.name == "OFFLINE") {
                        // 离线账号规范：离线账号每次启动用随机 token，userType 用 msa
                        java.util.UUID.randomUUID().toString().replace("-", "")
                    } else account.accessToken)
                    putExtra("userType", when (account.type.name) {
                        "MICROSOFT" -> "msa"
                        "OFFLINE" -> "msa"
                        "MOJANG" -> "mojang"
                        else -> "mojang"
                    })
                    // 外置登录：把验证服务器 API 根透传给启动链，供 authlib-injector 注入
                    val authlibUrl = if (account.type.name == "AUTHLIB") account.serverUrl else null
                    putExtra("authlibServerUrl", authlibUrl)
                    // 预取 metadata 一起带过去（参考实现/HMCL 的做法）：agent 在启动阶段不再联网拉取，
                    // 拉取失败时它会跳过注入、退回 Mojang 端点，玩家看到的就是「外置账号进不去服务器」。
                    // 取不到就不加该参数，退回旧行为，不让启动变脆。
                    if (!authlibUrl.isNullOrBlank()) {
                        val meta = withTimeoutOrNull(6000) {
                            com.verse.explorer.core.account.AuthlibAuthenticator()
                                .fetchMetadata(authlibUrl)
                        }
                        if (!meta.isNullOrBlank()) {
                            putExtra("authlibPrefetchedMeta", meta)
                        }
                    }
                    if (multiplayerArgs != null) {
                        putExtra("multiplayerMode", true)
                        multiplayerArgs.forEach { (k, v) -> putExtra(k, v) }
                    }
                }

                context.startActivity(intent)

                val allSteps = finalSteps.toMutableList()
                allSteps[allSteps.lastIndex] = LaunchStep("启动游戏", "已启动", "play")
                _launchState.value = _launchState.value.copy(
                    steps = allSteps,
                    isLaunching = false,
                    message = "Minecraft 正在启动..."
                )
                VerseLogger.info("GameActivity 已启动", "LaunchController")

            } catch (e: Exception) {
                Log.e("LaunchController", "启动异常: ${e.message}", e)
                VerseLogger.error("启动异常: ${e.message}", "LaunchController")
                _launchState.value = _launchState.value.copy(
                    phase = LaunchPhase.FAILED,
                    isLaunching = false,
                    message = "启动异常",
                    errors = listOf("系统异常: ${e.message ?: "未知错误"}")
                )
            }
        }
    }

    /**
     * 启动内存分配：autoMemory 模式下按启动时实时可用内存计算建议值，与用户设定的下限取大。
     */
    private fun resolveLaunchMaxMemory(userMax: Int, userMin: Int): Int {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val freeM = (memInfo.availMem / 1048576L).toInt()
            val availableM = freeM - 384
            if (availableM <= 0) {
                userMax
            } else {
                val threshold = 8 * 1024
                val suggested = if (availableM <= threshold) {
                    (availableM * 0.8).toInt()
                } else {
                    ((threshold * 0.8) + (availableM - threshold) * 0.2).toInt()
                }.coerceAtMost(16384)
                val allocated = maxOf(userMax, suggested)
                VerseLogger.info(
                    "内存分配: 用户设定=${userMax}M, 可用=${freeM}M, 建议=${suggested}M, 实际=$allocated M",
                    "LaunchController"
                )
                allocated
            }
        } catch (e: Exception) {
            VerseLogger.warn("内存自动分配失败，使用用户设定值: ${e.message}", "LaunchController")
            userMax
        }
    }

    private suspend fun launchCheck(versionId: String?): PhaseData? {
        val steps = mutableListOf<LaunchStep>()
        val criticalErrors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var stepIdx = 0
        var cachedVersion: com.verse.explorer.core.version.MinecraftVersion? = null
        var cachedAccount: com.verse.explorer.core.account.Account? = null
        var cachedRuntime: JavaRuntime? = null
        var cachedRecommendedJava: com.verse.explorer.core.java.JavaVersion? = null

        val targetVersionId = versionId ?: settingsRepo.getCustomSetting("last_version")

        // ========== 账户验证 ==========
        steps.add(LaunchStep("账户验证", "进行中...", "person"))
        emitState(LaunchPhase.ACCOUNT_CHECK, steps, stepIdx, "正在检查账户状态...")
        delay(200)

        var account = VerseApplication.accountManager.selectedAccount.value
        if (account == null) {
            // 离线模式：未选择账户时自动创建并选中默认离线账户
            account = VerseApplication.accountManager.createOfflineAccount("Player")
            steps[stepIdx] = LaunchStep("账户验证", "自动创建离线账户", "check")
        } else {
            val currentAccount = account!!
            if (currentAccount.type == com.verse.explorer.core.account.AccountType.MICROSOFT &&
                currentAccount.refreshToken.isNotBlank()
            ) {
                steps[stepIdx] = LaunchStep("账户验证", "正在刷新微软令牌...", "person")
                emitState(LaunchPhase.ACCOUNT_CHECK, steps, stepIdx, "正在刷新微软令牌...")
                val refreshResult = VerseApplication.microsoftAuthenticator.refresh(currentAccount.refreshToken)
                if (refreshResult.success && refreshResult.account != null) {
                    val refreshed = refreshResult.account!!
                    account = refreshed.copy(
                        id = currentAccount.id,
                        selected = true,
                        refreshToken = refreshed.refreshToken.ifBlank { currentAccount.refreshToken }
                    )
                    VerseApplication.accountManager.updateAccount(account)
                } else {
                    VerseLogger.warn("微软令牌刷新失败: ${refreshResult.error}", "Launch")
                }
            }
            steps[stepIdx] = LaunchStep("账户验证", "完成 (${account.username})", "check")
        }
        cachedAccount = account
        // 离线名会作为玩家名进入单人服务器；中文/空格/符号会被原版服务端以
        // "Invalid characters in username" 拒绝，启动前给出明确提示而不是进游戏才失败
        account?.let { acc ->
            if (acc.type == com.verse.explorer.core.account.AccountType.OFFLINE &&
                !com.verse.explorer.core.account.AccountManager.isValidOfflineUsername(acc.username)
            ) {
                criticalErrors.add(
                    "离线用户名「${acc.username}」包含中文或特殊字符，单人游戏会拒绝连接。" +
                        "请到账户页重新创建仅含字母、数字、下划线的离线账户"
                )
            }
        }
        emitState(LaunchPhase.ACCOUNT_CHECK, steps, stepIdx, steps[stepIdx].status)

        // ========== 版本解析 ==========
        stepIdx++
        steps.add(LaunchStep("版本解析", "进行中...", "download"))
        emitState(LaunchPhase.VERSION_CHECK, steps, stepIdx, "正在解析版本信息...")
        delay(200)

        if (cachedAccount == null) {
            steps[stepIdx] = LaunchStep("版本解析", "跳过 (未登录)", "skip")
        } else {
            val version = versionManager.getLocalVersions().find { it.id == targetVersionId }
            if (version == null) {
                steps[stepIdx] = LaunchStep("版本解析", "失败", "error")
                criticalErrors.add("未找到游戏版本: $targetVersionId，请先下载版本")
            } else {
                steps[stepIdx] = LaunchStep("版本解析", "完成 (${version.id})", "check")
                cachedVersion = version
                settingsRepo.setCustomSetting("last_version", version.id)
            }
        }
        emitState(LaunchPhase.VERSION_CHECK, steps, stepIdx, steps[stepIdx].status)

        // ========== Java 检查 ==========
        stepIdx++
        steps.add(LaunchStep("Java 检查", "进行中...", "code"))
        emitState(LaunchPhase.JAVA_CHECK, steps, stepIdx, "正在检查 Java 运行时...")

        if (cachedVersion == null) {
            steps[stepIdx] = LaunchStep("Java 检查", "跳过 (前置失败)", "skip")
        } else {
            val rawJsonJavaVer = resolveVersionJsonJavaVersion(cachedVersion.id)
            // 26.2 需要 java-runtime-epsilon (Java 25)；arm64 真机直接使用 JSON 要求的版本。
            // 严格采用版本 JSON 声明的 Java 版本（26.2 -> Java 25 -> jre25）。
            val jsonJavaVer = rawJsonJavaVer
            val recommendedJava = jsonJavaVer?.let { JavaVersion.fromMajorVersion(it) }
                ?: JavaVersion.getRecommended(cachedVersion.id)
            cachedRecommendedJava = recommendedJava
            VerseLogger.info("需要 Java: ${recommendedJava.displayName}", "Launch")

            val installedRuntimes = JavaRuntimeManager.getInstalledRuntimes(context)
            // 找不到时回退自动选择并告警
            val verSettingsForJava = versionId?.let {
                VersionSettingsRepository(context).getVersionSettings(it)
            }
            var bestRuntime: com.verse.explorer.core.java.JavaRuntime? = null
            if (verSettingsForJava != null && !verSettingsForJava.usesGlobal &&
                verSettingsForJava.java != VersionSettingsRepository.JAVA_AUTO
            ) {
                bestRuntime = installedRuntimes.find { it.name == verSettingsForJava.java }
                if (bestRuntime == null) {
                    VerseLogger.warn("定向 Java ${verSettingsForJava.java} 未安装，回退自动选择", "Launch")
                }
            }
            if (bestRuntime == null) {
                bestRuntime = selectBestRuntime(installedRuntimes, recommendedJava.majorVersion)
            }

            if (bestRuntime == null) {
                VerseLogger.warn("JRE ${recommendedJava.displayName} 未安装，尝试自动安装...", "Launch")
                steps[stepIdx] = LaunchStep("Java 检查", "自动安装中...", "download")
                emitState(LaunchPhase.JAVA_CHECK, steps, stepIdx, "正在自动安装 ${recommendedJava.displayName}...")

                val javaKey = when (recommendedJava.majorVersion) {
                    8 -> "java8"; 21 -> "java21"; 25 -> "java25"
                    else -> "java17"
                }
                val result = JavaRuntimeManager.installJre(context, javaKey) { progress ->
                    val status = when {
                        progress.status.name == "COMPLETED" -> "安装完成"
                        progress.status.name.contains("FAILED", ignoreCase = true) -> "安装失败: ${progress.message}"
                        else -> "解压中..."
                    }
                    steps[stepIdx] = LaunchStep("Java 检查", status, if (status == "安装完成") "check" else "download")
                    emitState(LaunchPhase.JAVA_CHECK, steps, stepIdx, progress.message)
                }

                if (result.isSuccess) {
                    val newRuntimes = JavaRuntimeManager.getInstalledRuntimes(context)
                    bestRuntime = selectBestRuntime(newRuntimes, recommendedJava.majorVersion)
                }
            }

            if (bestRuntime == null) {
                steps[stepIdx] = LaunchStep("Java 检查", "失败", "error")
                criticalErrors.add("需要 ${recommendedJava.displayName}+，请先在Java页面安装")
            } else {
                steps[stepIdx] = LaunchStep("Java 检查", "完成 (${bestRuntime.name})", "check")
                cachedRuntime = bestRuntime
            }
        }
        emitState(LaunchPhase.JAVA_CHECK, steps, stepIdx, steps[stepIdx].status)

        // ========== 文件检查 (仅警告，不阻断) ==========
        stepIdx++
        steps.add(LaunchStep("文件检查", "进行中...", "folder"))
        emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, "正在验证游戏文件...")
        delay(200)

        val notCheckGame = versionId?.let {
            val vs = VersionSettingsRepository(context).getVersionSettings(it)
            if (!vs.usesGlobal) vs.notCheckGame else null
        } ?: settingsRepo.getNotCheckGame()
        if (notCheckGame) {
            steps[stepIdx] = LaunchStep("文件检查", "跳过 (未检查)", "skip")
        } else if (cachedVersion == null) {
            steps[stepIdx] = LaunchStep("文件检查", "跳过 (版本缺失)", "skip")
        } else {
            val versionDir = File(gameDir, "versions/${cachedVersion.id}")
            val versionJar = File(versionDir, "${cachedVersion.id}.jar")
            val versionJson = File(versionDir, "${cachedVersion.id}.json")
            val nativesDir = GameConfig.getNativesDir(gameDir)

            val clientOk = (versionJar.exists() && versionJar.length() > 1024) ||
                findInheritedJar(versionDir, gameDir) != null
            val jsonOk = versionJson.exists() && versionJson.length() > 0
            val nativesOk = nativesDir.exists() && (nativesDir.listFiles()?.size ?: 0) > 0

            val problems = mutableListOf<String>()
            if (!clientOk) problems.add("客户端JAR缺失")
            if (!jsonOk) problems.add("版本JSON缺失")
            if (!nativesOk) problems.add("原生库缺失")

            if (problems.isNotEmpty()) {
                steps[stepIdx] = LaunchStep("文件检查", "警告", "warning")
                warnings.addAll(problems)
            } else {
                steps[stepIdx] = LaunchStep("文件检查", "完成", "check")
            }
        }
        emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, steps[stepIdx].status)

        // ========== Vulkan 能力评估 ==========
        // 26.2+（带 Vulkan 后端）的版本，游戏初始化阶段会加载 Vulkan 查询设备能力，
        // 与最终用的渲染器是不是 OpenGL 无关。所以这里对这类版本**一律**先按缓存评估一次
        // （只读缓存、不弹窗、不拦截），目的仅是刷新 vkshim 门控（VulkanCheckManager.needsVulkanShim）：
        // 驱动缺 VK_EXT_vertex_attribute_divisor / fillModeNonSolid 时，不启用 shim 会拿到
        // 缺扩展的系统加载器，调用未实现入口即 NULL 函数指针 → SIGSEGV（退出码 6）。
        // 以前只在「渲染器是 Zink/Freedreno 或后端显式 vulkan」时才评估，走 MobileGlues/OpenGL
        // 的设备因此永远拿不到 shim，26.3 一进游戏就崩。
        if (cachedVersion != null && VulkanCheckManager.hasVulkanBackend(mcVersionOf(cachedVersion.id))) {
            val (useTurnip, driverPath) = vulkanDriverSelection(cachedVersion.id)
            runCatching {
                VulkanCheckManager.ensureSupported(context, mcVersionOf(cachedVersion.id), useTurnip, driverPath)
            }.onFailure {
                VerseLogger.warn("Vulkan 能力评估失败（仅影响 vkshim 门控）: ${it.message}", "Launch")
            }
            VerseLogger.info(
                "Vulkan 能力评估: shim=${VulkanCheckManager.needsVulkanShim}" +
                    "（渲染器判定=${needsVulkanCheck(cachedVersion.id)}）", "Launch"
            )
        }

        // ========== Vulkan 检测（仅当所选渲染器/图形后端需要 Vulkan）==========
        // 需要 Vulkan 的启动方式先询问"是否检测"，检测完成后展示报告，
        // 无论结论是否支持都允许继续启动；选择 OpenGL/GL4ES/MobileGlues 等渲染器时一律不弹窗。
        if (cachedVersion != null && needsVulkanCheck(cachedVersion.id)) {
            stepIdx++
            steps.add(LaunchStep("Vulkan 检查", "进行中...", "code"))
            emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, "正在读取设备 Vulkan 能力...")

            val (useTurnip, driverPath) = vulkanDriverSelection(cachedVersion.id)
            val ensure = VulkanCheckManager.ensureSupported(
                context, mcVersionOf(cachedVersion.id), useTurnip, driverPath
            )
            var continueLaunch = true
            if (ensure == VulkanEnsureResult.SUPPORTED) {
                steps[stepIdx] = LaunchStep("Vulkan 检查", "完成 (已缓存)", "check")
            } else {
                steps[stepIdx] = LaunchStep("Vulkan 检查", "等待确认", "warning")
                emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, "等待确认是否检测 Vulkan 支持")
                when (awaitVulkanDecision(VulkanGateDialogState.Ask)) {
                    VulkanGateDecision.DETECT -> {
                        steps[stepIdx] = LaunchStep("Vulkan 检查", "检测中...", "code")
                        emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, "正在检测设备 Vulkan 支持...")
                        val capabilities = VulkanCheckManager.check(context, useTurnip, driverPath)
                        val support = capabilities?.supportFor(mcVersionOf(cachedVersion.id))
                        val supported = support?.isSupported == true
                        val missingRequired = support?.missingRequired
                            ?.map { it.dependency.name }.orEmpty()
                        val missingOptional = support?.missingOptional
                            ?.map { it.dependency.name }.orEmpty()
                        val decision = awaitVulkanDecision(
                            VulkanGateDialogState.Report(
                                capabilities = capabilities,
                                useTurnip = useTurnip,
                                supported = supported,
                                missingRequired = missingRequired,
                                missingOptional = missingOptional
                            )
                        )
                        continueLaunch = decision != VulkanGateDecision.CANCEL
                        steps[stepIdx] = LaunchStep(
                            "Vulkan 检查",
                            when {
                                capabilities == null -> "跳过 (检测失败)"
                                supported -> "完成 (${capabilities.versionString})"
                                else -> "警告 (缺少必需项)"
                            },
                            if (supported) "check" else "warning"
                        )
                        VerseLogger.info(
                            "Vulkan 检测: supported=$supported, missing=$missingRequired, " +
                                "可选缺失=$missingOptional, 继续启动=$continueLaunch",
                            "LaunchController"
                        )
                    }
                    VulkanGateDecision.IGNORE -> {
                        steps[stepIdx] = LaunchStep("Vulkan 检查", "已忽略", "skip")
                        VerseLogger.info("用户忽略 Vulkan 检测，直接启动", "LaunchController")
                    }
                    else -> continueLaunch = false
                }
            }
            emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, steps[stepIdx].status)
            if (!continueLaunch) {
                VerseLogger.info("用户取消 Vulkan 检测流程，终止本次启动", "LaunchController")
                _launchState.value = LaunchState(
                    phase = LaunchPhase.IDLE,
                    isLaunching = false,
                    message = "已取消启动"
                )
                return null
            }
        }

        // ========== 渲染器支持上限确认 ==========
        // 对齐 参考实现：版本号超过渲染器声明的最高支持版本时先弹窗确认（可坚持使用），
        // 避免用户在 26.3 等超出上限的版本上直接撞上着色器编译失败崩溃。
        if (cachedVersion != null) {
            val resolvedMc = resolveMinecraftVersionForJudgement(cachedVersion.id)
            val vsLimit = VersionSettingsRepository(context).getVersionSettings(cachedVersion.id)
            val selectedRenderer = if (vsLimit.usesGlobal) settingsRepo.getRenderer() else vsLimit.renderer
            val rendererId = resolveRendererForVersion(resolvedMc, selectedRenderer)
            val rendererConfig = RendererManager.getRendererById(context, rendererId)
            val maxVer = rendererConfig?.maxMcVersion
            if (rendererConfig != null && !maxVer.isNullOrBlank() && resolvedMc.isNotBlank() &&
                com.tungsten.fclcore.util.versioning.GameVersionNumber.compare(resolvedMc, maxVer) > 0
            ) {
                val shownMax = rendererConfig.displayMaxMcVersion.ifBlank { maxVer }
                stepIdx++
                steps.add(LaunchStep("渲染器版本", "等待确认", "warning"))
                emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, "渲染器超出支持上限，等待确认")
                val continueLaunch = awaitRendererLimitDecision(
                    RendererLimitDialogState(
                        rendererName = rendererConfig.displayName,
                        version = resolvedMc,
                        displayMax = shownMax
                    )
                )
                if (!continueLaunch) {
                    steps[stepIdx] = LaunchStep("渲染器版本", "已取消", "skip")
                    emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, "已取消启动")
                    VerseLogger.info(
                        "渲染器 $rendererId 超出支持上限（$shownMax），用户取消启动",
                        "LaunchController"
                    )
                    _launchState.value = LaunchState(
                        phase = LaunchPhase.IDLE,
                        isLaunching = false,
                        message = "已取消启动"
                    )
                    return null
                }
                steps[stepIdx] = LaunchStep("渲染器版本", "已确认继续 (超出 $shownMax)", "warning")
                emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, steps[stepIdx].status)
                VerseLogger.warn(
                    "渲染器 $rendererId 最高支持 MC $shownMax（判定上限 $maxVer），" +
                        "用户确认继续启动 $resolvedMc",
                    "LaunchController"
                )
            }
        }

        // ========== 渲染器/模组兼容性（阻断） ==========
        // Sodium 0.6+ 走 GL 3.3 core 管线，GL4ES/Krypton 这类转译层翻不出它的 uint/UBO 着色器，
        // 进世界瞬间管线编译失败 → SIGSEGV（真机：26.2 FO + NGGL4ES，退出码 6）。
        // 这种组合每次必崩，拦在启动前，并给出可执行的换法。
        stepIdx++
        steps.add(LaunchStep("渲染器兼容", "进行中...", "display"))
        emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, "正在检查渲染器与模组兼容性...")
        if (cachedVersion == null) {
            steps[stepIdx] = LaunchStep("渲染器兼容", "跳过 (版本缺失)", "skip")
        } else {
            val checkVersionId = cachedVersion.id
            val vsRender = VersionSettingsRepository(context).getVersionSettings(checkVersionId)
            val rendererId = if (vsRender.usesGlobal) settingsRepo.getRenderer() else vsRender.renderer
            val issue = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    com.verse.explorer.app.game.RendererCompatCheck.check(
                        context, gameDir, checkVersionId, rendererId
                    )
                }.onFailure {
                    VerseLogger.warn("渲染器兼容性检查失败（忽略）: ${it.message}", "LaunchController")
                }.getOrNull()
            }
            if (issue != null) {
                steps[stepIdx] = LaunchStep("渲染器兼容", "不兼容", "error")
                criticalErrors.add(issue.toMessage())
                VerseLogger.error(
                    "渲染器不兼容，阻止启动: renderer=$rendererId version=$checkVersionId", "LaunchController"
                )
            } else {
                steps[stepIdx] = LaunchStep("渲染器兼容", "完成", "check")
            }
        }
        emitState(LaunchPhase.FILE_CHECK, steps, stepIdx, steps[stepIdx].status)

        // ========== 检查汇总 ==========
        if (criticalErrors.isNotEmpty()) {
            _launchState.value = _launchState.value.copy(
                phase = LaunchPhase.FAILED,
                steps = steps,
                currentStepIndex = stepIdx,
                message = "启动检查失败，请修复以下问题后重试",
                isLaunching = false,
                errors = criticalErrors
            )
            VerseLogger.error("启动检查失败: ${criticalErrors.joinToString("; ")}", "LaunchController")
            return null
        }

        // ========== 有警告但继续启动 ==========
        if (warnings.isNotEmpty()) {
            VerseLogger.warn("启动时有文件警告: ${warnings.joinToString(", ")}", "LaunchController")
        }

        // ========== 准备启动 ==========
        stepIdx++
        steps.add(LaunchStep("构建参数", "进行中...", "settings"))
        emitState(LaunchPhase.BUILD_ARGS, steps, stepIdx, "正在生成启动参数...")
        delay(200)
        steps[stepIdx] = LaunchStep("构建参数", "完成", "check")

        return PhaseData(
            cachedAccount!!,
            cachedVersion!!,
            cachedRuntime!!,
            cachedRuntime!!.version,
            cachedRuntime!!.path,
            steps
        )
    }

    fun stopGame() {
        _launchState.value = LaunchState(message = "游戏已停止")
    }

    fun destroy() {
        scope.cancel()
    }


    /**
     * 根据游戏版本自动选择渲染器。
     * GL4ES（ES2 模式）最高支持 MC 1.21.4；26.x 及更高版本引入了
     * glMapBufferRange/持久化缓冲映射等 ES3/GL3 API，ES2 下会
     * "Failed to map buffer"，因此自动切换到 NGGL4ES(ES3)。
     */
    /**
     * 解析用于渲染器判定的真实 Minecraft 版本号。
     * 普通版本直接返回版本 id；整合包版本（id 为整合包名）从版本目录的
     * modpack.json 读取 manifest.dependencies.minecraft（如 "26.2"）。
     */
    private fun resolveMinecraftVersionForJudgement(versionId: String): String {
        val id = versionId.ifBlank { return "" }
        // 版本 id 以数字/字母数字形式出现（"26.2"、"1.21.1"、"1.RV-Pre1"）无需特殊处理
        if (Regex("""^\d""").matches(id)) return id
        try {
            val modpackJson = File(gameDir, "versions/$id/modpack.json")
            if (modpackJson.exists()) {
                val json = com.google.gson.GsonBuilder().create()
                    .fromJson(modpackJson.readText(), com.google.gson.JsonObject::class.java)
                val deps = json.getAsJsonObject("manifest")?.getAsJsonObject("dependencies")
                val mc = deps?.get("minecraft")?.asString
                if (!mc.isNullOrBlank()) {
                    VerseLogger.info("整合包 $id 的 Minecraft 版本: $mc (来自 modpack.json)", "Launch")
                    return mc
                }
            }
        } catch (e: Exception) {
            VerseLogger.warn("解析整合包 Minecraft 版本失败: ${e.message}", "Launch")
        }
        return id
    }

    private fun resolveRendererForVersion(versionId: String, selectedRenderer: String): String {
        // gl4es（ES2，libgl4es_114.so）无法提供，主菜单渲染即 "Failed to map buffer" 崩溃。
        // 其配套 EGL 必须为 ANGLE（libEGL_angle.so/libGLESv2_angle.so），否则落到系统 Mali EGL SIGSEGV。
        // APK 已打包 libng_gl4es.so/libspirv-cross-c-shared.so/libEGL_angle.so/libGLESv2_angle.so。
        if (selectedRenderer.isBlank() || selectedRenderer.equals("gl4es", ignoreCase = true)) {
            if (versionNewerThan(versionId, "1.21.4")) {
                return "nggl4es"
            }
        }
        return selectedRenderer.ifBlank { "gl4es" }
    }

    private fun versionNewerThan(versionId: String, base: String): Boolean {
        try {
            val a = numericPrefix(versionId)
            val b = numericPrefix(base)
            if (a.isNotEmpty() && b.isNotEmpty()) {
                val len = maxOf(a.size, b.size)
                for (i in 0 until len) {
                    val x = if (i < a.size) a[i] else 0
                    val y = if (i < b.size) b[i] else 0
                    if (x != y) return x > y
                }
                return false
            }
        } catch (_: Exception) {}
        return versionId.startsWith("26.") || versionId.startsWith("25.") ||
            versionId.startsWith("24.") || versionId.startsWith("1.22.")
    }

    private fun numericPrefix(v: String): List<Int> {
        val m = Regex("""\d+(\.\d+)*""").find(v) ?: return emptyList()
        return m.value.split(".").mapNotNull { it.toIntOrNull() }
    }

    /** 启动流程挂起，等待 UI 确认是否无视渲染器版本上限继续启动 */
    private suspend fun awaitRendererLimitDecision(state: RendererLimitDialogState): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        rendererLimitDecision = deferred
        _rendererLimitDialog.value = state
        try {
            return deferred.await()
        } finally {
            rendererLimitDecision = null
            _rendererLimitDialog.value = null
        }
    }

    /** 启动流程挂起，等待 UI 对 Vulkan 对话框做出选择 */
    private suspend fun awaitVulkanDecision(state: VulkanGateDialogState): VulkanGateDecision {
        val deferred = CompletableDeferred<VulkanGateDecision>()
        vulkanDecision = deferred
        _vulkanGateDialog.value = state
        try {
            return deferred.await()
        } finally {
            vulkanDecision = null
            _vulkanGateDialog.value = null
        }
    }

    /**
     * 版本实例对应的真实 MC 版本号（"26.2"）。
     * 整合包实例的 id 是包名，直接拿 id 判断 26.x 会永远为假 —— 之前 26.2 的
     * 「Fabulously Optimized」因此跳过了 Vulkan 环境注入，回落到 gl4es OpenGL 3.1。
     */
    private fun mcVersionOf(versionId: String): String {
        return com.verse.explorer.app.game.McVersionResolver.resolve(gameDir, versionId) ?: versionId
    }

    /**
     * 是否需要 Vulkan 检测：仅当版本带 Vulkan 后端（26.2+）且当前启动方式真的走 Vulkan
     * （Zink/Freedreno 渲染器，或图形 API 显式 vulkan）。
     * OpenGL/GL4ES/MobileGlues 等渲染方式一律不检测。
     */
    private fun needsVulkanCheck(versionId: String): Boolean {
        if (!VulkanCheckManager.hasVulkanBackend(mcVersionOf(versionId))) return false
        val vs = VersionSettingsRepository(context).getVersionSettings(versionId)
        val rendererId = if (vs.usesGlobal) settingsRepo.getRenderer() else vs.renderer
        val backend = if (vs.usesGlobal) {
            SettingsRepository.getGraphicsBackend()
        } else vs.graphicsBackend
        val renderer = RendererManager.getRendererById(context, rendererId)
        // MobileGlues 是 GL 实现，OptionsInjector 会强制 opengl 后端，无需 Vulkan 检测
        if (renderer != null && renderer.glName.contains("mobileglues", ignoreCase = true)) {
            return false
        }
        // GL 系渲染器同理：gl4es / Krypton / FPE 只实现 OpenGL，后端由 OptionsInjector
        // 固定成 opengl，弹 Vulkan 检测只会打扰用户
        if (renderer != null && com.verse.explorer.app.game.RendererCompatCheck.isTranslationLayer(renderer)) {
            return false
        }
        val vulkanRenderer = renderer != null && (
            renderer.id.equals("zink", ignoreCase = true) ||
                renderer.id.equals("freedreno", ignoreCase = true) ||
                renderer.glName.contains("zink", ignoreCase = true) ||
                renderer.glName.contains("freedreno", ignoreCase = true) ||
                renderer.pojavRenderer.contains("zink", ignoreCase = true) ||
                renderer.pojavRenderer.contains("freedreno", ignoreCase = true)
            )
        return vulkanRenderer || backend.equals("vulkan", ignoreCase = true)
    }

    /** 当前版本的 Vulkan 驱动选择：返回 (是否使用 Turnip, Turnip 驱动目录) */
    private fun vulkanDriverSelection(versionId: String): Pair<Boolean, String?> {
        val vs = VersionSettingsRepository(context).getVersionSettings(versionId)
        val systemDriver = if (vs.usesGlobal) settingsRepo.getVkDriverSystem() else vs.vkDriverSystem
        return if (systemDriver) {
            false to null
        } else {
            true to context.applicationInfo.nativeLibraryDir
        }
    }

    private fun selectBestRuntime(runtimes: List<JavaRuntime>, requiredVersion: Int): JavaRuntime? {
        val exactMatch = runtimes.find { it.version == requiredVersion }
        if (exactMatch != null) {
            VerseLogger.info("精确匹配Java ${exactMatch.version}", "Launch")
            return exactMatch
        }
        val minHigher = runtimes.filter { it.version >= requiredVersion }.minByOrNull { it.version }
        if (minHigher != null) {
            VerseLogger.info("选择最小兼容Java ${minHigher.version}", "Launch")
            return minHigher
        }
        VerseLogger.warn("无兼容版本 (需要Java $requiredVersion)", "Launch")
        return null
    }

    private fun resolveVersionJsonJavaVersion(versionId: String?): Int? {
        if (versionId.isNullOrEmpty()) return null
        try {
            val versionsRootDir = File(gameDir, "versions")
            var jsonFile = File(versionsRootDir, "$versionId/$versionId.json")
            val resolved = mutableSetOf<String>()

            while (jsonFile.exists() && resolved.add(jsonFile.parentFile?.name ?: "")) {
                val jsonStr = jsonFile.readText()
                val json = com.google.gson.GsonBuilder().create()
                    .fromJson(jsonStr, com.google.gson.JsonObject::class.java)

                val javaVersionObj = json.getAsJsonObject("javaVersion")
                if (javaVersionObj != null) {
                    val majorVersion = javaVersionObj.get("majorVersion")?.asInt
                    if (majorVersion != null && majorVersion > 0) return majorVersion
                }

                val complianceLevel = json.get("complianceLevel")?.asInt
                if (complianceLevel != null && complianceLevel > 0) return complianceLevel

                val inheritsFrom = json.get("inheritsFrom")?.asString
                if (inheritsFrom.isNullOrEmpty() || inheritsFrom == versionId) break
                jsonFile = File(versionsRootDir, "$inheritsFrom/$inheritsFrom.json")
            }
        } catch (e: Exception) {
            VerseLogger.error("解析版本JSON继承链失败: ${e.message}", "Launch")
        }
        return null
    }

    private fun findInheritedJar(versionDir: File, gameDir: File): File? {
        val jsonFile = File(versionDir, "${versionDir.name}.json")
        if (!jsonFile.exists()) return null
        try {
            val jsonText = jsonFile.readText()
            val jarMatch = Regex("\"jar\"\\s*:\\s*\"([^\"]+)\"").find(jsonText)
            val inheritMatch = Regex("\"inheritsFrom\"\\s*:\\s*\"([^\"]+)\"").find(jsonText)
            val parentId = jarMatch?.groupValues?.get(1) ?: inheritMatch?.groupValues?.get(1)
            if (parentId != null) {
                val parentDir = File(gameDir, "versions/$parentId")
                val parentJar = File(parentDir, "$parentId.jar")
                if (parentJar.exists() && parentJar.length() > 1024) return parentJar
            }
        } catch (_: Exception) {}
        return null
    }

    private fun emitState(phase: LaunchPhase, steps: List<LaunchStep>, idx: Int, msg: String) {
        _launchState.value = _launchState.value.copy(
            phase = phase,
            steps = steps.toList(),
            currentStepIndex = idx,
            message = msg
        )
    }

    private data class PhaseData(
        val account: com.verse.explorer.core.account.Account,
        val version: com.verse.explorer.core.version.MinecraftVersion,
        val runtime: JavaRuntime,
        val javaVersion: Int,
        val javaHome: File,
        val steps: MutableList<LaunchStep>
    )
}