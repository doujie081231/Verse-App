package com.verse.explorer.app.game

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.WindowManager

/**
 * 游戏窗口的运行期特征：常亮 + 满频 + 最高刷新率。
 *
 * 清单里的 `android:isGame` / `android:appCategory="game"` 只解决「归类」；
 * vivo（OriginOS 游戏魔盒）、OPPO、荣耀这些 ROM 的游戏空间还会看运行期表现。
 * 常亮 + 持续性能模式 + 最高刷新率是最基础的三项，缺一项都可能被当普通应用调度。
 */
object GameWindow {

    /** 幂等：重复调用只是重设同样的窗口属性。 */
    fun apply(activity: Activity) {
        val window = activity.window ?: return
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        runCatching { window.setSustainedPerformanceMode(true) }
        runCatching { applyMaxRefreshRate(activity) }
    }

    /** 切到这块屏支持的最高刷新率（同刷新率时取分辨率更高的模式）。 */
    fun applyMaxRefreshRate(activity: Activity) {
        val dm = activity.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val best = display.supportedModes.maxWithOrNull(
            compareBy<Display.Mode>({ it.refreshRate }, { it.physicalWidth * it.physicalHeight })
        ) ?: return
        val window = activity.window ?: return
        val lp = window.attributes
        if (lp.preferredDisplayModeId != best.modeId) {
            lp.preferredDisplayModeId = best.modeId
            window.attributes = lp
        }
    }
}
