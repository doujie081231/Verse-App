package com.verse.explorer.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 公告拉取与「已读」状态。
 *
 * 产品约束（来自后台约定）：
 *  - 公告发布后 **24 小时内**有效，由服务端 `?app=1` 先筛一遍，本地再按 `expiresAt` 兜底一次；
 *  - 用户点「知道了」后按 id 记账，同一条永不再弹；
 *  - 图片由后台随公告上传，接口已返回绝对地址，客户端直接交给 Coil 加载。
 *
 * 这里刻意不做「每次启动都请求」：15 分钟限速，避免用户反复切前后台把接口打满，
 * 也避免公告弹窗打断正在启动游戏的流程。拉取失败一律静默 —— 公告不是必需功能，
 * 不能因为它断网就影响启动器本身。
 */
object AnnouncementRepository {

    private const val ENDPOINT = "https://verselauncher.cn/api/announcements?app=1"

    private const val PREFS = "launcher"
    private const val KEY_LAST_FETCH = "announcement_last_fetch"
    private const val KEY_ACK_PREFIX = "announcement_ack_"

    /** 两次网络请求的最小间隔 */
    private const val FETCH_INTERVAL_MS = 15 * 60 * 1000L

    /** 已读记录的保留时长（超过就清掉，别让 SharedPreferences 无限长） */
    private const val ACK_RETENTION_MS = 30L * 24 * 60 * 60 * 1000

    data class Notice(
        val id: String,
        val title: String,
        val content: String,
        val imageUrl: String?,
        val createdAt: Long,
        val expiresAt: Long
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /**
     * 取一条「还没确认过、且仍在有效期内」的公告。
     * 没有可弹的就返回 null（调用方据此不显示任何东西）。
     */
    suspend fun fetchPending(context: Context): Notice? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (isWithinRateLimit(app)) return@withContext null
        val notice = runCatching { requestLatest() }.getOrNull()
        markFetchTime(app)
        if (notice == null) return@withContext null
        if (notice.expiresAt <= System.currentTimeMillis()) return@withContext null
        if (isAcknowledged(app, notice.id)) return@withContext null
        notice
    }

    private fun requestLatest(): Notice? {
        val request = Request.Builder()
            .url(ENDPOINT)
            .header("User-Agent", "VerseApp/${com.verse.explorer.app.BuildConfig.VERSION_NAME}")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return null
            val items = JSONObject(body).optJSONArray("items") ?: return null
            // 服务端已按发布时间倒序；只弹最新一条，多条公告不叠弹窗
            val obj = items.optJSONObject(0) ?: return null
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: return null
            val title = obj.optString("title").takeIf { it.isNotBlank() } ?: return null
            val createdAt = obj.optLong("createdAt", 0L)
            if (createdAt <= 0L) return null
            return Notice(
                id = id,
                title = title,
                content = obj.optString("content").orEmpty(),
                imageUrl = obj.optString("imageUrl").takeIf { it.isNotBlank() && it != "null" },
                createdAt = createdAt,
                // 服务端没给就按「发布后 24 小时」算
                expiresAt = obj.optLong("expiresAt", createdAt + 24 * 60 * 60 * 1000L)
            )
        }
    }

    fun isAcknowledged(context: Context, id: String): Boolean =
        prefs(context).contains(KEY_ACK_PREFIX + id)

    /** 用户点过「知道了」（或主动关掉弹窗）后记账，同一条不再弹 */
    fun acknowledge(context: Context, id: String) {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        p.edit().putLong(KEY_ACK_PREFIX + id, now).apply()
        pruneOld(p, now)
    }

    private fun isWithinRateLimit(context: Context): Boolean {
        val last = prefs(context).getLong(KEY_LAST_FETCH, 0L)
        val now = System.currentTimeMillis()
        // 时间被往回调过就当作过期，直接重新请求
        if (last > now) return false
        return now - last < FETCH_INTERVAL_MS
    }

    private fun markFetchTime(context: Context) {
        prefs(context).edit().putLong(KEY_LAST_FETCH, System.currentTimeMillis()).apply()
    }

    /**
     * 清理过期已读记录。公告最多活 24 小时，30 天的保留期足够覆盖
     * 「用户隔很久再装回来」的场景，同时避免键无限堆积。
     */
    private fun pruneOld(p: android.content.SharedPreferences, now: Long) {
        val stale = p.all.keys.filter { it.startsWith(KEY_ACK_PREFIX) }
            .filter { key ->
                val ts = (p.all[key] as? Long) ?: 0L
                ts == 0L || now - ts > ACK_RETENTION_MS
            }
        if (stale.isEmpty()) return
        val editor = p.edit()
        stale.forEach { editor.remove(it) }
        editor.apply()
    }

    private fun prefs(context: Context): android.content.SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
