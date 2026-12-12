package com.verse.explorer.app.ui.onboarding

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.theme.VerseColors
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * 首次使用开场动画：横版 lockup —— 左侧图标三面聚拢拼合、描出白色 V，右侧 VerseApp 字样逐字铺开。
 *
 * 设计上的三个意图：
 *  1. 图标和文字是一个整体（lockup），不做「图标淡出 + 文字淡入」的拼接，中间没有断点；
 *  2. 吸合不用「到位后单独抖一下」的独立位移段 —— 那种写法会让速度曲线在接缝处归零再重启，
 *     人眼读作卡顿。这里把错位量按 (1-t)² 衰减（末值和斜率同时为 0），并在同一条曲线上加
 *     轻微过冲，落位瞬间就是「吸住」；
 *  3. 全程只有一个 master progress 驱动，五个段落都是它的子区间映射。多个独立 Animatable
 *     在低端机上会时序漂移（文字已经开始铺、立方体还没拼完）。
 *
 * 交互：动画播完前点击任意位置直接跳到终帧，播完之后点击进入协议页。
 * 系统开启「移除动画」（ANIMATOR_DURATION_SCALE = 0）时直接画终帧。
 */
@Composable
internal fun IntroScreen(
    onContinue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()

    // 页面走黑白风格，但图标保留品牌紫（见 VerseMarkColors）：文字用主题前景色，
    // 原来写死 Color.White，浅色主题下等于白字压白底（启动链路默认就是浅色）。
    val ink = VerseColors.PcTextPrimary

    // 无障碍 / 省电模式下的「移除动画」：读一次比例，为 0 就不播
    val animationScale = remember {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        }.getOrDefault(1f)
    }

    val progress = remember {
        Animatable(if (animationScale == 0f) INTRO_TOTAL_MS.toFloat() else 0f)
    }
    LaunchedEffect(Unit) {
        if (animationScale > 0f) {
            progress.animateTo(
                targetValue = INTRO_TOTAL_MS.toFloat(),
                animationSpec = tween(INTRO_TOTAL_MS, easing = LinearEasing)
            )
        }
    }

    val hintBreath by rememberInfiniteTransition(label = "introHint").animateFloat(
        initialValue = 0.38f,
        targetValue = 0.82f,
        animationSpec = infiniteRepeatable(tween(1500), RepeatMode.Reverse),
        label = "hintAlpha"
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(VerseColors.PcBgPrimary)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if (progress.value < INTRO_TOTAL_MS) {
                    // 第一次点击：跳到终帧（不硬切到下一页，先让用户看到完整的 lockup）
                    scope.launch {
                        progress.animateTo(INTRO_TOTAL_MS.toFloat(), tween(220))
                    }
                } else {
                    onContinue()
                }
            }
    ) {
        // 图标高度跟可用高度联动，字号再跟图标联动：任何宽高比下 lockup 只做整体缩放，比例恒定
        val iconHeightDp = minOf(maxHeight * 0.44f, maxWidth * 0.30f)
        val iconHeightPx = with(density) { iconHeightDp.toPx() }
        val mark = remember(iconHeightPx) { VerseMarkData(iconHeightPx) }

        val fontPx = iconHeightPx * 0.27f
        val textStyle = remember(fontPx, ink) {
            TextStyle(
                fontSize = with(density) { fontPx.toSp() },
                fontWeight = FontWeight.Bold,
                color = ink
            )
        }
        // 逐字：每个字的 advance 累加得到 x，排版结果与整串一致（VerseApp 没有 kerning 对）
        val charLayouts = remember(fontPx) {
            INTRO_LABEL.map { measurer.measure(AnnotatedString(it.toString()), textStyle) }
        }
        val textWidthPx = charLayouts.sumOf { it.size.width }.toFloat()
        val gapPx = iconHeightPx * 0.165f

        Canvas(modifier = Modifier.fillMaxSize()) {
            val t = progress.value
            val totalWidth = mark.widthPx + gapPx + textWidthPx
            val lockupLeft = (size.width - totalWidth) / 2f
            val iconCx = lockupLeft + mark.widthPx / 2f
            val cy = size.height / 2f

            // ---------- 段 1：三面从外侧聚拢 ----------
            val assemble = easeOut(
                ((t - INTRO_ASSEMBLE_START) / INTRO_ASSEMBLE_MS).coerceIn(0f, 1f),
                power = 5
            )
            // 轻微过冲：聚过头一点再回弹，落位那一下才有「吸住」的重量感
            val assembleOvershoot = easeOutBack(
                ((t - INTRO_ASSEMBLE_START) / INTRO_ASSEMBLE_MS).coerceIn(0f, 1f),
                overshoot = 1.05f
            )
            val spread = INTRO_MAX_SPREAD_RATIO * iconHeightPx * (1f - assembleOvershoot)
            val faceAlpha = (t / 240f).coerceIn(0f, 1f)
            val enterScale = 0.94f + 0.06f * assemble

            // ---------- 段 2：描出白色 V ----------
            val glyphProgress = ((t - INTRO_GLYPH_START) / INTRO_GLYPH_MS).coerceIn(0f, 1f)

            // ---------- 段 3：写完后图标微弹 ----------
            val bouncePhase = ((t - INTRO_BOUNCE_START) / INTRO_BOUNCE_MS).coerceIn(0f, 1f)
            val bounce = if (bouncePhase > 0f && bouncePhase < 1f) {
                1f + sin(PI.toFloat() * bouncePhase) * 0.035f
            } else {
                1f
            }

            scaleAt(enterScale * bounce, Offset(iconCx, cy)) {
                drawVerseMark(
                    data = mark,
                    center = Offset(iconCx, cy),
                    spread = spread,
                    glyphProgress = glyphProgress,
                    faceAlpha = faceAlpha
                )
            }

            // ---------- 段 4：VerseApp 逐字上浮 ----------
            var x = lockupLeft + mark.widthPx + gapPx
            val textTop = cy - charLayouts[0].size.height / 2f
            INTRO_LABEL.forEachIndexed { index, _ ->
                val start = INTRO_TEXT_START + index * INTRO_TEXT_STAGGER
                val eased = easeOut(
                    ((t - start) / INTRO_TEXT_MS).coerceIn(0f, 1f),
                    power = 3
                )
                if (eased > 0f) {
                    drawText(
                        textLayoutResult = charLayouts[index],
                        color = ink,
                        topLeft = Offset(x, textTop + (1f - eased) * iconHeightPx * 0.13f),
                        alpha = eased
                    )
                }
                x += charLayouts[index].size.width
            }
        }

        // ---------- 底部提示 ----------
        val hintIn = ((progress.value - INTRO_HINT_MS) / 420f).coerceIn(0f, 1f)
        if (hintIn > 0f) {
            Text(
                text = "点击空白处继续",
                color = ink.copy(alpha = hintIn * hintBreath),
                fontSize = 12.sp,
                letterSpacing = 1.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 28.dp)
            )
        }
    }
}

private const val INTRO_LABEL = "VerseApp"
private const val INTRO_TOTAL_MS = 2450

private const val INTRO_ASSEMBLE_START = 0
private const val INTRO_ASSEMBLE_MS = 560f
private const val INTRO_GLYPH_START = 540f
private const val INTRO_GLYPH_MS = 360f
private const val INTRO_BOUNCE_START = 870f
private const val INTRO_BOUNCE_MS = 150f
private const val INTRO_TEXT_START = 930f
private const val INTRO_TEXT_STAGGER = 42f
private const val INTRO_TEXT_MS = 290f
private const val INTRO_HINT_MS = 1980f

/** 三面散开的最大距离（相对图标高度）。太小会被当成抖动，太大会像散架。 */
private const val INTRO_MAX_SPREAD_RATIO = 0.075f

private fun easeOut(t: Float, power: Int): Float = 1f - (1f - t).pow(power)

private fun easeOutBack(t: Float, overshoot: Float): Float {
    val c = overshoot + 1f
    val p = t - 1f
    return 1f + c * p * p * p + overshoot * p * p
}
