package com.verse.explorer.app.ui.onboarding

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Verse 品牌图标的矢量定义。
 *
 * 原来的图标是 `drawable/ic_launcher_foreground.png`（256×256 位图），画的是一个等距立方体 +
 * 白色 V。这里按位图采样出的精确比例重建为纯矢量：
 *
 *  - 六边形轮廓：宽 212 / 高 228（单位：位图 px），左右各有 115 长的竖直边
 *  - 顶面 #9070FF、左面 #4A2ECC、右面 #5A3EDC（品牌固定色，不随主题变化）
 *  - 白色 V：包围盒 58×63，笔画宽 16，居中
 *
 * 好处是开场动画、协议页品牌区、将来的自适应图标可以共用同一份几何，
 * 不会出现「动画里的图标和桌面上的图标不一样」。
 */

/**
 * 品牌图标的固定取色。这三色就是产品图标本身，**不参与**明暗主题切换，
 * 也不跟着首启页的黑白风格走 —— 图标是品牌标识，改色等于换 logo。
 */
internal object VerseMarkColors {
    val Top = Color(0xFF9070FF)
    val Left = Color(0xFF4A2ECC)
    val Right = Color(0xFF5A3EDC)
}

/** 图标宽高比（宽 / 高），居中排版时用它算水平占位 */
internal const val VERSE_MARK_ASPECT = 212f / 228f

/** 以 [iconHeightPx] 为基准预先构建好的三面路径（相对原点居中，单位已换算成 px）。 */
internal class VerseMarkData(val iconHeightPx: Float) {
    val widthPx: Float = iconHeightPx * VERSE_MARK_ASPECT
    internal val topFace: Path
    internal val leftFace: Path
    internal val rightFace: Path

    init {
        val hw = iconHeightPx * (106f / 228f)
        val hh = iconHeightPx * 0.5f
        topFace = polygon(
            0f to -hh, hw to -hh / 2f, 0f to 0f, -hw to -hh / 2f
        )
        leftFace = polygon(
            -hw to -hh / 2f, 0f to 0f, 0f to hh, -hw to hh / 2f
        )
        rightFace = polygon(
            0f to 0f, hw to -hh / 2f, hw to hh / 2f, 0f to hh
        )
    }

    private fun polygon(vararg points: Pair<Float, Float>): Path {
        val path = Path()
        points.forEachIndexed { index, (x, y) ->
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }
}

/**
 * 绘制图标。
 *
 * @param spread 三面沿各自外法线方向外扩的距离（px）。0 表示完全拼合；
 *               正值是「散开」，配一段衰减到 0 的曲线就是「吸合」。
 * @param glyphProgress 白色 V 的描出进度 0..1（按笔画长度从左向右生长）
 * @param faceAlpha 三面整体透明度
 * @param glyphColor V 的颜色，默认白色（图标自带的白 V）
 */
internal fun DrawScope.drawVerseMark(
    data: VerseMarkData,
    center: Offset,
    spread: Float = 0f,
    glyphProgress: Float = 1f,
    faceAlpha: Float = 1f,
    glyphColor: Color = Color.White
) {
    val alpha = faceAlpha.coerceIn(0f, 1f)
    if (alpha > 0f) {
        // 顶面沿正上方、左右面沿 ±30° 的外法线分离；收紧时才读作「合拢」而不是「错位」
        translate(center.x, center.y - spread) {
            drawPath(data.topFace, VerseMarkColors.Top.copy(alpha = alpha))
        }
        translate(center.x - spread * 0.866f, center.y + spread * 0.5f) {
            drawPath(data.leftFace, VerseMarkColors.Left.copy(alpha = alpha))
        }
        translate(center.x + spread * 0.866f, center.y + spread * 0.5f) {
            drawPath(data.rightFace, VerseMarkColors.Right.copy(alpha = alpha))
        }
    }

    val progress = glyphProgress.coerceIn(0f, 1f)
    if (progress <= 0f || glyphColor.alpha <= 0f) return

    // V 只有两段直线，直接按长度算部分绘制，省掉每帧 new PathMeasure + getSegment 的分配
    val gx = data.iconHeightPx * (21f / 256f)
    val gy = data.iconHeightPx * (23.5f / 256f)
    val start = Offset(center.x - gx, center.y - gy)
    val valley = Offset(center.x, center.y + gy)
    val end = Offset(center.x + gx, center.y - gy)
    val segment = hypot(valley.x - start.x, valley.y - start.y)
    if (segment <= 0f) return
    val drawn = segment * 2f * progress

    val path = Path()
    path.moveTo(start.x, start.y)
    if (drawn <= segment) {
        val k = drawn / segment
        path.lineTo(start.x + (valley.x - start.x) * k, start.y + (valley.y - start.y) * k)
    } else {
        path.lineTo(valley.x, valley.y)
        val k = ((drawn - segment) / segment).coerceIn(0f, 1f)
        path.lineTo(valley.x + (end.x - valley.x) * k, valley.y + (end.y - valley.y) * k)
    }
    drawPath(
        path = path,
        color = glyphColor,
        style = Stroke(
            width = data.iconHeightPx * (16f / 256f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
    )
}

/** 静态图标（协议页品牌区等场景使用）。动画场景直接调 [drawVerseMark]。 */
@Composable
internal fun VerseMark(
    modifier: Modifier = Modifier,
    iconHeight: Dp = 52.dp,
    spreadRatio: Float = 0f,
    glyphProgress: Float = 1f,
    glyphColor: Color? = null,
    faceAlpha: Float = 1f
) {
    val density = LocalDensity.current
    val heightPx = with(density) { iconHeight.toPx() }
    val data = remember(heightPx) { VerseMarkData(heightPx) }
    Canvas(
        modifier = modifier.size(
            width = with(density) { data.widthPx.toDp() },
            height = iconHeight
        )
    ) {
        drawVerseMark(
            data = data,
            center = Offset(size.width / 2f, size.height / 2f),
            spread = heightPx * spreadRatio,
            glyphProgress = glyphProgress,
            faceAlpha = faceAlpha,
            glyphColor = glyphColor ?: Color.White
        )
    }
}

/** 缩放包一层，但不改变 [drawVerseMark] 的坐标语义（开场动画的入场缩放 / 落位微弹用） */
internal inline fun DrawScope.scaleAt(factor: Float, pivot: Offset, block: DrawScope.() -> Unit) {
    if (abs(factor - 1f) < 0.0005f) {
        block()
    } else {
        scale(factor, factor, pivot, block)
    }
}
