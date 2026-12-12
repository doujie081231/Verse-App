package com.verse.explorer.core.plugin

import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 精选市场（官方索引）与插件包清单。
 *
 * 为什么要有一个自己的索引：手机网络下 api.github.com 基本不可达，纯 GitHub 发现等于没有市场。
 * 所以索引本身放在国内可达的 Gitee 上（`gitee.com/<owner>/<repo>/raw/<branch>/index.json`），
 * 客户端只拉这一份 JSON；包仍然由作者自己的地址分发（Gitee raw / GitHub Release 镜像），
 * 我们不转存任何插件包 —— 索引是「目录」，不是「仓库」。
 *
 * 索引格式与 VersePC2 保持一致，端上靠 [PluginIndexEntry.platforms] 区分：
 * 没写 platforms 视为「未标注」，界面上会标出来但不隐藏。
 */

/** index.json 里的一项 */
data class PluginIndexEntry(
    val id: String? = null,
    val name: String? = null,
    val version: String? = null,
    val description: String? = null,
    val author: String? = null,
    val icon: String? = null,
    val category: String? = null,
    @SerializedName("downloadUrl")
    val downloadUrl: String? = null,
    val sha256: String? = null,
    val size: Long? = null,
    /** ["android"] / ["windows"] / 不写 */
    val platforms: List<String>? = null,
    /** "apk" / "page" / 不写（按下载文件后缀判断） */
    val type: String? = null,
    @SerializedName("minAppVersion")
    val minAppVersion: String? = null
) {
    val pluginId: String get() = id.orEmpty()
    val title: String get() = name?.takeIf { it.isNotBlank() } ?: pluginId
    val ver: String get() = version?.takeIf { it.isNotBlank() } ?: "-"
    val authorText: String get() = author?.takeIf { it.isNotBlank() } ?: "未署名"
    val descText: String get() = description?.trim().orEmpty()
    val download: String get() = downloadUrl.orEmpty()
    val byteSize: Long get() = size ?: 0L
    val sha: String
        get() = sha256.orEmpty().trim().lowercase()
            .takeIf { it.length == 64 && it.all { c -> c in "0123456789abcdef" } } ?: ""

    /** 没写 platforms 时是「未知」，仍然展示；明确写了 windows 才判为 PC 专用 */
    val androidCompatible: Boolean
        get() {
            val list = platforms ?: return true
            if (list.isEmpty()) return true
            return list.any {
                it.equals("android", true) || it.equals("all", true) || it.equals("universal", true)
            }
        }

    val isPcOnly: Boolean get() = !androidCompatible

    /** 内置示例包用 `sample:` 前缀，不打网络 */
    val isBuiltinSample: Boolean get() = download.startsWith("sample:", ignoreCase = true)

    /** 下载文件是什么类型：优先看声明的 type，其次看后缀 */
    val kind: PluginKind
        get() = when {
            type.equals("apk", true) -> PluginKind.APK
            type.equals("page", true) -> PluginKind.PAGE
            type.equals("script", true) -> PluginKind.SCRIPT
            type.equals("renderer", true) -> PluginKind.RENDERER
            download.endsWith(".apk", true) -> PluginKind.APK
            download.endsWith(".zip", true) -> PluginKind.PAGE
            else -> PluginKind.UNKNOWN
        }

    val sizeText: String
        get() {
            val bytes = byteSize
            if (bytes <= 0) return "未知大小"
            val mb = bytes / 1024.0 / 1024.0
            return if (mb >= 1) String.format("%.1f MB", mb) else "${(bytes / 1024).coerceAtLeast(1)} KB"
        }
}

data class PluginIndexFile(
    val plugins: List<PluginIndexEntry>? = null,
    @SerializedName("updatedAt")
    val updatedAt: String? = null,
    val name: String? = null
)

enum class PluginKind(val label: String) {
    APK("功能 APK"),
    RENDERER("渲染器"),
    PAGE("页面"),
    SCRIPT("脚本"),
    UNKNOWN("未知")
}

/**
 * 插件包里的 plugin.json。
 *
 * 字段照 VersePC2 的写法（`main` / `ui.pages[]`），这样作者写一份清单两边都能认；
 * 但页面**入口**在安卓端要求是 html（`entry`），PC 的 Vue 组件（`component`）跑不了，
 * 这种情况在安装时直接拒掉并说明原因，不做「装上了却打不开」。
 */
data class PluginManifest(
    val id: String? = null,
    val name: String? = null,
    val version: String? = null,
    val author: String? = null,
    val description: String? = null,
    val icon: String? = null,
    val category: String? = null,
    val main: String? = null,
    val platforms: List<String>? = null,
    val ui: PluginUiDecl? = null,
    @SerializedName("minAppVersion")
    val minAppVersion: String? = null,
    val permissions: List<String>? = null,
    /**
     * 插件形态：`page`（默认，有 html 界面）或 `script`（无界面，按钩子跑一段 js）。
     *
     * 两种形态不是二选一的对立物：一个包可以既有页面又有脚本，
     * 此时 [kind] 仍写 `page`，脚本靠 [hooks] 非空来启用。
     */
    val kind: String? = null,
    /** script 形态的入口 js，相对插件目录 */
    val script: String? = null,
    /** script 形态的触发时机，见 [PluginHooks]；写错的名字直接忽略 */
    val hooks: List<String>? = null,
    /**
     * 扩展点声明：插件往宿主界面的哪些位置放东西。
     *
     * 这是「插件能改应用」的唯一入口 —— 宿主不认识插件的任何代码，
     * 只认识这几个固定的槽位；插件说自己往槽位里放什么，宿主负责渲染。
     * 没声明的槽位，插件碰不到。
     */
    val contributes: PluginContributes? = null
) {
    val pluginId: String get() = id.orEmpty().trim()
    val title: String get() = name?.takeIf { it.isNotBlank() } ?: pluginId
    val ver: String get() = version?.takeIf { it.isNotBlank() } ?: "0.0.0"

    /** script 入口相对路径（空串表示没声明） */
    val scriptPath: String get() = script?.trim().orEmpty()

    /**
     * 有脚本段落要执行吗。
     *
     * 判定不只看 [kind]：写 `kind: "page"` 但带了 `hooks` 的包同样要跑脚本，
     * 因为「页面 + 钩子」是合法组合（比如种子地图打开时有界面，建实例时自动记一条）。
     */
    val hasScript: Boolean get() = scriptPath.isNotEmpty() && validHooks.isNotEmpty()

    /** 只声明了脚本、没有可用页面的纯脚本包 */
    val isScriptOnly: Boolean
        get() = kind.equals("script", true) && ui?.pages.orEmpty().none { it.isAndroidPage }

    /** 过滤到宿主认识的钩子名，去重保序 */
    val validHooks: List<String>
        get() = hooks.orEmpty()
            .map { it.trim() }
            .filter { it in PluginHooks.ALL }
            .distinct()
}

/**
 * 脚本钩子的触发时机白名单。
 *
 * 只开放宿主**已经稳定发出**的几个时点。多一个钩子就多一条「插件在用户看不见的时候
 * 干活」的路径，所以这里刻意做得比页面 API 更窄：宿主不发的时点，插件写了也不会跑。
 */
object PluginHooks {
    /** 应用启动后（冷启动完成、首帧已出） */
    const val APP_START = "onAppStart"

    /** 游戏启动前；此时实例已确定、还没起 JVM */
    const val LAUNCH_BEFORE = "onLaunchBefore"

    /** 游戏进程退出后 */
    const val LAUNCH_AFTER = "onLaunchAfter"

    /** 新建实例完成后 */
    const val INSTANCE_CREATED = "onInstanceCreated"

    val ALL = listOf(APP_START, LAUNCH_BEFORE, LAUNCH_AFTER, INSTANCE_CREATED)
}

data class PluginUiDecl(
    val pages: List<PluginPageDecl>? = null
)

data class PluginPageDecl(
    val id: String? = null,
    val title: String? = null,
    val icon: String? = null,
    /** 安卓端页面入口：一个自包含的 html（可带同目录 css/js） */
    val entry: String? = null,
    /** PC 端 Vue 组件入口，安卓端不支持 */
    val component: String? = null
) {
    val pageId: String get() = id?.takeIf { it.isNotBlank() } ?: "main"
    val pageTitle: String get() = title?.takeIf { it.isNotBlank() } ?: pageId
    val entryPath: String get() = entry?.trim().orEmpty()
    val isAndroidPage: Boolean get() =
        entryPath.isNotEmpty() &&
            (entryPath.endsWith(".html", true) || entryPath.endsWith(".htm", true))
}

/**
 * 扩展点声明。每个槽位对应宿主界面上一处**固定**的挂载位置：
 *
 * | 槽位 | 宿主位置 | 需要的权限 |
 * |---|---|---|
 * | `nav` | 顶部横向导航（一级入口） | `ui.nav` |
 * | `resourceTabs` | 资源中心左栏分类 | `ui.tabs` |
 * | `settings` | 设置页「插件设置」分组 | `ui.settings` |
 * | `gameTabs` | 单个实例详情页的左栏（跟着实例走） | `ui.gameTabs` |
 *
 * 只声明不够 —— 对应权限必须被用户授予，否则宿主忽略这一项。
 * 这样「插件要改界面」是一件安装时就能看见、能拒绝的事。
 *
 * [gameTabs] 和其余三个的区别：那三个是全局入口，点开跟实例无关；
 * gameTabs 是**上下文入口**，宿主打开它时会把当前实例 id 带进去，
 * 插件因此能直接对着「这个存档/这个模组列表」干活。
 */
data class PluginContributes(
    val nav: List<PluginNavDecl>? = null,
    @SerializedName("resourceTabs") val resourceTabs: List<PluginResourceTabDecl>? = null,
    val settings: List<PluginSettingsDecl>? = null,
    @SerializedName("gameTabs") val gameTabs: List<PluginGameTabDecl>? = null
)

/** 实例详情页左栏新增一项 */
data class PluginGameTabDecl(
    val id: String? = null,
    val title: String? = null,
    val icon: String? = null,
    /** 本插件内的 html 入口，留空则用 ui.pages 的第一个 */
    val page: String? = null,
    val order: Int? = null
)

/** 导航项：点了跳到本插件的某个页面 */
data class PluginNavDecl(
    val id: String? = null,
    val title: String? = null,
    /** 图标名，宿主内置图标集里的键（见 PluginIcons）；不认识的键退化成通用图标 */
    val icon: String? = null,
    /** 本插件内的 html 入口，留空则用 ui.pages 的第一个 */
    val page: String? = null,
    /** 排序权重，越小越靠前；同权重按安装顺序 */
    val order: Int? = null
)

/** 资源中心左栏新增一个分类 */
data class PluginResourceTabDecl(
    val id: String? = null,
    val title: String? = null,
    val icon: String? = null,
    val page: String? = null,
    val order: Int? = null
)

/** 设置页新增一个分组入口 */
data class PluginSettingsDecl(
    val id: String? = null,
    val title: String? = null,
    val summary: String? = null,
    val icon: String? = null,
    val page: String? = null,
    val order: Int? = null
)

/**
 * 官方索引的拉取。索引放在国内可达的地址，所以不需要镜像层；
 * 拉不到就直接报错上去 —— 不再回落到随包内置清单，避免「索引挂了」被
 * 一份内置示例掩盖成「市场里就这几个」。
 */
object PluginIndexApi {

    /**
     * 索引地址。
     *
     * 只留通用 `index.json`：仓库里**没有** `android-index.json`（2026-12 实测 404），
     * 它原先排在第一位，等于每次刷新都先白打一次 404，还多给 Gitee 一次风控机会。
     * 通用索引内部用 `platforms` 字段区分平台，安卓端自己过滤即可。
     */
    val INDEX_URLS = listOf(
        "https://gitee.com/doujie081231/verseplugin/raw/master/index.json"
    )

    private val gson = Gson()

    private const val TTL_MS = 30 * 60_000L
    @Volatile
    private var cached: Cached? = null

    private data class Cached(val list: List<PluginIndexEntry>, val at: Long, val url: String)

    suspend fun fetch(force: Boolean = false): IndexResult = withContext(Dispatchers.IO) {
        val hit = cached
        if (!force && hit != null && System.currentTimeMillis() - hit.at <= TTL_MS) {
            return@withContext IndexResult(hit.list, hit.url, fromCache = true)
        }

        var lastError: String? = null
        for (url in INDEX_URLS) {
            try {
                val body = PluginHttp.getText(url)
                val parsed = try {
                    gson.fromJson(body, PluginIndexFile::class.java)
                } catch (e: JsonSyntaxException) {
                    throw PluginApiException("索引格式错误：${e.message}")
                }
                val list = parsed?.plugins.orEmpty()
                    .filter { it.pluginId.isNotBlank() && it.download.isNotBlank() }
                if (list.isEmpty()) {
                    lastError = "索引里没有插件"
                    continue
                }
                cached = Cached(list, System.currentTimeMillis(), url)
                return@withContext IndexResult(list, url, fromCache = false)
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
            }
        }
        throw PluginApiException(lastError ?: "索引拉取失败")
    }

    fun invalidate() {
        cached = null
    }

    data class IndexResult(
        val entries: List<PluginIndexEntry>,
        val sourceUrl: String,
        val fromCache: Boolean
    )
}
