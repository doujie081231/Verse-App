package com.verse.explorer.app.plugin

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.verse.explorer.core.plugin.GitHubPluginApi
import com.verse.explorer.core.plugin.PluginAsset
import com.verse.explorer.core.plugin.PluginHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 从 GitHub Releases 拿到 APK，校验后交给系统安装器。
 *
 * 刻意不自己调 PackageInstaller 静默装：插件是全权限 APK，安装过程必须让用户在
 * 系统界面里亲眼看到「来源」「权限」这两屏，并保留随时取消的机会。
 */
object PluginInstaller {

    private const val TAG = "PluginInstaller"

    private const val DIR_NAME = "plugin_download"

    private fun downloadDir(context: Context): File =
        File(context.cacheDir, DIR_NAME).apply { mkdirs() }

    /** 清掉上一次的残留包：一次只留一个，避免缓存目录堆成几十个 APK */
    fun clearCache(context: Context) {
        runCatching {
            downloadDir(context).listFiles()?.forEach { it.delete() }
        }
    }

    /**
     * 下载 + 解析 + 阻断判断，返回可安装文件。
     * 任一步失败都会删掉半成品并抛出带原因文案的异常。
     *
     * @param onProgress (已下载, 总量)
     */
    suspend fun download(
        context: Context,
        asset: PluginAsset,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Pair<File, ApkInspection> = withContext(Dispatchers.IO) {
        clearCache(context)
        val token = PluginStore.token(context)
        val file = GitHubPluginApi.downloadAsset(
            asset = asset,
            destDir = downloadDir(context),
            token = token,
            onProgress = onProgress
        )

        // API 给了摘要就必须对上：中途被 CDN/代理替换是最容易被忽略的投毒路径
        val expected = asset.sha256FromApi
        if (expected.isNotEmpty()) {
            val actual = PluginHttp.sha256(file)
            if (!actual.equals(expected, ignoreCase = true)) {
                file.delete()
                throw IllegalStateException(
                    "文件校验失败：GitHub 给出的 sha256 与下载结果不一致，已删除该文件"
                )
            }
        }

        val inspection = PluginApkInspector.inspect(context, file)
        if (inspection == null) {
            file.delete()
            throw IllegalStateException("无法解析这个 APK，文件可能已损坏")
        }

        val blocked = PluginApkInspector.blockingReason(context, inspection)
        if (blocked != null) {
            file.delete()
            throw IllegalStateException(blocked)
        }

        file to inspection
    }

    /** SHA-256，用于来源审计（API 未给摘要时也留一份本地计算值） */
    suspend fun sha256(file: File): String = withContext(Dispatchers.IO) { PluginHttp.sha256(file) }

    /** 交给系统安装器。返回失败原因（启动安装界面本身失败时） */
    fun install(context: Context, file: File): String? {
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            null
        }.getOrElse { e ->
            Log.w(TAG, "启动安装器失败: ${e.message}")
            "无法启动安装程序：${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** 写下来源记录，供「从哪装的」回查 */
    fun recordSource(
        context: Context,
        inspection: ApkInspection,
        repoFullName: String,
        releaseTag: String,
        assetName: String,
        sha256: String
    ) {
        PluginStore.putSource(
            context,
            PluginSourceRecord(
                packageName = inspection.packageName,
                repoFullName = repoFullName,
                releaseTag = releaseTag,
                assetName = assetName,
                sha256 = sha256,
                installedAt = System.currentTimeMillis()
            )
        )
    }

    /** 打开系统的应用详情页：卸载、看权限都在这里，我们不做静默卸载 */
    fun openAppDetails(context: Context, packageName: String): Boolean {
        return runCatching {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            true
        }.getOrDefault(false)
    }

    /** 用浏览器打开仓库主页 / Release 页面，方便用户自己核对作者与源码 */
    fun openUrl(context: Context, url: String): Boolean {
        if (!url.startsWith("https://github.com/")) return false
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            true
        }.getOrDefault(false)
    }
}
