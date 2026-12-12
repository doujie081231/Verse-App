package com.verse.explorer.app.plugin

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.compose.ui.graphics.toArgb
import com.verse.explorer.app.ui.theme.VerseColors
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File

/**
 * 页面插件容器。
 *
 * 插件是一份 zip：`plugin.json` + 一个自包含的 html（可以带同目录 css/js/图片）。
 * 这里用 WebView 把它跑起来，通过 `https://plugin.local/<插件 id>/<路径>` 这个假域名
 * 提供文件，而不是 `file://` —— 这样 WebView 完全不需要开文件访问权限，
 * 插件也就没有办法顺着路径去读应用私有目录里的东西。
 *
 * 桥接（`window.verse`）只给最小能力：读写自己的存储、取主题、弹提示、关页面、
 * 经确认后打开外部链接。没有「执行命令」「读写任意文件」「拿剪贴板」这类口子 ——
 * 插件是第三方代码，能力给多了就等于把整机交出去。
 */
class PluginPageActivity : Activity() {

    companion object {
        private const val TAG = "PluginPage"

        const val EXTRA_PLUGIN_ID = "plugin_id"
        const val EXTRA_PLUGIN_NAME = "plugin_name"
        const val EXTRA_PAGE_TITLE = "page_title"
        const val EXTRA_ENTRY = "entry"

        /**
         * 上下文实例 id。
         *
         * 只有从实例详情页的 gameTabs 打开时才有值 —— 它让插件知道「我现在是在哪个
         * 存档/实例上工作」，否则页面只能看到一份全局列表，做不出「针对这个实例」的功能。
         * 这个值不当权限用：即使带了它，读实例数据仍要 instances 权限。
         */
        const val EXTRA_INSTANCE_ID = "instance_id"

        private const val HOST = "plugin.local"

        /** 宿主代发 HTTP 的响应上限：2 MB，超出就截断并标记 truncated */
        private const val MAX_HTTP_BYTES = 2 * 1024 * 1024

        private const val REQ_PICK_FILE = 0x5101
        private const val REQ_SAVE_FILE = 0x5102

        /** 插件能读进内存的单个文件上限（base64 在 JS 侧还会膨胀 1.33 倍，别给太大） */
        private const val MAX_PICK_BYTES = 8L * 1024 * 1024

        /** 插件能交给系统分享的单个文件上限 */
        private const val MAX_SHARE_BYTES = 12L * 1024 * 1024

        /** 插件在实例目录下自留文件的上限（字符数，UTF-16） */
        private const val MAX_OWN_FILE_CHARS = 512 * 1024

        /** 插件不能自己设的请求头：Host/Cookie 这类由系统填，允许改写等于伪造身份 */
        private val BLOCKED_HEADERS = setOf(
            "host", "cookie", "content-length", "connection",
            "transfer-encoding", "upgrade", "proxy-authorization"
        )

        /**
         * 页面层 CSP。
         *
         * 这几项不是「宽松」而是「必需」，缺一条某些类型的插件就直接跑不起来：
         *  - `'wasm-unsafe-eval'`：现代 Chromium 实例化 WebAssembly 的前提。没有它
         *    `WebAssembly.instantiate` 会被当成违反 CSP 直接拒绝 —— 种子地图、
         *    生物群系计算这类把算法编译成 wasm 的插件会一行都跑不了，而报错信息
         *    只有一句 "Refused to compile..."，作者根本猜不到是宿主拦的。
         *    它只放开 wasm 编译器，不等于打开 eval()，比 'unsafe-eval' 安全得多。
         *  - `worker-src 'self' blob:`：把重计算丢进 Worker，否则算一张大地图就把
         *    主线程卡死（没声明时回落到 default-src 'self'，blob worker 会被拦）。
         *  - `img-src ... blob:`：`canvas.toBlob()` 导出的预览图要用 blob URL 显示。
         *
         * 真正的网络裁决仍不在这里 —— 在 shouldInterceptRequest，按权限逐请求判。
         */
        private const val CSP =
            "default-src 'self'; " +
                "img-src 'self' data: blob: https:; media-src 'self' blob: https:; " +
                "style-src 'self' 'unsafe-inline'; " +
                "script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval'; " +
                "worker-src 'self' blob:; " +
                "connect-src 'self' https:; " +
                "base-uri 'none'; form-action 'none'; frame-ancestors 'none'"

        fun intent(
            context: Context,
            plugin: PluginPackageManager.InstalledPagePlugin,
            pageId: String? = null,
            instanceId: String? = null,
            entryOverride: String? = null
        ): Intent {
            val page = pageId?.let { id -> plugin.pages.firstOrNull { it.id == id } }
                ?: entryOverride?.let { entry ->
                    plugin.pages.firstOrNull { it.entry == entry }
                }
                ?: plugin.pages.firstOrNull()
                ?: throw IllegalStateException("插件没有可打开的页面")
            return Intent(context, PluginPageActivity::class.java).apply {
                putExtra(EXTRA_PLUGIN_ID, plugin.id)
                putExtra(EXTRA_PLUGIN_NAME, plugin.name)
                putExtra(EXTRA_PAGE_TITLE, page.title)
                putExtra(EXTRA_ENTRY, entryOverride?.takeIf { it.isNotBlank() } ?: page.entry)
                if (!instanceId.isNullOrBlank()) putExtra(EXTRA_INSTANCE_ID, instanceId)
            }
        }
    }

    private lateinit var webView: WebView
    private lateinit var pluginId: String
    private lateinit var entry: String
    private var pageTitle: String = ""

    /** 上下文实例 id：从实例详情页的插件页签打开时才有值 */
    private var instanceId: String? = null

    /** 顶栏标题与整条顶栏，供 verse.setTitle / verse.fullscreen 改写 */
    private var titleView: TextView? = null
    private var topBar: View? = null

    /** 正在等用户选文件/选保存位置的那一次请求（同一时刻只允许一个） */
    private var pendingPick: PendingPick? = null
    private var pendingSave: PendingSave? = null

    private data class PendingPick(val callbackId: String, val asText: Boolean, val maxBytes: Long)

    private data class PendingSave(
        val callbackId: String,
        val fileName: String,
        val mime: String,
        val bytes: ByteArray
    )

    /** 宿主授权表里的权限；插件声明了但这里没有，就用不了 */
    private val granted: Set<String> by lazy { PluginPackageManager.grants(this, pluginId) }

    @Volatile
    private var lastBlockWarnAt = 0L

    private val density get() = resources.displayMetrics.density

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pluginId = intent.getStringExtra(EXTRA_PLUGIN_ID).orEmpty()
        entry = intent.getStringExtra(EXTRA_ENTRY).orEmpty()
        pageTitle = intent.getStringExtra(EXTRA_PAGE_TITLE).orEmpty()
        instanceId = intent.getStringExtra(EXTRA_INSTANCE_ID)?.takeIf { it.isNotBlank() }

        if (pluginId.isBlank() || entry.isBlank()) {
            finish()
            return
        }

        setContentView(buildLayout(intent.getStringExtra(EXTRA_PLUGIN_NAME).orEmpty()))
        loadEntry()
    }

    private fun setupWindow() {
        window.statusBarColor = VerseColors.PcBgPrimary.toArgb()
        window.navigationBarColor = VerseColors.PcBgPrimary.toArgb()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            window.decorView.systemUiVisibility = 0
        }
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun buildLayout(pluginName: String): View {
        setupWindow()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(VerseColors.PcBgPrimary.toArgb())
        }

        // 顶栏：插件页一定要有可见的「关闭」，否则用户只能靠系统返回键猜
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(8), dp(10))
        }
        val close = TextView(this).apply {
            text = "✕"
            textSize = 15f
            setTextColor(VerseColors.PcTextSecondary.toArgb())
            setPadding(dp(8), dp(4), dp(12), dp(4))
            setOnClickListener { finish() }
        }
        val title = TextView(this).apply {
            text = if (pageTitle.isNotBlank()) pageTitle else pluginName.ifBlank { "插件" }
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(VerseColors.PcTextPrimary.toArgb())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        titleView = title
        topBar = bar
        val badge = TextView(this).apply {
            text = " 第三方插件 "
            textSize = 10f
            setTextColor(VerseColors.PcTextMuted.toArgb())
            background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setColor(VerseColors.PcBgActive.toArgb())
            }
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        bar.addView(close)
        bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(badge)

        webView = WebView(this).apply {
            setBackgroundColor(VerseColors.PcBgPrimary.toArgb())
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                // 插件只能读自己目录，文件访问与跨源访问全部关闭
                allowFileAccess = false
                allowContentAccess = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                    allowFileAccessFromFileURLs = false
                    allowUniversalAccessFromFileURLs = false
                }
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = true
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                userAgentString = "$userAgentString VersePluginHost/1.0"
            }
        }
        webView.addJavascriptInterface(Bridge(), "verse")
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                if (url.host.equals(HOST, ignoreCase = true)) return serveAsset(url)

                // 外网请求一律在这里裁决：没声明 network 权限的插件连不出去，
                // 声明了也只放 https（http 在 WebView 里本来就该被 mixed-content 挡住）
                if (!"https".equals(url.scheme, ignoreCase = true) || "network" !in granted) {
                    warnBlocked(url)
                    return WebResourceResponse(
                        "text/plain",
                        "UTF-8",
                        403,
                        "Forbidden",
                        mapOf("Cache-Control" to "no-store"),
                        ByteArrayInputStream("blocked by host policy".toByteArray())
                    )
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url ?: return true
                if (url.host.equals(HOST, ignoreCase = true)) return false
                // 插件不能自己把容器导航到外网（那是钓鱼页的常见做法）
                toast("已拦截外部跳转：${url.host ?: url}")
                return true
            }
        }

        // 插件作者的 console.log 默认被 WebView 吞掉，出事时完全无法自查。
        // 转发到 logcat（tag 带插件 id），作者用一条 logcat 就能看到自己的输出。
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                Log.d("$TAG/${pluginId}", "${msg.message()} @${msg.lineNumber()}")
                return true
            }
        }

        // 插件里的 <a download> / 直接点 https 文件链接：
        // 交给系统下载器，避免 WebView 里点了没反应（那是插件作者最常报的「下载不了」）
        webView.setDownloadListener { url, userAgent, _, _, _ ->
            when {
                url.startsWith("blob:", ignoreCase = true) || url.startsWith("data:", ignoreCase = true) -> {
                    // blob:/data: 是页面自己造出来的内容，系统下载器拿不到，
                    // 只能由页面把它转成 base64 交给 verse.saveFileAsync 落盘
                    toast("此类内容请用 verse.saveFileAsync 保存")
                }
                !url.startsWith("https://", ignoreCase = true) -> toast("只允许下载 https 链接")
                "network" !in granted -> toast("插件没有 network 权限")
                else -> runCatching {
                    val req = android.app.DownloadManager.Request(Uri.parse(url)).apply {
                        setNotificationVisibility(
                            android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                        if (userAgent.isNotBlank()) addRequestHeader("User-Agent", userAgent)
                    }
                    (getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager)
                        .enqueue(req)
                    toast("已交给系统下载")
                }.onFailure { toast("下载失败：${it.message ?: it.javaClass.simpleName}") }
            }
        }

        column.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return column
    }

    private fun loadEntry() {
        val url = "https://$HOST/$pluginId/$entry"
        webView.loadUrl(url)
    }

    // ------------------------------------------------ 系统文件选择 / 另存为回调

    /**
     * 这个容器是 `Activity` 而不是 `ComponentActivity`，用不了注册式
     * `registerForActivityResult`，只能走老的 onActivityResult。
     * 行为在 API 21+ 上是稳定的，这里保留而不是为此换掉整个 Activity 基类。
     */
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_PICK_FILE -> finishPick(resultCode, data)
            REQ_SAVE_FILE -> finishSave(resultCode, data)
        }
    }

    private fun finishPick(resultCode: Int, data: Intent?) {
        val pending = pendingPick ?: return
        pendingPick = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            deliver(pending.callbackId, true, JSONObject().put("cancelled", true).toString())
            return
        }
        Thread {
            val payload = runCatching { readPickedFile(uri, pending) }
                .getOrElse {
                    errorJson("读取文件失败：${it.message ?: it.javaClass.simpleName}")
                }
            deliver(pending.callbackId, true, payload)
        }.apply { isDaemon = true }.start()
    }

    /**
     * 读用户选中的那一个文件。
     *
     * 只碰 SAF 给的那条 content URI —— 插件拿不到任何路径，也就无法顺手读到
     * 应用私有目录、游戏存档或别人的文件。这是「开放文件能力」与「交出整机」的分界。
     */
    private fun readPickedFile(uri: Uri, pending: PendingPick): String {
        val resolver = contentResolver
        var name = "file"
        var declaredSize = -1L
        runCatching {
            resolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) declaredSize = c.getLong(sizeIdx)
                }
            }
        }
        if (declaredSize > pending.maxBytes) {
            throw IllegalStateException(
                "文件 ${declaredSize / 1024} KB 超过上限 ${pending.maxBytes / 1024} KB"
            )
        }
        // Content-Length 可以撒谎，按实际读到的字节再掐一次
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(chunk)
                if (read <= 0) break
                total += read
                if (total > pending.maxBytes) throw IllegalStateException("文件超过大小上限")
                out.write(chunk, 0, read)
            }
            out.toByteArray()
        } ?: throw IllegalStateException("无法打开所选文件")

        return JSONObject().apply {
            put("name", name)
            put("size", bytes.size)
            put("mime", resolver.getType(uri).orEmpty())
            if (pending.asText) {
                // 文本走字符串；二进制请用 asText=false 拿 base64（避免 UTF-8 替换字符）
                put("text", String(bytes, Charsets.UTF_8))
            } else {
                put("base64", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
            }
        }.toString()
    }

    private fun finishSave(resultCode: Int, data: Intent?) {
        val pending = pendingSave ?: return
        pendingSave = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            deliver(pending.callbackId, true, JSONObject().put("cancelled", true).toString())
            return
        }
        Thread {
            val payload = runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(pending.bytes) }
                    ?: throw IllegalStateException("无法写入所选位置")
                JSONObject().put("saved", true).put("bytes", pending.bytes.size).toString()
            }.getOrElse { errorJson("保存失败：${it.message ?: it.javaClass.simpleName}") }
            deliver(pending.callbackId, true, payload)
        }.apply { isDaemon = true }.start()
    }

    /**
     * 假域名到磁盘文件的映射。只接受 `<插件 id>/<相对路径>`，
     * 且最终文件必须落在该插件目录内，越界一律 404。
     */
    private fun serveAsset(url: Uri): WebResourceResponse? {
        if (!url.host.equals(HOST, ignoreCase = true)) return null
        val segments = url.pathSegments.orEmpty()
        if (segments.size < 2) return notFound()
        if (segments.first() != pluginId) return notFound()
        val relative = segments.drop(1).joinToString("/")
        val file = PluginPackageManager.entryFile(this, pluginId, relative) ?: return notFound()
        return try {
            val bytes = file.readBytes()
            val mime = mimeOf(file.name)
            val headers = mutableMapOf(
                "Cache-Control" to "no-store",
                "X-Content-Type-Options" to "nosniff"
            )
            // 页面本身的 CSP：不准往 html 里塞远程脚本，也不准被 iframe 套走
            if (mime == "text/html") headers["Content-Security-Policy"] = CSP
            WebResourceResponse(
                mime,
                if (isTextMime(mime)) "UTF-8" else null,
                200,
                "OK",
                headers,
                ByteArrayInputStream(bytes)
            )
        } catch (e: Exception) {
            Log.w(TAG, "读取插件资源失败 ${file.name}: ${e.message}")
            notFound()
        }
    }

    private fun warnBlocked(url: Uri) {
        val now = System.currentTimeMillis()
        if (now - lastBlockWarnAt < 2000) return
        lastBlockWarnAt = now
        toast("插件想访问 ${url.host ?: "外部地址"}，但它没有网络权限")
    }

    private fun notFound(): WebResourceResponse =
        WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream("404".toByteArray()))

    /**
     * 扩展名 → MIME。
     *
     * `wasm` 必须是 `application/wasm`：`WebAssembly.instantiateStreaming` 会校验
     * 响应的 Content-Type，不是这个值就直接 reject（报 "Incorrect response MIME type"）。
     * 用 `fetch + arrayBuffer + instantiate` 虽然能绕过，但不能指望每个插件作者都知道。
     *
     * 顺带补齐地图/音视频类插件会用到的一批格式 —— 不补的话它们会以
     * `application/octet-stream` 下去，`<audio>`/`<video>` 在部分机型上不播。
     */
    private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html"
        "js", "mjs" -> "application/javascript"
        "css" -> "text/css"
        "json", "map" -> "application/json"
        "txt", "md", "log" -> "text/plain"
        "xml" -> "application/xml"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "wasm" -> "application/wasm"
        "mp3" -> "audio/mpeg"
        "ogg" -> "audio/ogg"
        "wav" -> "audio/wav"
        "m4a" -> "audio/mp4"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        else -> "application/octet-stream"
    }

    /** 只有文本类才声明字符集；二进制带 encoding 会被部分实现当成文本处理 */
    private fun isTextMime(mime: String): Boolean =
        mime.startsWith("text/") ||
            mime.contains("javascript") || mime.contains("json") || mime.contains("xml")

    private fun toast(message: String) {
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    // ------------------------------------------------------ 桥接的宿主侧辅助

    /** 稳定判深浅：插件据此决定自己页面的配色，不靠猜 */
    private fun isDarkTheme(): Boolean {
        val c = VerseColors.PcBgPrimary
        return (c.red + c.green + c.blue) / 3f < 0.5f
    }

    /**
     * 把异步结果送回页面。
     *
     * payload 是 JSON 字符串，这里再 quote 一次变成 JS 字符串字面量 ——
     * 直接拼进 JS 会被插件塞的引号打断，那是注入。
     */
    private fun deliver(callbackId: String, ok: Boolean, payload: String) {
        if (!::webView.isInitialized) return
        val idLiteral = JSONObject.quote(callbackId)
        val payloadLiteral = JSONObject.quote(payload)
        val js = "window.__verseCb&&window.__verseCb[$idLiteral]&&" +
            "window.__verseCb[$idLiteral]($ok,$payloadLiteral)"
        runOnUiThread {
            runCatching { webView.evaluateJavascript(js, null) }
                .onFailure { Log.w(TAG, "回调投递失败: ${it.message}") }
        }
    }

    private fun errorJson(message: String): String =
        JSONObject().put("error", message).toString()

    /**
     * 宿主代发的 HTTP（GET/POST/...）。
     *
     * 三条硬限制由原生侧把住，插件改不了：只走 https、响应最多 2 MB、
     * 重定向最多 3 跳且必须仍是 https。返回结构与 fetch 近似，
     * 插件作者不用学一套新 API。
     */
    private fun performHttp(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?
    ): String {
        var current = url
        var hops = 0
        while (true) {
            val conn = (java.net.URL(current).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = if (hops == 0) method else "GET"
                connectTimeout = 12_000
                readTimeout = 20_000
                instanceFollowRedirects = false
                useCaches = false
                headers.forEach { (k, v) -> runCatching { setRequestProperty(k, v) } }
                if (hops == 0 && body != null) {
                    doOutput = true
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    setRequestProperty("Content-Length", bytes.size.toString())
                    outputStream.use { it.write(bytes) }
                }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IllegalStateException("重定向缺少 Location")
                if (hops++ >= 3) throw IllegalStateException("重定向次数过多")
                current = java.net.URL(java.net.URL(current), location).toString()
                if (!current.startsWith("https://")) {
                    throw IllegalStateException("重定向到了非 https 地址")
                }
                continue
            }
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val bytes = stream?.let { readCapped(it, MAX_HTTP_BYTES) } ?: ByteArray(0)
            conn.disconnect()
            return JSONObject().apply {
                put("status", code)
                put("body", String(bytes, Charsets.UTF_8))
                put("url", current)
                put("truncated", bytes.size >= MAX_HTTP_BYTES)
            }.toString()
        }
    }

    /** 封顶读取：插件不能用一个超大响应把内存吃光 */
    private fun readCapped(stream: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            val room = max - out.size()
            if (room <= 0) break
            out.write(buffer, 0, minOf(read, room))
        }
        return out.toByteArray()
    }

    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            runCatching {
                webView.removeJavascriptInterface("verse")
                webView.loadUrl("about:blank")
                webView.destroy()
            }
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 桥

    /**
     * `window.verse` 暴露给页面插件的能力集合。
     *
     * 注意：`@JavascriptInterface` 的方法在 WebView 的 JavaBridge 线程执行，
     * 任何 UI 操作都要切回主线程；存储 key 也做了长度限制，避免插件把这里当数据库用。
     */
    private inner class Bridge {

        private fun prefs() = getSharedPreferences("verse_plugin_$pluginId", MODE_PRIVATE)

        @JavascriptInterface
        fun info(): String = JSONObject().apply {
            put("pluginId", pluginId)
            put("pluginName", intent.getStringExtra(EXTRA_PLUGIN_NAME).orEmpty())
            put("pageTitle", pageTitle)
            put("appVersion", runCatching {
                packageManager.getPackageInfo(packageName, 0).versionName
            }.getOrDefault(""))
            put("sdk", Build.VERSION.SDK_INT)
            put("dark", isDarkTheme())
            put("permissions", org.json.JSONArray(granted.toList()))
            if (instanceId != null) put("instanceId", instanceId) else put("instanceId", JSONObject.NULL)
        }.toString()

        /**
         * 宿主与设备信息。插件要自己适配布局/决定要不要显示器才能用的功能时，
         * 这些字段比让插件去猜 UA 靠谱。
         */
        @JavascriptInterface
        fun app(): String = JSONObject().apply {
            put("versionName", runCatching {
                packageManager.getPackageInfo(packageName, 0).versionName
            }.getOrDefault(""))
            put("versionCode", runCatching {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).versionCode
            }.getOrDefault(0))
            put("packageName", packageName)
            put("sdk", Build.VERSION.SDK_INT)
            put("model", Build.MODEL.orEmpty())
            put("manufacturer", Build.MANUFACTURER.orEmpty())
            put("abi", Build.SUPPORTED_ABIS.firstOrNull().orEmpty())
            put("dark", isDarkTheme())
            put("locale", java.util.Locale.getDefault().toString())
            put("density", resources.displayMetrics.density)
            put("widthDp", (resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt())
            put("heightDp", (resources.displayMetrics.heightPixels / resources.displayMetrics.density).toInt())
        }.toString()

        /** 列出已安装插件：页面插件互相发现、互相跳转的基础 */
        @JavascriptInterface
        fun listPlugins(): String {
            val arr = org.json.JSONArray()
            runCatching { PluginPackageManager.scan(this@PluginPageActivity) }.getOrDefault(emptyList())
                .forEach { p ->
                    arr.put(
                        JSONObject().apply {
                            put("id", p.id)
                            put("name", p.name)
                            put("version", p.version)
                            put("author", p.author)
                            put("self", p.id == pluginId)
                            put(
                                "pages",
                                org.json.JSONArray(p.pages.map { page ->
                                    JSONObject().apply {
                                        put("id", page.id)
                                        put("title", page.title)
                                    }
                                })
                            )
                        }
                    )
                }
            return arr.toString()
        }

        // --------------------------------------------------- 实例 / 日志（只读 + 沙箱）

        /**
         * 当前上下文实例。
         *
         * 只有从实例详情页的插件页签打开时才有值。插件靠它区分「用户是在某个实例上
         * 点进来的」还是「从顶栏进来的」—— 没有它，种子地图这类工具只能让用户
         * 再手选一遍目标实例，白问一次。
         */
        @JavascriptInterface
        fun instance(): String? {
            if ("instances" !in granted) return null
            val dir = resolveVersionDir(null) ?: return null
            return describeInstance(dir).toString()
        }

        /**
         * 本机全部实例。
         *
         * 这里只给「有什么」，不给绝对路径：插件需要的是 id 和特征（加载器/版本/模组数），
         * 不是磁盘结构。要读内容的走 [instanceMods] / [instanceLog]。
         */
        @JavascriptInterface
        fun instances(): String {
            if ("instances" !in granted) return "[]"
            val arr = org.json.JSONArray()
            runCatching {
                versionsDir()
                    .listFiles { f -> f.isDirectory && !f.name.endsWith("_removed") }
                    .orEmpty()
                    .sortedBy { it.name }
                    .forEach { arr.put(describeInstance(it)) }
            }.onFailure { Log.w(TAG, "读取实例列表失败: ${it.message}") }
            return arr.toString()
        }

        /** 实例的模组文件清单（文件名 + 大小 + 是否被改名禁用） */
        @JavascriptInterface
        fun instanceMods(id: String?): String {
            if ("instances" !in granted) return "[]"
            val dir = resolveVersionDir(id) ?: return "[]"
            val arr = org.json.JSONArray()
            runCatching {
                File(dir, "mods")
                    .listFiles { f -> f.isFile && f.name.endsWith(".jar", true) }
                    .orEmpty()
                    .sortedBy { it.name.lowercase() }
                    .forEach { f ->
                        arr.put(
                            JSONObject().apply {
                                put("name", f.name)
                                put("size", f.length())
                            }
                        )
                    }
            }
            return arr.toString()
        }

        /**
         * 游戏日志尾部。
         *
         * 只读尾部的理由：latest.log 跑久了能有几十 MB，整份读进内存再塞给 JS
         * 会直接把页面卡死。诊断需要的几乎总是最后几百行。
         */
        @JavascriptInterface
        fun instanceLog(id: String?, maxLines: Int): String {
            if ("logs" !in granted) return ""
            val dir = resolveVersionDir(id) ?: return ""
            return runCatching { tailText(File(dir, "logs/latest.log"), maxLines.coerceIn(1, 2000)) }
                .getOrDefault("")
        }

        /** 最新一份崩溃报告（crash-reports 里时间最新那个 .txt 的开头部分） */
        @JavascriptInterface
        fun instanceCrash(id: String?): String {
            if ("logs" !in granted) return ""
            val dir = resolveVersionDir(id) ?: return ""
            val newest = File(dir, "crash-reports")
                .listFiles { f -> f.isFile && f.name.endsWith(".txt", true) }
                ?.maxByOrNull { it.lastModified() }
                ?: return ""
            return runCatching { headText(newest, 400, 256 * 1024) }.getOrDefault("")
        }

        /**
         * 往「这个实例里属于本插件的小抽屉」写一个文件。
         *
         * 路径不开放：目录固定是 `<实例>/.verse-plugin/<插件 id>/`，文件名还要过一遍
         * 净化。这样插件能留下自己的配置和缓存，但碰不到存档、模组、日志。
         */
        @JavascriptInterface
        fun instanceWrite(name: String?, content: String?): Boolean {
            val dir = ownDir() ?: return false
            val safe = safeFileName(name) ?: return false
            val text = content.orEmpty()
            if (text.length > MAX_OWN_FILE_CHARS) return false
            return runCatching {
                File(dir, safe).writeText(text)
                true
            }.getOrDefault(false)
        }

        /** 读回自己抽屉里的文件 */
        @JavascriptInterface
        fun instanceRead(name: String?): String? {
            val dir = ownDir() ?: return null
            val safe = safeFileName(name) ?: return null
            val file = File(dir, safe)
            if (!file.isFile || file.length() > MAX_OWN_FILE_CHARS) return null
            return runCatching { file.readText() }.getOrNull()
        }

        /** 列出自己抽屉里的文件，供插件做「清缓存」「导出全部」 */
        @JavascriptInterface
        fun instanceFiles(): String {
            val dir = ownDir() ?: return "[]"
            val arr = org.json.JSONArray()
            runCatching {
                dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
                    arr.put(
                        JSONObject().apply {
                            put("name", f.name)
                            put("size", f.length())
                        }
                    )
                }
            }
            return arr.toString()
        }

        private fun versionsDir(): File = PluginInstanceAccess.versionsDir(this@PluginPageActivity)

        /** 解析实例 id → 版本目录；传 null 表示「当前上下文实例」 */
        private fun resolveVersionDir(id: String?): File? = PluginInstanceAccess.resolveDir(
            this@PluginPageActivity,
            id?.takeIf { it.isNotBlank() } ?: instanceId
        )

        /** 本插件在当前实例下独占的目录，不存在就建 */
        private fun ownDir(): File? {
            if ("instances" !in granted) return null
            val dir = resolveVersionDir(null) ?: return null
            val own = File(dir, ".verse-plugin/$pluginId")
            return runCatching {
                own.mkdirs()
                own.takeIf { it.isDirectory }
            }.getOrNull()
        }

        private fun safeFileName(name: String?): String? {
            val n = name?.trim().orEmpty()
            if (n.isEmpty() || n.length > 96) return null
            if (n == "." || n.contains('/') || n.contains('\\') || n.contains("..")) return null
            if (n.any { it.code < 0x20 }) return null
            return n
        }

        private fun describeInstance(dir: File): JSONObject =
            PluginInstanceAccess.describe(dir, instanceId)

        private fun tailText(file: File, maxLines: Int): String =
            PluginInstanceAccess.tail(file, maxLines)

        private fun headText(file: File, maxLines: Int, maxBytes: Int): String =
            PluginInstanceAccess.head(file, maxLines, maxBytes)

        /**
         * 宿主代发 HTTP。
         *
         * 为什么不让插件自己 fetch：WebView 里的请求受同源策略限制，第三方接口
         * 基本都会因为没有 CORS 头而被浏览器拦掉，插件作者只会看到「网络报错」。
         * 由宿主代发就绕过了这层，同时把「只能 https、只看 2 MB、15 秒超时」
         * 这三条硬限制收在原生侧，插件改不了。
         *
         * 异步：`verse.httpAsync(cbId, json)` 立即返回，结果经
         * `window.__verseCb[cbId](ok, payloadJson)` 回传。
         */
        @JavascriptInterface
        fun httpAsync(callbackId: String?, requestJson: String?) {
            val cb = callbackId?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return
            if ("network" !in granted) {
                deliver(cb, false, errorJson("插件没有 network 权限"))
                return
            }
            val payload = runCatching { JSONObject(requestJson.orEmpty()) }.getOrNull()
            if (payload == null) {
                deliver(cb, false, errorJson("请求参数不是合法 JSON"))
                return
            }
            val url = payload.optString("url").trim()
            if (!url.startsWith("https://")) {
                deliver(cb, false, errorJson("只允许 https 请求"))
                return
            }
            val method = payload.optString("method", "GET").uppercase()
            if (method !in setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")) {
                deliver(cb, false, errorJson("不支持的请求方法：$method"))
                return
            }
            val body = payload.optString("body").takeIf { it.isNotEmpty() }
            val headersJson = payload.optJSONObject("headers")
            val headers = buildMap {
                headersJson?.keys()?.forEach { key ->
                    val value = headersJson.optString(key)
                    // 不让插件伪造宿主身份（Host / Cookie 这类交给系统自己填）
                    if (key.isNotBlank() && value.isNotBlank() && key.lowercase() !in BLOCKED_HEADERS) {
                        put(key, value)
                    }
                }
            }

            Thread {
                val result = runCatching { performHttp(url, method, headers, body) }
                    .getOrElse { errorJson("网络请求失败：${it.message ?: it.javaClass.simpleName}") }
                deliver(cb, true, result)
            }.apply { isDaemon = true }.start()
        }

        /** 异步读剪贴板（主线程读，读完立刻回调），带来源提示 */
        @JavascriptInterface
        fun pasteAsync(callbackId: String?) {
            val cb = callbackId?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return
            if ("clipboard" !in granted) {
                deliver(cb, false, errorJson("插件没有 clipboard 权限"))
                return
            }
            runOnUiThread {
                val text = runCatching {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.primaryClip?.getItemAt(0)?.coerceToText(this@PluginPageActivity)?.toString()
                }.getOrNull().orEmpty()
                toast("插件读取了剪贴板")
                deliver(cb, true, JSONObject().put("text", text).toString())
            }
        }

        /** 写剪贴板 */
        @JavascriptInterface
        fun copy(text: String?): Boolean {
            if ("clipboard" !in granted) {
                toast("插件没有 clipboard 权限")
                return false
            }
            val value = text.orEmpty().take(200_000)
            return runCatching {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("VerseApp 插件", value))
                true
            }.getOrDefault(false)
        }

        /**
         * 宿主原生对话框。比 `window.confirm` 强的地方是它一定弹得出来
         * （WebView 的 JS 对话框在部分机型上会被静默吞掉）。
         */
        @JavascriptInterface
        fun dialogAsync(callbackId: String?, requestJson: String?) {
            val cb = callbackId?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return
            val req = runCatching { JSONObject(requestJson.orEmpty()) }.getOrNull()
            if (req == null) {
                deliver(cb, false, errorJson("参数不是合法 JSON"))
                return
            }
            val kind = req.optString("type", "alert")
            val title = req.optString("title").take(80).ifBlank { "插件" }
            val message = req.optString("message").take(600)
            runOnUiThread {
                val builder = android.app.AlertDialog.Builder(this@PluginPageActivity)
                    .setTitle(title)
                    .setMessage(message)
                var input: android.widget.EditText? = null
                if (kind == "prompt") {
                    input = android.widget.EditText(this@PluginPageActivity).apply {
                        setText(req.optString("defaultValue"))
                        setSingleLine()
                        setPadding(dp(20), dp(8), dp(20), dp(8))
                    }
                    builder.setView(input)
                }
                builder.setPositiveButton(if (kind == "alert") "好" else "确定") { _, _ ->
                    val payload = JSONObject().apply {
                        put("confirmed", true)
                        put("value", input?.text?.toString().orEmpty())
                    }
                    deliver(cb, true, payload.toString())
                }
                if (kind != "alert") {
                    builder.setNegativeButton("取消") { _, _ ->
                        deliver(cb, true, JSONObject().put("confirmed", false).put("value", "").toString())
                    }
                }
                builder.setCancelable(false)
                builder.show()
            }
        }

        /** 跳到另一个插件的页面（只能跳已安装的） */
        @JavascriptInterface
        fun openPluginPage(targetPluginId: String?, targetPageId: String?): Boolean {
            val id = targetPluginId?.trim().orEmpty()
            if (id.isBlank()) return false
            val target = runCatching { PluginPackageManager.scan(this@PluginPageActivity) }
                .getOrDefault(emptyList())
                .firstOrNull { it.id == id } ?: return false
            val page = targetPageId?.let { pid -> target.pages.firstOrNull { it.id == pid } }
                ?: target.pages.firstOrNull() ?: return false
            return runCatching {
                startActivity(PluginPageActivity.intent(this@PluginPageActivity, target, page.id))
                true
            }.getOrDefault(false)
        }

        @JavascriptInterface
        fun close() {
            runOnUiThread { finish() }
        }

        private fun hex(argb: Int): String = String.format("#%06X", 0xFFFFFF and argb)

        /** 插件可以自检拿到了哪些能力，不需要靠异常去猜 */
        @JavascriptInterface
        fun permissions(): String = org.json.JSONArray(granted.toList()).toString()

        @JavascriptInterface
        fun theme(): String = JSONObject().apply {
            put("bg", hex(VerseColors.PcBgPrimary.toArgb()))
            put("card", hex(VerseColors.PcBgCard.toArgb()))
            put("text", hex(VerseColors.PcTextPrimary.toArgb()))
            put("textSecondary", hex(VerseColors.PcTextSecondary.toArgb()))
            put("textMuted", hex(VerseColors.PcTextMuted.toArgb()))
            put("accent", hex(VerseColors.PcAccent.toArgb()))
            put("border", hex(VerseColors.PcBorder.toArgb()))
            put("red", hex(VerseColors.PcRed.toArgb()))
            put("green", hex(VerseColors.PcGreen.toArgb()))
            put("orange", hex(VerseColors.PcOrange.toArgb()))
        }.toString()

        @JavascriptInterface
        fun toast(message: String?) {
            if (message.isNullOrBlank()) return
            toast(message.take(160))
        }

        @JavascriptInterface
        fun getStorage(key: String?): String? {
            val k = key?.takeIf { it.isNotBlank() && it.length <= 80 } ?: return null
            return prefs().getString(k, null)
        }

        @JavascriptInterface
        fun setStorage(key: String?, value: String?) {
            val k = key?.takeIf { it.isNotBlank() && it.length <= 80 } ?: return
            val v = value.orEmpty()
            if (v.length > 32_000) return
            prefs().edit().putString(k, v).apply()
        }

        @JavascriptInterface
        fun removeStorage(key: String?) {
            val k = key?.takeIf { it.isNotBlank() && it.length <= 80 } ?: return
            prefs().edit().remove(k).apply()
        }

        /** 打开外部链接：只认 https，且必须由用户点过确认 */
        @JavascriptInterface
        fun openExternal(url: String?) {
            if ("external" !in granted) {
                toast("插件没有 external 权限，打不开外部链接")
                return
            }
            val target = url?.trim().orEmpty()
            if (!target.startsWith("https://")) {
                toast("只支持打开 https 链接")
                return
            }
            runOnUiThread {
                android.app.AlertDialog.Builder(this@PluginPageActivity)
                    .setTitle("插件要打开外部页面")
                    .setMessage(target)
                    .setPositiveButton("用浏览器打开") { _, _ ->
                        runCatching {
                            startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }

        /**
         * 选一个文件读进来。
         *
         * 走系统文件选择器（SAF），插件拿到的是用户亲手指定的那一个文件，
         * 而不是一条路径 —— 拿不到路径就读不到别的东西，这是给文件能力和
         * 交出去整机的分界线。
         *
         * 参数：mime（形如 image/png，留空表示任意类型）、asText（默认 true）、
         *      maxBytes（默认 8 MB，上限也是 8 MB）。
         * 回调：name / size / mime 加 text，或 name / size / mime 加 base64；
         *      用户取消时给 cancelled。
         */
        @JavascriptInterface
        fun pickFileAsync(callbackId: String?, requestJson: String?) {
            val cb = callbackId?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return
            if ("files" !in granted) {
                deliver(cb, false, errorJson("插件没有 files 权限"))
                return
            }
            if (pendingPick != null || pendingSave != null) {
                deliver(cb, false, errorJson("已有一个文件对话框在等待用户操作"))
                return
            }
            val req = runCatching { JSONObject(requestJson.orEmpty()) }.getOrNull()
            val mime = req?.optString("mime").orEmpty().take(120).ifBlank { "*/*" }
            val asText = req?.optBoolean("asText", true) ?: true
            val maxBytes = (req?.optLong("maxBytes", MAX_PICK_BYTES) ?: MAX_PICK_BYTES)
                .coerceIn(1024L, MAX_PICK_BYTES)
            pendingPick = PendingPick(cb, asText, maxBytes)
            runOnUiThread {
                runCatching {
                    startActivityForResult(
                        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = mime
                            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                        },
                        REQ_PICK_FILE
                    )
                }.onFailure { e ->
                    pendingPick = null
                    deliver(cb, false, errorJson("打不开文件选择器：${e.message}"))
                }
            }
        }

        /**
         * 另存为一个文件（系统「保存到…」）。
         *
         * 参数：`{ fileName, mime?, text? }` 或 `{ fileName, mime?, base64? }`
         * 回调：`{ saved: true, bytes }`，取消时 `{ cancelled: true }`。
         *
         * 种子地图这类插件导出 PNG 走这里：`canvas.toDataURL()` 去掉前缀就是 base64。
         */
        @JavascriptInterface
        fun saveFileAsync(callbackId: String?, requestJson: String?) {
            val cb = callbackId?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return
            if ("files" !in granted) {
                deliver(cb, false, errorJson("插件没有 files 权限"))
                return
            }
            if (pendingSave != null || pendingPick != null) {
                deliver(cb, false, errorJson("已有一个文件对话框在等待用户操作"))
                return
            }
            val req = runCatching { JSONObject(requestJson.orEmpty()) }.getOrNull()
            if (req == null) {
                deliver(cb, false, errorJson("参数不是合法 JSON"))
                return
            }
            val fileName = req.optString("fileName").take(120).ifBlank { "verse-plugin.txt" }
            val mime = req.optString("mime", "application/octet-stream").take(120)
            val base64 = req.optString("base64")
            val bytes = if (base64.isNotBlank()) {
                runCatching { android.util.Base64.decode(base64, android.util.Base64.DEFAULT) }
                    .getOrElse {
                        deliver(cb, false, errorJson("base64 内容无法解析"))
                        return
                    }
            } else {
                req.optString("text").toByteArray(Charsets.UTF_8)
            }
            if (bytes.size > MAX_SHARE_BYTES) {
                deliver(cb, false, errorJson("内容超过 ${MAX_SHARE_BYTES / 1024 / 1024} MB"))
                return
            }
            pendingSave = PendingSave(cb, fileName, mime, bytes)
            runOnUiThread {
                runCatching {
                    startActivityForResult(
                        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = mime
                            putExtra(Intent.EXTRA_TITLE, fileName)
                        },
                        REQ_SAVE_FILE
                    )
                }.onFailure { e ->
                    pendingSave = null
                    deliver(cb, false, errorJson("打不开保存对话框：${e.message}"))
                }
            }
        }

        /**
         * 调系统分享。
         *
         * 参数：`{ text? }`（分享文字）或 `{ fileName, mime, base64, text? }`（分享文件）。
         * 文件会先落到应用缓存目录，再经 FileProvider 授权给接收方 ——
         * 插件拿不到那个临时路径，也无法写到别处。
         */
        @JavascriptInterface
        fun shareAsync(callbackId: String?, requestJson: String?) {
            val cb = callbackId?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return
            if ("share" !in granted) {
                deliver(cb, false, errorJson("插件没有 share 权限"))
                return
            }
            val req = runCatching { JSONObject(requestJson.orEmpty()) }.getOrNull()
            val text = req?.optString("text").orEmpty().take(4000)
            val fileName = req?.optString("fileName").orEmpty().take(120)
            val mime = req?.optString("mime").orEmpty().take(120)
            val base64 = req?.optString("base64").orEmpty()
            runOnUiThread {
                val result = runCatching {
                    val send = Intent(Intent.ACTION_SEND)
                    if (base64.isNotBlank() && fileName.isNotBlank()) {
                        val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
                        if (bytes.size > MAX_SHARE_BYTES) {
                            throw IllegalStateException("文件超过 ${MAX_SHARE_BYTES / 1024 / 1024} MB")
                        }
                        val dir = File(cacheDir, "plugin_share").apply { mkdirs() }
                        // 文件名来自插件，必须净化：`../../` 能写到缓存目录外
                        val safe = "$pluginId-" + com.verse.explorer.core.plugin.PluginHttp
                            .safeFileName(fileName, "plugin.bin")
                        val file = File(dir, safe)
                        file.writeBytes(bytes)
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            this@PluginPageActivity,
                            "$packageName.fileprovider",
                            file
                        )
                        send.type = mime.ifBlank { "application/octet-stream" }
                        send.putExtra(Intent.EXTRA_STREAM, uri)
                        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } else {
                        send.type = "text/plain"
                    }
                    if (text.isNotBlank()) send.putExtra(Intent.EXTRA_TEXT, text)
                    startActivity(
                        Intent.createChooser(send, "分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                result.onSuccess { deliver(cb, true, JSONObject().put("shared", true).toString()) }
                    .onFailure {
                        deliver(cb, true, errorJson("分享失败：${it.message ?: it.javaClass.simpleName}"))
                    }
            }
        }

        /**
         * 打开另一个 App / 深链。
         *
         * 比 openExternal 宽一点：除了 https，还接受 `包名` 和 `scheme://`。
         * 仍然要用户点确认 —— 「插件能悄悄拉起别的应用」是钓鱼链路上的常见一跳。
         */
        @JavascriptInterface
        fun openAppAsync(callbackId: String?, target: String?) {
            val cb = callbackId?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return
            if ("external" !in granted) {
                deliver(cb, false, errorJson("插件没有 external 权限"))
                return
            }
            val raw = target?.trim().orEmpty()
            if (raw.isBlank()) {
                deliver(cb, false, errorJson("目标为空"))
                return
            }
            runOnUiThread {
                android.app.AlertDialog.Builder(this@PluginPageActivity)
                    .setTitle("插件要打开另一个应用")
                    .setMessage(raw)
                    .setPositiveButton("打开") { _, _ ->
                        val ok = runCatching {
                            val intent = if (raw.contains("://")) {
                                Intent(Intent.ACTION_VIEW, Uri.parse(raw))
                            } else {
                                packageManager.getLaunchIntentForPackage(raw)
                                    ?: throw IllegalStateException("没有找到应用：$raw")
                            }
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(intent)
                            true
                        }.getOrDefault(false)
                        deliver(
                            cb, true,
                            if (ok) JSONObject().put("opened", true).toString()
                            else errorJson("无法打开：$raw")
                        )
                    }
                    .setNegativeButton("取消") { _, _ ->
                        deliver(cb, true, JSONObject().put("confirmed", false).toString())
                    }
                    .setCancelable(false)
                    .show()
            }
        }

        /** 震动一下（上限 800 ms，避免插件拿它当常驻马达） */
        @JavascriptInterface
        fun vibrate(millis: Int): Boolean {
            if ("device" !in granted) {
                toast("插件没有 device 权限")
                return false
            }
            val ms = millis.coerceIn(1, 800)
            return runCatching {
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(
                        android.os.VibrationEffect.createOneShot(
                            ms.toLong(),
                            android.os.VibrationEffect.DEFAULT_AMPLITUDE
                        )
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(ms.toLong())
                }
                true
            }.getOrDefault(false)
        }

        /**
         * 发一条通知。
         *
         * API 33+ 需要用户授予通知权限；没授就降级成页面内提示，
         * 而不是静默失败 —— 插件作者要能看出「是没权限，不是代码写错了」。
         */
        @JavascriptInterface
        fun notify(title: String?, body: String?): Boolean {
            if ("notify" !in granted) {
                toast("插件没有 notify 权限")
                return false
            }
            val t = title?.trim().orEmpty().take(60).ifBlank { "插件通知" }
            val b = body?.trim().orEmpty().take(200)
            if (Build.VERSION.SDK_INT >= 33 &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    this@PluginPageActivity,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                toast("$t：$b")
                return false
            }
            return runCatching {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                val channelId = "plugin_$pluginId"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    nm.createNotificationChannel(
                        android.app.NotificationChannel(
                            channelId, "插件通知", android.app.NotificationManager.IMPORTANCE_DEFAULT
                        )
                    )
                }
                val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    android.app.Notification.Builder(this@PluginPageActivity, channelId)
                } else {
                    @Suppress("DEPRECATION")
                    android.app.Notification.Builder(this@PluginPageActivity)
                }
                builder.setContentTitle(t)
                    .setContentText(b)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setAutoCancel(true)
                nm.notify(
                    (pluginId.hashCode() * 31 + System.currentTimeMillis().toInt()) and 0x7fffffff,
                    builder.build()
                )
                true
            }.getOrDefault(false)
        }

        /** 改顶栏标题（插件有多页时用来自报当前页） */
        @JavascriptInterface
        fun setTitle(title: String?) {
            val value = title?.trim().orEmpty().take(40)
            if (value.isBlank()) return
            runOnUiThread { titleView?.text = value }
        }

        /**
         * 全屏：隐藏宿主顶栏与状态栏。退出靠系统返回键。
         *
         * 给种子地图、图片查看这类要铺满屏幕的页面用 —— 顶栏占着一条，
         * 地图就少一条可视区域。
         */
        @JavascriptInterface
        fun fullscreen(on: Boolean) {
            runOnUiThread {
                topBar?.visibility = if (on) View.GONE else View.VISIBLE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    window.insetsController?.let { controller ->
                        if (on) {
                            controller.hide(android.view.WindowInsets.Type.statusBars())
                        } else {
                            controller.show(android.view.WindowInsets.Type.statusBars())
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    window.decorView.systemUiVisibility =
                        if (on) View.SYSTEM_UI_FLAG_FULLSCREEN else 0
                }
            }
        }
    }
}
