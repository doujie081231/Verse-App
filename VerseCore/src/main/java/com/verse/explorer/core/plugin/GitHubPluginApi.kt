package com.verse.explorer.core.plugin

import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * 插件发现走 GitHub，不经过任何官方服务（照 DeepSeek Harness 的注册表模型）：
 * 作者给仓库打上 [TOPIC] 标签，仓库就被收录；客户端各自请求 Search API 取列表，
 * Releases 里的 APK 就是安装包。官方只提供一个随版本更新的离线种子清单，
 * 不参与索引、不代理下载，几百万台设备也不会打到我们自己的服务器上。
 *
 * 配额现实：Search API 匿名 10 次/分钟、其余 REST 60 次/小时，且按出口 IP 计。
 * 运营商大陆动辄成百上千台设备共享一个出口 IP，所以这里做两件事：
 *   - 内存缓存挡住重复请求，列表 10 分钟、Releases 1 小时；
 *   - 限速时不做重试，把恢复时间交给界面提示（或让用户填自己的 Token）。
 */
object GitHubPluginApi {

    /** 约定 topic：插件作者在仓库 Settings → Topics 里加这一项即被收录 */
    const val TOPIC = "verse-plugin"

    /** 兼容存量生态：FCL 系渲染器插件早就有人打了 renderer-plugin，不必要求作者改 */
    const val COMPAT_TOPIC = "renderer-plugin"

    private const val API_ROOT = "https://api.github.com"

    private const val SEARCH_TTL_MS = 10 * 60_000L
    private const val RELEASE_TTL_MS = 60 * 60_000L

    private val gson = Gson()

    private class CacheEntry(val value: Any, val ts: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    // ---------------------------------------------------------------- 搜索

    /**
     * 没输关键词时的兜底查询链。
     *
     * 现实：`topic:verse-plugin` 在 GitHub 上是 0 个仓库（2026-12 实测），
     * 所以「浏览全部」如果只查这一个 topic，页签永远是空的 —— 用户看到的表现
     * 跟「网络断了」一模一样。这里依次退到兼容标签、再到生态关键词，保证
     * 至少能列出真实存在的仓库，而不是一句「访问不了」。
     */
    private val BROWSE_FALLBACKS = listOf(
        "topic:$COMPAT_TOPIC",
        "fcl-plugin in:name,description",
        "mobileglues in:name,description"
    )

    /** 有具体关键词时的兜底链：先限定兼容标签，再退到整个安卓启动器插件生态 */
    private fun keywordFallbacks(keyword: String) = listOf(
        "$keyword topic:$COMPAT_TOPIC",
        "$keyword in:name,description (fcl OR zalith OR pojav OR mobileglues)"
    )

    /**
     * 搜索插件仓库。
     *
     * @param query 用户输入；空串表示「浏览全部收录插件」
     * @param page 从 1 开始
     */
    suspend fun search(
        query: String,
        page: Int = 1,
        perPage: Int = 12,
        token: String? = null
    ): PluginSearchResult = withContext(Dispatchers.IO) {
        // 用户输入直接拼进 GitHub 查询语法：冒号能构造 qualifier（`foo:bar` 会变成过滤器），
        // 引号能改变分组，所以先当普通文本处理掉
        val keyword = query.trim().replace(Regex("[:\\\"()]"), " ").trim()
        val cacheKey = "search:$keyword:${page.coerceAtLeast(1)}"
        cache[cacheKey]?.let { entry ->
            if (System.currentTimeMillis() - entry.ts <= SEARCH_TTL_MS) {
                val cachedResult = entry.value as PluginSearchResult
                return@withContext cachedResult.copy(fromCache = true)
            }
        }

        // 主查询：失败时再打一次「极小分页」。
        // 依据是实测到的链路灯：/rate_limit 这种 424 字节的响应一次就过，
        // /search 十几 KB 的响应会在传输中途被掐。分页降到 3 条（≈6 KB）后
        // 一个 TCP 窗口就能传完，是「大响应必断」环境下唯一还能出内容的分支。
        val primary = try {
            if (keyword.isEmpty()) {
                searchRaw("topic:$TOPIC", page, perPage, token)
            } else {
                searchRaw("$keyword topic:$TOPIC", page, perPage, token)
            }
        } catch (e: PluginApiException) {
            // 配额 / 鉴权类错误换分页没有意义，别浪费一次请求
            if (e.httpCode == 401 || e.httpCode == 403 || e.httpCode == 429 || perPage <= 3) {
                throw e
            }
            if (keyword.isEmpty()) {
                searchRaw("topic:$TOPIC", page, 3, token)
            } else {
                searchRaw("$keyword topic:$TOPIC", page, 3, token)
            }
        }

        var items = primary.items
        var total = primary.totalCount
        var fallbackQuery: String? = null

        // 主查询空结果时的兼容链：按顺序试，命中一条就停。
        // 顺序是从「最接近官方收录」到「最宽」——代价是每次多一个请求，
        // 所以只在 page==1 且主查询真的空了才走，且结果会写进 10 分钟缓存。
        // 分页压到 5：兜底链是串行的，每条都要走完整的三轮重试，
        // 保持 12 条会让「没结果」这件事本身变成一次十几秒的等待。
        if (items.isEmpty() && page == 1) {
            val chain = if (keyword.isEmpty()) BROWSE_FALLBACKS else keywordFallbacks(keyword)
            for (q in chain) {
                val hit = runCatching { searchRaw(q, 1, 5, token) }.getOrNull() ?: continue
                if (hit.items.isNotEmpty()) {
                    items = hit.items
                    total = hit.totalCount
                    fallbackQuery = q
                    break
                }
            }
        }

        // 同一个仓库可能同时命中两条查询，按 full_name 去重并保持顺序
        val deduped = LinkedHashMap<String, PluginRepo>()
        for (item in items) {
            if (item.id.isBlank()) continue
            if (item.id.equals("doujie081231/Verse-App", ignoreCase = true)) continue // 自己不是插件
            deduped.putIfAbsent(item.id.lowercase(), item)
        }

        val result = PluginSearchResult(
            totalCount = total,
            items = deduped.values.toList().filterNot { it.isArchived },
            fromCache = false,
            cachedAt = System.currentTimeMillis(),
            fallbackQuery = fallbackQuery
        )
        cache[cacheKey] = CacheEntry(result, System.currentTimeMillis())
        result
    }

    private data class GhSearchResponse(
        @SerializedName("total_count") val totalCount: Int? = null,
        val items: List<PluginRepo>? = null
    )

    private suspend fun searchRaw(
        q: String,
        page: Int,
        perPage: Int,
        token: String?
    ): PluginSearchResult {
        val url = "$API_ROOT/search/repositories".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", q)
            .addQueryParameter("per_page", perPage.coerceIn(1, 100).toString())
            .addQueryParameter("page", page.coerceAtLeast(1).toString())
            .addQueryParameter("sort", if (q.contains("topic:")) "updated" else "stars")
            .addQueryParameter("order", "desc")
            .build()
            .toString()

        val body = PluginHttp.getText(url, token)
        val parsed = try {
            gson.fromJson(body, GhSearchResponse::class.java)
        } catch (e: JsonSyntaxException) {
            throw PluginApiException("解析 GitHub 搜索结果失败：${e.message}")
        } ?: throw PluginApiException("GitHub 返回了空结果")

        return PluginSearchResult(
            totalCount = parsed.totalCount ?: 0,
            items = parsed.items.orEmpty()
        )
    }

    // ---------------------------------------------------------------- 版本

    /**
     * 取仓库的 Releases（已过滤草稿，去掉没有任何安装包的版本）。
     *
     * 先走 ungh.cc：它是独立的公共数据代理，不需要 Token、不占调用方的 GitHub 配额，
     * 在「只有一条镜像还活着」的网络环境下是更稳的一条路。
     * ungh 挂了或者返回空，再退回 api.github.com（走镜像/直连竞速）。
     * 也就是说：搜不到不代表装不了 —— 装这一条链路有两套独立数据源。
     */
    suspend fun releases(
        repoFullName: String,
        token: String? = null
    ): List<PluginRelease> = withContext(Dispatchers.IO) {
        if (!isValidRepoName(repoFullName)) {
            throw PluginApiException("仓库名不合法：$repoFullName")
        }
        val cacheKey = "releases:${repoFullName.lowercase()}"
        cache[cacheKey]?.let { entry ->
            if (System.currentTimeMillis() - entry.ts <= RELEASE_TTL_MS) {
                @Suppress("UNCHECKED_CAST")
                return@withContext entry.value as List<PluginRelease>
            }
        }

        val viaUngh = runCatching { releasesViaUngh(repoFullName) }.getOrNull()
        val usable = if (!viaUngh.isNullOrEmpty()) {
            viaUngh
        } else {
            val viaApi = runCatching { releasesViaApi(repoFullName, token) }
            viaApi.getOrElse { e ->
                // 两套都不通才报错，报 ungh 的原始原因（它才是第一顺位）
                throw e
            }.ifEmpty { viaUngh.orEmpty() }
        }

        cache[cacheKey] = CacheEntry(usable, System.currentTimeMillis())
        usable
    }

    // ------------------------------------------------- ungh.cc（无鉴权数据代理）

    private data class UnghAsset(
        val size: Long? = null,
        val downloadUrl: String? = null,
        val updatedAt: String? = null,
        val contentType: String? = null
    )

    private data class UnghRelease(
        val tag: String? = null,
        val name: String? = null,
        val draft: Boolean? = null,
        val prerelease: Boolean? = null,
        val publishedAt: String? = null,
        val markdown: String? = null,
        val assets: List<UnghAsset>? = null
    )

    private data class UnghReleasesResponse(val releases: List<UnghRelease>? = null)

    /**
     * ungh 的资产里没有 `name` 字段，只有下载地址 —— 名字只能从 URL 末段取。
     * 末段被百分号编码过（中文文件名），这里解回来，否则显示成一串 `%E4%B8%AD`。
     */
    private suspend fun releasesViaUngh(repoFullName: String): List<PluginRelease> {
        val url = "https://ungh.cc/repos/$repoFullName/releases"
        val body = PluginHttp.getText(url, null)
        val parsed = gson.fromJson(body, UnghReleasesResponse::class.java)
            ?: throw PluginApiException("ungh 返回了空结果")
        val list = parsed.releases.orEmpty().map { r ->
            PluginRelease(
                tagName = r.tag,
                name = r.name,
                publishedAt = r.publishedAt,
                prerelease = r.prerelease,
                draft = r.draft,
                body = r.markdown,
                assets = r.assets.orEmpty().map { a ->
                    PluginAsset(
                        name = a.downloadUrl.orEmpty().substringAfterLast('/')
                            .let { decodeUrlSegment(it) },
                        size = a.size,
                        downloadUrl = a.downloadUrl,
                        updatedAt = a.updatedAt
                    )
                }
            )
        }
        return list.filter { !it.isDraft }.filter { it.installableAssets.isNotEmpty() }
    }

    private fun decodeUrlSegment(raw: String): String =
        runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)

    private suspend fun releasesViaApi(
        repoFullName: String,
        token: String?
    ): List<PluginRelease> {
        val url = "$API_ROOT/repos/$repoFullName/releases".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("per_page", "10")
            .build()
            .toString()

        val body = PluginHttp.getText(url, token)
        val parsed = try {
            gson.fromJson(body, Array<PluginRelease>::class.java)?.toList().orEmpty()
        } catch (e: JsonSyntaxException) {
            throw PluginApiException("解析版本列表失败：${e.message}")
        }
        return parsed.filter { !it.isDraft }.filter { it.installableAssets.isNotEmpty() }
    }

    /** 仓库名必须是 `owner/repo` 且字符受限，避免被拼进 URL 路径 */
    fun isValidRepoName(name: String): Boolean {
        if (name.length !in 3..140) return false
        val parts = name.split('/')
        if (parts.size != 2) return false
        val allowed = Regex("^[A-Za-z0-9._-]+$")
        return parts.all { allowed.matches(it) && it.isNotBlank() && it != "." && it != ".." }
    }

    /** 下载 APK 资产到指定文件，返回本地文件（失败会删半截） */
    suspend fun downloadAsset(
        asset: PluginAsset,
        destDir: java.io.File,
        token: String? = null,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): java.io.File {
        val name = PluginHttp.safeFileName(asset.fileName)
        val dest = java.io.File(destDir, name)
        return PluginHttp.download(
            url = asset.url,
            dest = dest,
            token = token,
            maxBytes = PluginHttp.MAX_APK_BYTES,
            onProgress = onProgress
        )
    }

    /** 供界面做「刷新」时丢缓存；不清空的话下拉刷新会拿到 10 分钟内的旧列表 */
    fun invalidate() {
        cache.clear()
    }
}
