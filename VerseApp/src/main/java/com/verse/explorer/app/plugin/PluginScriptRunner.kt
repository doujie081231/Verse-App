package com.verse.explorer.app.plugin

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.File

/**
 * 脚本插件的执行器。
 *
 * 脚本插件没有界面：zip 里只有 plugin.json + 一段 js，宿主在特定时点把它跑一遍。
 * 这样「新建实例后自动改内存」「启动前检查整合包完整性」这类规则型需求不用画页面。
 *
 * 实现上刻意复用了 WebView 而不是引入 JS 引擎（Rhino/QuickJS）：
 *  - 宿主已经有一整套「插件跑在 WebView 沙箱里」的隔离假设，多一个引擎就多一套边界；
 *  - 页面插件和脚本插件共享同一套 API 语义，作者不用学两种 runtime；
 *  - 代价是每次执行要建一个不可见的 WebView，因此这里严格串行、跑完即销毁、有硬超时。
 *
 * 三条硬约束：
 *  1. 必须有超时 —— 脚本里一个 `while(true)` 就能把主线程的 WebView 卡死；
 *  2. 用完立刻 destroy —— 不销毁的 WebView 会一直占着渲染进程；
 *  3. 任何一步失败都只记日志 —— 脚本挂了绝不能影响游戏启动。
 */
object PluginScriptRunner {

    private const val TAG = "PluginScript"

    /** 单次执行的硬超时 */
    private const val TIMEOUT_MS = 10_000L

    /** 页面加载兜底：某些 ROM 上未 attach 的 WebView 不回调 onPageFinished */
    private const val FALLBACK_START_MS = 800L

    private const val MAX_SCRIPT_CHARS = 512 * 1024
    private const val MAX_STORAGE_KEY = 128
    private const val MAX_STORAGE_VALUE = 64 * 1024
    private const val MAX_DATA_FILE_CHARS = 256 * 1024

    private const val HOST = "https://plugin.local/"

    /**
     * 触发某个钩子：找出所有声明了这个钩子的脚本插件，逐个执行。
     *
     * 串行而不并发：脚本多半在改本机状态（配置、文件），两个脚本同时跑容易互相覆盖；
     * 而且一次建多个 WebView 在低端机上直接 OOM。
     */
    fun runHook(context: Context, hook: String, instanceId: String? = null) {
        val app = context.applicationContext
        val plugins = runCatching { PluginPackageManager.scan(app) }
            .getOrDefault(emptyList())
            .filter { it.hasScript && hook in it.hooks }
        if (plugins.isEmpty()) return
        Log.i(TAG, "触发 $hook：${plugins.size} 个脚本插件")
        plugins.forEach { execute(app, it, hook, instanceId) }
    }

    /** 用户在插件列表里手动「运行一次」：用插件声明的第一个钩子当上下文 */
    fun runManual(context: Context, pluginId: String) {
        val app = context.applicationContext
        val plugin = runCatching { PluginPackageManager.scan(app) }
            .getOrDefault(emptyList())
            .firstOrNull { it.id == pluginId && it.hasScript }
            ?: return
        execute(app, plugin, plugin.hooks.firstOrNull() ?: "manual", null)
    }

    private fun execute(
        app: Context,
        plugin: PluginPackageManager.InstalledPagePlugin,
        hook: String,
        instanceId: String?
    ) {
        val rel = plugin.scriptPath ?: return
        val file = PluginPackageManager.entryFile(app, plugin.id, rel)
        if (file == null) {
            Log.w(TAG, "${plugin.id}: 脚本文件不见了 $rel")
            return
        }
        val source = runCatching { file.readText() }.getOrNull() ?: run {
            Log.w(TAG, "${plugin.id}: 读不出脚本 $rel")
            return
        }
        if (source.length > MAX_SCRIPT_CHARS) {
            Log.w(TAG, "${plugin.id}: 脚本超过 ${MAX_SCRIPT_CHARS / 1024} KB，跳过")
            return
        }
        val grants = PluginPackageManager.grants(app, plugin.id)

        Handler(Looper.getMainLooper()).post {
            val handler = Handler(Looper.getMainLooper())
            var finished = false
            var web: WebView? = null

            fun finish(note: String) {
                if (finished) return
                finished = true
                handler.removeCallbacksAndMessages(null)
                Log.i(TAG, "${plugin.id}/$hook → ${note.take(240)}")
                runCatching { web?.destroy() }
                web = null
            }

            val view = runCatching { WebView(app) }.getOrNull()
            if (view == null) {
                finish("无法创建 WebView")
                return@post
            }
            web = view

            var started = false
            fun start() {
                if (started || finished) return
                started = true
                runCatching { view.evaluateJavascript(wrap(source), null) }
                    .onFailure { finish("执行失败: ${it.message}") }
            }

            handler.postDelayed({ start() }, FALLBACK_START_MS)
            handler.postDelayed({ finish("超时") }, TIMEOUT_MS)

            runCatching {
                @SuppressLint("SetJavaScriptEnabled")
                view.settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    domStorageEnabled = true
                    databaseEnabled = false
                }
                view.addJavascriptInterface(
                    ScriptBridge(app, plugin.id, hook, instanceId, grants) { status, detail ->
                        handler.post { finish("$status ${detail.take(200)}") }
                    },
                    "__verseScript"
                )
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView?, url: String?) {
                        super.onPageFinished(v, url)
                        handler.post { start() }
                    }
                }
                // 不 attach 到窗口时手动给一个 layout，否则部分 ROM 不触发加载
                view.layout(0, 0, 1, 1)
                view.loadDataWithBaseURL(HOST, "<html><body></body></html>", "text/html", "utf-8", null)
            }.onFailure {
                finish("初始化失败: ${it.message}")
            }
        }
    }

    /**
     * 把脚本包进 IIFE。
     *
     * 包一层的目的：脚本里的 `return` 能提前结束而不报语法错，抛出的异常能就地捕获
     * 并回报，而不是只在 logcat 里留一行 JS 堆栈（作者根本看不到 logcat）。
     */
    private fun wrap(source: String): String = """
        (function(){
          var sent = false;
          function done(st, dt){
            if (sent) return;
            sent = true;
            try { __verseScript.done(st, dt == null ? '' : String(dt)); } catch (e) {}
          }
          try {
            (function(){
        $source
            }).call(window);
            done('ok', '');
          } catch (e) {
            done('error', (e && e.stack) ? e.stack : String(e));
          }
        })();
    """.trimIndent()

    /**
     * 脚本能看到的 API 面。
     *
     * 比页面插件小一大截，原因很直接：这里没有界面，凡是「需要用户确认」的能力
     * （选文件、弹对话框、开外链）在这里都没法安全地做 —— 用户看不见到底是谁在问。
     */
    private class ScriptBridge(
        private val app: Context,
        private val pluginId: String,
        private val hook: String,
        private val instanceId: String?,
        private val grants: Set<String>,
        private val onDone: (String, String) -> Unit
    ) {
        private fun prefs() = app.getSharedPreferences("verse_plugin_$pluginId", Context.MODE_PRIVATE)

        @JavascriptInterface
        fun done(status: String?, detail: String?) {
            onDone(status.orEmpty(), detail.orEmpty())
        }

        @JavascriptInterface
        fun log(message: String?) {
            Log.i(TAG, "[$pluginId] ${message.orEmpty().take(2000)}")
        }

        /** 本次执行的上下文：哪个插件、哪个钩子、哪个实例 */
        @JavascriptInterface
        fun context(): String = JSONObject().apply {
            put("pluginId", pluginId)
            put("hook", hook)
            if (instanceId != null) put("instanceId", instanceId) else put("instanceId", JSONObject.NULL)
            put("grants", org.json.JSONArray(grants.toList()))
        }.toString()

        @JavascriptInterface
        fun getStorage(key: String?): String? {
            val k = key?.takeIf { it.isNotBlank() && it.length <= MAX_STORAGE_KEY } ?: return null
            return prefs().getString(k, null)
        }

        @JavascriptInterface
        fun setStorage(key: String?, value: String?) {
            val k = key?.takeIf { it.isNotBlank() && it.length <= MAX_STORAGE_KEY } ?: return
            val v = value.orEmpty()
            if (v.length > MAX_STORAGE_VALUE) return
            prefs().edit().putString(k, v).apply()
        }

        @JavascriptInterface
        fun removeStorage(key: String?) {
            val k = key?.takeIf { it.isNotBlank() && it.length <= MAX_STORAGE_KEY } ?: return
            prefs().edit().remove(k).apply()
        }

        @JavascriptInterface
        fun instances(): String {
            if ("instances" !in grants) return "[]"
            val arr = org.json.JSONArray()
            runCatching {
                PluginInstanceAccess.listDirs(app)
                    .forEach { arr.put(PluginInstanceAccess.describe(it, instanceId)) }
            }.onFailure { Log.w(TAG, "脚本读实例列表失败: ${it.message}") }
            return arr.toString()
        }

        @JavascriptInterface
        fun instanceLog(id: String?, maxLines: Int): String {
            if ("logs" !in grants) return ""
            val dir = PluginInstanceAccess.resolveDir(
                app,
                id?.takeIf { it.isNotBlank() } ?: instanceId
            ) ?: return ""
            return PluginInstanceAccess.tail(File(dir, "logs/latest.log"), maxLines.coerceIn(1, 2000))
        }

        /** 脚本自己的数据抽屉：插件目录下的 .data/，也挡穿越 */
        @JavascriptInterface
        fun write(name: String?, content: String?): Boolean {
            val safe = safeName(name) ?: return false
            val text = content.orEmpty()
            if (text.length > MAX_DATA_FILE_CHARS) return false
            val dir = dataDir() ?: return false
            return runCatching {
                File(dir, safe).writeText(text)
                true
            }.getOrDefault(false)
        }

        @JavascriptInterface
        fun read(name: String?): String? {
            val safe = safeName(name) ?: return null
            val dir = dataDir() ?: return null
            val f = File(dir, safe)
            if (!f.isFile || f.length() > MAX_DATA_FILE_CHARS) return null
            return runCatching { f.readText() }.getOrNull()
        }

        private fun dataDir(): File? = runCatching {
            val d = File(PluginPackageManager.pluginDir(app, pluginId), ".data")
            d.mkdirs()
            d.takeIf { it.isDirectory }
        }.getOrNull()

        private fun safeName(name: String?): String? {
            val n = name?.trim().orEmpty()
            if (n.isEmpty() || n.length > 96) return null
            if (n == "." || n.contains('/') || n.contains('\\') || n.contains("..")) return null
            if (n.any { it.code < 0x20 }) return null
            return n
        }
    }
}
