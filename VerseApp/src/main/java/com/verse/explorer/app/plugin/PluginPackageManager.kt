package com.verse.explorer.app.plugin

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.verse.explorer.core.plugin.PluginContributes
import com.verse.explorer.core.plugin.PluginGameTabDecl
import com.verse.explorer.core.plugin.PluginHooks
import com.verse.explorer.core.plugin.PluginHttp
import com.verse.explorer.core.plugin.PluginIndexEntry
import com.verse.explorer.core.plugin.PluginManifest
import com.verse.explorer.core.plugin.PluginNavDecl
import com.verse.explorer.core.plugin.PluginResourceTabDecl
import com.verse.explorer.core.plugin.PluginSettingsDecl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipInputStream

/**
 * 页面插件包（zip）的下载、校验、解包、安装、卸载。
 *
 * 为什么用 zip + html 而不是「插件二进制的 dex / 动态加载」：
 *  - 安卓端没有可用的 JVM 注入点，插件跑不进游戏进程，只能跑在自己的容器里；
 *  - 用 WebView 承载页面，插件能力被系统沙箱关住，最坏情况是一个页面挂了，不是整机被接管；
 *  - 页面插件不需要「安装未知应用」权限，装上就能用、随时能删。
 *
 * 三条硬约束（zip 是外部输入，解包是最高危的一步）：
 *  1. 条目名一律净化，绝对路径 / `..` / 盘符直接中断整个安装，不「尽量跳过」；
 *  2. 解压总量和条目数封顶，防 zip 炸弹；
 *  3. 插件 id 必须匹配受限字符集，因为它同时是磁盘目录名。
 */
object PluginPackageManager {

    private const val TAG = "PluginPackage"

    private const val DIR_NAME = "plugin_packages"
    private const val INSTALLED_JSON = "installed.json"
    private const val MAX_TOTAL_UNCOMPRESSED = 64L * 1024 * 1024
    private const val MAX_ENTRIES = 800
    private const val MAX_MANIFEST_BYTES = 512 * 1024

    private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9._-]{0,47}$")

    private val gson = Gson()

    // ------------------------------------------------------------- 数据模型

    /** 插件内的一个页面 */
    data class PageEntry(
        val id: String,
        val title: String,
        /** 相对插件目录的 html 路径（已校验不含穿越） */
        val entry: String,
        val icon: String?
    )

    /** 已安装的页面插件 */
    data class InstalledPagePlugin(
        val id: String,
        val name: String,
        val version: String,
        val author: String,
        val description: String,
        val pages: List<PageEntry>,
        val installedAt: Long,
        val sha256: String,
        val sourceUrl: String,
        val kind: String,
        /** 宿主实际授予的权限（不是插件声明的） */
        val permissions: List<String> = emptyList(),
        /** 插件声明往哪些宿主位置放东西（实际生效还要看权限与入口是否存在） */
        val contributes: PluginContributes? = null,
        /** 脚本入口（相对插件目录）；null 表示这个包没有脚本段落 */
        val scriptPath: String? = null,
        /** 已过滤到宿主认识的钩子名 */
        val hooks: List<String> = emptyList()
    ) {
        val versionText: String get() = version.ifBlank { "-" }
        val pageCount: Int get() = pages.size
        val hasScript: Boolean get() = !scriptPath.isNullOrBlank() && hooks.isNotEmpty()
        val kindText: String
            get() = when {
                kind == "apk" -> "功能 APK"
                hasScript && pages.isEmpty() -> "脚本插件"
                hasScript -> "页面 + 脚本"
                else -> "页面插件"
            }

        val summary: String
            get() = buildString {
                append(versionText)
                append(" · ")
                append(if (pages.isEmpty()) "无页面" else "${pages.size} 个页面")
                if (hasScript) append(" · ${hooks.size} 个钩子")
                if (author.isNotBlank()) {
                    append(" · ")
                    append(author)
                }
            }
    }

    /** 落盘的安装记录（内嵌 pages，避免每次安装都重读 plugin.json） */
    private data class Record(
        val id: String? = null,
        val name: String? = null,
        val version: String? = null,
        val author: String? = null,
        val description: String? = null,
        val pages: List<PageRecord>? = null,
        @SerializedName("installedAt") val installedAt: Long? = null,
        val sha256: String? = null,
        @SerializedName("sourceUrl") val sourceUrl: String? = null,
        val kind: String? = null,
        val permissions: List<String>? = null,
        val contributes: PluginContributes? = null,
        @SerializedName("scriptPath") val scriptPath: String? = null,
        val hooks: List<String>? = null
    )

    private data class PageRecord(
        val id: String? = null,
        val title: String? = null,
        val entry: String? = null,
        val icon: String? = null
    )

    // -------------------------------------------------------------- 路径

    fun root(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun pluginDir(context: Context, id: String): File = File(root(context), id)

    private fun installedFile(context: Context): File = File(root(context), INSTALLED_JSON)

    // -------------------------------------------------------------- 扫描

    fun scan(context: Context): List<InstalledPagePlugin> {
        val file = installedFile(context)
        if (!file.exists()) return emptyList()
        val list = runCatching {
            gson.fromJson(file.readText(), Array<Record>::class.java)?.toList().orEmpty()
        }.getOrElse {
            Log.w(TAG, "读取安装记录失败: ${it.message}")
            emptyList()
        }
        return list.mapNotNull { record ->
            val id = record.id.orEmpty()
            if (id.isBlank()) return@mapNotNull null
            // 目录被人为删掉/清理过，记录就作废，不留幽灵条目
            if (!pluginDir(context, id).isDirectory) return@mapNotNull null
            InstalledPagePlugin(
                id = id,
                name = record.name.orEmpty().ifBlank { id },
                version = record.version.orEmpty(),
                author = record.author.orEmpty(),
                description = record.description.orEmpty(),
                pages = record.pages.orEmpty().mapNotNull { page ->
                    val entry = page.entry.orEmpty()
                    if (entry.isBlank()) return@mapNotNull null
                    PageEntry(
                        id = page.id.orEmpty().ifBlank { "main" },
                        title = page.title.orEmpty().ifBlank { page.id.orEmpty().ifBlank { "页面" } },
                        entry = entry,
                        icon = page.icon
                    )
                },
                installedAt = record.installedAt ?: 0L,
                sha256 = record.sha256.orEmpty(),
                sourceUrl = record.sourceUrl.orEmpty(),
                kind = record.kind.orEmpty().ifBlank { "page" },
                permissions = record.permissions.orEmpty(),
                contributes = record.contributes,
                scriptPath = record.scriptPath,
                hooks = record.hooks.orEmpty()
            )
        }.sortedByDescending { it.installedAt }
    }

    suspend fun scanAsync(context: Context): List<InstalledPagePlugin> =
        withContext(Dispatchers.IO) { scan(context) }

    // -------------------------------------------------------------- 下载

    /**
     * 按索引条目下载包到缓存目录，并对索引声明的 sha256 做校验。
     * 索引给了摘要就必须对上 —— 镜像节点能看到明文，摘要对不上就是被换了包。
     */
    suspend fun download(
        context: Context,
        entry: PluginIndexEntry,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "plugin_download").apply { mkdirs() }
        dir.listFiles()?.forEach { runCatching { it.delete() } }

        val suffix = if (entry.kind == com.verse.explorer.core.plugin.PluginKind.APK) "apk" else "zip"
        val baseName = entry.pluginId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48).ifBlank { "plugin" }
        val dest = File(dir, "$baseName.$suffix")

        if (entry.isBuiltinSample) {
            val name = entry.download.substringAfter("sample:").trim()
            if (name.isBlank() || name.contains("..") || name.contains('/')) {
                throw IllegalStateException("内置示例包名不合法")
            }
            context.assets.open("plugin_samples/$name.zip").use { input ->
                dest.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
            }
        } else {
            PluginHttp.download(entry.download, dest, maxBytes = PluginHttp.MAX_APK_BYTES, onProgress = onProgress)
        }

        if (entry.sha.isNotEmpty()) {
            val actual = PluginHttp.sha256(dest)
            if (!actual.equals(entry.sha, ignoreCase = true)) {
                dest.delete()
                throw IllegalStateException("校验失败：包内容与索引给出的 sha256 不一致，已删除")
            }
        }
        dest
    }

    // -------------------------------------------------------------- 安装

    /**
     * 权限白名单。插件在 plugin.json 里只能申请这几项，写别的名字直接忽略。
     * 这是「开放」与「可控」的分界线：谁都能发布插件，但能用什么能力由宿主说了算。
     *
     * 前两项是能力（联网 / 开外链），后四项是**界面扩展点** ——
     * 授予它们等于允许插件往主界面加东西，所以单独列出来、安装时逐项显示。
     */
    val KNOWN_PERMISSIONS = listOf(
        "network",
        "external",
        "ui.nav",
        "ui.tabs",
        "ui.settings",
        "ui.gameTabs",
        "clipboard",
        "files",
        "share",
        "notify",
        "device",
        "instances",
        "logs"
    )

    fun permissionLabel(perm: String): String = when (perm) {
        "network" -> "访问网络（https，可自行请求第三方接口）"
        "external" -> "打开外部链接 / 拉起其他应用（每次都会弹确认）"
        "ui.nav" -> "在主界面顶栏新增一个入口（新增页面会被宿主嵌在应用内打开）"
        "ui.tabs" -> "在资源中心左栏新增一个分类"
        "ui.settings" -> "在设置的「插件设置」里新增一项"
        "ui.gameTabs" -> "在单个实例的详情页左栏新增一项，并得知是哪个实例"
        "clipboard" -> "读写剪贴板（每次读取都会提示来源）"
        "files" -> "读取你亲手选中的文件，以及把你确认的内容另存为（拿不到路径，只能碰那一个文件）"
        "share" -> "调起系统分享面板（分享动作永远由你发起）"
        "notify" -> "发送通知（受系统通知权限约束，没授权会自动降级为页面提示）"
        "device" -> "震动之类的小幅设备反馈"
        "instances" -> "读取本机的实例清单、模组文件列表（只读，改不了游戏数据）"
        "logs" -> "读取某个实例的日志与崩溃报告（只读，用于诊断）"
        else -> perm
    }

    /** 敏感权限（会改变界面或读写用户数据）：安装界面上要单独强调 */
    fun isSensitive(perm: String): Boolean =
        perm == "clipboard" || perm == "files" || perm == "share" ||
            perm == "instances" || perm == "logs" || perm.startsWith("ui.")

    /** 下载完先解析、不落盘：把「它是什么、要什么权限」摆给用户看，再决定装不装 */
    data class PackageInfo(
        val id: String,
        val name: String,
        val version: String,
        val author: String,
        val description: String,
        val pages: List<PageEntry>,
        val permissions: List<String>,
        /** 脚本入口；null 表示纯页面包 */
        val scriptPath: String? = null,
        /** 声明的钩子（已过滤到宿主认识的） */
        val hooks: List<String> = emptyList()
    ) {
        val hasScript: Boolean get() = !scriptPath.isNullOrBlank() && hooks.isNotEmpty()
        val kindText: String
            get() = when {
                hasScript && pages.isEmpty() -> "脚本插件"
                hasScript -> "页面 + 脚本"
                else -> "页面插件"
            }
    }

    suspend fun peek(context: Context, zip: File): PackageInfo = withContext(Dispatchers.IO) {
        val temp = newTemp(context)
        try {
            val parsed = parseZip(zip, temp)
            PackageInfo(
                id = parsed.manifest.pluginId,
                name = parsed.manifest.title,
                version = parsed.manifest.ver,
                author = parsed.manifest.author.orEmpty(),
                description = parsed.manifest.description.orEmpty(),
                pages = parsed.pages,
                permissions = parsed.permissions,
                scriptPath = parsed.scriptPath,
                hooks = parsed.hooks
            )
        } finally {
            runCatching { temp.deleteRecursively() }
        }
    }

    /**
     * 解包并安装一个页面插件。
     *
     * @param granted 用户在确认界面同意授予的权限；没在这一项里的声明能力，运行期会被拦掉
     * @param sourceUrl 记录用：这个包从哪来的（索引地址或作者地址）
     */
    suspend fun installZip(
        context: Context,
        zip: File,
        sourceUrl: String,
        granted: Set<String> = emptySet()
    ): InstalledPagePlugin = withContext(Dispatchers.IO) {
        val sha = PluginHttp.sha256(zip)
        val temp = newTemp(context)
        try {
            val parsed = parseZip(zip, temp)
            val id = parsed.manifest.pluginId
            // 只记录真正授予了的；插件自己改 plugin.json 也提不了权
            val effective = parsed.permissions.filter { it in granted }.toSet()
            // 扩展点要在 rename 之前算：算完 contentRoot 就被挪走了
            val contributes = sanitizeContributions(parsed.manifest.contributes, parsed.pages, parsed.contentRoot)

            // 替换式安装：同 id 已存在就先清掉，避免新旧文件混在一起
            val target = pluginDir(context, id)
            if (target.exists()) target.deleteRecursively()
            if (!parsed.contentRoot.renameTo(target)) {
                parsed.contentRoot.copyRecursively(target, overwrite = true)
            }

            val installed = InstalledPagePlugin(
                id = id,
                name = parsed.manifest.title,
                version = parsed.manifest.ver,
                author = parsed.manifest.author.orEmpty(),
                description = parsed.manifest.description.orEmpty(),
                pages = parsed.pages,
                installedAt = System.currentTimeMillis(),
                sha256 = sha,
                sourceUrl = sourceUrl,
                kind = if (parsed.manifest.isScriptOnly) "script" else "page",
                permissions = effective.toList(),
                contributes = contributes,
                scriptPath = parsed.scriptPath,
                hooks = parsed.hooks
            )
            upsertRecord(context, installed)
            saveGrants(context, id, effective)
            installed
        } finally {
            runCatching { temp.deleteRecursively() }
            runCatching { zip.delete() }
        }
    }

    /** 宿主授权表：运行期只认这里，不认插件自己的声明 */
    fun grants(context: Context, id: String): Set<String> {
        if (!ID_PATTERN.matches(id)) return emptySet()
        return runCatching {
            val file = grantsFile(context)
            if (!file.exists()) return emptySet()
            val all = gson.fromJson(file.readText(), GrantsFile::class.java)
            all?.grants?.get(id).orEmpty().toSet()
        }.getOrDefault(emptySet())
    }

    private fun saveGrants(context: Context, id: String, granted: Set<String>) {
        runCatching {
            val file = grantsFile(context)
            val all = if (file.exists()) {
                gson.fromJson(file.readText(), GrantsFile::class.java) ?: GrantsFile()
            } else {
                GrantsFile()
            }
            val map = (all.grants.orEmpty()).toMutableMap()
            if (granted.isEmpty()) map.remove(id) else map[id] = granted.toList()
            file.writeText(gson.toJson(GrantsFile(map)))
        }.onFailure { Log.w(TAG, "写入授权表失败: ${it.message}") }
    }

    private data class GrantsFile(
        val grants: Map<String, List<String>>? = null
    )

    private fun grantsFile(context: Context): File = File(root(context), ".grants.json")

    private fun newTemp(context: Context): File =
        File(context.cacheDir, "plugin_unpack").apply {
            deleteRecursively()
            mkdirs()
        }

    private class ParsedPackage(
        val manifest: PluginManifest,
        val contentRoot: File,
        val pages: List<PageEntry>,
        val permissions: List<String>,
        val scriptPath: String? = null,
        val hooks: List<String> = emptyList()
    )

    /** 解包 + 校验清单与入口。安装与「只看信息」两条路共用，保证判断口径一致 */
    private fun parseZip(zip: File, temp: File): ParsedPackage {
        unzip(zip, temp)
        val contentRoot = resolveContentRoot(temp)
        val manifestFile = File(contentRoot, "plugin.json")
        if (!manifestFile.isFile) {
            throw IllegalStateException("插件包里没有 plugin.json，不是有效的插件包")
        }
        if (manifestFile.length() > MAX_MANIFEST_BYTES) {
            throw IllegalStateException("plugin.json 过大")
        }
        val manifest = runCatching {
            gson.fromJson(manifestFile.readText(), PluginManifest::class.java)
        }.getOrElse { throw IllegalStateException("plugin.json 解析失败：${it.message}") }
            ?: throw IllegalStateException("plugin.json 为空")

        val id = manifest.pluginId
        if (!ID_PATTERN.matches(id)) {
            throw IllegalStateException(
                "插件 id 不合法（$id）：只允许小写字母、数字、点、下划线、连字符"
            )
        }

        val pages = manifest.ui?.pages.orEmpty()
        val androidPages = pages.filter { it.isAndroidPage }

        // 脚本入口先解析，因为「只有脚本、没有页面」是合法形态
        val scriptPath = manifest.scriptPath
            .takeIf { it.isNotEmpty() }
            ?.let { normalizeRelative(it) }
        val hooks = manifest.validHooks
        val hasScript = scriptPath != null && hooks.isNotEmpty()
        if (scriptPath != null) {
            if (!File(contentRoot, scriptPath).isFile) {
                throw IllegalStateException("脚本入口文件不存在：$scriptPath")
            }
            if (hooks.isEmpty()) {
                throw IllegalStateException(
                    "插件声明了 script 但没有可用的 hooks。可用：" + PluginHooks.ALL.joinToString(" / ")
                )
            }
        }

        if (androidPages.isEmpty() && !hasScript) {
            val hasPcPages = pages.any { !it.component.isNullOrBlank() }
            throw IllegalStateException(
                if (hasPcPages) {
                    "这是 PC 版页面插件（Vue 组件），安卓端跑不了。请选标记为安卓的版本"
                } else {
                    "插件没有声明安卓端页面入口（plugin.json 的 ui.pages[].entry 需要指向 .html）"
                }
            )
        }

        // 入口文件必须真实存在，且路径不越界
        val resolvedPages = androidPages.map { page ->
            val entryPath = normalizeRelative(page.entryPath)
                ?: throw IllegalStateException("页面入口路径不合法：${page.entryPath}")
            if (!File(contentRoot, entryPath).isFile) {
                throw IllegalStateException("页面入口文件不存在：$entryPath")
            }
            PageEntry(
                id = page.pageId,
                title = page.pageTitle,
                entry = entryPath,
                icon = page.icon?.let { normalizeRelative(it) }
            )
        }

        val declared = manifest.permissions.orEmpty()
            .map { it.trim().lowercase() }
            .filter { it in KNOWN_PERMISSIONS }
            .distinct()

        return ParsedPackage(manifest, contentRoot, resolvedPages, declared, scriptPath, hooks)
    }

    /** 卸载：只删我们自己的目录和记录，不碰系统里的任何东西 */
    fun uninstall(context: Context, id: String): Boolean {
        if (!ID_PATTERN.matches(id)) return false
        // 先撤授权，再删文件：即使删除失败，也不留下一个还带着权限的半残插件
        runCatching { saveGrants(context, id, emptySet()) }
        val ok = runCatching { pluginDir(context, id).deleteRecursively() }.getOrDefault(false)
        val rest = scan(context).filterNot { it.id == id }
        writeRecords(context, rest)
        return ok
    }

    /** 页面入口的绝对路径（供 WebView 容器读取） */
    fun entryFile(context: Context, pluginId: String, entry: String): File? {
        val rel = normalizeRelative(entry) ?: return null
        val file = File(pluginDir(context, pluginId), rel)
        return if (file.isFile) file else null
    }

    // -------------------------------------------------------------- 内部

    /** 扩展点里用作路由片段 / 去重键的 id：太宽松会被拼进导航路由 */
    private val SLOT_ID_PATTERN = Regex("^[a-z0-9][a-z0-9._-]{0,31}$")

    /**
     * 清洗插件声明的扩展点。
     *
     * 三条规则，任何一条不满足就**丢掉这一项**而不是让整个包装不上：
     *  1. `page` 必须指向包内真实存在的文件（否则点了就是 404，比不显示更糟）；
     *  2. `id` 必须能安全拼进路由，不合法就用 `插件id/槽位/序号` 兜底；
     *  3. 标题去掉控制字符并截断，避免插件用超长文案把导航撑坏。
     *
     * 全被丢掉时返回 null，宿主就当它没声明扩展点。
     */
    private fun sanitizeContributions(
        raw: PluginContributes?,
        pages: List<PageEntry>,
        contentRoot: File
    ): PluginContributes? {
        if (raw == null) return null
        // 纯脚本包没有页面，fallbackPage 允许为空；此时只有显式写了 page 的声明能落地
        val fallbackPage = pages.firstOrNull()?.entry

        fun resolvePage(declared: String?): String? {
            val candidate = declared?.takeIf { it.isNotBlank() } ?: fallbackPage ?: return null
            val rel = normalizeRelative(candidate) ?: return null
            return if (File(contentRoot, rel).isFile) rel else null
        }

        fun cleanId(declared: String?, slot: String): String =
            declared?.trim()?.takeIf { SLOT_ID_PATTERN.matches(it) } ?: slot

        fun cleanTitle(declared: String?, fallback: String): String =
            declared.orEmpty()
                .filter { it.code >= 0x20 }
                .trim()
                .take(16)
                .ifBlank { fallback }

        val nav = raw.nav.orEmpty().mapNotNull { decl ->
            val entry = resolvePage(decl.page) ?: return@mapNotNull null
            PluginNavDecl(
                id = cleanId(decl.id, "nav"),
                title = cleanTitle(decl.title, "插件"),
                icon = decl.icon?.trim()?.takeIf { it.isNotBlank() },
                page = entry,
                order = decl.order
            )
        }
        val tabs = raw.resourceTabs.orEmpty().mapNotNull { decl ->
            val entry = resolvePage(decl.page) ?: return@mapNotNull null
            PluginResourceTabDecl(
                id = cleanId(decl.id, "tab"),
                title = cleanTitle(decl.title, "插件"),
                icon = decl.icon?.trim()?.takeIf { it.isNotBlank() },
                page = entry,
                order = decl.order
            )
        }
        val settings = raw.settings.orEmpty().mapNotNull { decl ->
            val entry = resolvePage(decl.page) ?: return@mapNotNull null
            PluginSettingsDecl(
                id = cleanId(decl.id, "settings"),
                title = cleanTitle(decl.title, "插件设置"),
                summary = decl.summary?.filter { it.code >= 0x20 }?.trim()?.take(60),
                icon = decl.icon?.trim()?.takeIf { it.isNotBlank() },
                page = entry,
                order = decl.order
            )
        }

        val gameTabs = raw.gameTabs.orEmpty().mapNotNull { decl ->
            val entry = resolvePage(decl.page) ?: return@mapNotNull null
            PluginGameTabDecl(
                id = cleanId(decl.id, "gameTab"),
                title = cleanTitle(decl.title, "插件"),
                icon = decl.icon?.trim()?.takeIf { it.isNotBlank() },
                page = entry,
                order = decl.order
            )
        }

        if (nav.isEmpty() && tabs.isEmpty() && settings.isEmpty() && gameTabs.isEmpty()) return null
        return PluginContributes(
            nav = nav.ifEmpty { null },
            resourceTabs = tabs.ifEmpty { null },
            settings = settings.ifEmpty { null },
            gameTabs = gameTabs.ifEmpty { null }
        )
    }

    private fun upsertRecord(context: Context, plugin: InstalledPagePlugin) {
        val rest = scan(context).filterNot { it.id == plugin.id }
        writeRecords(context, rest + plugin)
    }

    private fun writeRecords(context: Context, list: List<InstalledPagePlugin>) {
        val records = list.map { plugin ->
            Record(
                id = plugin.id,
                name = plugin.name,
                version = plugin.version,
                author = plugin.author,
                description = plugin.description,
                pages = plugin.pages.map { PageRecord(it.id, it.title, it.entry, it.icon) },
                installedAt = plugin.installedAt,
                sha256 = plugin.sha256,
                sourceUrl = plugin.sourceUrl,
                kind = plugin.kind,
                permissions = plugin.permissions,
                contributes = plugin.contributes,
                scriptPath = plugin.scriptPath,
                hooks = plugin.hooks
            )
        }
        runCatching {
            installedFile(context).writeText(gson.toJson(records))
        }.onFailure { Log.w(TAG, "写入安装记录失败: ${it.message}") }
    }

    /**
     * 相对路径净化。返回 null 表示这条路径不能要（绝对路径 / 穿越 / 控制字符）。
     * 注意这里不做「修一修还能用」的容错：入口路径不干净，整个包就是可疑的。
     */
    private fun normalizeRelative(raw: String?): String? {
        val path = raw.orEmpty().trim().replace('\\', '/').removePrefix("./")
        if (path.isEmpty()) return null
        if (path.startsWith("/")) return null
        if (path.contains(':')) return null
        if (path.split('/').any { it == ".." }) return null
        if (path.any { it.code < 0x20 }) return null
        return path
    }

    private fun unzip(zip: File, outDir: File) {
        var total = 0L
        var count = 0
        ZipInputStream(zip.inputStream().buffered()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                if (++count > MAX_ENTRIES) throw IllegalStateException("插件包条目过多")
                val rawName = entry.name ?: continue
                // 目录条目也要校验，穿越的目录同样能把后续文件写到外面
                val name = normalizeRelative(rawName)
                    ?: throw IllegalStateException("插件包含非法路径：$rawName")
                if (entry.isDirectory) continue
                if (name == "plugin.json") {
                    // manifest 单独限长，避免被塞一个几十兆的 json
                    val bytes = readLimited(input, MAX_MANIFEST_BYTES)
                    File(outDir, "plugin.json").writeBytes(bytes)
                    total += bytes.size
                    continue
                }
                val dest = File(outDir, name)
                val canonical = dest.canonicalFile
                if (!canonical.path.startsWith(outDir.canonicalFile.path + File.separator)) {
                    throw IllegalStateException("插件包含越界路径：$rawName")
                }
                canonical.parentFile?.mkdirs()
                var written = 0L
                canonical.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        written += read
                        total += read
                        if (total > MAX_TOTAL_UNCOMPRESSED) {
                            throw IllegalStateException("插件解压后超过 64 MB 上限")
                        }
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
                if (written == 0L) canonical.delete()
                input.closeEntry()
            }
        }
    }

    private fun readLimited(input: ZipInputStream, max: Int): ByteArray {
        val buffer = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(chunk)
            if (read <= 0) break
            buffer.write(chunk, 0, read)
            if (buffer.size() > max) throw IllegalStateException("plugin.json 过大")
        }
        return buffer.toByteArray()
    }

    /** 有的 zip 多包了一层目录：plugin.json 在唯一的子目录里就下探一层 */
    private fun resolveContentRoot(dir: File): File {
        if (File(dir, "plugin.json").isFile) return dir
        val children = dir.listFiles()?.filter { it.isDirectory }.orEmpty()
        if (children.size == 1 && File(children[0], "plugin.json").isFile) return children[0]
        return dir
    }
}
