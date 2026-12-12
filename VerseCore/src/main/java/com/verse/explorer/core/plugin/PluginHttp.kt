package com.verse.explorer.core.plugin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel as ResultQueue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 插件中心的网络出口：所有对 GitHub / Gitee 的请求都必须经过这里。
 *
 * 两条现实决定了这里必须先有「通道」这一层：
 *  1. 手机上直连 api.github.com 大多不通（不是慢，是连不上），所以镜像不是备份而是主路；
 *  2. 镜像节点是第三方，所以带用户 Token 的请求**只走直连**，绝不交给镜像。
 *
 * 三条安全约束（用户装的是第三方包，任何一条漏掉都可能变成装马）：
 *  - 只允许 HTTPS，host 在白名单内 —— 挡住仓库里被改指向的下载链接；
 *  - 重定向逐跳校验（不关自动跟随）—— 镜像 302 到外域同样拦下来；
 *  - 下载有体积上限并流式计数 —— Content-Length 可以撒谎，按实际写入的字节掐。
 */
object PluginHttp {

    /** GitHub 的 UA 是强制要求，缺失直接 403 */
    const val USER_AGENT = "VerseApp-PluginCenter/1.1"

    private const val MAX_REDIRECTS = 5

    const val MAX_APK_BYTES = 256L * 1024 * 1024
    const val MAX_JSON_BYTES = 8L * 1024 * 1024

    /** GitHub 本体与它的资产 CDN（直连可能不通，能通就是最快） */
    private val GITHUB_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "raw.githubusercontent.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    /** 镜像节点自身 */
    private val MIRROR_HOSTS = setOf("gh-proxy.com", "gh-proxy.org")

    /** 国内可达的官方索引（Gitee 的 raw 会 302 到它自己的 CDN 域） */
    private val INDEX_HOSTS = setOf("gitee.com", "raw.giteeusercontent.com")

    /**
     * 无鉴权的公共 GitHub 数据代理（unjs 的 ungh）。
     *
     * 为什么不只靠镜像：镜像本质是「帮你转发 github.com」，2026-12 实测这一整个
     * 生态已经塌了 —— ghfast.top / ghproxy.net / gh.llkk.cc / github.moeyy.xyz /
     * ghproxy.cc / hub.gitmirror.com 全部连不上，只剩 gh-proxy.com 与
     * gh-proxy.org 两个节点，而且它们共享同一个 GitHub 匿名配额（按出口 IP 计）。
     * ungh.cc 是另一条独立的路：它自己维护 GitHub 数据、对外只给 JSON，
     * 请求不需要 Token、不消耗调用方的 GitHub 配额，实测 release 列表 200 可用。
     * 它不能搜索（只提供已知仓库的信息），所以用在「装」这条链路上，不用于发现。
     */
    private val DATASET_HOSTS = setOf("ungh.cc")

    private val ALLOWED_HOSTS = GITHUB_HOSTS + MIRROR_HOSTS + INDEX_HOSTS + DATASET_HOSTS

    /** 只有直连 api.github.com 才带 Token；镜像节点看到 Token 就等于泄露 */
    private val TOKEN_HOSTS = setOf("api.github.com")

    /**
     * 一个传输通道。prefix 为空表示直连；否则把完整 URL 拼在前缀后面
     * （`https://gh-proxy.com/https://api.github.com/search/...`）。
     */
    data class Channel(val id: String, val label: String, val prefix: String)

    /**
     * 顺序即优先级：镜像优先。
     * 大陆手机网络下直连 GitHub 常态是超时/重置，先试直连会白等十几秒才失败。
     *
     * 2026-12 实测（本机与手机网络一致）：gh-proxy.com / gh-proxy.org 对
     * api.github.com 与 release 资产都是 200 直出；ghfast.top、ghproxy.net、
     * ghp.ci、hub.gitmirror.com 等一律连不上；gh-proxy.net 能过 API 但下载
     * 只回 195 字节的错误页 —— 那种「200 但内容不对」的镜像比连不上更危险
     * （半截 APK 会被当成成功），所以不进通道表。
     */
    private val CHANNELS = listOf(
        Channel("ghproxy", "镜像加速", "https://gh-proxy.com/"),
        Channel("ghproxy_org", "备用加速", "https://gh-proxy.org/"),
        Channel("direct", "直连", "")
    )

    /** 上次成功的通道排到最前面，避免每次都在坏节点上重试 */
    @Volatile
    private var lastGoodChannel: String? = null

    /** 失败冷却：某条通道刚失败过就排到最后，避免每个请求都白等一次超时 */
    private val coolingSince = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val COOLDOWN_MS = 90_000L

    /** 并行竞速时单条通道的总时限（含三轮重试）；超时即判这条不通 */
    private const val RACE_CHANNEL_TIMEOUT_MS = 14_000L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // 超时按「一次最多换 3 条通道」倒推：单条超过 6s 连接 / 15s 读 基本可以判死，
            // 拖到 8s/25s 只会让用户觉得整个插件页卡住了
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            // 手动处理重定向，才能逐跳校验 host
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /** 下载大文件时放宽读超时，避免 200MB 的包在慢速网络里被 25s 读超时掐断 */
    private val downloadClient: OkHttpClient by lazy {
        client.newBuilder()
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * 索引专用客户端：强制 HTTP/1.1。
     *
     * Gitee 的 raw 链接会 302 到 `raw.giteeusercontent.com` 的签名地址，部分节点在
     * HTTP/2 上对第二个请求直接 RST_STREAM，OkHttp 侧表现成 `EOFException:
     * unexpected end of stream`（2026-12 实测）。强制 1.1 后同一个流稳定返回，
     * 代价只是多一次 TCP 建连，对一个 2KB 的 JSON 完全不值得优化。
     */
    private val indexClient: OkHttpClient by lazy {
        client.newBuilder()
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .build()
    }

    /**
     * 走 HTTP/1.1 的 API 客户端，用于「h2 被掐断」时的降级重试。
     *
     * 和上面 indexClient 是同一个根因：国内链路上 HTTP/2 的多帧响应在传到一半时
     * 更容易被中间设备 RST，OkHttp 侧就是 `EOFException: unexpected end of
     * stream`。小响应（/rate_limit 只有 424 字节，一个段就传完）撞不上，
     * 所以「自检通过、搜索失败」是完全可能同时成立的 —— 搜索响应有十几 KB。
     * 同一个请求换成 1.1 往往就能完整拿回，这也是索引页当初修好的办法。
     */
    private val plainClient: OkHttpClient by lazy {
        client.newBuilder()
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .build()
    }

    fun isAllowedUrl(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val url = raw.toHttpUrlOrNull() ?: return false
        if (!url.isHttps) return false
        return url.host.lowercase() in ALLOWED_HOSTS
    }

    /** 当前实际使用（或上次成功）的通道名，界面用来说明「走的是哪条路」 */
    fun channelLabel(): String {
        // 还没成功过就别写「镜像加速」——那会让人以为已经在走加速通道，
        // 实际连的是哪条、通不通，用户有权知道是「自动选择」
        val id = lastGoodChannel ?: return "自动选择"
        return CHANNELS.firstOrNull { it.id == id }?.label ?: id
    }

    /**
     * 通道顺序：上次成功的排第一，然后是不在冷却期的，最后是刚失败过的。
     * 冷却只影响顺序，不会永久禁用 —— 镜像挂了又活的情况很常见。
     */
    private fun orderedChannels(): List<Channel> {
        val now = System.currentTimeMillis()
        fun cooling(c: Channel) = (coolingSince[c.id] ?: 0L) + COOLDOWN_MS > now
        val preferred = lastGoodChannel?.let { id -> CHANNELS.firstOrNull { it.id == id } }
        return buildList {
            preferred?.let { add(it) }
            CHANNELS.filter { it.id != preferred?.id && !cooling(it) }.forEach { add(it) }
            CHANNELS.filter { it.id != preferred?.id && cooling(it) }.forEach { add(it) }
        }
    }

    private fun markFailure(channel: Channel) {
        if (channel.prefix.isNotEmpty()) coolingSince[channel.id] = System.currentTimeMillis()
    }

    private fun markSuccess(channel: Channel) {
        lastGoodChannel = channel.id
        coolingSince.remove(channel.id)
    }

    private fun wrap(channel: Channel, url: String): String =
        if (channel.prefix.isEmpty() || url.startsWith(channel.prefix)) url else channel.prefix + url

    /** 重定向后如果是 GitHub 本体，就重新套上镜像前缀，否则手机会在 github.com 上卡死 */
    private fun rewriteRedirect(channel: Channel, resolved: String): String {
        if (channel.prefix.isEmpty()) return resolved
        val host = resolved.toHttpUrlOrNull()?.host?.lowercase() ?: return resolved
        return if (host in GITHUB_HOSTS) wrap(channel, resolved) else resolved
    }

    private fun buildRequest(url: String, token: String?, accept: String): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", accept)
        val host = url.toHttpUrlOrNull()?.host?.lowercase()
        if (!token.isNullOrBlank() && host in TOKEN_HOSTS) {
            builder.header("Authorization", "Bearer ${token.trim()}")
            builder.header("X-GitHub-Api-Version", "2022-11-28")
        }
        return builder.build()
    }

    /**
     * 取一段 JSON 文本。大小受限，避免被超大响应体拖爆内存。
     *
     * GitHub 地址会在镜像/直连之间自动换路；带 Token 时只走直连。
     *
     * @throws PluginApiException 全部通道失败；限速时带上配额恢复时间
     */
    suspend fun getText(url: String, token: String? = null, maxBytes: Long = MAX_JSON_BYTES): String =
        withContext(Dispatchers.IO) {
            if (!isAllowedUrl(url)) {
                throw PluginApiException("拒绝访问白名单外地址：$url")
            }
            val host = url.toHttpUrlOrNull()?.host?.lowercase()
            // Gitee 索引 / Token 请求没有镜像可言，直接单通道。
            // 索引走 HTTP/1.1 专用客户端，见 indexClient 的注释。
            if (host !in GITHUB_HOSTS || !token.isNullOrBlank()) {
                val http = if (host in INDEX_HOSTS) indexClient else client
                return@withContext fetchTextWithRetry(
                    url, Channel("direct", "直连", ""), token, maxBytes, http
                )
            }

            var last: PluginApiException? = null
            val tried = mutableListOf<String>()
            val channels = orderedChannels()

            // 只有一条通道时不值得开协程，直接走
            if (channels.size == 1) {
                val only = channels.first()
                tried += only.label
                try {
                    val text = fetchTextWithRetry(url, only, null, maxBytes, client)
                    markSuccess(only)
                    return@withContext text
                } catch (e: PluginApiException) {
                    last = e
                    markFailure(only)
                }
                throw exhausted(tried, last)
            }

            // 多通道并行竞速：谁先成功用谁。
            //
            // 原来是「按顺序试，每条最多等 25s」。问题是坏节点不是立刻失败而是慢死，
            // 三条通道串起来就是一分多钟，用户体感是「插件页卡住不动了」。
            // 并行之后总耗时 ≈ 最快那条通道的耗时，坏节点只是没人理它。
            // 代价是每个请求会被多条通道各发一次（镜像侧的带宽是他们出，不是用户出），
            // 对一天几次的插件搜索完全可接受。
            val winner = racingFetchText(url, channels, maxBytes, tried) { e -> last = e }
            winner?.let { return@withContext it }
            throw exhausted(tried, last)
        }

    /**
     * 单通道取文本，自带重试与协议降级。
     *
     * 三轮：默认协议（多为 h2）→ HTTP/1.1 → HTTP/1.1，间隔递增 280 / 520 ms。
     *
     * 为什么必须三轮而不是「重试一次」：
     *  `EOFException: unexpected end of stream` 有两种成因 —— 瞬时抖动（重试就好），
     *  以及 h2 流被中间设备打断（换 1.1 才好）。上一版只重试不降级，碰上后者时
     *  三次全走 h2、三次都被同一处掐断，用户看到的就是「自检通、搜索永远失败」。
     *
     * 也不能无脑重试：配额耗尽（403/429）和 4xx 语义错误换几次都一样，直接抛。
     */
    private suspend fun fetchTextWithRetry(
        url: String,
        channel: Channel,
        token: String?,
        maxBytes: Long,
        http: OkHttpClient
    ): String {
        // indexClient 本来就是 1.1，不必再降级
        val plain = if (http === indexClient) http else plainClient
        val attempts = listOf(http, plain, plain)
        var last: Exception? = null
        attempts.forEachIndexed { index, httpForAttempt ->
            try {
                return fetchTextOnce(url, channel, token, maxBytes, httpForAttempt)
            } catch (e: PluginApiException) {
                last = e
                if (!isRetryable(e)) throw e
            } catch (e: Exception) {
                last = e
            }
            if (index < attempts.lastIndex) delay(280L + index * 240L)
        }
        val code = (last as? PluginApiException)?.httpCode ?: 0
        val reason = last?.let { describeNetworkError(it) } ?: "未知错误"
        throw PluginApiException("网络请求失败：$reason", httpCode = code)
    }

    /**
     * 把底层异常翻成能指导下一步的说法。
     *
     * 裸的 `unexpected end of stream` 对用户等于没说 —— 既不能判断是断网、
     * 是镜像挂了，还是被运营商掐了。这里统一成人话，界面上才可能给出正确建议。
     */
    private fun describeNetworkError(e: Exception): String {
        val raw = e.message.orEmpty()
        return when {
            e is java.io.EOFException || raw.contains("unexpected end of stream", true) ->
                "连接被中断（响应没传完，多为链路中途掐断）"
            e is java.net.SocketTimeoutException || raw.contains("timeout", true) ->
                "连接超时"
            e is javax.net.ssl.SSLException ->
                "TLS 握手失败"
            e is java.net.UnknownHostException ->
                "域名解析失败"
            e is java.net.ConnectException ->
                "无法建立连接"
            else -> raw.ifBlank { e.javaClass.simpleName }
        }
    }

    private fun fetchTextOnce(
        url: String,
        channel: Channel,
        token: String?,
        maxBytes: Long,
        http: OkHttpClient = client
    ): String {
        var current = wrap(channel, url)
        var hops = 0
        while (true) {
            val response = try {
                http.newCall(buildRequest(current, token, "application/vnd.github+json")).execute()
            } catch (e: Exception) {
                throw PluginApiException("网络请求失败：${describeNetworkError(e)}")
            }

            var next: String? = null
            var body: String? = null
            response.use { resp ->
                if (resp.isRedirect) {
                    if (++hops > MAX_REDIRECTS) throw PluginApiException("重定向次数过多")
                    val location = resp.header("Location")
                        ?: throw PluginApiException("重定向缺少 Location")
                    val resolved = current.toHttpUrlOrNull()?.resolve(location)?.toString()
                        ?: throw PluginApiException("无法解析重定向地址")
                    val rewritten = rewriteRedirect(channel, resolved)
                    if (!isAllowedUrl(rewritten)) {
                        throw PluginApiException("重定向到白名单外地址已拦下：$rewritten")
                    }
                    next = rewritten
                } else {
                    if (!resp.isSuccessful) {
                        throw apiError(resp.code, resp.header("X-RateLimit-Reset"), current)
                    }
                    val respBody = resp.body ?: throw PluginApiException("响应为空")
                    val declared = respBody.contentLength()
                    if (declared > maxBytes) {
                        throw PluginApiException("响应体过大（${declared / 1024} KB）")
                    }
                    val bytes = respBody.source().readByteArray(maxBytes + 1)
                    if (bytes.size > maxBytes) throw PluginApiException("响应体超过上限")
                    body = bytes.toString(Charsets.UTF_8)
                }
            }

            body?.let { return it }
            current = next ?: throw PluginApiException("响应为空")
        }
    }

    /**
     * 并行竞速取文本：所有通道同时发，第一个成功的直接返回，其余取消。
     *
     * 每条通道都走 [fetchTextWithRetry]（三轮 + 协议降级），不是裸的一次请求 ——
     * 这正是上一版「自检能通、搜索永远 EOFException」的直接原因：竞速走的
     * `fetchTextOnce` 没有重试，一次瞬时断流就整条通道判死。
     *
     * @return 成功的响应体；全部失败返回 null（调用方负责拼错误信息）
     */
    private suspend fun racingFetchText(
        url: String,
        channels: List<Channel>,
        maxBytes: Long,
        tried: MutableList<String>,
        onError: (PluginApiException) -> Unit
    ): String? = coroutineScope {
        val out = ResultQueue<Pair<Channel, Result<String>>>(ResultQueue.UNLIMITED)
        val jobs = channels.map { ch ->
            launch(Dispatchers.IO) {
                // 每条通道整体限时：三轮重试理论上能挂到 75 秒（25s × 3），
                // 那是用户绝不会接受的等待。这里按「一次 RST 通常 1~3 秒返回」
                // 的经验值截断，超时当成这条通道失败，让其他通道的结果决定成败。
                val payload = withTimeoutOrNull(RACE_CHANNEL_TIMEOUT_MS) {
                    try {
                        Result.success(fetchTextWithRetry(url, ch, null, maxBytes, client))
                    } catch (e: PluginApiException) {
                        Result.failure(e)
                    } catch (e: Exception) {
                        // 裸异常绝不能上屏：用户没法从「EOFException」判断任何事
                        Result.failure(
                            PluginApiException("网络请求失败：${describeNetworkError(e)}")
                        )
                    }
                } ?: Result.failure(PluginApiException("通道超时（${RACE_CHANNEL_TIMEOUT_MS / 1000} 秒）"))
                out.send(ch to payload)
            }
        }

        var result: String? = null
        var remaining = channels.size
        try {
            while (result == null && remaining > 0) {
                remaining--
                val (ch, payload) = out.receive()
                tried += ch.label
                val text = payload.getOrNull()
                if (text != null) {
                    markSuccess(ch)
                    result = text
                } else {
                    markFailure(ch)
                    onError(
                        payload.exceptionOrNull() as? PluginApiException
                            ?: PluginApiException("网络请求失败：未知错误")
                    )
                }
            }
        } finally {
            jobs.forEach { it.cancel() }
        }
        result
    }

    // ------------------------------------------------------------ 网络自检

    /** 一条通道的实测结果，界面直接列出来 */
    data class ProbeResult(
        val label: String,
        val ok: Boolean,
        val ms: Long,
        val detail: String
    )

    /** 单条自检最多等多久；超过就判超时，不把用户留在加载圈里 */
    private const val PROBE_TIMEOUT_MS = 8_000L

    /**
     * 实测「这台设备现在能走哪几条路」。
     *
     * 用户能看到的永远只有一句「连不上」，但真实原因可能是：运营商拦了镜像域、
     * 公共代理挂了、匿名配额被同网段的人打光、或者镜像 200 但内容是错误页。
     * 这几种的处置方式完全不同，猜不出来，只能测。
     *
     * 只打极小的请求（rate_limit、一个仓库元信息），不消耗搜索配额。
     */
    suspend fun probe(): List<ProbeResult> = withContext(Dispatchers.IO) {
        val targets = listOf(
            ProbeTarget(
                "镜像 gh-proxy.org",
                Channel("ghproxy_org", "备用加速", "https://gh-proxy.org/"),
                "https://api.github.com/rate_limit"
            ),
            ProbeTarget(
                "镜像 gh-proxy.com",
                Channel("ghproxy", "镜像加速", "https://gh-proxy.com/"),
                "https://api.github.com/rate_limit"
            ),
            ProbeTarget(
                "直连 api.github.com",
                Channel("direct", "直连", ""),
                "https://api.github.com/rate_limit"
            ),
            ProbeTarget(
                "数据代理 ungh.cc",
                Channel("ungh", "ungh.cc", ""),
                "https://ungh.cc/repos/unjs/ungh"
            )
        )
        coroutineScope {
            targets.map { t ->
                async {
                    val started = System.currentTimeMillis()
                    val detail = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                        try {
                            probeOnce(t.target, t.channel)
                        } catch (e: Exception) {
                            "失败：${describeNetworkError(e)}"
                        }
                    } ?: "超时（${PROBE_TIMEOUT_MS / 1000} 秒内无响应）"
                    ProbeResult(
                        label = t.label,
                        ok = detail.startsWith("HTTP 2"),
                        ms = System.currentTimeMillis() - started,
                        detail = detail
                    )
                }
            }.map { it.await() }
        }
    }

    private data class ProbeTarget(val label: String, val channel: Channel, val target: String)

    private fun probeOnce(url: String, channel: Channel): String {
        val started = System.currentTimeMillis()
        val resp = client.newCall(buildRequest(wrap(channel, url), null, "application/json")).execute()
        resp.use {
            val cost = System.currentTimeMillis() - started
            if (!it.isSuccessful) return "HTTP ${it.code} · $cost ms"
            val left = it.header("X-RateLimit-Remaining")
            val base = "HTTP ${it.code} · $cost ms"
            return if (left != null) "$base · 剩余配额 $left" else base
        }
    }

    /**
     * 下载到 [dest]。失败时删除半截文件（半截 APK 如果能被点开安装，比报错更危险）。
     *
     * @param onProgress (已写入字节, 总字节或 -1)
     */
    suspend fun download(
        url: String,
        dest: File,
        token: String? = null,
        maxBytes: Long = MAX_APK_BYTES,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        if (!isAllowedUrl(url)) {
            throw PluginApiException("拒绝下载白名单外地址：$url")
        }
        dest.parentFile?.mkdirs()

        val host = url.toHttpUrlOrNull()?.host?.lowercase()
        if (host !in GITHUB_HOSTS || !token.isNullOrBlank()) {
            return@withContext downloadOnce(url, dest, Channel("direct", "直连", ""), token, maxBytes, onProgress)
        }

        var last: PluginApiException? = null
        val tried = mutableListOf<String>()
        for (channel in orderedChannels()) {
            tried += channel.label
            try {
                val file = downloadOnce(url, dest, channel, null, maxBytes, onProgress)
                markSuccess(channel)
                return@withContext file
            } catch (e: PluginApiException) {
                last = e
                if (!isRetryable(e)) throw e
                markFailure(channel)
            } catch (e: Exception) {
                last = PluginApiException("下载失败：${describeNetworkError(e)}")
                markFailure(channel)
            }
        }
        throw exhausted(tried, last)
    }

    /**
     * 全部通道失败时的统一异常。
     *
     * 只说「所有通道都不可用」等于没说 —— 用户没法判断是自己网络的问题、
     * 镜像挂了、还是额度用完了。把走过的通道和最后一条原因摊开，才能自查。
     */
    private fun exhausted(tried: List<String>, last: PluginApiException?): PluginApiException =
        PluginApiException(
            buildString {
                append("GitHub 连不上（已试：${tried.joinToString(" → ")}）")
                last?.message?.let { append("。最后一条：$it") }
            },
            rateLimitResetAt = last?.rateLimitResetAt ?: 0L,
            httpCode = last?.httpCode ?: 0
        )

    private fun downloadOnce(
        url: String,
        dest: File,
        channel: Channel,
        token: String?,
        maxBytes: Long,
        onProgress: (Long, Long) -> Unit
    ): File {
        if (dest.exists()) dest.delete()
        var current = wrap(channel, url)
        var hops = 0
        try {
            while (true) {
                val response = try {
                    downloadClient.newCall(buildRequest(current, token, "application/octet-stream"))
                        .execute()
                } catch (e: Exception) {
                    throw PluginApiException("下载失败：${describeNetworkError(e)}")
                }

                var followed = false
                response.use { resp ->
                    if (resp.isRedirect) {
                        if (++hops > MAX_REDIRECTS) throw PluginApiException("重定向次数过多")
                        val location = resp.header("Location")
                            ?: throw PluginApiException("重定向缺少 Location")
                        val resolved = current.toHttpUrlOrNull()?.resolve(location)?.toString()
                            ?: throw PluginApiException("无法解析重定向地址")
                        val rewritten = rewriteRedirect(channel, resolved)
                        if (!isAllowedUrl(rewritten)) {
                            throw PluginApiException("下载被重定向到白名单外地址，已拦截")
                        }
                        current = rewritten
                        followed = true
                    } else {
                        if (!resp.isSuccessful) {
                            throw apiError(resp.code, resp.header("X-RateLimit-Reset"), current)
                        }
                        val body = resp.body ?: throw PluginApiException("下载响应为空")
                        val total = body.contentLength()
                        if (total > maxBytes) {
                            throw PluginApiException("文件超过 ${maxBytes / 1024 / 1024} MB 上限")
                        }
                        var written = 0L
                        body.byteStream().use { input ->
                            dest.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    written += read
                                    if (written > maxBytes) {
                                        throw PluginApiException("文件超过 ${maxBytes / 1024 / 1024} MB 上限")
                                    }
                                    output.write(buffer, 0, read)
                                    onProgress(written, total)
                                }
                                output.flush()
                            }
                        }
                        if (written == 0L) throw PluginApiException("下载内容为空")
                        onProgress(written, if (total > 0) total else written)
                    }
                }
                if (!followed) break
            }
            return dest
        } catch (e: Exception) {
            runCatching { if (dest.exists()) dest.delete() }
            throw e
        }
    }

    /** 换下一个通道有意义吗：网络层失败、服务端 5xx、按 IP 计的配额，都值得换路 */
    private fun isRetryable(e: PluginApiException): Boolean {
        val code = e.httpCode
        return code == 0 || code >= 500 || code == 403 || code == 429
    }

    private fun apiError(code: Int, resetHeader: String?, url: String): PluginApiException {
        val host = url.toHttpUrlOrNull()?.host ?: ""
        return when {
            code == 403 || code == 429 -> {
                val reset = resetHeader?.toLongOrNull() ?: 0L
                val minutes = if (reset > 0) {
                    ((reset - System.currentTimeMillis() / 1000).coerceAtLeast(0) + 59) / 60
                } else 0L
                val hint = if (minutes > 0) "约 $minutes 分钟后恢复" else "稍后重试"
                PluginApiException(
                    "GitHub 请求配额已用尽（$host），$hint。可在插件页填入自己的 GitHub Token 提高配额",
                    reset
                )
            }
            code == 404 -> PluginApiException("内容不存在（$host 返回 404）", httpCode = 404)
            code == 401 -> PluginApiException("GitHub Token 无效或已过期", httpCode = 401)
            else -> PluginApiException("服务返回 HTTP $code（$host）", httpCode = code)
        }
    }

    /** 文件 sha256，小写十六进制 */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 文件名净化：杀掉路径分隔符与控制字符，去掉开头的点，限制长度。
     * 资产名来自第三方仓库，直接拼进路径就是路径穿越（`../../` 能写到私有目录外）。
     */
    fun safeFileName(raw: String?, fallback: String = "plugin.apk"): String {
        val cleaned = raw.orEmpty()
            .replace('\\', '_')
            .replace('/', '_')
            .filter { it.code >= 0x20 && it.code != 0x7f }
            .trim()
            .trimStart('.')
        val name = cleaned.ifBlank { fallback }.take(96)
        return if (name.contains('.')) name else "$name.apk"
    }
}
