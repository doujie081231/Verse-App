package com.verse.explorer.app.ui.game

/**
 * 当前游戏渲染缓冲（GLFW framebuffer / SurfaceTexture 默认缓冲）的真实尺寸。
 *
 * 指针坐标必须按「触控屏幕坐标 → 当前实际缓冲尺寸」换算：分辨率滑条、刘海避让
 * padding、Surface 尺寸变化都会改变缓冲尺寸，如果指针映射仍按 displayMetrics 估算，
 * 游戏内鼠标落点会整体偏移、屏幕一部分区域变成移不动的死区。
 * 所有调用 setDefaultBufferSize / pushEventWindow 的位置同步更新这里。
 */
object GameSurfaceSize {
    @Volatile
    var renderWidth: Int = 0
        private set

    @Volatile
    var renderHeight: Int = 0
        private set

    fun update(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            renderWidth = width
            renderHeight = height
        }
    }
}
