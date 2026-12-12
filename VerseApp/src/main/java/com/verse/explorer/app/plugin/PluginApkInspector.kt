package com.verse.explorer.app.plugin

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/** 从插件中心安装时留下的来源记录，用于事后审计与「从哪来的」回查 */
data class PluginSourceRecord(
    val packageName: String = "",
    val repoFullName: String = "",
    val releaseTag: String = "",
    val assetName: String = "",
    val sha256: String = "",
    val installedAt: Long = 0L
)

/** 本地 APK 的静态解析结果（装之前能看到的全部信息） */
data class ApkInspection(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val label: String,
    /** 声明方式：V2 / V1 / ALT，空表示这不是插件 APK */
    val pluginKinds: List<String>,
    /** 签名证书 SHA-256（多签名时取第一个，仅用于展示与一致性比对） */
    val signerSha256: String,
    val minSdk: Int,
    val targetSdk: Int,
    val sizeBytes: Long,
    val supportedAbis: List<String>,
    /** 是否为 64 位设备上装不了 32 位库等兼容问题，非阻断 */
    val abiWarning: String? = null
) {
    val isPlugin: Boolean get() = pluginKinds.isNotEmpty()

    val kindText: String get() = pluginKinds.joinToString("/")

    val versionText: String get() = versionName.ifBlank { versionCode.toString() }

    val sizeText: String
        get() {
            if (sizeBytes <= 0) return "未知"
            val mb = sizeBytes / 1024.0 / 1024.0
            return if (mb >= 1) String.format("%.1f MB", mb) else "${(sizeBytes / 1024).coerceAtLeast(1)} KB"
        }

    /** 界面上只露前 16 位，完整值进日志/审计记录 */
    val signerShort: String get() = if (signerSha256.length >= 16) signerSha256.take(16) + "…" else signerSha256
}

/**
 * 装之前先把 APK 拆开看清楚。
 *
 * 这一步不是「保险起见看一眼」—— 插件是第三方 APK，用户点一下就会把整个
 * 渲染器链路交出去。所以必须确认三件事再交给系统安装器：
 *  1. 它确实是插件（带 fclPlugin* 元数据），不是伪装成插件的一般应用；
 *  2. 它不是本应用自己（防伪装成「Verse 更新包」覆盖安装）；
 *  3. 若同包名已安装，签名必须一致（系统会拒装，但我们要提前讲清楚为什么）。
 */
object PluginApkInspector {

    private const val TAG = "PluginInspector"

    private const val META_V2 = "fclPlugin_V2"
    private const val META_V1 = "fclPlugin"
    private const val META_ALT = "zalithRendererPlugin"

    fun inspect(context: Context, file: File): ApkInspection? {
        if (!file.isFile || file.length() <= 0L) return null
        val pm = context.packageManager
        val flags = PackageManager.GET_META_DATA or
            (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0)

        val info: PackageInfo = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(file.absolutePath, flags)
        }.onFailure { Log.w(TAG, "解析 APK 失败: ${it.message}") }.getOrNull() ?: return null

        val appInfo = info.applicationInfo ?: return null
        // getPackageArchiveInfo 不会填充这两个路径，补上才能取到应用名
        appInfo.sourceDir = file.absolutePath
        appInfo.publicSourceDir = file.absolutePath

        val label = runCatching { appInfo.loadLabel(pm).toString() }
            .getOrDefault(info.packageName)

        val kinds = pluginKinds(appInfo.metaData)

        return ApkInspection(
            packageName = info.packageName,
            versionName = info.versionName.orEmpty(),
            versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong(),
            label = label,
            pluginKinds = kinds,
            signerSha256 = signerDigest(info, pm),
            minSdk = if (Build.VERSION.SDK_INT >= 24) info.applicationInfo?.minSdkVersion ?: 0 else 0,
            targetSdk = info.applicationInfo?.targetSdkVersion ?: 0,
            sizeBytes = file.length(),
            supportedAbis = readAbis(file)
        ).let { it.copy(abiWarning = abiWarning(it)) }
    }

    private fun pluginKinds(metaData: android.os.Bundle?): List<String> {
        if (metaData == null) return emptyList()
        val kinds = mutableListOf<String>()
        val v2 = runCatching { metaData.getInt(META_V2, -1) }.getOrDefault(-1)
        if (v2 > 0) kinds.add("V2")
        val v1 = runCatching { metaData.getBoolean(META_V1, false) }.getOrDefault(false)
        if (v1) kinds.add("V1")
        val alt = runCatching { metaData.getBoolean(META_ALT, false) }.getOrDefault(false)
        if (alt) kinds.add("ALT")
        return kinds
    }

    private fun signerDigest(info: PackageInfo, pm: PackageManager): String {
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            if (Build.VERSION.SDK_INT >= 28) {
                val signing = info.signingInfo ?: return ""
                val signers = signing.apkContentsSigners
                if (signers.isEmpty()) return ""
                digest.digest(signers[0].toByteArray()).joinToString("") { "%02x".format(it) }
            } else {
                @Suppress("DEPRECATION")
                val signatures = info.signatures
                if (signatures.isNullOrEmpty()) return ""
                digest.digest(signatures[0].toByteArray()).joinToString("") { "%02x".format(it) }
            }
        }.getOrDefault("")
    }

    /** 读 APK 内的 lib/<abi>/ 目录，判断它带了哪些架构的原生库 */
    private fun readAbis(file: File): List<String> {
        return runCatching {
            ZipFile(file).use { zip ->
                zip.entries().asSequence()
                    .mapNotNull { entry ->
                        val name = entry.name
                        if (!name.startsWith("lib/")) return@mapNotNull null
                        name.split('/').getOrNull(1)?.takeIf { it.isNotBlank() }
                    }
                    .distinct()
                    .toList()
            }
        }.getOrDefault(emptyList())
    }

    private fun abiWarning(inspection: ApkInspection): String? {
        if (inspection.supportedAbis.isEmpty()) return null // 纯 Java 插件，无原生库
        val device = Build.SUPPORTED_ABIS.toSet()
        val matched = inspection.supportedAbis.any { it in device }
        return if (matched) null else {
            "该插件只包含 ${inspection.supportedAbis.joinToString("/")} 库，与本机（${Build.SUPPORTED_ABIS.firstOrNull().orEmpty()}）不匹配，安装后可能不会生效"
        }
    }

    /**
     * 交给系统安装器之前的阻断判断。
     * 返回非空字符串即为「不能装」的原因，空表示可以继续。
     */
    fun blockingReason(context: Context, inspection: ApkInspection): String? {
        if (!inspection.isPlugin) {
            return "这不是插件包：没有声明 fclPlugin / fclPlugin_V2 / zalithRendererPlugin 中的任何一项"
        }
        if (inspection.packageName == context.packageName) {
            return "该 APK 的包名与本应用相同，可能伪装成 Verse 更新包，已拒绝安装"
        }
        val pm = context.packageManager
        val installed = runCatching { pm.getPackageInfo(inspection.packageName, 0) }.getOrNull()
        if (installed != null) {
            val installedSigner = installedSigner(pm, inspection.packageName)
            if (installedSigner.isNotBlank() && inspection.signerSha256.isNotBlank() &&
                !installedSigner.equals(inspection.signerSha256, ignoreCase = true)
            ) {
                return "已安装同包名插件，但签名不一致，系统会拒绝覆盖安装。" +
                    "请先卸载旧版（${inspection.packageName}）再安装"
            }
            // 降级安装：系统同样会拒，提前说明比让安装器弹一句英文错误好
            val installedVersion = if (Build.VERSION.SDK_INT >= 28) {
                installed.longVersionCode
            } else {
                @Suppress("DEPRECATION") installed.versionCode.toLong()
            }
            if (inspection.versionCode < installedVersion) {
                return "所选版本（${inspection.versionCode}）低于已安装版本（$installedVersion），" +
                    "系统不允许降级安装。请先卸载旧版或选择更新的版本"
            }
        }
        return null
    }

    private fun installedSigner(pm: PackageManager, packageName: String): String {
        return runCatching {
            val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0
            val info = pm.getPackageInfo(packageName, flags)
            val digest = MessageDigest.getInstance("SHA-256")
            if (Build.VERSION.SDK_INT >= 28) {
                val signers = info.signingInfo?.apkContentsSigners.orEmpty()
                if (signers.isEmpty()) return ""
                digest.digest(signers[0].toByteArray()).joinToString("") { "%02x".format(it) }
            } else {
                @Suppress("DEPRECATION")
                val signatures = info.signatures
                if (signatures.isNullOrEmpty()) return ""
                digest.digest(signatures[0].toByteArray()).joinToString("") { "%02x".format(it) }
            }
        }.getOrDefault("")
    }
}
