package com.verse.explorer.app.plugin

import android.content.Context
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Api
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.ui.graphics.vector.ImageVector
import java.io.File

/**
 * 插件往宿主界面注入的一项。
 *
 * 一个 slot 就是「插件界面上多出来的一个入口」，宿主只认这四件事：
 * 标题、图标、点开哪个页面、排在多前。它不包含任何插件代码路径 ——
 * 页面永远是插件包内的一个 html，由 [PluginPageActivity] 在沙箱里渲染。
 */
data class PluginSlot(
    val pluginId: String,
    val pluginName: String,
    val id: String,
    val title: String,
    /** 设置页/列表里的副标题，导航项不用 */
    val summary: String? = null,
    val iconName: String? = null,
    /** 相对插件目录的 html 入口 */
    val pageEntry: String,
    val order: Int = 100
) {
    val key: String get() = "$pluginId/$id"
    val icon: ImageVector get() = PluginIcons.of(iconName)

    fun open(context: Context, instanceId: String? = null) {
        val app = context.applicationContext
        val plugin = runCatching { PluginPackageManager.scan(app) }
            .getOrDefault(emptyList())
            .firstOrNull { it.id == pluginId }
        if (plugin == null) {
            Toast.makeText(app, "插件已卸载", Toast.LENGTH_SHORT).show()
            return
        }
        val page = plugin.pages.firstOrNull { it.entry == pageEntry } ?: plugin.pages.firstOrNull()
        if (page == null) {
            Toast.makeText(app, "插件没有可打开的页面", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            app.startActivity(
                PluginPageActivity.intent(app, plugin, page.id, instanceId).apply {
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }.onFailure {
            Toast.makeText(app, "打不开插件页面：${it.message}", Toast.LENGTH_SHORT).show()
        }
    }
}

/** 四类扩展点的汇总。空列表 = 该槽位没有插件贡献。 */
data class Contributions(
    val nav: List<PluginSlot> = emptyList(),
    val tabs: List<PluginSlot> = emptyList(),
    val settings: List<PluginSlot> = emptyList(),
    /** 实例详情页左栏；打开时宿主会带上当前实例 id */
    val gameTabs: List<PluginSlot> = emptyList()
) {
    val isEmpty: Boolean
        get() = nav.isEmpty() && tabs.isEmpty() && settings.isEmpty() && gameTabs.isEmpty()
    val total: Int get() = nav.size + tabs.size + settings.size + gameTabs.size
}

/**
 * 已安装插件的扩展点注册表。
 *
 * 生效条件（三条全满足才出现在界面上，缺一条就静默跳过）：
 *  1. 插件声明了 `contributes` 里对应的槽位；
 *  2. 该槽位需要的权限（`ui.nav` / `ui.tabs` / `ui.settings`）**用户真的授予了**；
 *  3. 声明的 html 入口此刻仍在插件目录里（用户手动删过文件也能优雅退化）。
 *
 * 第 2 条是关键：插件无法通过改自己的 plugin.json 往界面里塞东西，
 * 界面注入能力由用户在安装时逐项同意。
 */
object PluginContributions {

    /**
     * 版本号：安装 / 卸载 / 切换总开关后自增。
     *
     * 没有它，界面只在首次组合时读一次扩展点 —— 用户装完插件看不到新入口，
     * 必须重启应用，然后以为「功能没生效」。这类「装完没反应」的反馈最难查，
     * 因为代码路径其实是对的。
     */
    private val revision = androidx.compose.runtime.mutableStateOf(0)

    /** 扩展点表变了（装了/卸了/改授权了），让已组合的界面重新读一次 */
    fun invalidate() {
        revision.value++
    }

    /**
     * Compose 侧入口：读扩展点，并在 [revision] 变化时自动重算。
     * 同步读盘（installed.json 通常几 KB），比先渲染空导航再跳一下更好。
     */
    @androidx.compose.runtime.Composable
    fun rememberPluginContributions(context: Context): Contributions {
        val rev = revision.value
        return androidx.compose.runtime.remember(rev, context) { load(context) }
    }

    fun load(context: Context): Contributions {
        // 全局开关关掉时一律不注入，方便「怀疑插件把界面搞坏」时一键排除
        if (!PluginStore.uiExtensionsEnabled(context)) return Contributions()

        val plugins = runCatching { PluginPackageManager.scan(context) }.getOrDefault(emptyList())
        if (plugins.isEmpty()) return Contributions()

        val nav = ArrayList<PluginSlot>()
        val tabs = ArrayList<PluginSlot>()
        val settings = ArrayList<PluginSlot>()
        val gameTabs = ArrayList<PluginSlot>()

        for (plugin in plugins) {
            val contributes = plugin.contributes ?: continue
            val grants = PluginPackageManager.grants(context, plugin.id)
            val dir = PluginPackageManager.pluginDir(context, plugin.id)

            fun exists(entry: String?) = entry != null && File(dir, entry).isFile

            if ("ui.nav" in grants) {
                contributes.nav.orEmpty().forEach { decl ->
                    val entry = decl.page
                    if (!exists(entry)) return@forEach
                    nav += PluginSlot(
                        pluginId = plugin.id,
                        pluginName = plugin.name,
                        id = decl.id ?: "nav",
                        title = decl.title ?: plugin.name,
                        iconName = decl.icon,
                        pageEntry = entry!!,
                        order = decl.order ?: 100
                    )
                }
            }
            if ("ui.tabs" in grants) {
                contributes.resourceTabs.orEmpty().forEach { decl ->
                    val entry = decl.page
                    if (!exists(entry)) return@forEach
                    tabs += PluginSlot(
                        pluginId = plugin.id,
                        pluginName = plugin.name,
                        id = decl.id ?: "tab",
                        title = decl.title ?: plugin.name,
                        iconName = decl.icon,
                        pageEntry = entry!!,
                        order = decl.order ?: 100
                    )
                }
            }
            if ("ui.settings" in grants) {
                contributes.settings.orEmpty().forEach { decl ->
                    val entry = decl.page
                    if (!exists(entry)) return@forEach
                    settings += PluginSlot(
                        pluginId = plugin.id,
                        pluginName = plugin.name,
                        id = decl.id ?: "settings",
                        title = decl.title ?: plugin.name,
                        summary = decl.summary,
                        iconName = decl.icon,
                        pageEntry = entry!!,
                        order = decl.order ?: 100
                    )
                }
            }
            if ("ui.gameTabs" in grants) {
                contributes.gameTabs.orEmpty().forEach { decl ->
                    val entry = decl.page
                    if (!exists(entry)) return@forEach
                    gameTabs += PluginSlot(
                        pluginId = plugin.id,
                        pluginName = plugin.name,
                        id = decl.id ?: "gameTab",
                        title = decl.title ?: plugin.name,
                        summary = plugin.name,
                        iconName = decl.icon,
                        pageEntry = entry!!,
                        order = decl.order ?: 100
                    )
                }
            }
        }

        return Contributions(
            nav = dedupe(nav),
            tabs = dedupe(tabs),
            settings = dedupe(settings),
            gameTabs = dedupe(gameTabs)
        )
    }

    /** 同插件内 id 撞了就只留第一个，并统一按 order → 标题排序 */
    private fun dedupe(list: List<PluginSlot>): List<PluginSlot> =
        list.distinctBy { it.key }
            .sortedWith(compareBy({ it.order }, { it.title }))
}

/**
 * 插件声明的图标名 → 宿主内置图标。
 *
 * 为什么不加载插件自带的图片：导航栏是系统级 UI，图标要跟着主题变色、要在
 * 各种密度下清晰，交给插件提供位图必然糊。所以只开放一组命名图标，
 * 认不出的名字退化成通用方块 —— 插件写错了不会导致入口消失。
 */
object PluginIcons {

    private val table: Map<String, ImageVector> = mapOf(
        "widgets" to Icons.Outlined.Widgets,
        "extension" to Icons.Outlined.Extension,
        "play" to Icons.Outlined.PlayArrow,
        "star" to Icons.Outlined.Star,
        "book" to Icons.Outlined.MenuBook,
        "palette" to Icons.Outlined.Palette,
        "code" to Icons.Outlined.Code,
        "game" to Icons.Outlined.SportsEsports,
        "globe" to Icons.Outlined.Public,
        "search" to Icons.Outlined.Search,
        "storage" to Icons.Outlined.Storage,
        "cloud" to Icons.Outlined.Cloud,
        "download" to Icons.Outlined.Download,
        "info" to Icons.Outlined.Info,
        "music" to Icons.Outlined.MusicNote,
        "image" to Icons.Outlined.Image,
        "folder" to Icons.Outlined.Folder,
        "link" to Icons.Outlined.Link,
        "chat" to Icons.Outlined.Chat,
        "translate" to Icons.Outlined.Translate,
        "settings" to Icons.Outlined.Settings,
        "bolt" to Icons.Outlined.Bolt,
        "api" to Icons.Outlined.Api,
        "map" to Icons.Outlined.Map,
        "bug" to Icons.Outlined.BugReport,
        "terminal" to Icons.Outlined.Terminal,
        "science" to Icons.Outlined.Science,
        "backup" to Icons.Outlined.Backup
    )

    /** 可用的图标名，文档与设置页展示用 */
    val names: List<String> get() = table.keys.sorted()

    fun of(name: String?): ImageVector {
        val key = name?.trim()?.lowercase().orEmpty()
        return table[key] ?: Icons.Outlined.Extension
    }
}
