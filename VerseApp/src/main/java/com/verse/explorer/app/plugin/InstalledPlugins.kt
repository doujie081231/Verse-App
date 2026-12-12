package com.verse.explorer.app.plugin

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.verse.explorer.launcher.renderer.RendererPluginManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 已安装插件在界面上的呈现数据 */
data class InstalledPluginInfo(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    /** V2 / V1 / ALT */
    val kinds: List<String>,
    /** 插件声明的渲染器显示名（来自 RendererPluginManager 解析结果） */
    val rendererName: String,
    val installedAt: Long,
    val apkPath: String,
    val source: PluginSourceRecord?
) {
    val kindText: String get() = kinds.joinToString("/")

    val versionText: String get() = versionName.ifBlank { versionCode.toString() }
}

/**
 * 已安装插件的扫描。
 *
 * 与 [RendererPluginManager] 用同一套识别口径（ACTION_MAIN + fclPlugin* 元数据），
 * 保证「插件页显示已安装」和「设置里渲染器候选出现」永远一致；
 * 区别只是这里额外取版本号、安装时间与来源记录，供列表展示。
 */
object InstalledPlugins {

    private const val TAG = "InstalledPlugins"

    fun scan(context: Context): List<InstalledPluginInfo> = runCatching {
        val pm = context.packageManager
        val flags = PackageManager.GET_META_DATA
        val resolved = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN), flags)
        val renderers = runCatching { RendererPluginManager.load(context, force = true) }
            .getOrDefault(emptyList())
            .associateBy { it.pluginPackage }

        val result = LinkedHashMap<String, InstalledPluginInfo>()
        for (item in resolved) {
            val appInfo = item.activityInfo?.applicationInfo ?: continue
            if (appInfo.packageName == context.packageName) continue
            if (appInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0) continue

            val kinds = pluginKinds(appInfo)
            if (kinds.isEmpty()) continue

            val packageInfo = runCatching { pm.getPackageInfo(appInfo.packageName, 0) }.getOrNull()
            val label = runCatching { appInfo.loadLabel(pm).toString() }
                .getOrDefault(appInfo.packageName)

            result[appInfo.packageName] = InstalledPluginInfo(
                packageName = appInfo.packageName,
                label = label,
                versionName = packageInfo?.versionName.orEmpty(),
                versionCode = if (Build.VERSION.SDK_INT >= 28) {
                    packageInfo?.longVersionCode ?: 0L
                } else {
                    @Suppress("DEPRECATION") (packageInfo?.versionCode ?: 0).toLong()
                },
                kinds = kinds,
                rendererName = renderers[appInfo.packageName]?.displayName.orEmpty(),
                installedAt = packageInfo?.firstInstallTime ?: 0L,
                apkPath = appInfo.sourceDir.orEmpty(),
                source = PluginStore.sourceOf(context, appInfo.packageName)
            )
        }
        Log.i(TAG, "已安装插件 ${result.size} 个")
        result.values.sortedBy { it.label }
    }.getOrElse { e ->
        Log.w(TAG, "扫描已安装插件失败: ${e.message}")
        emptyList()
    }

    suspend fun scanAsync(context: Context): List<InstalledPluginInfo> =
        withContext(Dispatchers.IO) { scan(context) }

    private fun pluginKinds(info: ApplicationInfo): List<String> {
        val meta = info.metaData ?: return emptyList()
        val kinds = mutableListOf<String>()
        val v2 = runCatching { meta.getInt("fclPlugin_V2", -1) }.getOrDefault(-1)
        if (v2 > 0) kinds.add("V2")
        if (runCatching { meta.getBoolean("fclPlugin", false) }.getOrDefault(false)) kinds.add("V1")
        if (runCatching { meta.getBoolean("zalithRendererPlugin", false) }.getOrDefault(false)) kinds.add("ALT")
        return kinds
    }
}
