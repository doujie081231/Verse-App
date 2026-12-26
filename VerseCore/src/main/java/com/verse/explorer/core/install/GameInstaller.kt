package com.verse.explorer.core.install

import android.content.Context
import android.os.Build
import android.util.Log
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.download.DownloadManager
import com.verse.explorer.core.download.MirrorSourceManager
import com.verse.explorer.core.download.SmartDownloadClient
import com.verse.explorer.core.version.MinecraftVersion
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream

data class InstallProgress(
    val stage: InstallStage,
    val message: String,
    val progress: Float = 0f,
    val currentFile: String = "",
    val mirrorName: String = "",
    val speed: Long = 0L,
    val downloaded: Long = 0L,
    val totalBytes: Long = 0L
)

enum class InstallStage {
    PREPARING,
    DOWNLOADING_VERSION,
    DOWNLOADING_CLIENT,
    DOWNLOADING_LIBRARIES,
    DOWNLOADING_ASSETS,
    EXTRACTING_NATIVES,
    COMPLETED,
    FAILED
}

class GameInstaller(private val context: Context) {

    private val gameDir = GameConfig.getGameDir(context)
    private val versionsDir = GameConfig.getVersionsDir(gameDir)
    private val librariesDir = GameConfig.getLibrariesDir(gameDir)
    private val assetsDir = GameConfig.getAssetsDir(gameDir)
    private val nativesDir = GameConfig.getNativesDir(gameDir)

    private val downloadManager = DownloadManager()
    private val gson = GsonBuilder().setLenient().serializeNulls().create()

    // 智能混合下载客户端：小文件竞速、大文件测速分块、低速换源、镜像熔断
    private val smartClient = SmartDownloadClient(context = context)

    // 专用于 assets 小文件下载的快速客户端（源不可达时快速失败换源，不占住并发窗口）。
    //  - 固定 HTTP/1.1：与 SmartDownloadClient.defaultClient() 一致。此前继承
    //    downloadManager.httpClient 的默认协议（含 h2），而部分镜像/CDN 的 h2 协商
    //    会失败（"Required SETTINGS preface not received"），每个小文件都要多跑一轮
    //    失败重试，资源阶段整体退化。OkHttp 的 BridgeInterceptor 会自动完成
    //    ZL2 Fetcher 手动做的 gzip 协商与解压，故不显式设置 Accept-Encoding。
    //  - 超时严格对齐 ZL2 Fetcher.TIMEOUT_MILLIS = 10_000（connect 与 read 都是 10s），
    //    且不设 callTimeout（ZL2 没有「整个调用」上限）。此前 readTimeout=30s，
    //    配合 5 次重试，一个 502 镜像节点最多要烧 150s，ZL2 只需 50s。
    //  - 关闭 OkHttp 的 retryOnConnectionFailure：ZL2 的 HttpURLConnection 没有隐式重试，
    //    重试完全由 Fetcher.downloadCandidate 的 5 次循环控制；OkHttp 默认的隐式重试
    //    会在连接失败时再叠一层，把每个坏源的等待放大。
    //  - Dispatcher 每 host 并发显式放开：OkHttp 默认每 host 仅 5 个连接。
    private val fastHttpClient = downloadManager.httpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .protocols(listOf(Protocol.HTTP_1_1))
        .dispatcher(okhttp3.Dispatcher().apply {
            maxRequests = 256
            maxRequestsPerHost = 128
        })
        .dns(SmartDownloadClient.ipv4Only())
        .build()

    // 版本信息（manifest / 版本 JSON）专用客户端：8s 连接/读取超时快速失败，逐镜像轮换不卡安装流程；
    // IPv4-only DNS 避免部分手机 AAAA 优先时先挂满 connect 超时才回退
    private val metaHttpClient = downloadManager.httpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .dns(SmartDownloadClient.ipv4Only())
        .build()

    private val isArm64 = Build.SUPPORTED_ABIS.contains("arm64-v8a")
    private val isArm32 = Build.SUPPORTED_ABIS.contains("armeabi-v7a")

    /** 单个候选源的重试次数 */
    private val sourceRetry = 5

    /** 单源重试间隔 */
    private val retryBackoffMs = 200L

    // 全局下载聚合：各阶段实时累计已下载字节与速度（供进度 UI 显示）
    private val downloadAgg = DownloadAggregator()

    /**
     * assets 文件级并发，对齐 ZL2 `MinecraftDownloader.DEFAULT_DOWNLOAD_THREADS = 64`
     * 与 `BatchDownloader.DEFAULT_MAX_CONNECTIONS = 64`。
     * 此前设 128：Dispatchers.IO 默认并行度只有 64，多出的 64 个协程拿到 Semaphore
     * 许可后仍排在 IO 线程池队列里空占窗口，实际并发并未提升，反而挡住后续任务。
     */
    private val concurrentAssets = 64

    /**
     * 整批零成功时，连续多少个资源彻底失败判定为系统性故障
     * （对齐 ZL2 `BatchDownloader.SYSTEMIC_FAILURE_LIMIT`）
     */
    private val systemicFailureLimit = 5

    @Volatile
    var cancelled = false

    fun cancel() {
        cancelled = true
    }

    private fun checkCancelled() {
        if (cancelled) throw CancelledInstallException()
    }

    class CancelledInstallException : Exception("安装已取消")

    /** 单次请求返回的 HTTP 状态码：4xx 表示该源没有此文件，直接换源而不是重试 */
    private class HttpStatusException(val code: Int, url: String) : Exception("HTTP $code: $url")

    /** 对齐 ZL2 `DownloadTask`：候选源之外，sha1 与 size 一并进入任务规格 */
    private data class AssetSpec(
        val url: String,
        val target: File,
        val sha1: String?,
        val size: Long
    )

    /**
     * 对齐 ZL2 `DownloadStats`：热路径只有原子字节加法，速率用 1 秒采样窗口
     * （ZL2 `SAMPLE_INTERVAL_NANOS`）统一刷新，并对采样过程加锁。
     * 旧实现在 128 路并发下各自无同步地写 lastTime/lastBytes，互相覆盖导致
     * 速率读数失真；按 key 换算增量的方式保留，以兼容其它阶段的累计值上报。
     */
    private class DownloadAggregator {
        private val lastByKey = ConcurrentHashMap<String, Long>()
        private val bytesNow = AtomicLong()

        @Volatile var speed: Long = 0L; private set
        @Volatile var downloaded: Long = 0L; private set

        private var blockStartNanos = System.nanoTime()
        private var blockStartBytes = 0L

        fun reset() {
            lastByKey.clear()
            bytesNow.set(0L)
            downloaded = 0L
            speed = 0L
            blockStartNanos = System.nanoTime()
            blockStartBytes = 0L
        }

        /** 各阶段上报「单文件累计已下载量」，换算成真实增量后累加 */
        fun report(key: String, fileDownloaded: Long) {
            val last = lastByKey.put(key, fileDownloaded) ?: 0L
            if (fileDownloaded <= last) return
            val total = bytesNow.addAndGet(fileDownloaded - last)
            downloaded = total
            refreshSpeed(total)
        }

        @Synchronized
        private fun refreshSpeed(total: Long) {
            val now = System.nanoTime()
            val elapsed = now - blockStartNanos
            if (elapsed < 1_000_000_000L) return
            speed = ((total - blockStartBytes) * 1_000_000_000L / elapsed).coerceAtLeast(0L)
            blockStartNanos = now
            blockStartBytes = total
        }
    }

    suspend fun installVersion(
        version: MinecraftVersion,
        installName: String = version.id,
        loaderType: String? = null,
        loaderVersion: String? = null,
        extraMods: List<ExtraModFile> = emptyList(),
        progressCallback: (InstallProgress) -> Unit
    ): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                com.verse.explorer.core.log.DownloadLog.version(
                    "开始安装版本: ${version.id} (实例=$installName, 加载器=${loaderType ?: "无"}${loaderVersion?.let { "/$it" } ?: ""})"
                )
                progressCallback(InstallProgress(InstallStage.PREPARING, "准备安装..."))

                // 原版基础版本永远落盘真实 MC 版本号目录，加载器版本由安装器生成独立 id。
                // 带加载器安装时，基础原版固定写入 versions/<version.id>/（可跨实例复用，
                // 已存在则整个下载阶段按文件级 SHA 校验跳过），加载器版本 id = 命名弹窗的
                // 仅原版安装时实例名即版本目录名：json 的 id/jar 与 JAR 文件名同步写回，
                // 否则 getVersion 会因目录名与 json id 不一致报 'xxx does not exist'。
                val installId = installName.ifBlank { version.id }
                val baseId = if (loaderType.isNullOrBlank() || loaderVersion.isNullOrBlank()) installId else version.id
                val versionDir = File(versionsDir, baseId)
                if (!versionDir.exists()) versionDir.mkdirs()

                val versionJsonFile = File(versionDir, "$baseId.json")
                var versionJson: JsonObject? = if (versionJsonFile.exists()) {
                    try { gson.fromJson(versionJsonFile.readText(), JsonObject::class.java) } catch (_: Exception) { null }
                } else null

                if (versionJson == null) {
                    progressCallback(InstallProgress(InstallStage.DOWNLOADING_VERSION, "下载版本信息...", 0.02f))
                    var lastError: Exception? = null
                    val failedMirrors = mutableListOf<String>()
                    for (mirrorIndex in GameConfig.MOJANG_MIRRORS.indices) {
                        try {
                            val mirror = GameConfig.MOJANG_MIRRORS[mirrorIndex]
                            progressCallback(InstallProgress(
                                InstallStage.DOWNLOADING_VERSION,
                                "从 ${mirror.name} 获取版本信息...",
                                0.03f,
                                mirrorName = mirror.name
                            ))
                            versionJson = downloadVersionJson(version.id, mirrorIndex)
                            if (versionJson != null) {
                                // 否则 getVersion(baseId) 找不到 '<baseId>.json' 报不存在
                                // （原版自定义名安装时为实例名；带加载器时为真实 MC 版本号，值不变）。
                                versionJson.addProperty("id", baseId)
                                versionJson.addProperty("jar", baseId)
                                versionJsonFile.writeText(versionJson.toString())
                                Log.d("GameInstaller", "Version JSON downloaded from ${mirror.name}")
                                break
                            } else {
                                failedMirrors.add(mirror.name)
                                Log.w("GameInstaller", "Version JSON from ${mirror.name} returned null")
                            }
                        } catch (e: Exception) {
                            Log.w("GameInstaller", "Version JSON from mirror ${mirrorIndex}: ${e.message}")
                            lastError = e
                            failedMirrors.add(GameConfig.MOJANG_MIRRORS.getOrNull(mirrorIndex)?.name ?: "mirror$mirrorIndex")
                        }
                    }
                    if (versionJson == null) {
                        val errorMsg = "下载版本信息失败: 所有镜像源均失败 (尝试了: ${failedMirrors.joinToString()})"
                        Log.e("GameInstaller", errorMsg)
                        com.verse.explorer.core.log.DownloadLog.version(errorMsg)
                        progressCallback(InstallProgress(InstallStage.FAILED, errorMsg))
                        return@withContext false
                    }
                }

                val downloadsBlock = versionJson.get("downloads")?.asJsonObject

                checkCancelled()
                downloadAgg.reset()
                progressCallback(InstallProgress(InstallStage.DOWNLOADING_CLIENT, "下载游戏客户端...", 0.05f))

                val clientDownload = downloadsBlock?.get("client")?.asJsonObject
                if (clientDownload != null) {
                    val clientUrl = clientDownload.get("url")?.asString
                    val clientSize = clientDownload.get("size")?.asLong ?: 0L
                    val clientSha1 = clientDownload.get("sha1")?.asString
                    val clientJar = File(versionDir, "$baseId.jar")

                    if (clientUrl != null) {
                        val needDownload = !clientJar.exists() || clientJar.length() < 1024 ||
                            (clientSize > 0 && clientJar.length() != clientSize) ||
                            (clientSha1 != null && try { InstallFileUtils.calculateSHA1(clientJar).lowercase() != clientSha1.lowercase() } catch (_: Exception) { true })

                        if (needDownload) {
                            // 智能混合下载：自动测速选最快源 + 分块并发 + 低速换源
                            val result = smartClient.download(
                                originalUrl = clientUrl,
                                targetFile = clientJar,
                                expectedSha1 = clientSha1,
                                knownSize = clientSize,
                                isCancelled = { cancelled }
                            ) { progress ->
                                val p = if (progress.total > 0) progress.downloaded.toFloat() / progress.total else 0f
                                val sizeStr = InstallFileUtils.formatSize(progress.downloaded) + "/" + InstallFileUtils.formatSize(progress.total)
                                val msg = "下载中 $sizeStr (${MirrorSourceManager.getSourceLabel(MirrorSourceManager.getCurrentSource(context))})"
                                progressCallback(InstallProgress(
                                    InstallStage.DOWNLOADING_CLIENT, msg, 0.05f + p * 0.15f,
                                    "$baseId.jar", progress.mirrorName,
                                    speed = progress.speed, downloaded = progress.downloaded, totalBytes = progress.total
                                ))
                            }
                            if (result.isFailure) {
                                Log.e("GameInstaller", "Client jar smart download failed: ${result.exceptionOrNull()?.message}")
                                throw result.exceptionOrNull() ?: Exception("客户端 JAR 下载失败")
                            }
                        }
                    }
                }

                val validLibraries = LibraryFilter.filterValidLibraries(versionJson)
                val totalLibs = validLibraries.size

                checkCancelled()
                progressCallback(InstallProgress(InstallStage.DOWNLOADING_LIBRARIES, "下载库文件 (0/$totalLibs)...", 0.2f))

                // 收集缺失库：保留原始 URL，由 SmartDownloadClient 自动多源选择
                val missingLibs = mutableListOf<Triple<String, String, String?>>()
                validLibraries.forEach { lib ->
                    val artifact = lib.get("artifact")?.asJsonObject ?: return@forEach
                    val libPath = artifact.get("path")?.asString ?: return@forEach
                    val libUrl = artifact.get("url")?.asString ?: return@forEach
                    val libSha1 = artifact.get("sha1")?.asString
                    val libSize = artifact.get("size")?.asLong ?: -1L
                    val libFile = File(librariesDir, libPath)
                    // 已存在的文件必须与清单校验一致：被取消的下载会留下半截 jar，
                    // 只判断存在性会让它永远跳过，直到启动时 zip END header not found
                    if (InstallFileUtils.libraryNeedsDownload(libFile, libSha1, libSize)) {
                        missingLibs.add(Triple(libUrl, libPath, libSha1))
                    }
                }

                Log.d("GameInstaller", "Downloading ${missingLibs.size}/$totalLibs missing libraries (32 threads, smart)")

                val completedCounter = java.util.concurrent.atomic.AtomicInteger(0)
                // 失败必须让安装失败：否则界面显示「安装完成」，玩家启动时才崩在
                // 类加载阶段（如缺 netty-common 导致 NoClassDefFoundError）
                val failedLibs = java.util.concurrent.ConcurrentLinkedQueue<Triple<String, String, String?>>()
                // 滑动并发（替代 32 个一批的批栅栏）：批栅栏下一个慢源（如镜像限速
                // 2 分钟的库）会冻结整批的进度计数、并让下一批 32 个库全部空等，
                // 用户看到的就是「卡在下载依赖库」。信号量只限并发数，完成一个
                // 立即计数+放行下一个，进度持续推进。
                val libSemaphore = kotlinx.coroutines.sync.Semaphore(32)
                coroutineScope {
                    missingLibs.map { (url, path, sha1) ->
                        async {
                            libSemaphore.withPermit {
                                val libFile = File(librariesDir, path)
                                try {
                                    val result = smartClient.download(
                                        originalUrl = url,
                                        targetFile = libFile,
                                        expectedSha1 = sha1,
                                        isCancelled = { cancelled }
                                    ) { p -> downloadAgg.report(path, p.downloaded) }
                                    if (result.isFailure) {
                                        Log.w("GameInstaller", "Lib failed: $path - ${result.exceptionOrNull()?.message}")
                                        failedLibs.add(Triple(url, path, sha1))
                                    }
                                } catch (e: Exception) {
                                    Log.w("GameInstaller", "Lib failed: $path - ${e.message}")
                                    failedLibs.add(Triple(url, path, sha1))
                                }
                                val done = completedCounter.incrementAndGet()
                                emitProgressThrottled(force = done == missingLibs.size) {
                                    progressCallback(InstallProgress(
                                        InstallStage.DOWNLOADING_LIBRARIES,
                                        "下载库文件 ($done/${missingLibs.size})...",
                                        0.2f + (0.40f * done / missingLibs.size.coerceAtLeast(1)),
                                        "智能混合下载",
                                        speed = downloadAgg.speed,
                                        downloaded = downloadAgg.downloaded
                                    ))
                                }
                            }
                        }
                    }.forEach { it.await() }
                }

                checkCancelled()
                // 镜像波动（瞬时 5xx/超时/SHA1 校验失败）会让个别库单次下载失败，
                // 与 FCL 一致做一次补下载，避免整个安装因此中断
                if (failedLibs.isNotEmpty()) {
                    val retryList = failedLibs.toList()
                    failedLibs.clear()
                    retryList.forEach { (url, path, sha1) ->
                        checkCancelled()
                        val libFile = File(librariesDir, path)
                        val result = runCatching {
                            smartClient.download(
                                originalUrl = url,
                                targetFile = libFile,
                                expectedSha1 = sha1,
                                isCancelled = { cancelled }
                            ) { p -> downloadAgg.report(path, p.downloaded) }
                        }.getOrNull()
                        if (result == null || result.isFailure) {
                            Log.w("GameInstaller", "Lib retry failed: $path")
                            failedLibs.add(Triple(url, path, sha1))
                        }
                    }
                }

                if (failedLibs.isNotEmpty()) {
                    val sample = failedLibs.take(3).joinToString("、") { File(it.second).name }
                    val more = if (failedLibs.size > 3) " 等" else ""
                    throw java.io.IOException("${failedLibs.size} 个库文件下载失败：$sample$more，请重试安装")
                }

                progressCallback(InstallProgress(InstallStage.DOWNLOADING_LIBRARIES, "下载原生库文件...", 0.60f))
                com.verse.explorer.core.log.DownloadLog.write("version", "阶段: 原生库下载开始")
                downloadNativeClassifiers(versionJson) { p, msg, speed, downloaded ->
                    progressCallback(InstallProgress(InstallStage.DOWNLOADING_LIBRARIES, msg, 0.60f + p * 0.05f, speed = speed, downloaded = downloaded))
                }
                com.verse.explorer.core.log.DownloadLog.write("version", "阶段: 原生库下载完成")
                checkCancelled()

                val assetIndex = versionJson.get("assetIndex")?.asJsonObject
                if (assetIndex != null) {
                    val assetId = assetIndex.get("id")?.asString ?: version.id
                    val assetUrl = assetIndex.get("url")?.asString
                    val assetSha1 = assetIndex.get("sha1")?.asString
                    val assetSize = assetIndex.get("size")?.asLong ?: -1L
                    val assetFile = File(assetsDir, "indexes/$assetId.json")

                    // 已存在也要校验：下载被中断/取消会在目标路径留下半截 json，
                    // 只判 exists() 会永久跳过重下，之后每次安装都在解析时报
                    // Gson「Unterminated string ... $.objects...」而失败
                    if (assetUrl != null && assetIndexBroken(assetFile, assetSha1, assetSize)) {
                        assetFile.delete()
                        com.verse.explorer.core.log.DownloadLog.write("version", "阶段: 资源索引重新下载")
                        downloadAssetIndex(smartClient, assetUrl, assetFile, assetSha1) { p, progress ->
                            progressCallback(InstallProgress(
                                InstallStage.DOWNLOADING_ASSETS,
                                "下载资源索引... (${MirrorSourceManager.getSourceLabel(MirrorSourceManager.getCurrentSource(context))})",
                                0.65f + p * 0.03f,
                                assetFile.name,
                                progress.mirrorName,
                                speed = progress.speed,
                                downloaded = progress.downloaded,
                                totalBytes = progress.total
                            ))
                        }
                    }

                    if (assetFile.exists()) {
                        progressCallback(InstallProgress(InstallStage.DOWNLOADING_ASSETS, "解析资源列表...", 0.68f))
                        com.verse.explorer.core.log.DownloadLog.write("version", "阶段: 资源索引解析开始")

                        val assetIndexData = parseAssetIndexOrRedownload(
                            assetFile, assetSha1, assetUrl, smartClient
                        )
                        com.verse.explorer.core.log.DownloadLog.write("version", "阶段: 资源索引解析完成")
                        val objects = assetIndexData.get("objects")?.asJsonObject

                        if (objects != null) {
                            val entries = objects.entrySet().toList()
                            val totalAssets = entries.size

                            // 对齐 ZL2 `BaseMinecraftDownloader.loadAssetsDownload()`：
                            // 每个 object 连同 hash(sha1) 与 size 一起进入任务规格，
                            // 候选源由 MirrorSourceManager 按 ZL2 orderCandidates 生成。
                            val missingAssets = mutableListOf<AssetSpec>()
                            entries.forEach { entry ->
                                val obj = entry.value.asJsonObject
                                val hash = obj.get("hash")?.asString ?: return@forEach
                                val size = obj.get("size")?.asLong ?: -1L
                                val subDir = hash.substring(0, 2)
                                val assetPath = File(assetsDir, "objects/$subDir/$hash")
                                if (!assetPath.exists() || assetPath.length() == 0L) {
                                    missingAssets.add(
                                        AssetSpec(
                                            url = "https://resources.download.minecraft.net/$subDir/$hash",
                                            target = assetPath,
                                            sha1 = hash,
                                            size = size
                                        )
                                    )
                                }
                            }

                            Log.d("GameInstaller", "Downloading ${missingAssets.size}/$totalAssets missing assets (ZL2 BatchDownloader-style, $concurrentAssets connections)")
                            com.verse.explorer.core.log.DownloadLog.write(
                                "version",
                                "阶段: 资源下载开始（待下载 ${missingAssets.size}，并发 $concurrentAssets，2 候选源）"
                            )

                            // 始终保持 concurrentAssets 个活跃下载，一个完成立即补下一个，
                            // 避免慢文件拖住整批导致"下一下卡一下"。
                            downloadAssetsSlidingWindow(missingAssets) { completed, total ->
                                if (completed % 200 == 0 || completed == total) {
                                    com.verse.explorer.core.log.DownloadLog.write(
                                        "version",
                                        "资源进度: ${completed}/${total}"
                                    )
                                }
                                emitProgressThrottled(force = completed == total) {
                                    val progress = 0.68f + (0.22f * completed / total.coerceAtLeast(1))
                                    progressCallback(InstallProgress(
                                        InstallStage.DOWNLOADING_ASSETS,
                                        "下载资源 ($completed/$total)...",
                                        progress,
                                        "智能混合下载",
                                        speed = downloadAgg.speed,
                                        downloaded = downloadAgg.downloaded
                                    ))
                                }
                            }
                        }
                    }
                }

                com.verse.explorer.core.log.DownloadLog.write("version", "阶段: 资源下载完成，开始提取原生库")
                progressCallback(InstallProgress(InstallStage.EXTRACTING_NATIVES, "提取原生库...", 0.90f))
                extractNatives(versionJson)

                if (!loaderType.isNullOrBlank() && !loaderVersion.isNullOrBlank()) {
                    checkCancelled()
                    progressCallback(InstallProgress(
                        InstallStage.DOWNLOADING_LIBRARIES,
                        "安装 $loaderType $loaderVersion...",
                        0.92f
                    ))
                    val loaderResult = com.verse.explorer.core.install.loader.FclLoaderInstaller.installFcl(
                        gameDir = gameDir,
                        versionId = version.id,
                        loaderType = loaderType,
                        loaderVersion = loaderVersion,
                        baseVersionId = baseId,
                        newVersionId = installId,
                        progress = { message, p ->
                            progressCallback(InstallProgress(
                                InstallStage.DOWNLOADING_LIBRARIES,
                                message,
                                0.92f + 0.06f * p.coerceIn(0f, 1f)
                            ))
                        }
                    )
                    loaderResult.getOrThrow()
                    progressCallback(InstallProgress(InstallStage.DOWNLOADING_LIBRARIES, "$loaderType 安装完成", 0.98f))
                }

                // 附加模组（如 Fabric API）：与 ZL2 一致，下载到本实例的 mods 目录。
                // 目录判定复用启动链路同一套隔离语义（usesGlobal || isolateGameDir → versions/<id>/mods）。
                if (extraMods.isNotEmpty()) {
                    val isolated = runCatching {
                        val s = com.verse.explorer.core.data.VersionSettingsRepository(context)
                            .getVersionSettings(installId)
                        s.usesGlobal || s.isolateGameDir
                    }.getOrDefault(true)
                    val modsDir = if (isolated) File(File(versionsDir, installId), "mods") else File(gameDir, "mods")
                    modsDir.mkdirs()
                    extraMods.forEachIndexed { index, mod ->
                        checkCancelled()
                        val label = mod.label.ifBlank { mod.fileName }
                        progressCallback(InstallProgress(
                            InstallStage.DOWNLOADING_LIBRARIES,
                            "下载 $label...",
                            0.98f,
                            currentFile = mod.fileName
                        ))
                        val target = File(modsDir, mod.fileName)
                        try {
                            downloadFileWithProgress(
                                url = mod.url,
                                targetFile = target,
                                expectedSha1 = mod.sha1.takeIf { it.isNotBlank() }
                            ) { p, message ->
                                progressCallback(InstallProgress(
                                    InstallStage.DOWNLOADING_LIBRARIES,
                                    "$label $message",
                                    0.98f + 0.015f * ((index + p.coerceIn(0f, 1f)) / extraMods.size),
                                    currentFile = mod.fileName
                                ))
                            }
                            com.verse.explorer.core.log.DownloadLog.version("附加模组已安装: $label -> ${target.absolutePath}")
                        } catch (e: Exception) {
                            // 附加模组失败不回滚整个版本：实例本体可用，用户可手动补装
                            com.verse.explorer.core.log.DownloadLog.version(
                                "附加模组下载失败: $label — ${e.javaClass.simpleName}: ${e.message}"
                            )
                            Log.w("GameInstaller", "extra mod failed: $label", e)
                        }
                    }
                }

                // 落盘校验：目录/权限异常时下载阶段可能全部「成功」但文件没留在磁盘上，
                // 旧实现照样报「安装完成」，玩家回到主页却看不到版本（反馈里的「目录里只有一个 versions」）。
                // 与其显示成功，不如明确失败并给出可操作的原因。
                val finalId = installId
                val finalDir = File(versionsDir, finalId)
                val finalJson = File(finalDir, "$finalId.json")
                if (!finalJson.isFile) {
                    val msg = "安装未写入磁盘：${finalJson.absolutePath} 不存在（请检查游戏目录是否可写）"
                    com.verse.explorer.core.log.DownloadLog.version(msg)
                    progressCallback(InstallProgress(InstallStage.FAILED, msg))
                    return@withContext false
                }

                progressCallback(InstallProgress(InstallStage.COMPLETED, "安装完成", 1f))
                com.verse.explorer.core.log.DownloadLog.version("安装完成: $installName")
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 协程取消必须原样抛出，交给上层（installJob.cancel）处理，不能被当成普通下载失败吞掉
                throw e
            } catch (e: CancelledInstallException) {
                Log.i("GameInstaller", "Install cancelled by user")
                com.verse.explorer.core.log.DownloadLog.version("安装取消: ${version.id}")
                progressCallback(InstallProgress(InstallStage.FAILED, "已取消下载"))
                false
            } catch (e: Exception) {
                if (cancelled) {
                    Log.i("GameInstaller", "Install cancelled (download aborted)")
                    com.verse.explorer.core.log.DownloadLog.version("安装取消（下载中止）: ${version.id}")
                    progressCallback(InstallProgress(InstallStage.FAILED, "已取消下载"))
                } else {
                    Log.e("GameInstaller", "Install failed: ${e.message}", e)
                    com.verse.explorer.core.log.DownloadLog.version("安装失败: ${version.id} — ${e.javaClass.simpleName}: ${e.message}")
                    progressCallback(InstallProgress(InstallStage.FAILED, "安装失败: ${e.message}"))
                }
                false
            }
        }
    }

    /**
     * 单个镜像源内重试 sourceRetry 次、间隔 retryBackoffMs（对齐 ZL2 Fetcher：
     * 4xx 视为该源没有此版本立即换源，其余错误重试同一源）。
     */
    private suspend fun downloadVersionJson(versionId: String, mirrorIndex: Int): JsonObject? {
        val mirror = GameConfig.MOJANG_MIRRORS.getOrNull(mirrorIndex) ?: return null
        var lastError: Exception? = null
        for (attempt in 0 until sourceRetry) {
            if (cancelled) return null
            try {
                val json = downloadVersionJsonOnce(versionId, mirrorIndex)
                if (json != null) return json
                // 源明确返回 4xx / 清单中无此版本：不再重试
                return null
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                lastError = e
                Log.w("GameInstaller", "Version JSON ${mirror.name} attempt ${attempt + 1}/$sourceRetry failed: ${e.message}")
                if (attempt + 1 < sourceRetry) delay(retryBackoffMs)
            }
        }
        throw lastError ?: IOException("下载版本信息失败: ${mirror.name}")
    }

    private suspend fun downloadVersionJsonOnce(versionId: String, mirrorIndex: Int): JsonObject? {
        val mirror = GameConfig.MOJANG_MIRRORS.getOrNull(mirrorIndex) ?: return null
        Log.d("GameInstaller", "Downloading version JSON from mirror: ${mirror.name}")

        val isMojang = mirror.name.contains("Mojang") || mirror.name.contains("官方")

        if (isMojang) {
            return downloadVersionJsonFromManifest(versionId, mirror.name)
        }

        val url = GameConfig.getVersionJsonUrl(versionId, mirrorIndex)
        Log.d("GameInstaller", "Version JSON URL: $url")

        val request = okhttp3.Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "VerseExplorerX/1.0")
            .build()

        metaHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val msg = "HTTP ${response.code} for: $url"
                Log.w("GameInstaller", msg)
                if (response.code in 400..499) return null
                throw IOException(msg)
            }
            val body = response.body?.string() ?: throw IOException("Empty response from: $url")
            if (!body.trimStart().startsWith("{")) {
                throw IOException("Non-JSON response from: $url")
            }
            return gson.fromJson(body, JsonObject::class.java)
        }
    }

    private suspend fun downloadVersionJsonFromManifest(versionId: String, mirrorName: String): JsonObject? {
        Log.d("GameInstaller", "Downloading version manifest for Mojang mirror")
        val manifestUrl = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"

        val request = okhttp3.Request.Builder().url(manifestUrl)
            .header("Accept", "application/json")
            .header("User-Agent", "VerseExplorerX/1.0")
            .build()

        val manifestBody = metaHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val msg = "Manifest HTTP ${response.code}"
                Log.w("GameInstaller", msg)
                if (response.code in 400..499) return null
                throw IOException(msg)
            }
            response.body?.string() ?: throw IOException("Manifest: empty response")
        }

        if (!manifestBody.trimStart().startsWith("{")) {
            throw IOException("Manifest: non-JSON response")
        }

        val manifest = gson.fromJson(manifestBody, JsonObject::class.java)
        val versions = manifest.get("versions")?.asJsonArray
            ?: throw IOException("Manifest: no versions array")

        for (element in versions) {
            val entry = element.asJsonObject
            val id = entry.get("id")?.asString
            if (id == versionId) {
                val versionUrl = entry.get("url")?.asString
                if (versionUrl != null) {
                    Log.d("GameInstaller", "Found version URL in manifest: $versionUrl")
                    val versionRequest = okhttp3.Request.Builder().url(versionUrl)
                        .header("Accept", "application/json")
                        .header("User-Agent", "VerseExplorerX/1.0")
                        .build()

                    return metaHttpClient.newCall(versionRequest).execute().use { response ->
                        if (!response.isSuccessful) {
                            val msg = "Version JSON HTTP ${response.code}"
                            Log.w("GameInstaller", msg)
                            if (response.code in 400..499) return null
                            throw IOException(msg)
                        }
                        val body = response.body?.string() ?: throw IOException("Version JSON: empty response")
                        if (!body.trimStart().startsWith("{")) throw IOException("Version JSON: non-JSON response")
                        gson.fromJson(body, JsonObject::class.java)
                    }
                }
                break
            }
        }

        Log.w("GameInstaller", "Version $versionId not found in manifest")
        return null
    }

    private suspend fun downloadFileWithRetry(
        url: String,
        targetFile: File,
        expectedSha1: String? = null,
        onProgress: (Float, String) -> Unit = { _, _ -> },
        maxRetries: Int = 3
    ) {
        var lastException: Exception? = null
        for (attempt in 1..maxRetries) {
            try {
                downloadFileWithProgress(url, targetFile, expectedSha1, onProgress)
                return
            } catch (e: Exception) {
                lastException = e
                if (attempt < maxRetries) Thread.sleep(1000L * attempt)
            }
        }
        throw lastException ?: Exception("Download failed after $maxRetries attempts")
    }

    private suspend fun downloadFileWithProgress(
        url: String,
        targetFile: File,
        expectedSha1: String?,
        onProgress: (Float, String) -> Unit
    ) {
        targetFile.parentFile?.mkdirs()

        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")

        val request = okhttp3.Request.Builder().url(url)
            .header("User-Agent", "VerseExplorerX/1.0")
            .header("Accept", "*/*")
            .build()

        var totalSize = -1L
        var downloaded = 0L

        try {
            downloadManager.httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw Exception("HTTP ${response.code}: $url")

                val body = response.body ?: throw Exception("Empty body: $url")
                totalSize = body.contentLength()

                body.byteStream().use { input ->
                    tempFile.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var bytesRead: Int
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                            downloaded += bytesRead
                            if (totalSize > 0) {
                                val progress = downloaded.toFloat() / totalSize.toFloat()
                                val sizeStr = InstallFileUtils.formatSize(downloaded) + "/" + InstallFileUtils.formatSize(totalSize)
                                onProgress(progress, "下载中 $sizeStr")
                            }
                        }
                    }
                }
            }

            if (totalSize >= 0 && downloaded != totalSize) {
                tempFile.delete()
                throw Exception("文件大小不匹配: 已下载 $downloaded, 期望 $totalSize")
            }

            if (expectedSha1 != null) {
                val actualSha1 = InstallFileUtils.calculateSHA1(tempFile)
                if (actualSha1.lowercase() != expectedSha1.lowercase()) {
                    tempFile.delete()
                    throw Exception("SHA1 校验失败 ${targetFile.name}: 期望=$expectedSha1, 实际=$actualSha1")
                }
            }

            targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                // renameTo 可能因跨挂载点失败，用拷贝回退
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
        } catch (e: Exception) {
            // 下载失败时删除临时文件，避免残留
            tempFile.delete()
            throw e
        }
    }

    private suspend fun downloadFile(url: String, targetFile: File) {
        targetFile.parentFile?.mkdirs()

        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")

        val request = okhttp3.Request.Builder().url(url)
            .header("User-Agent", "VerseExplorerX/1.0")
            .header("Accept", "*/*")
            .build()

        try {
            downloadManager.httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw Exception("HTTP ${response.code}: $url")
                val body = response.body ?: throw Exception("Empty body: $url")
                body.byteStream().use { input ->
                    tempFile.outputStream().use { output -> input.copyTo(output) }
                }
            }
            targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }
    }

    /**
     * 对齐 ZL2 `Fetcher.transfer()` + `FileSink.finish()`：
     *  - 32KB 传输缓冲（ZL2 `BUFFER_SIZE = 32 * 1024`，旧实现 8KB）
     *  - 下载过程中流式计算 SHA-1，落盘前校验
     *  - 写同目录临时文件，校验通过后原子替换目标（ZL2 `Files.move(REPLACE_EXISTING)`）
     *  - 失败（含校验失败）删除临时文件，由上层换源重试
     *
     * OkHttp 的 BridgeInterceptor 已自动完成 ZL2 Fetcher 手动做的 gzip 协商与解压，
     * 因此不显式设置 Accept-Encoding：显式设置会让 OkHttp 跳过自动解压，
     * 把压缩字节直接落盘导致 SHA-1 失败。
     */
    private suspend fun downloadAssetFile(
        url: String,
        targetFile: File,
        expectedSha1: String?,
        onBytes: (Long, Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ) {
        targetFile.parentFile?.mkdirs()
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        val request = Request.Builder().url(url)
            .header("User-Agent", "VerseExplorerX/1.0")
            .header("Accept", "*/*")
            .build()
        val digest = expectedSha1?.let { MessageDigest.getInstance("SHA-1") }
        try {
            fastHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw HttpStatusException(response.code, url)
                val body = response.body ?: throw IOException("Empty body: $url")
                val totalBytes = body.contentLength().coerceAtLeast(-1L)
                body.byteStream().use { input ->
                    tempFile.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var bytesRead: Int
                        var downloaded = 0L
                        var lastReport = System.currentTimeMillis()
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            if (isCancelled()) throw CancelledInstallException()
                            output.write(buffer, 0, bytesRead)
                            digest?.update(buffer, 0, bytesRead)
                            downloaded += bytesRead
                            val now = System.currentTimeMillis()
                            if (now - lastReport >= 300) {
                                onBytes(downloaded, totalBytes)
                                lastReport = now
                            }
                        }
                        onBytes(downloaded, totalBytes)
                    }
                }
            }
            if (digest != null) {
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actual.equals(expectedSha1, ignoreCase = true)) {
                    throw IOException("SHA-1 校验失败: ${targetFile.name}")
                }
            }
            // 原子替换：目标存在（半截文件）时直接覆盖，等价于 ZL2 FileSink.finish()
            Files.move(tempFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }
    }

    /**
     * 对齐 ZL2 `BatchDownloader.run()`：文件级并发由 Semaphore 控制，
     * 一个完成立即补下一个，不做分批等待整批完成。
     *
     * 每个文件只在「ZL2 顺序候选源（镜像 → 官方）× 单源 5 次重试」内完成，
     * 4xx 立即换下一候选。**不再回退 SmartDownloadClient**：ZL2 的 Fetcher 没有
     * 第二层下载器，旧链路在候选源全失败后会再跑一遍多源竞速 + 15s 低速检测 +
     * 分块探测，把单个失败文件的耗时放大到几十秒并占住并发窗口，
     * 数千个小文件里只要有一部分命中，整批吞吐就会塌到几百 KB/s。
     */
    /** 进度回调节流时间戳（CAS 更新，避免 64 路并发同时进 UI 回调） */
    private val lastProgressEmitAt = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * 进度回调节流：滑动窗口下每完成一个文件就回调一次（资源阶段 3000 个文件、
     * 64 路并发时等于每秒数百次 StateFlow 更新 → 安装弹窗整块重组，进度条肉眼卡住）。
     * 统一 150ms 节流，阶段完成（force=true）时必定放行。
     */
    private fun emitProgressThrottled(force: Boolean, block: () -> Unit) {
        val now = System.currentTimeMillis()
        if (!force) {
            val last = lastProgressEmitAt.get()
            if (now - last < 150) return
            if (!lastProgressEmitAt.compareAndSet(last, now)) return
        } else {
            lastProgressEmitAt.set(now)
        }
        block()
    }

    private suspend fun downloadAssetsSlidingWindow(
        assets: List<AssetSpec>,
        onProgress: (completed: Int, total: Int) -> Unit
    ) {
        if (assets.isEmpty()) return
        val total = assets.size
        val completed = AtomicInteger(0)
        val semaphore = Semaphore(concurrentAssets)

        // 系统性故障熔断（ZL2 `BatchDownloader.SYSTEMIC_FAILURE_LIMIT` 同语义）：
        // 「整批还没有任何一个文件成功」且「连续 5 个文件彻底失败」时判为确定性故障
        // （镜像与官方全挂、网络不可用、DNS 被劫持等）。任一文件成功即清零，
        // 单个文件失败仍跳过，保留「少数资源缺失但要能启动」的容错。
        val consecutiveFailures = AtomicInteger(0)
        val anySuccess = java.util.concurrent.atomic.AtomicBoolean(false)
        val systemicAbort = java.util.concurrent.atomic.AtomicBoolean(false)
        val abortDetail = java.util.concurrent.atomic.AtomicReference("")
        val failedSpecs = java.util.concurrent.ConcurrentLinkedQueue<AssetSpec>()

        suspend fun runPass(batch: List<AssetSpec>, allowSystemicAbort: Boolean) {
            coroutineScope {
                val worker = this
                batch.forEach { spec ->
                    worker.launch {
                        semaphore.withPermit {
                            checkCancelled()
                            if (allowSystemicAbort && systemicAbort.get()) {
                                throw IOException("资源下载已中止：${abortDetail.get()}")
                            }
                            // 候选源沿用 ZL2 orderCandidates 的 2 源集合（官方 + BMCLAPI），
                            // 顺序由 MirrorSourceManager 按实测可用性给出；
                            // 首个成功即止，4xx 立即换下一候选（ZL2 Fetcher 语义）。
                            val urls = MirrorSourceManager.getAssetCandidateUrls(context, spec.url)
                            var success = false
                            for (candidate in urls) {
                                if (cancelled) throw CancelledInstallException()
                                var attempt = 0
                                // ZL2 Fetcher.DEFAULT_RETRY = 5，退避 200ms
                                while (attempt < sourceRetry) {
                                    try {
                                        downloadAssetFile(
                                            url = candidate,
                                            targetFile = spec.target,
                                            expectedSha1 = spec.sha1,
                                            onBytes = { d, _ -> downloadAgg.report(spec.target.name, d) },
                                            isCancelled = { cancelled }
                                        )
                                        success = true
                                        break
                                    } catch (e: CancelledInstallException) {
                                        throw e
                                    } catch (e: HttpStatusException) {
                                        if (e.code in 400..499) break
                                        attempt++
                                    } catch (_: Exception) {
                                        attempt++
                                    }
                                    if (attempt < sourceRetry) delay(retryBackoffMs)
                                }
                                if (success) break
                            }
                            if (success) {
                                anySuccess.set(true)
                                consecutiveFailures.set(0)
                            } else {
                                Log.w("GameInstaller", "Asset failed after all candidates: ${spec.target.name}")
                                failedSpecs.add(spec)
                                if (allowSystemicAbort && !anySuccess.get()) {
                                    val fails = consecutiveFailures.incrementAndGet()
                                    if (fails >= systemicFailureLimit && systemicAbort.compareAndSet(false, true)) {
                                        val reason = "连续 $fails 个资源下载失败，且整批还没有任何文件成功（最后失败：${spec.target.name}）"
                                        abortDetail.set(reason)
                                        Log.e("GameInstaller", "系统性下载故障，中止剩余资源：$reason")
                                        com.verse.explorer.core.log.DownloadLog.write("version", "资源下载系统性失败: $reason")
                                        throw IOException("资源下载已中止：$reason")
                                    }
                                }
                            }
                            if (allowSystemicAbort) {
                                val done = completed.incrementAndGet()
                                if (done % 8 == 0 || done == total) {
                                    onProgress(done, total)
                                }
                            }
                        }
                    }
                }
            }
        }

        runPass(assets, allowSystemicAbort = true)

        // 对齐 ZL2 BatchDownloader 的 retryRounds=1：首轮失败的资源整批再重试一轮，
        // 移动网络下载 3000+ 资源时单文件瞬时失败很常见，直接判安装失败过于脆弱
        if (failedSpecs.isNotEmpty() && !cancelled) {
            val retryBatch = failedSpecs.toList()
            failedSpecs.clear()
            Log.i("GameInstaller", "Retrying ${retryBatch.size} failed asset(s) once (ZL2 BatchDownloader retryRounds=1)")
            com.verse.explorer.core.log.DownloadLog.write("version", "资源补下: ${retryBatch.size} 个失败文件重试一轮")
            runPass(retryBatch, allowSystemicAbort = false)
            if (failedSpecs.isNotEmpty()) {
                val names = failedSpecs.take(5).joinToString("、") { it.target.name }
                Log.w("GameInstaller", "Assets permanently failed after retry: ${failedSpecs.size} ($names)")
                com.verse.explorer.core.log.DownloadLog.write("version", "资源补下后仍失败 ${failedSpecs.size} 个: $names")
            }
        }
    }

    suspend fun extractNatives(versionJson: JsonObject) {
        val libsArray = versionJson.get("libraries")?.asJsonArray ?: return
        nativesDir.mkdirs()

        val osNativesKey = "linux"
        var extractedCount = 0

        for (element in libsArray) {
            val lib = element.asJsonObject
            val rules = lib.get("rules")?.asJsonArray
            if (rules != null && !LibraryFilter.evaluateRules(rules.map { it.asJsonObject })) continue

            val downloads = lib.get("downloads")?.asJsonObject ?: continue

            // 26.x 新格式：natives 为独立 library 条目（name 形如 org.lwjgl:lwjgl:3.4.1:natives-linux）
            val libName = lib.get("name")?.asString ?: ""
            if (libName.contains("natives-linux")) {
                val artifact = downloads.get("artifact")?.asJsonObject ?: continue
                val nativePath = artifact.get("path")?.asString ?: continue
                val nativeFile = File(librariesDir, nativePath)
                if (nativeFile.exists() && nativeFile.length() > 1024) {
                    try {
                        extractNativeJarToDir(nativeFile, nativesDir)
                        extractedCount++
                    } catch (e: Exception) {
                        Log.w("GameInstaller", "Failed to extract ${nativeFile.name}: ${e.message}")
                    }
                }
                continue
            }

            val classifiers = downloads.get("classifiers")?.asJsonObject
            val nativesObj = lib.get("natives")?.asJsonObject

            val nativeKey = if (nativesObj != null && nativesObj.has(osNativesKey)) {
                nativesObj.get(osNativesKey)?.asString
            } else if (classifiers != null) {
                when {
                    isArm64 -> classifiers.keySet().firstOrNull { it.contains("arm64") || (it.contains("linux") && !it.contains("arm32") && !it.contains("x86")) }
                    isArm32 -> classifiers.keySet().firstOrNull { it.contains("arm32") }
                    else -> classifiers.keySet().firstOrNull { it.contains("linux") && !it.contains("arm") }
                }
            } else null

            if (nativeKey == null || classifiers == null) continue

            val nativeLib = classifiers.get(nativeKey)?.asJsonObject ?: continue
            val nativePath = nativeLib.get("path")?.asString ?: continue
            val nativeFile = File(librariesDir, nativePath)

            if (nativeFile.exists() && nativeFile.length() > 1024) {
                try {
                    extractNativeJarToDir(nativeFile, nativesDir)
                    extractedCount++
                } catch (e: Exception) {
                    Log.w("GameInstaller", "Failed to extract ${nativeFile.name}: ${e.message}")
                }
            }
        }

        Log.d("GameInstaller", "Extracted $extractedCount native JARs to $nativesDir")
    }

    private suspend fun downloadNativeClassifiers(
        versionJson: JsonObject,
        onProgress: (Float, String, speed: Long, downloaded: Long) -> Unit
    ) {
        val libsArray = versionJson.get("libraries")?.asJsonArray ?: return

        val missingNatives = mutableListOf<Triple<String, String, String?>>()

        for (element in libsArray) {
            val lib = element.asJsonObject
            val rules = lib.get("rules")?.asJsonArray
            if (rules != null && !LibraryFilter.evaluateRules(rules.map { it.asJsonObject })) continue

            val downloads = lib.get("downloads")?.asJsonObject ?: continue

            // 26.x 新格式：独立 natives-linux 条目（name 带 natives-linux 后缀，走 artifact 下载）
            val libName = lib.get("name")?.asString ?: ""
            if (libName.contains("natives-linux")) {
                val artifact = downloads.get("artifact")?.asJsonObject ?: continue
                val nativePath = artifact.get("path")?.asString ?: continue
                val nativeUrl = artifact.get("url")?.asString ?: continue
                val nativeSha1 = artifact.get("sha1")?.asString
                val nativeFile = File(librariesDir, nativePath)

                val needDownload = if (!nativeFile.exists()) true
                else if (nativeSha1 != null) {
                    try { InstallFileUtils.calculateSHA1(nativeFile).lowercase() != nativeSha1.lowercase() } catch (_: Exception) { true }
                } else false

                if (needDownload) {
                    missingNatives.add(Triple(nativeUrl, nativePath, nativeSha1))
                    if (nativeFile.exists()) nativeFile.delete()
                }
                continue
            }

            val classifiers = downloads.get("classifiers")?.asJsonObject ?: continue
            val nativesObj = lib.get("natives")?.asJsonObject

            val nativeKey: String? = if (nativesObj != null && nativesObj.has("linux")) {
                nativesObj.get("linux")?.asString
            } else {
                when {
                    isArm64 -> classifiers.keySet().firstOrNull { it.contains("arm64") || (it.contains("linux") && !it.contains("arm32") && !it.contains("x86")) }
                    isArm32 -> classifiers.keySet().firstOrNull { it.contains("arm32") }
                    else -> classifiers.keySet().firstOrNull { it.contains("linux") && !it.contains("arm") }
                }
            }

            if (nativeKey == null) continue

            val nativeLib = classifiers.get(nativeKey)?.asJsonObject ?: continue
            val nativePath = nativeLib.get("path")?.asString ?: continue
            val nativeUrl = nativeLib.get("url")?.asString ?: continue
            val nativeSha1 = nativeLib.get("sha1")?.asString

            val nativeFile = File(librariesDir, nativePath)
            val needDownload = if (!nativeFile.exists()) true
            else if (nativeSha1 != null) {
                try { InstallFileUtils.calculateSHA1(nativeFile).lowercase() != nativeSha1.lowercase() } catch (_: Exception) { true }
            } else false

            if (needDownload) {
                missingNatives.add(Triple(nativeUrl, nativePath, nativeSha1))
                if (nativeFile.exists()) nativeFile.delete()
            }
        }

        if (missingNatives.isEmpty()) return

        Log.d("GameInstaller", "Downloading ${missingNatives.size} native classifier JARs (32 threads, smart)")

        var successCount = AtomicInteger(0)
        val failedNatives = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val batchSize = 32
        var done = 0
        missingNatives.chunked(batchSize).forEach { batch ->
            coroutineScope {
                batch.map { (originalUrl, path, sha1) ->
                    async {
                        val nativeFile = File(librariesDir, path)
                        try {
                            val result = smartClient.download(
                                originalUrl = originalUrl,
                                targetFile = nativeFile,
                                expectedSha1 = sha1,
                                isCancelled = { cancelled }
                            ) { p -> downloadAgg.report(path, p.downloaded) }
                            if (result.isSuccess) successCount.incrementAndGet()
                            else failedNatives.add(nativeFile.name)
                        } catch (_: Exception) {
                            failedNatives.add(nativeFile.name)
                        }
                    }
                }.forEach { it.await() }
            }
            done += batch.size
            onProgress(done.toFloat() / missingNatives.size, "下载原生库 ($done/${missingNatives.size})...", downloadAgg.speed, downloadAgg.downloaded)
        }

        Log.d("GameInstaller", "Native classifiers: ${successCount.get()}/${missingNatives.size} downloaded")
        // 原生库缺失会在调用 System.loadLibrary 时崩，同样不能静默放过
        if (failedNatives.isNotEmpty()) {
            throw java.io.IOException("${failedNatives.size} 个原生库下载失败：${failedNatives.take(3).joinToString("、")}，请重试安装")
        }
    }

    private fun extractNativeJarToDir(jarFile: File, targetDir: File) {
        ZipInputStream(jarFile.inputStream()).use { zipIn ->
            var entry = zipIn.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && !entry.name.contains("META-INF")) {
                    val fileName = entry.name.substringAfterLast("/").ifEmpty { entry.name }
                    if (fileName.endsWith(".so") || fileName.endsWith(".dll") || fileName.endsWith(".dylib")) {
                        val file = File(targetDir, fileName)
                        file.outputStream().use { output -> zipIn.copyTo(output) }
                    }
                }
                zipIn.closeEntry()
                entry = zipIn.nextEntry
            }
        }
    }

    suspend fun downloadMissingLibraries(
        versionJson: JsonObject,
        onProgress: ((Float) -> Unit)? = null
    ) {
        val libsArray = versionJson.get("libraries")?.asJsonArray ?: return
        val downloadedCount = AtomicInteger(0)

        val missingLibs = mutableListOf<Pair<String, JsonObject>>()

        for (element in libsArray) {
            val lib = element.asJsonObject
            val rules = lib.get("rules")?.asJsonArray
            if (rules != null && !LibraryFilter.evaluateRules(rules.map { it.asJsonObject })) continue

            val downloads = lib.get("downloads")?.asJsonObject ?: continue
            val artifact = downloads.get("artifact")?.asJsonObject ?: continue
            val path = artifact.get("path")?.asString ?: continue
            val url = artifact.get("url")?.asString ?: continue
            val sha1 = artifact.get("sha1")?.asString
            val size = artifact.get("size")?.asLong ?: -1L

            val targetFile = File(librariesDir, path)
            // 与安装流程用同一套校验：长度/sha1/zip 结构任一不符都视为需要重下
            if (!InstallFileUtils.libraryNeedsDownload(targetFile, sha1, size)) continue

            missingLibs.add(url to artifact)
        }

        if (missingLibs.isEmpty()) return

        // 对齐 ZL2 的批量并发下载：小文件逐个串行会被每个文件的握手/重试拖慢到数分钟，
        // 这里按文件级信号量并发（至多 64 个在途），进度按完成数量回调。
        val done = AtomicInteger(0)
        val total = missingLibs.size
        val semaphore = Semaphore(64)
        coroutineScope {
            for ((url, artifact) in missingLibs) {
                launch(Dispatchers.IO) {
                    semaphore.withPermit {
                        val path = artifact.get("path")?.asString
                        if (path != null) {
                            val sha1 = artifact.get("sha1")?.asString
                            val targetFile = File(librariesDir, path)
                            try {
                                val result = smartClient.download(
                                    originalUrl = url,
                                    targetFile = targetFile,
                                    expectedSha1 = sha1,
                                    isCancelled = { cancelled }
                                )
                                if (result.isSuccess) downloadedCount.incrementAndGet()
                            } catch (e: Exception) {
                                Log.w("GameInstaller", "Failed library: $path")
                            }
                        }
                        val finished = done.incrementAndGet()
                        onProgress?.invoke(finished.toFloat() / total)
                    }
                }
            }
        }
    }

    // ===== 资源索引下载与校验 =====

    /**
     * 资源索引是否为坏文件（需要重新下载）：
     * 不存在、长度与清单不符、或 sha1 不匹配都算坏。
     * 只按 exists() 判断会把下载中断留下的半截 json 当成已完成。
     */
    private fun assetIndexBroken(file: File, sha1: String?, expectedSize: Long): Boolean {
        if (!file.exists() || file.length() == 0L) return true
        if (expectedSize > 0 && file.length() != expectedSize) return true
        if (!sha1.isNullOrBlank()) {
            val actual = runCatching { InstallFileUtils.calculateSHA1(file) }.getOrNull() ?: return true
            return !actual.equals(sha1, ignoreCase = true)
        }
        return false
    }

    /** 下载资源索引（多源 + sha1 校验），失败给出可读原因 */
    private suspend fun downloadAssetIndex(
        smartClient: SmartDownloadClient,
        url: String,
        target: File,
        sha1: String?,
        onProgress: (Float, com.verse.explorer.core.download.SmartDownloadClient.Progress) -> Unit
    ) {
        target.parentFile?.mkdirs()
        val result = smartClient.download(
            originalUrl = url,
            targetFile = target,
            expectedSha1 = sha1,
            isCancelled = { cancelled }
        ) { progress ->
            val p = if (progress.total > 0) progress.downloaded.toFloat() / progress.total else 0f
            onProgress(p, progress)
        }
        if (result.isFailure) {
            Log.e("GameInstaller", "Asset index smart download failed: ${result.exceptionOrNull()?.message}")
            val reason = result.exceptionOrNull()?.message ?: "网络异常"
            throw IOException("资源索引下载失败：$reason，请重试安装")
        }
    }

    /**
     * 解析资源索引；文件损坏时删掉重下一次再解析。
     * 覆盖「sha1 校验通过但内容仍不可解析」等极端情况，避免用户反复重试都失败。
     */
    private suspend fun parseAssetIndexOrRedownload(
        file: File,
        sha1: String?,
        url: String?,
        smartClient: SmartDownloadClient
    ): JsonObject {
        runCatching { gson.fromJson(file.readText(), JsonObject::class.java) }
            .onSuccess { if (it != null) return it }
            .onFailure { Log.w("GameInstaller", "资源索引解析失败(${file.length()}B): ${it.message}") }

        if (url.isNullOrBlank()) {
            throw IOException("资源索引文件损坏（${file.length()}B）且没有下载地址，请删除 assets/indexes 后重试安装")
        }
        Log.w("GameInstaller", "资源索引损坏，删除后重新下载: ${file.absolutePath}")
        file.delete()
        downloadAssetIndex(smartClient, url, file, sha1) { _, _ -> }
        return runCatching { gson.fromJson(file.readText(), JsonObject::class.java) }
            .getOrElse {
                file.delete()
                throw IOException("资源索引下载后仍无法解析，请更换下载源或稍后重试（${it.message}）")
            }
    }
}
