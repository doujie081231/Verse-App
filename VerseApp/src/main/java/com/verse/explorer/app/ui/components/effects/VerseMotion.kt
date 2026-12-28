package com.verse.explorer.app.ui.components.effects

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.verse.explorer.app.data.VersePersonalization

/**
 * 界面装饰动效开关（由设置页「界面动效」总开关 + 系统动画倍率共同决定）。
 *
 * 读取本 CompositionLocal 的动效组件在关闭时会直接跳过动画、粒子与反馈效果，
 * 只保留静态内容与必要的交互反馈。
 */
val LocalVerseMotionEnabled = compositionLocalOf { true }

/** 当前界面是否允许播放装饰性动效 */
@Composable
fun isVerseMotionEnabled(): Boolean = LocalVerseMotionEnabled.current

/**
 * 在界面根部提供 [LocalVerseMotionEnabled]：
 * 设置页关闭「界面动效」，或系统「移除动画 / 动画时长 0」时，装饰动效整体停用。
 */
@Composable
fun VerseMotionProvider(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val systemAnimationOff = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) <= 0f
        }.getOrDefault(false)
    }
    val enabled = VersePersonalization.uiMotionEnabled && !systemAnimationOff
    CompositionLocalProvider(LocalVerseMotionEnabled provides enabled, content = content)
}
