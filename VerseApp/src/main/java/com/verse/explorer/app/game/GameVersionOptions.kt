package com.verse.explorer.app.game

import android.content.Context
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.version.VersionManager
import com.verse.explorer.core.version.VersionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 模组 / 整合包下载页的「游戏版本」筛选项。
 *
 * 旧实现是写死的 `1.21, 1.20.6, 1.20.4 ...`：Mojang 一发新版本（1.21.1、1.21.4、26.x），
 * 下拉里就再也选不到，用户看到的就是「只能选到 1.21 及以下」。
 *
 * 对齐 ZL2 `MinecraftVersions`：从官方 version_manifest_v2 拿**完整**版本清单
 * （本地缓存 1 天），按版本号倒序喂给筛选器；拉取失败时退回一份保底清单。
 */
object GameVersionOptions {

    private const val PREFS = "game_version_options"
    private const val KEY_IDS = "versions_json"
    private const val KEY_TIME = "versions_ts"
    private const val TTL_MS = 24 * 60 * 60 * 1000L

    /** 拉不到清单时的保底（覆盖到 26.x，至少不比旧写死列表更差） */
    private val FALLBACK = listOf(
        "26.4", "26.3", "26.2", "26.1",
        "1.21.5", "1.21.4", "1.21.3", "1.21.1", "1.21",
        "1.20.6", "1.20.4", "1.20.2", "1.20.1", "1.20",
        "1.19.4", "1.19.2", "1.19", "1.18.2", "1.18.1", "1.18",
        "1.17.1", "1.16.5", "1.16.4", "1.15.2", "1.14.4", "1.12.2", "1.12", "1.8.9", "1.7.10"
    )

    @Volatile
    private var cached: List<String>? = null

    /**
     * 同步取当前可用清单（内存缓存 > 上次落盘 > 保底），UI 可以先渲染再刷新。
     */
    fun cachedOrFallback(context: Context): List<String> {
        cached?.let { return it }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_IDS, null)
        if (!saved.isNullOrBlank()) {
            val list = runCatching {
                saved.split('\n').filter { it.isNotBlank() }
            }.getOrDefault(emptyList())
            if (list.isNotEmpty()) {
                cached = list
                return list
            }
        }
        return FALLBACK
    }

    /**
     * 拉取/刷新完整版本清单。网络失败时保留原缓存，不把列表清空。
     */
    suspend fun load(context: Context, force: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedAt = prefs.getLong(KEY_TIME, 0L)
        if (!force) {
            val memory = cached
            if (memory != null && System.currentTimeMillis() - savedAt < TTL_MS) return@withContext memory
        }
        try {
            val manifest = VersionManager(GameConfig.getGameDir(context)).fetchRemoteVersions(forceRefresh = force)
            // 正式版在前（模组/整合包绝大多数按正式版标注），后面补快照，避免快照标签也选不到
            val releases = manifest.versions.filter { it.type == VersionType.RELEASE }.map { it.id }
            val snapshots = manifest.versions
                .filter { it.type == VersionType.SNAPSHOT }
                .map { it.id }
                .take(30)
            val ids = (releases + snapshots).distinct()
            if (ids.isEmpty()) return@withContext cachedOrFallback(context)
            prefs.edit()
                .putString(KEY_IDS, ids.joinToString("\n"))
                .putLong(KEY_TIME, System.currentTimeMillis())
                .apply()
            cached = ids
            ids
        } catch (e: Exception) {
            android.util.Log.w("GameVersionOptions", "拉取版本清单失败: ${e.message}")
            cachedOrFallback(context)
        }
    }
}
