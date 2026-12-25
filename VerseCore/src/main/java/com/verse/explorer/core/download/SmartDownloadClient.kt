package com.verse.explorer.core.download

import android.content.Context
import android.util.Log
import com.verse.explorer.core.util.FileUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.io.RandomAccessFile
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 智能混合下载客户端：
 *  - 小文件（≤1MB）多源并发竞速，首个成功即取消其他
 *  - 大文件（>5MB）并行测速选最快源，多线程分块下载
 *  - 中等文件（1MB-5MB）单流下载 + 低速检测换源
 *  - 镜像熔断：连续失败 3 次熔断 1 分钟
 *
 *  所有 URL 均通过 [MirrorSourceManager.getMirrorUrls] 生成多源列表后选取。
 *
 *  @param context 用于读取用户下载源设置（SharedPreferences）
 */
class SmartDownloadClient(
    private val context: Context? = null,
    private val source: String? = null,
    private val httpClient: OkHttpClient = defaultClient()
) {

    companion object {
        private const val TAG = "SmartDownload"

        /**
         * 全局共享热连接池：
         * 高并发小文件下载（assets 滑动窗口 64 路、libraries 32 路）时，
         * OkHttp 默认池只保留 5 个空闲连接，稳态下每个新文件几乎都要重新
         * DNS 解析 + TCP/TLS 握手；国内网络下这一握手成本远超文件本体下载，
         * 表现为"每个小文件 2-3 秒"。池容量对齐最大并发，让整个下载阶段
         * 复用同一批长连接（DNS 只解析一次）。
         */
        val sharedConnectionPool: okhttp3.ConnectionPool =
            okhttp3.ConnectionPool(128, 5, TimeUnit.MINUTES)

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            // 与 ZL2 Fetcher 对齐：连接/读取均 10s，单源最多重试 5 次、4xx 立即换源
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .connectionPool(sharedConnectionPool)
            // 下载链路固定 HTTP/1.1：部分镜像/CDN 的 h2 协商会失败，
            // 表现为 "Required SETTINGS preface not received"（更新包下载的真实故障）
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            // OkHttp 默认每 host 仅 5 个并发连接：分块下载 8 块/多源竞速都会被
            // 每 host 队列卡住，必须显式放开
            .dispatcher(okhttp3.Dispatcher().apply {
                maxRequests = 256
                maxRequestsPerHost = 128
            })
            .dns(ipv4Only())
            .retryOnConnectionFailure(true)
            .build()

        /**
         * 设备处于 IPv6 无出站路由环境（如模拟器 fec0:: 黑洞、校园网某类 IPv6 半联通）时，
         * OkHttp 按 DNS 返回顺序（AAAA 优先）连接会先挂满 connectTimeout 才回退 IPv4，
         * 表现为"每个阶段卡一段时间"。直接只解析 A 记录，连接一步到 IPv4。
         *
         * 同时带 DNS 负缓存：对解析失败的 host（如 download.mcbbs.net 域名失效）记忆 60s，
         * 直接抛 UnknownHostException 让其瞬时失败，避免每次请求都陷入系统 DNS 阻塞
         * （Android getaddrinfo 对不可解析域名约 10s 超时，且 withTimeout 无法中断该阻塞）。
         */
        private val dnsFailCache = ConcurrentHashMap<String, Long>()

        fun ipv4Only(): Dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val failUntil = dnsFailCache[hostname] ?: 0L
                if (System.currentTimeMillis() < failUntil) {
                    throw java.net.UnknownHostException("$hostname: DNS fail cached")
                }
                return try {
                    InetAddress.getAllByName(hostname).filterIsInstance<Inet4Address>().toList()
                        .ifEmpty { listOfNotNull(InetAddress.getAllByName(hostname).firstOrNull()) }
                } catch (e: Exception) {
                    if (e is java.net.UnknownHostException) {
                        dnsFailCache[hostname] = System.currentTimeMillis() + 60_000L
                    }
                    throw e
                }
            }
        }

        /**
         * 低速检测阈值：64KB/s（15s 窗口）
         *
         * 20KB/s 太宽松：1.6.8 反馈里同一个 2.7MB 的 iris jar 正常时 4s 下完，
         * 出问题时拖了 84~117s（24~33KB/s，刚好卡在旧阈值之上），既不触发换源也不触发
         * readTimeout，用户看到的就是「模组下载特别慢」。
         * 只有「后面还有候选源」时才做低速中断；最后一个候选不做低速中断，
         * 保证慢网下仍能下完（真正的卡死由 30s readTimeout 兜底）。
         */
        private const val LOW_SPEED_THRESHOLD = 64L * 1024

        /** 低速检测窗口：15s */
        private const val LOW_SPEED_CHECK_INTERVAL = 15_000L

        /** 镜像熔断：连续失败次数 */
        private const val MIRROR_FAILS_THRESHOLD = 3

        /** 镜像熔断时长：60s */
        private const val MIRROR_CIRCUIT_BREAK_MS = 60_000L

        /** 单个候选源的重试次数（对齐 ZL2 Fetcher.DEFAULT_RETRY） */
        private const val SOURCE_RETRY = 5

        /** 单源重试间隔（对齐 ZL2 Fetcher.RETRY_BACKOFF_MILLIS） */
        private const val RETRY_BACKOFF_MS = 200L

        /** 源不可达标记有效期（对齐 ZL2 Fetcher.UNREACHABLE_TTL_MILLIS） */
        private const val UNREACHABLE_TTL_MS = 300_000L
    }

    /** 进度回调 */
    data class Progress(
        val downloaded: Long,
        val total: Long,
        val speed: Long,
        val mirrorName: String = "",
        val message: String = ""
    )

    private data class MirrorHealth(
        val fails: AtomicInteger = AtomicInteger(0),
        val circuitOpenUntil: AtomicLong = AtomicLong(0L)
    )

    private val mirrorHealthMap = ConcurrentHashMap<String, MirrorHealth>()
    private val healthLock = Mutex()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun resolveUrls(originalUrl: String): List<String> {
        return when {
            context != null -> MirrorSourceManager.getMirrorUrls(context, originalUrl)
            source != null -> MirrorSourceManager.getMirrorUrls(source, originalUrl)
            else -> listOf(originalUrl)
        }
    }

    /**
     * 智能下载入口：根据文件大小自动选择策略
     *
     *  - assets/libraries 小文件：跳过 probe，直接顺序尝试镜像列表（单流 + 短超时）
     *  - 大文件（client.jar）：probe + 分块下载
     */
    suspend fun download(
        originalUrl: String,
        targetFile: File,
        expectedSha1: String? = null,
        knownSize: Long = -1L,
        isCancelled: () -> Boolean = { false },
        onProgress: (Progress) -> Unit = { _ -> }
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            targetFile.parentFile?.mkdirs()

            if (isCancelled()) throw CancelledException()

            // 空白 SHA-1 一律视为「没有哈希可校验」。
            // BMCLAPI 与 PCL2 生成的版本 JSON 会写 `"sha1": ""`（镜像侧不提供哈希），
            // 若直接拿空串比较，任何文件都「校验不符」：先删再下、下完再删，
            // 启动前补全因此对每个库都返回失败。安装侧一直在用 sha1.ifEmpty { null }，
            // 这里对齐同一口径。
            val expectSha1 = expectedSha1?.takeIf { it.isNotBlank() }

            // 已存在文件的复用判定：
            //  - 已知总量且长度吻合时做完整性校验，通过则直接跳过；
            //  - 长度不符（半截文件）时保留文件进入续传流程，不做整文件校验
            //    （否则中断残留的 .part 会被误判损坏直接删除，无法续传）
            if (targetFile.exists() && targetFile.length() > 0) {
                val sizeComplete = if (knownSize > 0) targetFile.length() == knownSize else true
                if (expectSha1 != null && sizeComplete) {
                    val actualSha1 = calculateSHA1(targetFile)
                    if (actualSha1.equals(expectSha1, ignoreCase = true)) {
                        return@withContext Result.success(targetFile)
                    }
                    targetFile.delete()
                } else if (expectSha1 == null && sizeComplete) {
                    if (targetFile.length() > 1024) {
                        return@withContext Result.success(targetFile)
                    }
                }
            }

            val urls = resolveUrls(originalUrl)
            Log.d(TAG, "Download ${targetFile.name} from ${urls.size} sources: $urls")
            com.verse.explorer.core.log.DownloadLog.write(
                "download",
                "开始: ${targetFile.name} (${if (knownSize > 0) "${knownSize / 1024}KB" else "大小未知"}, ${urls.size} 源)"
            )

            // 与 ZL2 Fetcher 对齐：不做分块并发，所有文件统一按候选源顺序单流下载。
            // 旧版对 >5MB 文件走 8 分块并发，但镜像节点不保证支持 Range：返回 200 时
            // 每个分块都会重下整文件（8 倍流量 + 连接互相抢速），且分块路径没有低速换源，
            // 表现为 41MB 客户端 jar 长期卡在 10% 不动（官网反馈 1.8.3）。
            val result = downloadWithMirrorFallback(urls, targetFile, expectSha1, isCancelled, onProgress)

            if (isCancelled()) throw CancelledException()

            if (result) {
                var sha1Verified = false
                if (expectSha1 != null) {
                    val actualSha1 = calculateSHA1(targetFile)
                    if (!actualSha1.equals(expectSha1, ignoreCase = true)) {
                        Log.e(TAG, "SHA1 mismatch for ${targetFile.name}: expected=$expectSha1 actual=$actualSha1")
                        com.verse.explorer.core.log.DownloadLog.write(
                            "download",
                            "SHA1 校验失败: ${targetFile.name} expected=$expectSha1 actual=$actualSha1"
                        )
                        targetFile.delete()
                        return@withContext Result.failure(Exception("SHA1 校验失败: ${targetFile.name}"))
                    }
                    sha1Verified = true
                }

                // 损坏则删除并抛错，由上层重试（mod/库/客户端 jar 均受益）。
                // 例外：SHA-1 已与清单一致时以清单为准——官方对部分库下发 22 字节占位 jar
                // （如 1.12.2 的 lwjgl-platform-2.9.4-nightly-20150209.jar），它本来就不是
                // 合法 zip，按损坏处理会让这类版本永远装不上
                if (!sha1Verified && targetFile.name.endsWith(".jar") && !FileUtils.isValidJar(targetFile)) {
                    Log.e(TAG, "JAR corrupted after download: ${targetFile.name}")
                    com.verse.explorer.core.log.DownloadLog.write("download", "JAR 损坏: ${targetFile.name}")
                    targetFile.delete()
                    return@withContext Result.failure(Exception("JAR 文件损坏: ${targetFile.name}"))
                }

                com.verse.explorer.core.log.DownloadLog.write(
                    "download",
                    "完成: ${targetFile.name} (${targetFile.length() / 1024}KB)"
                )
                Result.success(targetFile)
            } else {
                com.verse.explorer.core.log.DownloadLog.write("download", "失败: ${targetFile.name}（所有镜像均不可用）")
                Result.failure(Exception("下载失败: ${targetFile.name}"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Download error for ${targetFile.name}: ${e.message}", e)
            com.verse.explorer.core.log.DownloadLog.write(
                "download",
                "失败: ${targetFile.name} — ${e.javaClass.simpleName}: ${e.message}"
            )
            Result.failure(e)
        }
    }

    private suspend fun downloadWithMirrorFallback(
        urls: List<String>,
        targetFile: File,
        expectedSha1: String?,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit
    ): Boolean {
        // 连不上的源排到最后（对齐 ZL2 Fetcher 的 unreachableSources），
        // 避免后续每个文件都先吃一轮连接超时
        val availableUrls = filterAvailableMirrors(urls)
            .sortedBy { if (isUnreachable(it)) 1 else 0 }
        if (availableUrls.isEmpty()) return false

        var lastError: Exception? = null
        for ((index, url) in availableUrls.withIndex()) {
            if (isCancelled()) return false
            // 还有候选源时才允许「低速换源」；最后一个源慢也让它下完，否则慢网直接失败
            val canSwitchOnLowSpeed = index < availableUrls.lastIndex
            var attempt = 0
            // 单源内重试：临时网络错误重试同一源（半截文件续传），
            // 4xx（源无此文件）与低速源立即换源，不再空转
            while (attempt < SOURCE_RETRY) {
                if (isCancelled()) return false
                try {
                    // 小文件直接写目标文件，避免 .tmp rename 的 IO 开销
                    val success = downloadSingleStreamWithLowSpeedDetection(
                        url, targetFile, isCancelled, onProgress, url, canSwitchOnLowSpeed
                    )
                    if (success) {
                        if (expectedSha1 != null) {
                            val actualSha1 = calculateSHA1(targetFile)
                            if (!actualSha1.equals(expectedSha1, ignoreCase = true)) {
                                targetFile.delete()
                                lastError = Exception("SHA1 mismatch from $url")
                                Log.w(TAG, "SHA1 mismatch from $url, trying next mirror")
                                break
                            }
                        }
                        markMirrorSuccess(url)
                        return true
                    }
                    lastError = Exception("Download failed: $url")
                    attempt++
                } catch (e: CancelledException) {
                    // 取消：保留半截文件供下次续传
                    throw e
                } catch (e: LowSpeedException) {
                    // 低速源立即换源：重试同一慢速源没有意义
                    lastError = e
                    break
                } catch (e: HttpResultException) {
                    lastError = e
                    if (e.code in 400..499) {
                        // 4xx：该源没有此文件，不重试直接换下一候选
                        break
                    }
                    attempt++
                } catch (e: Exception) {
                    lastError = e
                    // 连接层失败（域名解析失败/拒绝连接/连接超时）重试同一源没有意义，
                    // 与 ZL2 Fetcher 一样直接换下一候选并标记该源不可达
                    if (e.isUnreachable()) {
                        markUnreachable(url)
                        break
                    }
                    attempt++
                }
                if (attempt < SOURCE_RETRY) delay(RETRY_BACKOFF_MS)
            }
            markMirrorFail(url)
            Log.w(TAG, "Mirror $url failed: ${lastError?.message}")
        }
        if (lastError != null) Log.e(TAG, "All mirrors failed: ${lastError.message}")
        return false
    }

    private suspend fun downloadSingleStreamWithLowSpeedDetection(
        url: String,
        targetFile: File,
        isCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit,
        mirrorName: String,
        canSwitchOnLowSpeed: Boolean = true
    ): Boolean = withContext(Dispatchers.IO) {
        // 断点续传：目标存在半截数据时从其末尾字节续传（服务端 206 才续，200 全量重来）
        val resumeFrom = if (targetFile.exists() && targetFile.length() > 0) targetFile.length() else 0L

        val request = Request.Builder().url(url)
            .header("User-Agent", "VerseExplorerX/1.0")
            .apply { if (resumeFrom > 0) header("Range", "bytes=$resumeFrom-") }
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw HttpResultException(response.code)
            val body = response.body ?: throw Exception("Empty body")

            // 200：服务端不支持 Range（或没有半截数据），清空重来
            val resuming = response.code == 206 && resumeFrom > 0
            if (!resuming && resumeFrom > 0) {
                targetFile.delete()
            }
            // 总量优先取 Content-Range 的完整长度（206 时 contentLength 只是剩余量）
            val totalSize = if (resuming) {
                Regex("""/(\d+)""").find(response.header("Content-Range") ?: "")?.groupValues?.get(1)?.toLongOrNull()
                    ?: (resumeFrom + body.contentLength().coerceAtLeast(0L))
            } else {
                body.contentLength().coerceAtLeast(-1L)
            }

            var downloaded = if (resuming) resumeFrom else 0L
            var lastCheckTime = System.currentTimeMillis()
            var lastCheckBytes = downloaded
            var lastReportTime = System.currentTimeMillis()
            var lastReportBytes = downloaded

            body.byteStream().use { input ->
                // 续传：定位到半截文件末尾追加；全新下载：截空后从头写
                RandomAccessFile(targetFile, "rw").use { raf ->
                    if (resuming) {
                        raf.seek(downloaded)
                    } else {
                        raf.setLength(0)
                        raf.seek(0)
                    }
                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        if (isCancelled()) throw CancelledException()
                        raf.write(buffer, 0, bytesRead)
                        downloaded += bytesRead

                        val now = System.currentTimeMillis()

                        if (now - lastReportTime >= 300) {
                            val speed = if (now - lastReportTime > 0) {
                                (downloaded - lastReportBytes) * 1000 / (now - lastReportTime)
                            } else 0L
                            onProgress(Progress(downloaded, totalSize, speed, mirrorName, "下载中"))
                            lastReportTime = now
                            lastReportBytes = downloaded
                        }

                        if (now - lastCheckTime >= LOW_SPEED_CHECK_INTERVAL) {
                            val windowBytes = downloaded - lastCheckBytes
                            val windowMs = now - lastCheckTime
                            val speedBps = if (windowMs > 0) windowBytes * 1000 / windowMs else 0
                            // 不设已下载量门槛：小文件（库 jar 多为几十 KB）卡流时
                            // 永远达不到大门槛，readTimeout 又被 trickle 字节喂着不触发 → 整批挂住。
                            // 15s 窗口低于阈值即换源，半截文件由下一源续传；
                            // 最后一个候选不做低速中断（canSwitchOnLowSpeed=false），慢网也能下完。
                            if (canSwitchOnLowSpeed && speedBps < LOW_SPEED_THRESHOLD) {
                                Log.w(TAG, "Low speed detected from $mirrorName: ${speedBps / 1024}KB/s, switching mirror")
                                throw LowSpeedException(speedBps)
                            }
                            lastCheckTime = now
                            lastCheckBytes = downloaded
                        }
                    }
                }
            }

            // 对齐 ZL2 Fetcher.transfer：连接被提前断开（流提前 EOF）必须判失败，
            // 不能把半截文件当成功（SHA1 缺失的库 jar 会被截断后直接落盘）
            if (totalSize >= 0 && downloaded != totalSize) {
                throw java.io.IOException("Unexpected file size: $downloaded, expected: $totalSize")
            }

            onProgress(Progress(downloaded, downloaded.coerceAtLeast(totalSize), 0, mirrorName, "完成"))
            true
        }
    }

    /** 源不可达标记（host 维度，5 分钟内排到最后，对齐 ZL2 Fetcher） */
    private val unreachableHosts = ConcurrentHashMap<String, Long>()

    private fun originOf(url: String): String = try {
        val parsed = url.toHttpUrl()
        "${parsed.scheme}://${parsed.host}:${parsed.port}"
    } catch (_: Exception) {
        url
    }

    private fun isUnreachable(url: String): Boolean {
        val origin = originOf(url)
        val markedAt = unreachableHosts[origin] ?: return false
        if (System.currentTimeMillis() - markedAt > UNREACHABLE_TTL_MS) {
            unreachableHosts.remove(origin)
            return false
        }
        return true
    }

    private fun markUnreachable(url: String) {
        unreachableHosts[originOf(url)] = System.currentTimeMillis()
    }

    private fun Throwable.isUnreachable(): Boolean {
        var current: Throwable? = this
        while (current != null) {
            when (current) {
                is ConnectException, is UnknownHostException, is NoRouteToHostException -> return true
                is SocketTimeoutException ->
                    if (current.message?.contains("connect", ignoreCase = true) == true) return true
            }
            current = current.cause?.takeIf { it !== current }
        }
        return false
    }

    private class LowSpeedException(val speedBps: Long) : Exception("Low speed: ${speedBps / 1024}KB/s")

    /** 单次请求返回的 HTTP 状态码：4xx 表示该源没有此文件，直接换源而不是重试 */
    private class HttpResultException(val code: Int) : Exception("HTTP $code")

    /** 用户取消下载：抛出后由上层捕获，不再重试 */
    private class CancelledException : Exception("下载已取消")

    private suspend fun filterAvailableMirrors(urls: List<String>): List<String> {
        val now = System.currentTimeMillis()
        return urls.filter { url ->
            val health = mirrorHealthMap[url]
            if (health == null) return@filter true
            val until = health.circuitOpenUntil.get()
            if (until > 0 && now < until) {
                Log.d(TAG, "Mirror $url is in circuit break, skip")
                false
            } else {
                if (until > 0 && now >= until) {
                    health.fails.set(0)
                    health.circuitOpenUntil.set(0L)
                }
                true
            }
        }
    }

    private suspend fun markMirrorFail(url: String) {
        healthLock.withLock {
            val health = mirrorHealthMap.getOrPut(url) { MirrorHealth() }
            val fails = health.fails.incrementAndGet()
            if (fails >= MIRROR_FAILS_THRESHOLD) {
                health.circuitOpenUntil.set(System.currentTimeMillis() + MIRROR_CIRCUIT_BREAK_MS)
                Log.w(TAG, "Mirror $url circuit broken for ${MIRROR_CIRCUIT_BREAK_MS / 1000}s (fails=$fails)")
            }
        }
    }

    private fun markMirrorSuccess(url: String) {
        val health = mirrorHealthMap[url] ?: return
        health.fails.set(0)
        health.circuitOpenUntil.set(0L)
    }

    private fun calculateSHA1(file: File): String {
        val md = MessageDigest.getInstance("SHA-1")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (input.read(buffer).also { bytesRead = it } != -1) {
                md.update(buffer, 0, bytesRead)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun shutdown() {
        scope.cancel()
    }
}
