package com.verse.explorer.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.verse.explorer.app.data.VersePersonalization
import com.verse.explorer.app.ui.theme.VerseColors
import java.io.File

/**
 * 加载动画入口：参数与旧约定兼容（size 仅用于布局占位）。
 * 个性化里上传了自定义表情包（GIF 动图/图片）时优先显示该动图；
 * 未上传或读取失败时回退玫瑰曲线。
 */
@Composable
fun RoseLoader(
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    color: Color = VerseColors.PcAccent
) {
    val customPath = VersePersonalization.loaderImagePath
    if (customPath != null) {
        var loadFailed by remember(customPath) { mutableStateOf(false) }
        if (!loadFailed) {
            AsyncImage(
                model = File(customPath),
                contentDescription = null,
                modifier = modifier,
                contentScale = ContentScale.Fit,
                onError = { loadFailed = true }
            )
            return
        }
    }
    RoseCurveLoader(modifier = modifier, color = color)
}
