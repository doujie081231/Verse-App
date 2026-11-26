package com.verse.explorer.app.horizon

import android.content.Context
import android.content.Intent
import com.verse.explorer.app.ui.VerseLogger
import java.io.File

/**
 * 实验通道：用 Starling（FCL-Team/starling，MIT）编译好的引擎启动 26.3。
 *
 * 与现有 Rust 版的区别：
 *  - 现有：`libhorizon.so`（我们自己编的）+ 我们的 Java 外壳 + 我们的触控层
 *  - 实验：`libsunrise_core.so` + `libsunrise_android.so`（他们的平台层）+ 他们的触控
 *
 * Java 层不是我们写的：他们的 `GameActivity`（android.app.NativeActivity 子类）来自
 * `starling-dex/starling-classes.dex`，构建时由 `tools/inject-starling-dex.sh` 注入成
 * classesN.dex。这么做是因为他们的 JNI 符号把包名写死成
 * `Java_io_github_juanluci_starling_*`，自己重写平台层等于照抄一遍，且他们的 Java 源码并未开源。
 *
 * 入口仍在我们的 Rust 页（UI 是我们的）；进入引擎之后，画面/触控/设置都是 Starling 自己的。
 */
object HorizonStarling {

    private const val GAME_ACTIVITY = "io.github.juanluci.starling.GameActivity"

    /** 引擎的 Java 层是否在包里（dex 注入成功且未被裁剪） */
    fun isAvailable(context: Context): Boolean =
        runCatching { Class.forName(GAME_ACTIVITY, false, context.classLoader) }.isSuccess

    /**
     * 拉起 Starling 的 GameActivity。
     *
     * @param gameDir 传给引擎的游戏目录；`null` 时由它自己按默认路径初始化
     * @return 是否成功发起（不代表引擎一定能起来，首启还需要它自己的资源解包）
     */
    fun launch(context: Context, gameDir: File?): Boolean {
        if (!isAvailable(context)) {
            VerseLogger.warn("未找到 Starling 引擎类（dex 未注入或已被裁剪）", "Starling")
            return false
        }
        return runCatching {
            val intent = Intent().apply {
                setClassName(context.packageName, GAME_ACTIVITY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                gameDir?.let {
                    putExtra("gameDir", it.absolutePath)
                    putExtra("game_dir", it.absolutePath)
                }
            }
            VerseLogger.info("拉起 Starling 引擎: $GAME_ACTIVITY gameDir=${gameDir?.absolutePath}", "Starling")
            context.startActivity(intent)
            true
        }.onFailure {
            VerseLogger.error("拉起 Starling 引擎失败: ${it.message}", "Starling")
        }.getOrDefault(false)
    }
}
