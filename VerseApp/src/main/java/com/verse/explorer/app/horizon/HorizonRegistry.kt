package com.verse.explorer.app.horizon

import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** 注册表里一个可下载文件（schema 1 的 `versions[].file`） */
data class RegistryFile(
    val name: String,
    val url: String,
    val size: Long,
    val sha256: String,
)

/** 注册表里一个版本 */
data class RegistryVersion(
    val version: String,
    val published: String,
    val game: String,
    val changelog: String,
    val file: RegistryFile?,
)

/** 注册表里一个项目 */
data class RegistryProject(
    val id: String,
    val kind: String,
    val name: String,
    val summary: String,
    val authors: List<String>,
    val license: String,
    val icon: String,
    val source: String,
    val downloads: Long,
    val categories: List<String>,
    val tags: List<String>,
    val versions: List<RegistryVersion>,
) {
    /**
     * 原生模组（`kind` 里带 native）现在也按 `.hmod` 成品发布，目录里带文件就能装。
     * 这个字段只用于界面打「原生」标记。
     */
    val isNative: Boolean get() = kind.contains("native", ignoreCase = true)

    /** 最新一个带文件的版本（索引里版本是新的在前） */
    val installable: RegistryVersion? get() = versions.firstOrNull { it.file != null }
}

/** 在线目录的可用性 */
sealed class RegistryState {
    object Checking : RegistryState()

    data class Available(
        val projects: List<RegistryProject>,
        val fromCache: Boolean,
    ) : RegistryState()

    data class Unavailable(val reason: String) : RegistryState()
}

/**
 * Horizon 官方模组注册表客户端。
 *
 * 官方地址仍是 `https://horizon-rust.github.io/horizon-mods/index.json`（2026-12 恢复，
 * 已 646 个项目 / 7MB），但 GitHub Pages 在移动网络下很慢。本仓库 Actions 每半小时把它
 * 裁剪成只含最新版本的小索引（约 120KB gzip），挂到 release `horizon-mods-index`，
 * App 优先通过 gh-proxy.com / ghproxy.net 镜像下载，镜像都不行再回退官方原址。
 *
 * 索引格式（schema 1）：
 * ```
 * { "schema": 1, "generated": "...",
 *   "projects": [ { "id","kind","name","summary","authors","license","icon","source",
 *                   "downloads","categories","tags",
 *                   "versions": [ { "version","published","game","changelog",
 *                                   "file": { "name","url","size","sha256","signature" } } ] } ],
 *   "revoked": [ { "id","sha256","reason","date" } ] }
 * ```
 */
object HorizonRegistry {

    const val INDEX_URL = "https://horizon-rust.github.io/horizon-mods/index.json"

    /** 本仓库 release 里的裁剪索引（约 120KB gzip） */
    private const val MIRROR_ASSET_URL =
        "https://github.com/doujie081231/Verse-App/releases/download/horizon-mods-index/horizon-mods-index.json.gz"

    /** 镜像源在前、官方原址在后，逐个尝试 */
    private val INDEX_CANDIDATES = listOf(
        "https://gh-proxy.com/$MIRROR_ASSET_URL",
        "https://ghproxy.net/$MIRROR_ASSET_URL",
        MIRROR_ASSET_URL,
        INDEX_URL,
    )

    private const val CACHE_TTL_MS = 30 * 60 * 1000L
    private const val MAX_INDEX_BYTES = 16L * 1024 * 1024
    private const val MAX_UNZIPPED_BYTES = 32L * 1024 * 1024

    /** 只接受这几个 host 的下载地址：注册表本身 + GitHub Release 的跳转目标 */
    private val ALLOWED_HOSTS = setOf(
        "horizon-rust.github.io",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private const val UA =
        "VerseApp (Android; https://verselauncher.cn) HorizonRegistry/1.0"

    private fun indexFile(context: Context): File =
        File(File(context.cacheDir, "horizon-registry"), "index.json")

    /**
     * 探测并读出项目列表。
     *
     * 顺序：新鲜缓存 → 网络 → 过期缓存（离线也能看到上次的列表）→ 不可用。
     */
    suspend fun probe(context: Context, force: Boolean = false): RegistryState =
        withContext(Dispatchers.IO) {
            val cache = indexFile(context)
            val fresh = cache.isFile &&
                System.currentTimeMillis() - cache.lastModified() < CACHE_TTL_MS

            if (!force && fresh) {
                parseIndex(cache.readText())?.let {
                    return@withContext RegistryState.Available(it, fromCache = true)
                }
            }

            val fetched = runCatching { fetchIndex() }.getOrNull()
            if (fetched == null) {
                // 网络不通时退回旧缓存，比直接报错有用
                val stale = runCatching { cache.readText() }.getOrNull()
                if (stale != null) {
                    parseIndex(stale)?.let {
                        return@withContext RegistryState.Available(it, fromCache = true)
                    }
                }
                return@withContext RegistryState.Unavailable("模组目录加载失败，镜像和官方源都试过了")
            }

            val (text, projects) = fetched
            runCatching {
                cache.parentFile?.mkdirs()
                cache.writeText(text)
            }
            RegistryState.Available(projects, fromCache = false)
        }

    /** 依次尝试镜像与官方源，返回（原文, 解析结果）；全部失败抛异常 */
    private fun fetchIndex(): Pair<String, List<RegistryProject>> {
        var last: Throwable? = null
        for (url in INDEX_CANDIDATES) {
            try {
                val text = fetchText(url)
                val projects = parseIndex(text)
                if (projects != null) return text to projects
                last = IOException("索引内容无效：$url")
            } catch (t: Throwable) {
                last = t
            }
        }
        throw last ?: IOException("没有可用的索引地址")
    }

    private fun fetchText(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "application/json")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("空响应")
            // OkHttp 对带 Content-Encoding: gzip 的响应会自动解压；镜像文件是裸 .gz，需自行识别
            val bytes = readLimited(body.byteStream(), MAX_INDEX_BYTES)
            val json = if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
                GZIPInputStream(bytes.inputStream()).use { gz ->
                    readLimited(gz, MAX_UNZIPPED_BYTES)
                }
            } else {
                bytes
            }
            return String(json, Charsets.UTF_8)
        }
    }

    private fun readLimited(input: java.io.InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > limit) throw IOException("响应过大")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** 解析失败返回 null（格式变了或拿到的其实是 HTML 404 页） */
    internal fun parseIndex(text: String): List<RegistryProject>? = runCatching {
        val root = JsonParser.parseString(text).asJsonObject
        // 文档要求：读不懂更高版本的 schema 就拒绝，别猜
        val schema = root.get("schema")?.takeIf { !it.isJsonNull }?.asInt ?: 1
        if (schema > 1) return null
        val arr = root.getAsJsonArray("projects") ?: return emptyList()
        arr.mapNotNull { el ->
            val o = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val id = o.str("id")
            if (id.isBlank()) return@mapNotNull null
            val versions = o.getAsJsonArray("versions")?.mapNotNull { vEl ->
                val v = vEl.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val f = v.getAsJsonObject("file")?.let { fo ->
                    val url = fo.str("url")
                    val sha = fo.str("sha256")
                    if (url.isBlank() || sha.isBlank()) null
                    else RegistryFile(
                        name = fo.str("name").ifBlank { url.substringAfterLast('/') },
                        url = url,
                        size = fo.num("size"),
                        sha256 = sha,
                    )
                }
                RegistryVersion(
                    version = v.str("version"),
                    published = v.str("published"),
                    game = v.str("game"),
                    changelog = v.str("changelog"),
                    file = f,
                )
            } ?: emptyList()

            RegistryProject(
                id = id,
                kind = o.str("kind").ifBlank { "mod" },
                name = o.str("name").ifBlank { id },
                summary = o.str("summary"),
                authors = o.strList("authors"),
                license = o.str("license"),
                icon = o.str("icon"),
                source = o.str("source"),
                downloads = o.num("downloads"),
                categories = o.strList("categories"),
                tags = o.strList("tags"),
                versions = versions,
            )
        }
    }.getOrNull()

    /**
     * 下载并安装一个项目的最新版本。
     *
     * - 只允许 https + 白名单 host，避免注册表被改指向任意服务器；
     * - 边下边算 SHA-256，与 index 里的值不一致就丢弃；
     * - 落到 `horizon-mods/<id>.hmod`（引擎按这个目录登记内容模组）。
     */
    suspend fun install(
        context: Context,
        project: RegistryProject,
        version: RegistryVersion,
        onProgress: (Float) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val file = version.file ?: throw IOException("该版本没有可下载的文件")
            val uri = file.url.toHttpUrlOrNull()
                ?: throw IOException("下载地址无效")
            if (uri.scheme != "https" || uri.host !in ALLOWED_HOSTS) {
                throw IOException("下载地址不在允许的域名内：${uri.host}")
            }

            val dir = HorizonInstall.modsFolder(context)
            if (!dir.isDirectory && !dir.mkdirs()) {
                throw IOException("无法创建目录: ${dir.absolutePath}")
            }

            val tmpDir = File(File(context.cacheDir, "horizon-registry"), "downloads")
            tmpDir.mkdirs()
            val part = File(tmpDir, "${safeId(project.id)}.part")
            part.delete()

            val digest = MessageDigest.getInstance("SHA-256")
            val request = Request.Builder().url(uri).header("User-Agent", UA).build()

            downloadClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("下载失败：HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("下载响应为空")
                val total = body.contentLength().takeIf { it > 0 } ?: file.size
                var done = 0L
                var lastTick = 0L
                body.byteStream().use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            done += n
                            if (total > 0 && done - lastTick >= 256 * 1024) {
                                lastTick = done
                                onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
                if (total > 0 && done != total) {
                    part.delete()
                    throw IOException("下载不完整（$done/$total 字节）")
                }
            }

            val actual = digest.digest().joinToString("") {
                (it.toInt() and 0xFF).toString(16).padStart(2, '0')
            }
            if (!actual.equals(file.sha256, ignoreCase = true)) {
                part.delete()
                throw IOException("校验失败：SHA-256 与索引不一致")
            }

            val target = File(dir, "${safeId(project.id)}.hmod")
            if (target.exists() && !target.delete()) {
                part.delete()
                throw IOException("无法覆盖已存在的 ${target.name}")
            }
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            onProgress(1f)
            target
        }
    }

    /** 项目 id 直接当文件名用，先滤掉路径分隔符等危险字符 */
    private fun safeId(id: String): String {
        val cleaned = id.replace(Regex("""[^A-Za-z0-9._-]"""), "_").trim('.', '_')
        return cleaned.ifBlank { "mod" }.take(64)
    }

    private fun JsonObject.str(key: String): String =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString.orEmpty()

    private fun JsonObject.num(key: String): Long =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.let {
            runCatching { it.asLong }.getOrDefault(0L)
        } ?: 0L

    private fun JsonObject.strList(key: String): List<String> =
        getAsJsonArray(key)?.mapNotNull { el ->
            runCatching { el.asString }.getOrNull()?.takeIf { it.isNotBlank() }
        } ?: emptyList()
}
