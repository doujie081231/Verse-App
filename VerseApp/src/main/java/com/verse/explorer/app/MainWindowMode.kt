package com.verse.explorer.app

import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 应用「启动器部分屏幕全屏」与「忽略刘海」相互独立组合后的窗口显示模式：
 *  - 全屏开关控制系统栏是否沉浸隐藏，并把画面铺满刘海/挖孔区域；
 *  - 忽略刘海控制在非全屏状态下内容是否延伸进刘海/挖孔区域。
 */
internal fun applyWindowDisplayMode(activity: ComponentActivity, fullScreen: Boolean, ignoreNotch: Boolean) {
    com.verse.explorer.app.ui.VerseLogger.debug(
        "applyWindowDisplayMode fullScreen=$fullScreen ignoreNotch=$ignoreNotch",
        "Window"
    )
    val window = activity.window
    if (fullScreen) {
        window.setFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN,
            WindowManager.LayoutParams.FLAG_FULLSCREEN
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // API 30+ FLAG_FULLSCREEN 已废弃，edge-to-edge 下系统栏不会自动隐藏（尤其导航栏），
            // 必须通过 WindowInsetsController 显式 hide；滑动才临时显示、随后自动隐藏。
            WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                )
        }
    } else if (ignoreNotch) {
        // 不隐藏系统栏，但内容延伸到系统栏后方（时间悬浮显示在画面上）
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
    } else {
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        WindowCompat.setDecorFitsSystemWindows(window, true)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        }
    }
    // 全屏开启时铺满挖孔区（含左上角针孔等位于长边的 corner cutout），
    // 关闭全屏后是否延伸仍由「忽略刘海」决定
    setDisplayCutoutMode(activity, extendToCutout = ignoreNotch || fullScreen)
}

/**
 * 协议页的强制沉浸全屏：与「启动器全屏」设置无关，同意协议后由
 * [applyWindowDisplayMode] 按用户设置恢复。协议页是首次启动的第一屏，
 * 留一条状态栏会让它看起来像"弹窗"而不是整页。
 */
internal fun applyEulaImmersive(activity: ComponentActivity, ignoreNotch: Boolean) {
    val window = activity.window
    window.setFlags(
        WindowManager.LayoutParams.FLAG_FULLSCREEN,
        WindowManager.LayoutParams.FLAG_FULLSCREEN
    )
    WindowCompat.setDecorFitsSystemWindows(window, false)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )
    } else {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
    // 协议正文自身有内边距，整页铺满挖孔区才是"全屏"观感，因此这里始终延伸
    setDisplayCutoutMode(activity, extendToCutout = true)
}

/**
 * 刘海显示模式（API 30+ 用 ALWAYS，28/29 用 SHORT_EDGES）。
 * 左上角针孔等 corner cutout 在横屏时会落在长边一侧，SHORT_EDGES 只允许短边延伸，
 * 该区域会被系统保留成黑边；ALWAYS 允许四边都延伸，内容避让改由 Compose 层 padding 控制。
 */
private fun setDisplayCutoutMode(activity: ComponentActivity, extendToCutout: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val mode = if (extendToCutout) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
        }
        val params = activity.window.attributes
        if (params.layoutInDisplayCutoutMode != mode) {
            params.layoutInDisplayCutoutMode = mode
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            activity.window.attributes = params
            // 属性变更后强制重新布局，部分机型不会主动重算 displayCutout inset
            activity.window.decorView.requestLayout()
        }
    }
}
