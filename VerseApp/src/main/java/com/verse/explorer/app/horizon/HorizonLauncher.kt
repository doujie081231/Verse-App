package com.verse.explorer.app.horizon

import android.content.Context
import android.content.Intent
import com.google.gson.Gson
import java.io.File

/**
 * Rust 版（Horizon 安卓移植，引擎已内置 APK）的启动门面。
 *
 * 引擎 so 已随 APK 收编（jniLibs/arm64-v8a/libhorizon.so），壳层 Java 保持原包名
 * `dev.horizonlab.horizon`（native 层 JNI 反调只认这个包名）。启动入口统一走壳层的
 * SetupActivity：资源未就绪时它自己会引导下载（约 500MB，Mojang 官方端点），就绪后
 * 由用户点 Play 进入游戏。
 */
object HorizonLauncher {

    /** 主页版本选择器里的固定条目 id；启动链路据此分流 */
    const val VERSION_ID = "horizon-rust-26.3"
    const val VERSION_TITLE = "Rust 版 26.3"

    data class HorizonMeta(
        val repo: String = "",
        val tag: String = "",
        val version: String = "",
        val publishedAt: String = "",
        val notesUrl: String = "",
        val engineLib: String = "libhorizon.so",
        val abi: String = "arm64-v8a",
        val shellPackage: String = "dev.horizonlab.horizon",
        val apkSize: Long = 0,
        /** 派生包下载地址（官网静态托管，国内直连）；为空时只能手动导入 */
        val derivedUrl: String = "",
        /** GitHub 原始资产地址：主地址不可用时经镜像兜底 */
        val derivedUrlFallback: String = "",
        /** 外置引擎下载地址（libhorizon.so.gz），0.4.9.7 起引擎不随 APK 打包 */
        val engineUrl: String = "",
        /** 引擎 gzip 包大小（字节） */
        val engineGzSize: Long = 0,
        /** 引擎 gzip 包 SHA-256 */
        val engineGzSha256: String = "",
        /** 解压后的 libhorizon.so 大小（字节） */
        val engineSize: Long = 0,
        /** 解压后的 libhorizon.so SHA-256 */
        val engineSha256: String = ""
    )

    fun readMeta(context: Context): HorizonMeta? = runCatching {
        context.assets.open("horizon_meta.json").bufferedReader().use {
            Gson().fromJson(it, HorizonMeta::class.java)
        }
    }.getOrNull()

    /** 引擎 so 是否随包收编成功 */
    fun isEnginePackaged(context: Context): Boolean =
        File(context.applicationInfo.nativeLibraryDir, "libhorizon.so").exists()

    /**
     * 启动 Rust 版：引擎已就绪直接进壳层启动器（0.4.9 的 WebView 界面，
     * 世界/模组/光影/设置都在里面），否则先进准备页把派生数据和游戏文件备齐。
     */
    fun start(context: Context) {
        // 引擎界面语言表：每次启动前确认一次（幂等，差量才写）
        runCatching { HorizonPrep.ensureLangPack(context) }
        // 启动前快照写进 download.log：Rust 侧崩溃（引擎在 native 里直接退出）
        // 拿不到 Java 堆栈，这条快照是唯一能还原现场的信息（反馈里的「进 Rust 一闪退」）
        runCatching {
            val home = HorizonPrep.home(context)
            val so = File(context.applicationInfo.nativeLibraryDir, "libhorizon.so")
            com.verse.explorer.core.log.DownloadLog.version(
                "Rust 启动: home=${home.absolutePath}, ready=${HorizonPrep.isEngineReady(context)}, " +
                    "so=${so.exists()}/${so.length()}, derived=${HorizonPrep.hasDerivedPack(context)}"
            )
        }
        val target = if (HorizonPrep.isEngineReady(context) && HorizonPrep.isEngineAvailable(context)) {
            dev.horizonlab.horizon.LauncherActivity::class.java
        } else {
            HorizonPrepActivity::class.java
        }
        context.startActivity(Intent(context, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** 准备完成后进启动器（壳层检测到就绪会立即启动游戏） */
    fun startGame(context: Context) {
        runCatching { HorizonPrep.ensureLangPack(context) }
        context.startActivity(
            Intent(context, dev.horizonlab.horizon.LauncherActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** 启动链路分流标记 */
    fun isHorizonVersion(versionId: String?): Boolean = versionId == VERSION_ID

    /** 主页版本选择器的合成条目：只有 id 有意义，其余字段留默认 */
    fun syntheticVersion(): com.verse.explorer.core.version.MinecraftVersion =
        com.verse.explorer.core.version.MinecraftVersion(id = VERSION_ID)
}
