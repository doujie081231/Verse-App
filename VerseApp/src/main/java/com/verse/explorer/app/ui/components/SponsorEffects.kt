package com.verse.explorer.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.verse.explorer.app.R
import com.verse.explorer.app.data.SponsorTier
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 赞助条目动效。
 *
 * 三档方案各对应一种动效：
 *  - GOLD  重金方案：流光 + 令牌徽标 + 镜头缓晃
 *  - JADE  常规方案：斜向拖尾流星
 *  - SILVER 自选金额：星屑闪烁
 *
 * 所有渐变色、流光色、粒子色都收束到灰阶，
 * 令牌改用应用图标做单色剪影，流星头部用四角星绘制，不再引用彩色位图。
 */

private const val NANOS_PER_SECOND = 1_000_000_000f
private const val TAU = (PI * 2.0).toFloat()

class SponsorEffectClock internal constructor(
    internal val elapsedNanos: State<Long>
)

@Composable
fun rememberSponsorEffectClock(): SponsorEffectClock {
    val elapsedNanos = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var firstFrameNanos = Long.MIN_VALUE
        while (isActive) {
            withFrameNanos { frameNanos ->
                if (firstFrameNanos == Long.MIN_VALUE) firstFrameNanos = frameNanos
                elapsedNanos.longValue = frameNanos - firstFrameNanos
            }
        }
    }
    return remember { SponsorEffectClock(elapsedNanos) }
}

private data class SponsorEffectPalette(
    val baseStart: Color,
    val baseEnd: Color,
    val flowPrimary: Color,
    val particle: Color
)

@Composable
private fun sponsorEffectPalette(tier: SponsorTier): SponsorEffectPalette {
    val dark = com.verse.explorer.app.ui.theme.VerseColors.isDark
    return when (tier) {
        SponsorTier.GOLD -> SponsorEffectPalette(
            baseStart = if (dark) Color(0xFF4A4A4A) else Color(0xFFEDEDED),
            baseEnd = if (dark) Color(0xFF141414) else Color(0xFFC2C2C2),
            flowPrimary = if (dark) Color(0xFFFFFFFF) else Color(0xFF2B2B2B),
            particle = if (dark) Color(0xFFFFFFFF) else Color(0xFF2B2B2B)
        )
        SponsorTier.JADE -> SponsorEffectPalette(
            baseStart = if (dark) Color(0xFF343434) else Color(0xFFF3F3F3),
            baseEnd = if (dark) Color(0xFF141414) else Color(0xFFD2D2D2),
            flowPrimary = if (dark) Color(0xFFEAEAEA) else Color(0xFF3E3E3E),
            particle = if (dark) Color(0xFFF6F6F6) else Color(0xFF333333)
        )
        SponsorTier.SILVER -> SponsorEffectPalette(
            baseStart = if (dark) Color(0xFF262626) else Color(0xFFF6F6F6),
            baseEnd = if (dark) Color(0xFF121212) else Color(0xFFDEDEDE),
            flowPrimary = if (dark) Color(0xFFD2D2D2) else Color(0xFF4A4A4A),
            particle = if (dark) Color(0xFFE2E2E2) else Color(0xFF565656)
        )
    }
}

private fun contrastRatio(first: Color, second: Color): Float {
    val firstLuminance = first.luminance()
    val secondLuminance = second.luminance()
    return (maxOf(firstLuminance, secondLuminance) + 0.05f) /
        (minOf(firstLuminance, secondLuminance) + 0.05f)
}

/** 内容色在对比度达标后统一混入的亮/暗量，保证卡片上的文字始终够清楚 */
private const val CONTENT_MIX = 0.7f

private fun contentColorFor(baseStart: Color, baseEnd: Color): Color {
    val brightestColor = if (baseStart.luminance() >= baseEnd.luminance()) baseStart else baseEnd
    val darkestColor = if (baseStart.luminance() >= baseEnd.luminance()) baseEnd else baseStart
    val target = if (brightestColor.luminance() < 0.5f) Color.White else Color.Black
    val dominant = if (target == Color.White) brightestColor else darkestColor
    var result = dominant
    var weight = 0f
    while (weight < 1f && contrastRatio(result, brightestColor) < 3f) {
        weight = (weight + 0.1f).coerceAtMost(1f)
        result = lerp(dominant, target, weight)
    }
    return if (target == Color.White) lerp(result, Color.White, CONTENT_MIX) else result
}

/** 当前条目卡片上的内容色，供条目内的文字/头像取用 */
internal val LocalSponsorContentColor = compositionLocalOf { Color.White }

@Composable
internal fun SponsorEffectBox(
    tier: SponsorTier,
    clock: SponsorEffectClock,
    seed: Int,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val palette = sponsorEffectPalette(tier)
    val contentColor = remember(palette) {
        contentColorFor(palette.baseStart, palette.baseEnd)
    }
    val tokenPainter = if (tier == SponsorTier.GOLD) {
        painterResource(R.drawable.ic_launcher_foreground)
    } else {
        null
    }

    CompositionLocalProvider(LocalSponsorContentColor provides contentColor) {
        Box(
            modifier = modifier.drawWithCache {
                val width = size.width
                val height = size.height
                val phaseOffset = (seed and 0x3FF) * 0.013f
                val cornerRadius = 18.dp.toPx()
                val clipPath = Path().apply {
                    addRoundRect(RoundRect(0f, 0f, width, height, cornerRadius, cornerRadius))
                }
                val backgroundBrush = Brush.linearGradient(
                    colors = listOf(palette.baseStart, palette.baseEnd),
                    start = Offset.Zero,
                    end = Offset(width, height * 0.7f)
                )
                val starPath = createStarPath()
                val meteors = if (tier == SponsorTier.JADE) createMeteors(seed, density) else emptyList()
                val stars = if (tier == SponsorTier.SILVER) createStars(seed) else emptyList()
                val streaks = if (tier == SponsorTier.GOLD) createStreaks(seed, density) else emptyList()
                val tokenMaxHeight = 44.dp.toPx()
                val tokenTail = if (tier == SponsorTier.GOLD) {
                    TokenTailGeometry(width, height, tokenMaxHeight, palette.flowPrimary)
                } else {
                    null
                }
                val cameraMargin = 8.dp.toPx()
                val cameraMaxY = 4.dp.toPx()

                onDrawBehind {
                    val time = clock.elapsedNanos.value / NANOS_PER_SECOND + phaseOffset
                    clipPath(clipPath) {
                        drawRect(brush = backgroundBrush)

                        when (tier) {
                            SponsorTier.GOLD -> {
                                tokenPainter?.let { painter ->
                                    drawToken(
                                        painter = painter,
                                        streaks = streaks,
                                        tail = tokenTail,
                                        tintColor = palette.particle,
                                        time = time,
                                        phase = phaseOffset,
                                        tokenMaxHeight = tokenMaxHeight,
                                        cameraMargin = cameraMargin,
                                        cameraMaxY = cameraMaxY
                                    )
                                }
                            }
                            SponsorTier.JADE -> {
                                drawMeteors(
                                    starPath = starPath,
                                    meteors = meteors,
                                    color = palette.flowPrimary,
                                    time = time,
                                    seedPhase = phaseOffset
                                )
                            }
                            SponsorTier.SILVER -> {
                                drawStars(
                                    path = starPath,
                                    stars = stars,
                                    color = palette.particle,
                                    time = time,
                                    seedPhase = phaseOffset
                                )
                            }
                        }
                    }
                }
            },
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

// ==================== 流星（JADE） ====================

private data class MeteorSpec(
    val duration: Float,
    val phase: Float,
    val scale: Float,
    val tailLength: Float,
    val pathOffset: Float
)

private fun createMeteors(seed: Int, density: Float): List<MeteorSpec> {
    val random = Random(seed xor 0x1A915)
    return List(4 + random.nextInt(3)) {
        MeteorSpec(
            duration = 1.25f + random.nextFloat() * 0.95f,
            phase = random.nextFloat(),
            scale = 0.72f + random.nextFloat() * 0.42f,
            tailLength = (20f + random.nextFloat() * 16f) * density,
            pathOffset = random.nextFloat()
        )
    }
}

private fun DrawScope.drawMeteors(
    starPath: Path,
    meteors: List<MeteorSpec>,
    color: Color,
    time: Float,
    seedPhase: Float
) {
    val side = 14.dp.toPx()
    meteors.forEach { spec ->
        val progress = fraction(time / spec.duration + spec.phase + seedPhase * 0.09f)
        val alpha = smoothStep(0f, 0.06f, progress) *
            (1f - smoothStep(0.94f, 1f, progress))
        if (alpha <= 0.01f) return@forEach

        val meteorSide = side * spec.scale
        val startX = meteorSide + spec.pathOffset * (size.width + size.height)
        val travel = startX + meteorSide
        val centerX = startX - progress * travel
        val centerY = -meteorSide + progress * travel
        val tailX = centerX + spec.tailLength
        val tailY = centerY - spec.tailLength
        val tailDx = tailX - centerX
        val tailDy = tailY - centerY
        val tailDistance = sqrt(tailDx * tailDx + tailDy * tailDy)
        val headWidth = meteorSide * 0.24f
        val perpendicularX = -tailDy / tailDistance
        val perpendicularY = tailDx / tailDistance
        val tailPath = Path().apply {
            moveTo(
                centerX + perpendicularX * headWidth,
                centerY + perpendicularY * headWidth
            )
            lineTo(tailX, tailY)
            lineTo(
                centerX - perpendicularX * headWidth,
                centerY - perpendicularY * headWidth
            )
            close()
        }
        val tailBrush = Brush.linearGradient(
            colorStops = arrayOf(
                0f to color.copy(alpha = 0f),
                0.65f to color.copy(alpha = 0.12f),
                1f to color.copy(alpha = 0.58f)
            ),
            start = Offset(tailX, tailY),
            end = Offset(centerX, centerY)
        )
        drawPath(tailPath, tailBrush, alpha = alpha)

        // 流星头：四角星
        val headRadius = meteorSide * 0.5f
        withTransform({
            translate(centerX, centerY)
            scale(headRadius, headRadius, Offset.Zero)
        }) {
            drawPath(path = starPath, color = color, alpha = alpha)
        }
    }
}

// ==================== 星屑（SILVER） ====================

private data class StarSpec(
    val x: Float,
    val y: Float,
    val radius: Float,
    val duration: Float,
    val phase: Float
)

private fun createStars(seed: Int): List<StarSpec> {
    val random = Random(seed xor 0x57A5)
    return List(5 + random.nextInt(5)) {
        StarSpec(
            x = 0.06f + random.nextFloat() * 0.88f,
            y = 0.16f + random.nextFloat() * 0.68f,
            radius = 2.8f + random.nextFloat() * 1.9f,
            duration = 3.4f + random.nextFloat() * 2.8f,
            phase = random.nextFloat()
        )
    }
}

private fun createStarPath(): Path = Path().apply {
    moveTo(0f, -1f)
    cubicTo(0.10f, -0.28f, 0.28f, -0.10f, 1f, 0f)
    cubicTo(0.28f, 0.10f, 0.10f, 0.28f, 0f, 1f)
    cubicTo(-0.10f, 0.28f, -0.28f, 0.10f, -1f, 0f)
    cubicTo(-0.28f, -0.10f, -0.10f, -0.28f, 0f, -1f)
    close()
}

private fun DrawScope.drawStars(
    path: Path,
    stars: List<StarSpec>,
    color: Color,
    time: Float,
    seedPhase: Float
) {
    stars.forEach { spec ->
        val cycle = fraction(time / spec.duration + spec.phase + seedPhase * 0.05f)
        val entrance = smoothStep(0f, 0.18f, cycle)
        val exit = 1f - smoothStep(0.76f, 1f, cycle)
        val breathing = sin(time * 2.1f + spec.phase * TAU)
        val alpha = entrance * exit * (0.85f + breathing * 0.13f)
        if (alpha <= 0.01f) return@forEach

        val scaleY = when {
            cycle < 0.18f -> lerpFloat(0.16f, 1f, entrance)
            cycle > 0.76f -> lerpFloat(1f, 0.16f, smoothStep(0.76f, 1f, cycle))
            else -> 1f + breathing * 0.045f
        }
        val scaleX = 1f + (1f - scaleY) * 0.42f
        val radius = spec.radius.dp.toPx()

        withTransform({
            translate(size.width * spec.x, size.height * spec.y)
            scale(radius * scaleX, radius * scaleY, Offset.Zero)
        }) {
            drawPath(path = path, color = color, alpha = alpha)
        }
    }
}

// ==================== 流光令牌（GOLD） ====================

private data class StreakSpec(
    val y: Float,
    val length: Float,
    val duration: Float,
    val phase: Float,
    val alpha: Float,
    val strokeWidth: Float
)

private fun createStreaks(seed: Int, density: Float): List<StreakSpec> {
    val random = Random(seed xor 0x601D)
    return List(12) { index ->
        StreakSpec(
            y = (index + 0.5f + random.nextFloat() * 0.35f) / 12f,
            length = (10f + random.nextFloat() * 26f) * density,
            duration = 0.5f + random.nextFloat() * 0.45f,
            phase = random.nextFloat(),
            alpha = 0.35f + random.nextFloat() * 0.38f,
            strokeWidth = (0.7f + random.nextFloat() * 0.8f) * density
        )
    }
}

private class TokenTailGeometry(
    width: Float,
    height: Float,
    tokenMaxHeight: Float,
    color: Color
) {
    private val tokenHeight = minOf(height * 0.72f, tokenMaxHeight)
    private val tokenWidth = tokenHeight * 0.866f
    val path = Path().apply {
        val endX = -width * 0.12f
        val headX = width * 0.50f - tokenWidth * 0.10f
        moveTo(endX, height * 0.50f)
        cubicTo(
            width * 0.15f, height * 0.40f,
            headX - width * 0.12f, height * 0.50f - tokenHeight * 0.35f,
            headX, height * 0.50f - tokenHeight * 0.22f
        )
        lineTo(headX, height * 0.50f + tokenHeight * 0.22f)
        cubicTo(
            headX - width * 0.12f, height * 0.50f + tokenHeight * 0.35f,
            width * 0.15f, height * 0.60f, endX, height * 0.50f
        )
        close()
    }
    val brush = Brush.horizontalGradient(
        colorStops = arrayOf(
            0f to color.copy(alpha = 0f),
            0.28f to color.copy(alpha = 0.04f),
            0.66f to color.copy(alpha = 0.16f),
            0.90f to color.copy(alpha = 0.36f),
            1f to color.copy(alpha = 0.65f)
        ),
        startX = -width * 0.12f,
        endX = width * 0.50f - tokenWidth * 0.10f
    )
    val core = Path().apply {
        moveTo(width * 0.04f, height * 0.50f)
        lineTo(width * 0.50f - tokenWidth * 0.16f, height * 0.50f)
    }
    val coreBrush = Brush.horizontalGradient(
        colors = listOf(Color.Transparent, color.copy(alpha = 0.60f)),
        startX = width * 0.04f,
        endX = width * 0.50f - tokenWidth * 0.16f
    )
    val coreStroke = Stroke(width = (height * 0.025f).coerceAtLeast(1f), cap = StrokeCap.Round)
}

private fun DrawScope.drawToken(
    painter: Painter,
    streaks: List<StreakSpec>,
    tail: TokenTailGeometry?,
    tintColor: Color,
    time: Float,
    phase: Float,
    tokenMaxHeight: Float,
    cameraMargin: Float,
    cameraMaxY: Float
) {
    val visibleHeight = minOf(size.height * 0.72f, tokenMaxHeight)
    val visibleWidth = visibleHeight * 0.866f
    val painterSide = visibleHeight * 2f
    val availableX = ((size.width - visibleWidth) / 2f - cameraMargin).coerceAtLeast(0f)
    // 纵向余量以 cameraMaxY 为保留量，避免安全边距吃掉全部晃动幅度
    val availableY = ((size.height - visibleHeight) / 2f - cameraMaxY).coerceAtLeast(0f)
    val amplitudeX = minOf(size.width * 0.08f, availableX)
    val amplitudeY = minOf(cameraMaxY, availableY)
    val cameraX = sin(time * TAU / 4.1f + phase) * amplitudeX
    val cameraY = sin(time * TAU / 2.9f + phase + 1.3f) * amplitudeY

    withTransform({
        translate(cameraX, cameraY)
    }) {
        streaks.forEach { spec ->
            val progress = fraction(time / spec.duration + spec.phase + phase * 0.03f)
            val margin = spec.length * 1.5f
            val x = size.width + margin - progress * (size.width + margin * 2f)
            val y = size.height * spec.y
            drawLine(
                color = tintColor,
                start = Offset(x, y),
                end = Offset(x + spec.length, y),
                strokeWidth = spec.strokeWidth,
                cap = StrokeCap.Round,
                alpha = spec.alpha
            )
        }

        tail?.let {
            drawPath(it.path, it.brush)
            drawPath(it.core, it.coreBrush, style = it.coreStroke)
        }
        translate(
            left = (size.width - painterSide) / 2f,
            top = (size.height - painterSide) / 2f
        ) {
            // 应用图标染成单色剪影，保持整体黑白风格
            with(painter) {
                draw(
                    size = androidx.compose.ui.geometry.Size(painterSide, painterSide),
                    colorFilter = ColorFilter.tint(tintColor)
                )
            }
        }
    }
}

private fun fraction(value: Float): Float = value - floor(value)

private fun smoothStep(start: Float, end: Float, value: Float): Float {
    val progress = ((value - start) / (end - start)).coerceIn(0f, 1f)
    return progress * progress * (3f - 2f * progress)
}

private fun lerpFloat(start: Float, end: Float, progress: Float): Float {
    return start + (end - start) * progress
}
