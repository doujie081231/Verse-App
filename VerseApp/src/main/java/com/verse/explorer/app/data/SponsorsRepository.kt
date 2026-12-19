package com.verse.explorer.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 赞助名单拉取与「上月结算是否已展示」记账。
 *
 * 几条与公告一致的取舍：
 *  - 名单是静态 JSON，拉一次缓存一天，不做每次启动都请求；
 *  - 拉取失败一律静默回退到本地缓存，赞助弹窗不能影响启动；
 *  - 结算弹窗按月份记账，同一个月只自动弹一次，用户关掉就不再打扰。
 */
object SponsorsRepository {

    /** 官方爱发电主页，与官网、「关于 → 致谢」里挂的是同一个地址 */
    const val SUPPORT_URL = "https://ifdian.net/a/versejava"

    private const val ENDPOINT = "https://verselauncher.cn/sponsors/monthly_sponsors.json"

    private const val PREFS = "launcher"
    private const val KEY_CACHE = "sponsors_cache"
    private const val KEY_CACHE_AT = "sponsors_cache_at"
    private const val KEY_CACHE_VERSION = "sponsors_cache_version"

    /** 缓存版本：名单数据结构或数据语义变化时加一，让旧缓存立即失效重拉 */
    private const val CACHE_VERSION = 2
    private const val KEY_LAST_REPORT = "sponsors_last_report_month"
    private const val KEY_ENVELOPE_MONTH = "envelope_last_shown_month"

    /** 名单缓存有效期 */
    private const val CACHE_TTL_MS = 24L * 60 * 60 * 1000

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /**
     * 取月度赞助数据。优先用未过期的缓存，过期或强制刷新时请求远端；
     * 远端失败则退回旧缓存，两者都没有才返回 null。
     */
    suspend fun load(context: Context, forceRefresh: Boolean = false): MonthlySponsors? =
        withContext(Dispatchers.IO) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val cachedBody = prefs.getString(KEY_CACHE, null)
            val cachedAt = prefs.getLong(KEY_CACHE_AT, 0L)
            // 旧版本缓存（v1 的名单头像全为空）视为无缓存，下次打开立即重拉
            val cachedVersion = prefs.getInt(KEY_CACHE_VERSION, 1)
            val cached = if (cachedVersion == CACHE_VERSION) cachedBody?.let(SponsorJson::parse) else null
            val fresh = cached != null && System.currentTimeMillis() - cachedAt < CACHE_TTL_MS

            if (!forceRefresh && fresh) return@withContext cached

            val body = runCatching { request() }.getOrNull()
            val remote = body?.let(SponsorJson::parse)
            if (remote != null) {
                prefs.edit()
                    .putString(KEY_CACHE, body)
                    .putLong(KEY_CACHE_AT, System.currentTimeMillis())
                    .putInt(KEY_CACHE_VERSION, CACHE_VERSION)
                    .apply()
                return@withContext remote
            }
            cached
        }

    private fun request(): String? {
        val request = Request.Builder()
            .url(ENDPOINT)
            .header("User-Agent", "VerseApp/${com.verse.explorer.app.BuildConfig.VERSION_NAME}")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return resp.body?.string()?.takeIf { it.isNotBlank() }
        }
    }

    /** 上次已经自动展示过结算的月份，`YYYY-MM`；没展示过为空串 */
    fun lastReportMonth(context: Context): String =
        prefs(context).getString(KEY_LAST_REPORT, "").orEmpty()

    /** 记账：这个月的结算弹窗已经展示过，之后不再自动弹 */
    fun markReportShown(context: Context, month: String) {
        if (month.isBlank()) return
        prefs(context).edit().putString(KEY_LAST_REPORT, month).apply()
    }

    /** 信封上次出现的自然月，`YYYY-MM`；没出现过为空串 */
    fun lastEnvelopeMonth(context: Context): String =
        prefs(context).getString(KEY_ENVELOPE_MONTH, "").orEmpty()

    /** 记账：这个自然月的信封已经出现过，本月内不再自动弹 */
    fun markEnvelopeShown(context: Context, month: String) {
        if (month.isBlank()) return
        prefs(context).edit().putString(KEY_ENVELOPE_MONTH, month).apply()
    }

    /** 当前自然月，`YYYY-MM`，与远端名单里的月份同格式 */
    fun currentMonth(): String =
        java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.ROOT).format(java.util.Date())

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
