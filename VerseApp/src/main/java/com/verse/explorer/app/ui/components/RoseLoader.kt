package com.verse.explorer.app.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.verse.explorer.app.data.VersePersonalization
import com.verse.explorer.app.ui.theme.VerseColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 加载动画入口：参数与旧约定兼容（size 仅用于布局占位）。
 * 个性化里上传了自定义表情包（GIF 动图 / 动态 WebP / 图片）时优先显示该动图；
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
            LoaderCustomImage(
                path = customPath,
                modifier = modifier,
                onFailed = { loadFailed = true }
            )
            return
        }
    }
    RoseCurveLoader(modifier = modifier, color = color)
}

private sealed interface LoaderImageState {
    data object Loading : LoaderImageState
    data object Failed : LoaderImageState
    data class DrawableReady(val drawable: Drawable) : LoaderImageState
    data class MovieReady(val movie: Movie) : LoaderImageState
}

/**
 * 自定义加载动画渲染：
 * - Android 9+ 用系统 ImageDecoder 直接解成 Drawable / AnimatedImageDrawable（GIF、动态 WebP 均循环播放）；
 * - Android 8.x 用 Movie 播放 GIF，静态图用 BitmapDrawable。
 * 直接由系统解码并显式启动动画，避免动图只停在第一帧。
 */
@Composable
private fun LoaderCustomImage(
    path: String,
    modifier: Modifier,
    onFailed: () -> Unit
) {
    val state by produceState<LoaderImageState>(LoaderImageState.Loading, path) {
        value = withContext(Dispatchers.IO) {
            decodeLoaderImage(path)
        }
    }
    LaunchedEffect(state) {
        if (state is LoaderImageState.Failed) onFailed()
    }
    when (val current = state) {
        is LoaderImageState.DrawableReady -> DrawableLoaderView(current.drawable, modifier)
        is LoaderImageState.MovieReady -> MovieLoaderView(current.movie, modifier)
        else -> Spacer(modifier)
    }
}

private fun decodeLoaderImage(path: String): LoaderImageState {
    return runCatching {
        val file = File(path)
        if (!file.isFile || file.length() == 0L) return LoaderImageState.Failed
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file))
            if (drawable is AnimatedImageDrawable) {
                // 加载动画需要循环播放
                drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            }
            LoaderImageState.DrawableReady(drawable)
        } else {
            @Suppress("DEPRECATION")
            val movie = Movie.decodeFile(path)
            if (movie != null && movie.duration() > 0 && movie.width() > 0 && movie.height() > 0) {
                LoaderImageState.MovieReady(movie)
            } else {
                val bitmap = BitmapFactory.decodeFile(path)
                    ?: return LoaderImageState.Failed
                LoaderImageState.DrawableReady(BitmapDrawable(android.content.res.Resources.getSystem(), bitmap))
            }
        }
    }.getOrElse { LoaderImageState.Failed }
}

@Composable
private fun DrawableLoaderView(drawable: Drawable, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
            }
        },
        update = { imageView ->
            if (imageView.drawable !== drawable) {
                imageView.setImageDrawable(drawable)
                // 进入窗口后启动动画（AnimatedImageDrawable / 其他 Animatable 都需要显式 start）
                imageView.post {
                    if (imageView.isAttachedToWindow) {
                        (drawable as? Animatable)?.start()
                    }
                }
            }
        },
        onRelease = { imageView ->
            (imageView.drawable as? Animatable)?.stop()
            imageView.setImageDrawable(null)
        }
    )
    DisposableEffect(drawable) {
        onDispose { (drawable as? Animatable)?.stop() }
    }
}

@Composable
private fun MovieLoaderView(movie: Movie, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context -> MovieView(context, movie) }
    )
}

/** Android 8.x 的 GIF 播放视图：按 Movie 帧时长循环绘制并保持 FitCenter 居中 */
private class MovieView(context: Context, private val movie: Movie) : View(context) {
    private val startedAt = SystemClock.uptimeMillis()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val duration = movie.duration().coerceAtLeast(1)
        val elapsed = SystemClock.uptimeMillis() - startedAt
        movie.setTime((elapsed % duration).toInt())
        val movieWidth = movie.width().toFloat()
        val movieHeight = movie.height().toFloat()
        if (movieWidth <= 0f || movieHeight <= 0f || width <= 0 || height <= 0) return
        val scale = minOf(width / movieWidth, height / movieHeight)
        canvas.save()
        canvas.translate((width - movieWidth * scale) / 2f, (height - movieHeight * scale) / 2f)
        canvas.scale(scale, scale)
        @Suppress("DEPRECATION")
        movie.draw(canvas, 0f, 0f)
        canvas.restore()
        postInvalidateOnAnimation()
    }
}
