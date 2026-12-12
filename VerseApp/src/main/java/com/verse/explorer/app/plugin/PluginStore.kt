package com.verse.explorer.app.plugin

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import java.io.File

/**
 * 插件中心的本地状态：GitHub Token、安装来源审计、安全确认、离线种子清单缓存。
 *
 * 全部落在应用私有目录（SharedPreferences + filesDir），不写公共存储，
 * 也不上传任何地方 —— 这个功能除了直连 GitHub 之外没有第二个网络出口。
 */
object PluginStore {

    private const val PREF = "verse_plugin_center"

    private const val KEY_TOKEN = "github_token"
    private const val KEY_DISCLOSURE = "install_disclosure_accepted"
    private const val KEY_SOURCES = "install_sources"
    private const val KEY_SEARCH_CACHE = "last_search_json"
    private const val KEY_UI_EXTENSIONS = "ui_extensions_enabled"

    private val gson = Gson()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    // ------------------------------------------------------------- Token

    /** 用户自带的 GitHub Token（可选）。只为抬高配额，不做登录/账号绑定。 */
    fun token(context: Context): String? =
        prefs(context).getString(KEY_TOKEN, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setToken(context: Context, value: String?) {
        val trimmed = value?.trim().orEmpty()
        prefs(context).edit().apply {
            if (trimmed.isEmpty()) remove(KEY_TOKEN) else putString(KEY_TOKEN, trimmed)
        }.apply()
    }

    /**
     * Token 只用于 api.github.com，且不进日志。
     * 这里是唯一的脱敏出口，界面与日志都要走它。
     */
    fun maskedToken(context: Context): String {
        val token = token(context) ?: return "未设置"
        return if (token.length <= 8) "****" else token.take(4) + "…" + token.takeLast(4)
    }

    // ------------------------------------------------------- 安全确认

    fun disclosureAccepted(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DISCLOSURE, false)

    fun acceptDisclosure(context: Context) {
        prefs(context).edit().putBoolean(KEY_DISCLOSURE, true).apply()
    }

    // -------------------------------------------------- 界面扩展总开关

    /**
     * 插件能不能往主界面加东西。
     *
     * 默认开 —— 否则「插件能加页面」这件事默认不成立，用户装完什么都看不到。
     * 但必须留一个一键关的地方：怀疑某个插件把界面改坏时，不用挨个卸载。
     */
    fun uiExtensionsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_UI_EXTENSIONS, true)

    fun setUiExtensionsEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_UI_EXTENSIONS, value).apply()
    }

    // -------------------------------------------------- 安装来源审计
    private fun readSources(context: Context): MutableMap<String, PluginSourceRecord> {
        val raw = prefs(context).getString(KEY_SOURCES, null) ?: return mutableMapOf()
        return try {
            val array = gson.fromJson(raw, Array<PluginSourceRecord>::class.java)
            array?.filterNotNull()?.associateBy { it.packageName }?.toMutableMap() ?: mutableMapOf()
        } catch (e: JsonSyntaxException) {
            mutableMapOf()
        }
    }

    fun sourceOf(context: Context, packageName: String): PluginSourceRecord? =
        readSources(context)[packageName]

    fun sources(context: Context): List<PluginSourceRecord> = readSources(context).values.toList()

    fun putSource(context: Context, record: PluginSourceRecord) {
        val map = readSources(context)
        map[record.packageName] = record
        prefs(context).edit().putString(KEY_SOURCES, gson.toJson(map.values.toTypedArray())).apply()
    }

    fun removeSource(context: Context, packageName: String) {
        val map = readSources(context)
        if (map.remove(packageName) != null) {
            prefs(context).edit().putString(KEY_SOURCES, gson.toJson(map.values.toTypedArray())).apply()
        }
    }

    // ------------------------------------------------ 最后一次搜索结果

    /**
     * 上一次成功的列表落盘。
     * 手机流量下打开插件页很可能先失败（GitHub 大陆可达性不稳定），
     * 有这份缓存就能先把内容铺出来，而不是给用户一个空页面加报错。
     */
    fun saveSearchCache(context: Context, json: String) {
        runCatching {
            File(context.filesDir, "plugin_center").apply { mkdirs() }
            File(context.filesDir, "plugin_center/last_search.json").writeText(json)
        }
    }

    fun readSearchCache(context: Context): String? =
        runCatching {
            File(context.filesDir, "plugin_center/last_search.json")
                .takeIf { it.isFile && it.length() in 1..(2 * 1024 * 1024) }
                ?.readText()
        }.getOrNull()
}
