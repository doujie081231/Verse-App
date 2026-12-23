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
import com.verse.explorer.app.ui.VerseLogger
import com.verse.explorer.app.ui.theme.VerseColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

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

private const val TAG = "LoaderCustomImage"

private sealed interface LoaderImageState {
    data object Loading : LoaderImageState
    data object Failed : LoaderImageState
    data class DrawableReady(val drawable: Drawable) : LoaderImageState
    data class MovieReady(val movie: Movie) : LoaderImageState
}

/**
 * 自定义加载动画渲染：
 * - GIF 文件统一用 Movie 自绘按帧循环播放（不依赖 AnimatedImageDrawable 的 start 时机，所有系统版本表现一致）；
 * - 动态 WebP 等由系统 ImageDecoder 解成 AnimatedImageDrawable，附着窗口后显式 start 循环播放；
 * - 静态图直接显示，解码失败回退玫瑰曲线。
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
        when (val current = state) {
            is LoaderImageState.Failed -> {
                VerseLogger.warn("自定义加载动画解码失败，回退玫瑰曲线: $path", TAG)
                onFailed()
            }
            is LoaderImageState.MovieReady ->
                VerseLogger.info("自定义加载动画按 GIF 帧循环播放: $path", TAG)
            is LoaderImageState.DrawableReady ->
                VerseLogger.info("自定义加载动画解码为 ${current.drawable.javaClass.simpleName}: $path", TAG)
            LoaderImageState.Loading -> Unit
        }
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
        if (isGifFile(file)) {
            decodeGifMovie(path)?.let { return LoaderImageState.MovieReady(it) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file))
            if (drawable is AnimatedImageDrawable) {
                // 加载动画需要循环播放
                drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            }
            LoaderImageState.DrawableReady(drawable)
        } else {
            decodeGifMovie(path)?.let { return LoaderImageState.MovieReady(it) }
            val bitmap = BitmapFactory.decodeFile(path)
                ?: return LoaderImageState.Failed
            LoaderImageState.DrawableReady(BitmapDrawable(android.content.res.Resources.getSystem(), bitmap))
        }
    }.getOrElse { LoaderImageState.Failed }
}

/** 读取文件头判断是否为 GIF（GIF87a / GIF89a） */
private fun isGifFile(file: File): Boolean {
    return runCatching {
        val header = ByteArray(6)
        FileInputStream(file).use { input ->
            if (input.read(header) != 6) return false
        }
        val magic = String(header, Charsets.US_ASCII)
        magic == "GIF87a" || magic == "GIF89a"
    }.getOrDefault(false)
}

@Suppress("DEPRECATION")
private fun decodeGifMovie(path: String): Movie? {
    val movie = runCatching { Movie.decodeFile(path) }.getOrNull() ?: return null
    if (movie.duration() <= 0 || movie.width() <= 0 || movie.height() <= 0) return null
    return movie
}

@Composable
private fun DrawableLoaderView(drawable: Drawable, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context -> LoaderImageView(context) },
        update = { imageView -> imageView.bind(drawable) },
        onRelease = { imageView -> imageView.clear() }
    )
}

/** 负责在附着窗口/重新可见时启动 Animatable，分离时停止 */
private class LoaderImageView(context: Context) : ImageView(context) {
    private var boundDrawable: Drawable? = null

    init {
        scaleType = ScaleType.FIT_CENTER
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    fun bind(drawable: Drawable) {
        if (boundDrawable === drawable) return
        (boundDrawable as? Animatable)?.stop()
        boundDrawable = drawable
        setImageDrawable(drawable)
        if (isAttachedToWindow) {
            (drawable as? Animatable)?.start()
        }
    }

    fun clear() {
        (boundDrawable as? Animatable)?.stop()
        boundDrawable = null
        setImageDrawable(null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        (boundDrawable as? Animatable)?.start()
    }

    override fun onDetachedFromWindow() {
        (boundDrawable as? Animatable)?.stop()
        super.onDetachedFromWindow()
    }
}

@Composable
private fun MovieLoaderView(movie: Movie, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context -> MovieView(context, movie) }
    )
}

/** GIF 播放视图：按 Movie 帧时长循环绘制并保持 FitCenter 居中 */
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
