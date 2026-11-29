package com.verse.explorer.app.game

import android.app.Activity
import android.app.GameManager
import android.app.GameState
import android.os.Build
import com.verse.explorer.app.ui.VerseLogger

/**
 * 系统级「游戏模式」接入（Android 12 / API 31 起的 GameManager）。
 *
 * 与 [android.view.Window.setSustainedPerformanceMode] 的区别：
 * 后者只是告诉窗口「别降频」，属于 AOSP 的省电策略提示；
 * 这里走的是 GameManager，会驱动 Power HAL 的 GAME 模式、厂商性能调度（真我 GT 模式、
 * 小米性能模式等），并让系统把当前运行识别为一段「游戏会话」——
 * 通知抑制、防误触、游戏侧边栏都挂在这条链路上。
 *
 * 应用侧只有两个能力（AOSP 未向第三方应用开放 setGameMode）：
 *   · [reportGameplay]：上报游戏状态，系统据此决定是否进入/退出游戏会话；
 *   · [currentMode]：读取系统当前给本应用选的模式（由 Game Dashboard 或厂商助手切换）。
 *
 * 支持哪些模式由 manifest 的 game_mode_config 声明（见 res/xml/game_mode_config.xml）。
 */
object GameModeController {

    private const val TAG = "GameMode"

    /** 系统是否提供游戏模式。老系统（< API 33）或厂商裁剪过的 ROM 返回 false。 */
    fun isSupported(activity: Activity): Boolean = withManager(activity) {
        it.gameMode != GameManager.GAME_MODE_UNSUPPORTED
    } ?: false

    /**
     * 进入游戏会话。
     *
     * 用 MODE_GAMEPLAY_UNINTERRUPTIBLE：这类游戏（我的世界）进入世界后不应被来电/通知
     * 强行中断，系统据此保持游戏模式，而不是在每次窗口失焦时退出。
     *
     * @param loading 是否仍在加载（启动器/JVM/资源加载阶段）。加载阶段上报 true，
     *                系统会走 GAME_LOADING 的调度策略（提频但不拉满帧率）。
     */
    fun reportGameplay(activity: Activity, loading: Boolean = false): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val ok = withManager(activity) { gm ->
            if (gm.gameMode == GameManager.GAME_MODE_UNSUPPORTED) {
                VerseLogger.info("系统未提供游戏模式（GAME_MODE_UNSUPPORTED），跳过上报", TAG)
                return@withManager false
            }
            val state = GameState(loading, GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE)
            gm.setGameState(state)
            VerseLogger.info(
                "游戏会话已上报: loading=$loading, mode=${label(gm.gameMode)}",
                TAG
            )
            true
        } ?: false
        return ok
    }

    /** 退出游戏会话（退出游戏、回到启动器时调用），让系统恢复普通调度。 */
    fun reportExit(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        withManager(activity) { gm ->
            if (gm.gameMode == GameManager.GAME_MODE_UNSUPPORTED) return@withManager
            runCatching { gm.setGameState(GameState(false, GameState.MODE_NONE)) }
            VerseLogger.info("游戏会话已结束", TAG)
        }
    }

    /** 读取系统当前模式；不支持时返回 -1。 */
    fun currentMode(activity: Activity): Int = withManager(activity) {
        val mode = it.gameMode
        if (mode == GameManager.GAME_MODE_UNSUPPORTED) -1 else mode
    } ?: -1

    /** 记录一次当前模式，用于排查「系统有没有切到性能模式」。 */
    fun logCurrentMode(activity: Activity) {
        val mode = currentMode(activity)
        if (mode < 0) return
        VerseLogger.info("当前系统游戏模式: ${label(mode)}", TAG)
    }

    private fun label(mode: Int): String = when (mode) {
        GameManager.GAME_MODE_STANDARD -> "standard"
        GameManager.GAME_MODE_PERFORMANCE -> "performance"
        GameManager.GAME_MODE_BATTERY -> "battery"
        GameManager.GAME_MODE_UNSUPPORTED -> "unsupported"
        4 -> "custom" // GameManager.GAME_MODE_CUSTOM，API 34 才有常量
        else -> "mode($mode)"
    }

    private inline fun <T> withManager(activity: Activity, block: (GameManager) -> T): T? {
        return runCatching {
            val manager = activity.getSystemService(GameManager::class.java) ?: return@runCatching null
            block(manager)
        }.getOrElse {
            VerseLogger.warn("游戏模式接口不可用: ${it.message}", TAG)
            null
        }
    }
}
