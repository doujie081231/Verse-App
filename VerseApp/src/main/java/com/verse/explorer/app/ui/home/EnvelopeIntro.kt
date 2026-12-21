package com.verse.explorer.app.ui.home

import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import coil.compose.AsyncImage
import com.verse.explorer.app.data.MonthlySponsors
import com.verse.explorer.app.data.Sponsor
import com.verse.explorer.app.data.SponsorsRepository
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.util.IntentHelper
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 本进程内信封是否已经出场过：转屏、Activity 重建不会重播（状态在组合里用 rememberSaveable 兜住）。
 * 是否轮到信封出现（首开不弹、第二次打开起、每个自然月一次、与其他启动弹窗错开）
 * 由 MainScreen 的启动弹窗调度决定，月份记账见 [SponsorsRepository]。
 */
internal object EnvelopeIntroGate {
    var consumed = false
}

private enum class EnvelopePhase { Entering, Closed, Opening, Opened, Closing }

/**
 * 主页冷启动的信封互动（纯视觉，2D 扁平 + 纸感配色）：
 *
 *  1. 信封从上方落下（入场）；
 *  2. 点击信封 → 火漆印弹开、封口向上掀开、信纸从袋口抽出；
 *  3. 信纸移到一侧展开成整张信纸，信封退到旁边并微微歪斜；
 *  4. 再点一次 → 信纸按原路折回、塞回信封、封口合上，整屏淡出露出主页。
 *
 * 全程由一个 master progress（毫秒）驱动，四个子动作都是它的子区间映射 ——
 * 多个独立 Animatable 在低端机上会时序漂移。
 * 配色是固定的纸色（牛皮纸信封 + 米白信纸），不跟随黑白主题；底色用主题背景色。
 * 系统开启「移除动画」时所有过渡直接跳到终态，不会卡在入场那一帧。
 *
 * 信纸上的内容是真实的赞助名单（[SponsorsRepository] 官网接口，头像 / 名字 / 金额 + 致谢语）；
 * 名单全部列出、不折叠：人数多时信纸变长，整张纸比屏幕高时可上下拖动查看；
 * 名单没拉到时退回纯装饰的信纸（横线、徽标、波浪线），不因为接口失败而空白。
 */
@Composable
internal fun EnvelopeIntroOverlay(
    onDismiss: () -> Unit,
    /** 点击左下角星空按钮：把已拉到的赞助数据交给上层，由上层打开全屏星图 */
    onOpenStarMap: (MonthlySponsors) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var phase by remember { mutableStateOf(EnvelopePhase.Entering) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val progress = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }
    // 信纸超过屏幕时的纵向滚动量（px）：0 为纸的顶部，增大表示纸向上移、看下面的内容
    var scroll by remember { mutableStateOf(0f) }

    // 赞助名单：走官网接口，命中 24 小时缓存时不会发请求；拉不到就一直是 null（退回装饰信纸）
    var monthly by remember { mutableStateOf<MonthlySponsors?>(null) }
    LaunchedEffect(Unit) {
        monthly = SponsorsRepository.load(context)
    }
    val letterEntries = remember(monthly) {
        val data = monthly ?: return@remember emptyList<Sponsor>()
        data.sponsors.ifEmpty { data.lastMonth.list }
    }
    val letterMonth = remember(monthly) {
        val data = monthly ?: return@remember ""
        if (data.sponsors.isNotEmpty()) data.month else data.lastMonth.month
    }
    // 接口拉到了就写真实内容（名单为空时只写致谢语）；没拉到才退回装饰信纸
    val hasContent = monthly != null

    val animationsEnabled = remember {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) > 0f
        }.getOrDefault(true)
    }

    // 信纸随名单人数变长：内容高度参与布局；整张纸比屏幕高时靠上下拖动查看
    val layout = remember(canvasSize, density, letterEntries.size, hasContent) {
        if (canvasSize.width <= 0 || canvasSize.height <= 0) {
            null
        } else {
            val contentHeight = if (hasContent) {
                with(density) { letterContentHeight(letterEntries.size).toPx() }
            } else {
                0f
            }
            EnvelopeLayout(
                canvasSize.width.toFloat(),
                canvasSize.height.toFloat(),
                density,
                contentHeight
            )
        }
    }
    val maxScroll = layout?.maxScroll(canvasSize.height.toFloat()) ?: 0f

    suspend fun play(target: Float, durationMs: Float) {
        if (animationsEnabled) {
            progress.animateTo(target, tween(durationMs.toInt(), easing = LinearEasing))
        } else {
            progress.snapTo(target)
        }
    }

    LaunchedEffect(Unit) {
        play(ENVELOPE_ENTER_MS, ENVELOPE_ENTER_MS)
        phase = EnvelopePhase.Closed
    }

    // 收信时复位滚动位置，下次展开从纸的顶部开始看
    LaunchedEffect(phase) {
        if (phase != EnvelopePhase.Opened) scroll = 0f
    }

    // 待机呼吸：整体轻微上下浮动 + 火漆印外圈扩散，暗示「这里可以点」
    val idle = rememberInfiniteTransition(label = "envelopeIdle")
    val bob by idle.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
        label = "bob"
    )
    val pulse by idle.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart),
        label = "pulse"
    )

    Box(modifier = Modifier.fillMaxSize()) {
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { canvasSize = it }
            .graphicsLayer {
                // 入场淡入 + 轻微放大落位；退场整体淡出。缩放以画布中心为轴，正好是信封中心
                val enter = (progress.value / ENVELOPE_ENTER_MS).coerceIn(0f, 1f)
                alpha = (enter / 0.45f).coerceIn(0f, 1f) * fade.value
                val s = 0.84f + 0.16f * easeOutBack(enter)
                scaleX = s
                scaleY = s
            }
            .pointerInput(layout, phase) {
                detectTapGestures { offset ->
                    val l = layout ?: return@detectTapGestures
                    when (phase) {
                        // 只有点在信封上才开信；点空白处不响应，保持「这是一个物件」的感觉
                        EnvelopePhase.Closed -> if (l.hitRect.contains(offset)) {
                            phase = EnvelopePhase.Opening
                            scope.launch {
                                play(ENVELOPE_TOTAL_MS, ENVELOPE_OPEN_MS)
                                phase = EnvelopePhase.Opened
                            }
                        }
                        // 展开后点任意位置收起
                        EnvelopePhase.Opened -> {
                            phase = EnvelopePhase.Closing
                            scope.launch {
                                play(ENVELOPE_ENTER_MS, ENVELOPE_CLOSE_MS)
                                if (animationsEnabled) {
                                    fade.animateTo(0f, tween(ENVELOPE_FADE_MS))
                                } else {
                                    fade.snapTo(0f)
                                }
                                onDismiss()
                            }
                        }
                        else -> Unit
                    }
                }
            }
            .pointerInput(phase, maxScroll) {
                if (phase != EnvelopePhase.Opened || maxScroll <= 0f) return@pointerInput
                detectVerticalDragGestures { change, dragAmount ->
                    change.consume()
                    // 手指上拖看下方内容：纸相对屏幕向上移，scroll 增大
                    scroll = (scroll - dragAmount).coerceIn(0f, maxScroll)
                }
            }
    ) {
        val l = layout ?: return@Canvas
        drawRect(VerseColors.PcBgPrimary)

        val t = progress.value
        val enter = (t / ENVELOPE_ENTER_MS).coerceIn(0f, 1f)
        val drop = (1f - easeOutCubic(enter)) * -l.envH * 0.4f
        val o = (t - ENVELOPE_ENTER_MS).coerceAtLeast(0f)
        val flap = easeInOutCubic((o / ENVELOPE_FLAP_MS).coerceIn(0f, 1f))
        val seal = (o / ENVELOPE_SEAL_MS).coerceIn(0f, 1f)
        val slide = easeInOutCubic(((o - ENVELOPE_SLIDE_START) / ENVELOPE_SLIDE_MS).coerceIn(0f, 1f))
        val lift = easeInOutCubic(((o - ENVELOPE_LIFT_START) / ENVELOPE_LIFT_MS).coerceIn(0f, 1f))

        val bobOffset = sin(bob * 2f * PI.toFloat()) * l.envH * 0.022f * (1f - flap)
        val envCx = lerp(l.centerX, l.envEndCx, lift)
        val envCy = lerp(l.centerY, l.envEndCy, lift) + drop + bobOffset
        val envScale = lerp(1f, ENVELOPE_END_SCALE, lift)

        translate(envCx, envCy) {
            rotate(ENVELOPE_END_TILT * lift, Offset.Zero) {
                scale(envScale, envScale, Offset.Zero) {
                    drawEnvelopeBack(l, flap)
                    // 信纸还在袋里时画在信封前后两层之间：袋口 V 形缺口里能看到它
                    if (flap > 0f && lift <= 0f) {
                        drawLetter(0f, -l.slideDist * slide, l.paperW, l.paperH, 0f, showMarks = false)
                    }
                    drawEnvelopeFront(l, flap, seal, pulse)
                }
            }
        }

        // 抽出后画在最上层：从袋口位置平移到信纸位置，同时展开成整张
        if (lift > 0f) {
            drawLetter(
                cx = lerp(l.centerX, l.sheetCx, lift),
                cy = lerp(l.centerY - l.slideDist, l.sheetCy, lift) - scroll * lift,
                w = lerp(l.paperW, l.sheetW, lift),
                h = lerp(l.paperH, l.sheetH, lift),
                unfold = lift,
                showMarks = !hasContent
            )
        }
    }

    // 信纸上的真实内容：按展开后的最终位置摆放，再用同一份 progress 在图层里跟着纸一起缩放平移，
    // 这样每帧只更新图层属性，不触发重组
    if (hasContent) {
        val l = layout
        if (l != null) {
            Box(
                modifier = Modifier
                    // 信纸比屏幕高时会被滚到屏幕外：内容层按真实信纸高度测量，不受父布局屏幕高度约束
                    .offset {
                        IntOffset(
                            (l.sheetCx - l.sheetW / 2f).roundToInt(),
                            (l.sheetCy - l.sheetH / 2f).roundToInt()
                        )
                    }
                    .wrapContentSize(Alignment.TopStart, unbounded = true)
                    .size(with(density) { l.sheetW.toDp() }, with(density) { l.sheetH.toDp() })
                    .graphicsLayer {
                        val o = (progress.value - ENVELOPE_ENTER_MS).coerceAtLeast(0f)
                        val lift = easeInOutCubic(
                            ((o - ENVELOPE_LIFT_START) / ENVELOPE_LIFT_MS).coerceIn(0f, 1f)
                        )
                        scaleX = lerp(l.paperW, l.sheetW, lift) / l.sheetW
                        scaleY = lerp(l.paperH, l.sheetH, lift) / l.sheetH
                        translationX = lerp(l.centerX, l.sheetCx, lift) - l.sheetCx
                        translationY = lerp(l.centerY - l.slideDist, l.sheetCy, lift) - l.sheetCy - scroll * lift
                        // 纸展开到后半段才把内容亮出来，避免还在袋口时内容就跟着挤
                        alpha = ((lift - 0.6f) / 0.4f).coerceIn(0f, 1f) * fade.value
                    }
            ) {
                SponsorLetterContent(
                    entries = letterEntries,
                    month = letterMonth,
                    interactive = phase == EnvelopePhase.Opened
                )
            }
        }
    }

    // 左下角星空入口：与信封同一套纸色，跟着入场 / 退场一起淡入淡出
    Box(
        modifier = Modifier
            .align(Alignment.BottomStart)
            .padding(start = 24.dp, bottom = 28.dp)
            .graphicsLayer {
                val enter = (progress.value / ENVELOPE_ENTER_MS).coerceIn(0f, 1f)
                alpha = (enter / 0.45f).coerceIn(0f, 1f) * fade.value
            }
    ) {
        StarMapEntryButton(
            enabled = phase != EnvelopePhase.Closing,
            pulse = { pulse },
            onClick = {
                val data = monthly
                if (data != null) {
                    onOpenStarMap(data)
                } else {
                    Toast.makeText(context, "星图数据暂时拉取不到，请稍后再试", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }
    }
}

// ---------------------------------------------------------------- 时间轴

private const val ENVELOPE_ENTER_MS = 720f

/** 开信：掀封口 → 抽信纸 → 展开，各段首尾相接（920 = 300 + 620，1560 = 920 + 640） */
private const val ENVELOPE_FLAP_MS = 420f
private const val ENVELOPE_SEAL_MS = 240f
private const val ENVELOPE_SLIDE_START = 300f
private const val ENVELOPE_SLIDE_MS = 620f
private const val ENVELOPE_LIFT_START = 920f
private const val ENVELOPE_LIFT_MS = 640f
private const val ENVELOPE_OPEN_MS = 1560f
private const val ENVELOPE_TOTAL_MS = 2280f

/** 收信：时间轴整体倒放（各段按比例压缩），随后整屏淡出 */
private const val ENVELOPE_CLOSE_MS = 1000f
private const val ENVELOPE_FADE_MS = 320

/** 展开后信封的缩小比例与倾角 */
private const val ENVELOPE_END_SCALE = 0.9f
private const val ENVELOPE_END_TILT = -6f

// ---------------------------------------------------------------- 布局

private class EnvelopeLayout(
    width: Float,
    height: Float,
    density: Density,
    /** 信纸内容的自然高度（px）；0 表示无真实内容，沿用原来的固定尺寸 */
    contentHeight: Float = 0f
) {
    val centerX = width / 2f
    val centerY = height / 2f

    /** 信封主体（宽高比固定 1 : 0.62） */
    val envW = min(width * 0.34f, height * 0.56f)
        .coerceAtMost(with(density) { 380.dp.toPx() })
    val envH = envW * 0.62f
    val corner = envW * 0.035f

    /** 袋内折叠状态的信纸：比信封小一圈，抽出时从袋口滑出 */
    val paperW = envW * 0.84f
    val paperH = envH * 0.76f

    /** 抽出距离：抽到底时信纸下沿仍压在袋口内一小截，随后才整体离袋 */
    val slideDist = envH * 0.74f

    /** 展开后的整张信纸：宽度固定，高度在基础尺寸上随赞助者人数变长 */
    val sheetW = min(width * 0.36f, height * 0.58f)
    val sheetH = maxOf(min(height * 0.80f, sheetW * 1.30f), contentHeight)

    /** 信纸与屏幕边缘的留白（长到超出屏幕时用于排版与滚动边界） */
    val sheetMargin = with(density) { 24.dp.toPx() }

    val envEndCx: Float
    val envEndCy: Float
    val sheetCx: Float
    val sheetCy: Float

    /** 点击开信的响应区域：信封外扩一圈 */
    val hitRect: Rect

    /** 信纸可向上拖动的最大距离：0 表示整张纸都在屏幕内，不需要滚动 */
    fun maxScroll(viewportHeight: Float): Float =
        (sheetH + sheetMargin * 2f - viewportHeight).coerceAtLeast(0f)

    init {
        // 整张纸放得下就居中；放不下时从顶部留白开始排版，超出部分靠上下拖动查看
        sheetCy = if (sheetH + sheetMargin * 2f <= height) centerY else sheetMargin + sheetH / 2f
        val gap = with(density) { 36.dp.toPx() }
        val margin = with(density) { 24.dp.toPx() }
        val groupW = envW * ENVELOPE_END_SCALE + gap + sheetW
        if (groupW + margin * 2f <= width) {
            // 横向放得下：信封退到左边，信纸在右
            val left = centerX - groupW / 2f
            envEndCx = left + envW * ENVELOPE_END_SCALE / 2f
            envEndCy = centerY
            sheetCx = left + envW * ENVELOPE_END_SCALE + gap + sheetW / 2f
        } else {
            // 窄屏：信纸居中盖住信封，信封往下挪一点露出下半截
            envEndCx = centerX
            envEndCy = centerY + height * 0.10f
            sheetCx = centerX
        }
        val pad = with(density) { 28.dp.toPx() }
        hitRect = Rect(
            centerX - envW / 2f - pad,
            centerY - envH / 2f - pad,
            centerX + envW / 2f + pad,
            centerY + envH / 2f + pad
        )
    }
}

// ---------------------------------------------------------------- 绘制

private object EnvelopeColors {
    val Flap = Color(0xFFEBD3AE)
    val FlapInner = Color(0xFFCFA97C)
    val Inner = Color(0xFFB88E62)
    val Front = Color(0xFFE6C9A0)
    val SideLeft = Color(0xFFD9B98C)
    val SideRight = Color(0xFFDDBF93)
    val Line = Color(0xFF6E5236)
    val Seal = Color(0xFFB4432C)
    val SealLight = Color(0xFFE9B9A6)
    val Paper = Color(0xFFFCF7EC)
    val PaperShade = Color(0xFFEFE5D0)
    val PaperRule = Color(0xFF8FA9C2)
    val PaperMargin = Color(0xFFD98B7A)
    val Ink = Color(0xFF4A3B2C)
}

/** 前几行「字迹」的相对长度：只暗示有内容，不是文字 */
private val HANDWRITING_RATIOS = floatArrayOf(0.92f, 0.78f, 0.86f, 0.55f, 0.8f, 0.4f)

/** 信封后层：投影、内衬底色、掀开的封口（翻过中点后画在主体后面） */
private fun DrawScope.drawEnvelopeBack(l: EnvelopeLayout, flapOpen: Float) {
    val body = roundedRect(-l.envW / 2f, -l.envH / 2f, l.envW / 2f, l.envH / 2f, l.corner)
    translate(0f, l.envH * 0.05f) {
        drawPath(body, Color.Black.copy(alpha = 0.16f))
    }
    drawPath(body, EnvelopeColors.Inner)
    if (flapOpen >= 0.5f) {
        drawFlap(l, flapOpen, EnvelopeColors.FlapInner, clipped = false)
    }
}

/** 信封前层：左右与底部三片折面、描边、未掀开的封口、火漆印 */
private fun DrawScope.drawEnvelopeFront(
    l: EnvelopeLayout,
    flapOpen: Float,
    sealProgress: Float,
    pulse: Float
) {
    val hw = l.envW / 2f
    val hh = l.envH / 2f
    val body = roundedRect(-hw, -hh, hw, hh, l.corner)
    val line = Stroke(1.2.dp.toPx())

    // 三片折面在中心交汇，围出顶部一个 V 形缺口 —— 缺口里露出的是内衬与信纸
    clipPath(body) {
        drawPath(triangle(-hw, -hh, 0f, 0f, -hw, hh), EnvelopeColors.SideLeft)
        drawPath(triangle(hw, -hh, 0f, 0f, hw, hh), EnvelopeColors.SideRight)
        drawPath(triangle(-hw, hh, hw, hh, 0f, 0f), EnvelopeColors.Front)
        val crease = EnvelopeColors.Line.copy(alpha = 0.32f)
        drawLine(crease, Offset(-hw, -hh), Offset(0f, 0f), strokeWidth = line.width)
        drawLine(crease, Offset(hw, -hh), Offset(0f, 0f), strokeWidth = line.width)
        drawLine(crease, Offset(-hw, hh), Offset(0f, 0f), strokeWidth = line.width)
        drawLine(crease, Offset(hw, hh), Offset(0f, 0f), strokeWidth = line.width)
        if (flapOpen < 0.5f) {
            drawFlap(l, flapOpen, EnvelopeColors.Flap, clipped = true)
        }
    }
    drawPath(body, EnvelopeColors.Line.copy(alpha = 0.35f), style = line)

    if (sealProgress < 1f) {
        val alpha = 1f - sealProgress
        val radius = l.envW * 0.085f * (1f + 0.45f * sealProgress)
        // 呼吸圈：只在待机时扩散，开信瞬间随火漆印一起消失
        drawCircle(
            color = EnvelopeColors.Seal,
            radius = l.envW * 0.085f * (1.2f + 0.9f * pulse),
            center = Offset.Zero,
            alpha = (1f - pulse) * 0.5f * alpha,
            style = Stroke(1.5.dp.toPx())
        )
        drawCircle(EnvelopeColors.Seal, radius = radius, center = Offset.Zero, alpha = alpha)
        drawCircle(
            color = EnvelopeColors.SealLight,
            radius = radius * 0.6f,
            center = Offset.Zero,
            alpha = alpha,
            style = Stroke(1.5.dp.toPx())
        )
    }
}

/**
 * 封口：底边贴着信封上沿，尖角在「合上时指向中心」与「掀开时指向外侧」之间线性移动 ——
 * 经过中点时三角退化成一条线，就是 2D 里翻面的那一帧。
 */
private fun DrawScope.drawFlap(
    l: EnvelopeLayout,
    open: Float,
    color: Color,
    clipped: Boolean
) {
    val hw = l.envW / 2f
    val top = -l.envH / 2f
    val depth = l.envH / 2f
    val apexY = top + depth * (1f - 1.9f * open)
    val path = Path().apply {
        moveTo(-hw, top)
        lineTo(hw, top)
        lineTo(0f, apexY)
        close()
    }
    drawPath(path, color)
    if (!clipped) {
        drawPath(path, EnvelopeColors.Line.copy(alpha = 0.35f), style = Stroke(1.2.dp.toPx()))
    }
}

/**
 * 信纸。[unfold] 为 0 时是袋内折叠状态（只有下半张的折痕阴影），为 1 时是展开的整张。
 * [showMarks] 为 true 时展开后画横线、边线、徽标与「字迹」——那是没拉到赞助名单时的装饰版本；
 * 有真实内容时由 [SponsorLetterContent] 叠在纸面上，这里只留白纸。
 */
private fun DrawScope.drawLetter(
    cx: Float,
    cy: Float,
    w: Float,
    h: Float,
    unfold: Float,
    showMarks: Boolean
) {
    val left = cx - w / 2f
    val top = cy - h / 2f
    val sheet = roundedRect(left, top, left + w, top + h, w * 0.035f)

    if (unfold > 0f) {
        // 平涂一层偏移的半透明矩形当投影：扁平风格不做模糊
        translate(w * 0.02f, h * 0.03f) {
            drawPath(sheet, Color.Black.copy(alpha = 0.16f * unfold))
        }
    }
    drawPath(sheet, EnvelopeColors.Paper)

    if (unfold < 1f) {
        val folded = 1f - unfold
        clipPath(sheet) {
            drawRect(
                color = EnvelopeColors.PaperShade,
                topLeft = Offset(left, cy),
                size = Size(w, h / 2f),
                alpha = 0.9f * folded
            )
            drawLine(
                color = EnvelopeColors.Line,
                start = Offset(left, cy),
                end = Offset(left + w, cy),
                strokeWidth = 1.dp.toPx(),
                alpha = 0.3f * folded
            )
        }
    }
    drawPath(sheet, EnvelopeColors.Line.copy(alpha = 0.28f), style = Stroke(1.dp.toPx()))

    if (unfold > 0f && showMarks) {
        drawLetterMarks(left, top, w, h, unfold)
    }
}

private fun DrawScope.drawLetterMarks(left: Float, top: Float, w: Float, h: Float, alpha: Float) {
    val inset = w * 0.10f
    val stroke = 1.dp.toPx()

    drawLine(
        color = EnvelopeColors.PaperMargin,
        start = Offset(left + w * 0.17f, top + h * 0.07f),
        end = Offset(left + w * 0.17f, top + h * 0.93f),
        strokeWidth = stroke,
        alpha = 0.55f * alpha
    )

    var y = top + h * 0.26f
    val lastLine = top + h * 0.86f
    var index = 0
    while (y < lastLine) {
        drawLine(
            color = EnvelopeColors.PaperRule,
            start = Offset(left + inset, y),
            end = Offset(left + w - inset, y),
            strokeWidth = stroke,
            alpha = 0.5f * alpha
        )
        val ratio = HANDWRITING_RATIOS.getOrNull(index)
        if (ratio != null) {
            val startX = left + w * 0.21f
            val length = (w - w * 0.21f - inset) * ratio
            drawPath(
                path = squiggle(startX, y - h * 0.018f, length, h * 0.012f),
                color = EnvelopeColors.Ink,
                alpha = 0.42f * alpha,
                style = Stroke(stroke * 1.4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
        y += h * 0.072f
        index++
    }

    // 顶部徽标：圆环 + V
    val radius = w * 0.06f
    val center = Offset(left + w / 2f, top + h * 0.13f)
    val mark = Stroke(stroke * 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    drawCircle(
        color = EnvelopeColors.Seal,
        radius = radius,
        center = center,
        alpha = 0.8f * alpha,
        style = mark
    )
    drawPath(
        path = Path().apply {
            moveTo(center.x - radius * 0.42f, center.y - radius * 0.3f)
            lineTo(center.x, center.y + radius * 0.4f)
            lineTo(center.x + radius * 0.42f, center.y - radius * 0.3f)
        },
        color = EnvelopeColors.Seal,
        alpha = 0.8f * alpha,
        style = mark
    )
}

// ---------------------------------------------------------------- 几何与缓动

private fun roundedRect(left: Float, top: Float, right: Float, bottom: Float, radius: Float): Path =
    Path().apply {
        addRoundRect(RoundRect(Rect(left, top, right, bottom), CornerRadius(radius, radius)))
    }

private fun triangle(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float): Path =
    Path().apply {
        moveTo(x1, y1)
        lineTo(x2, y2)
        lineTo(x3, y3)
        close()
    }

/** 一段波浪线：相邻两段二次曲线的控制点一上一下 */
private fun squiggle(x: Float, y: Float, length: Float, amplitude: Float): Path {
    val path = Path()
    path.moveTo(x, y)
    val waves = (length / (amplitude * 5f)).toInt().coerceAtLeast(2)
    val segment = length / waves
    for (i in 0 until waves) {
        val x0 = x + segment * i
        val direction = if (i % 2 == 0) -1f else 1f
        path.quadraticTo(x0 + segment / 2f, y + direction * amplitude * 2f, x0 + segment, y)
    }
    return path
}

private fun easeOutCubic(t: Float): Float = 1f - (1f - t) * (1f - t) * (1f - t)

private fun easeInOutCubic(t: Float): Float =
    if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f) * (-2f * t + 2f) * (-2f * t + 2f) / 2f

private fun easeOutBack(t: Float, overshoot: Float = 1.4f): Float {
    val p = t - 1f
    return 1f + (overshoot + 1f) * p * p * p + overshoot * p * p
}

// ---------------------------------------------------------------- 信纸内容

/** 一行赞助者占的高度（含行间余量），与 [SponsorLetterRow] 的固定行高一致 */
private val LETTER_ROW_SLOT = 36.dp
/** 信纸头部（标题 + 副标题 + 分隔线）占的高度 */
private val LETTER_HEADER = 78.dp
/** 信纸底部（落款 + 「添加你的名字」入口 + 内边距）占的高度 */
private val LETTER_FOOTER = 100.dp

/**
 * 信纸内容的自然高度：头部 + 每位赞助者一行 + 底部落款。
 * 名单越长纸越长；空名单按一行占位高度算，保证提示语放得下。
 */
private fun letterContentHeight(count: Int): Dp =
    LETTER_HEADER + LETTER_FOOTER + LETTER_ROW_SLOT * count.coerceAtLeast(1) + 12.dp

/**
 * 信纸正文：致谢语 + 全部赞助者（头像 / 名字 / 金额）。
 * 名单全部显示不折叠；人数多时信纸跟着变长，整张纸超过屏幕高度时上下拖动查看。
 * 底部落款「— Verse 团队」下方是「添加你的名字」入口，点击跳出到爱发电赞助页；
 * [interactive] 只在信纸完全展开后为 true，避免展开动画途中误触。
 */
@Composable
private fun SponsorLetterContent(entries: List<Sponsor>, month: String, interactive: Boolean) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp, vertical = 18.dp)
    ) {
        Text(
            text = "感谢支持",
            color = EnvelopeColors.Ink,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = if (entries.isEmpty()) {
                "感谢每一份支持"
            } else {
                "感谢 ${monthLabel(month)}的 ${entries.size} 位赞助者"
            },
            color = EnvelopeColors.Ink.copy(alpha = 0.7f),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp)
        )
        Spacer(Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(EnvelopeColors.Line.copy(alpha = 0.25f))
        )
        Spacer(Modifier.height(6.dp))

        if (entries.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().height(60.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "还没有赞助记录，期待你的加入",
                    color = EnvelopeColors.Ink.copy(alpha = 0.6f),
                    fontSize = 12.sp
                )
            }
        } else {
            // 全部列出，不做「还有 N 位」折叠；信纸高度由 letterContentHeight 按人数撑开
            entries.forEach { sponsor -> SponsorLetterRow(sponsor) }
        }

        Spacer(Modifier.weight(1f))
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = "每一份支持，都让 Verse 走得更远",
                color = EnvelopeColors.Ink.copy(alpha = 0.75f),
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "— Verse 团队",
                    color = EnvelopeColors.Seal,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                // 落款下方的赞助入口：点击跳到官方爱发电主页
                Text(
                    text = "添加你的名字 →",
                    color = EnvelopeColors.Seal,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = interactive) {
                            runCatching { IntentHelper.openUrl(context, SponsorsRepository.SUPPORT_URL) }
                        }
                        .padding(horizontal = 4.dp, vertical = 3.dp)
                )
            }
        }
    }
}

@Composable
private fun SponsorLetterRow(sponsor: Sponsor) {
    Row(
        modifier = Modifier.fillMaxWidth().height(LETTER_ROW_SLOT),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(EnvelopeColors.PaperShade)
                .border(1.dp, EnvelopeColors.Line.copy(alpha = 0.3f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            val avatar = sponsor.user.avatar
            var failed by remember(avatar) { mutableStateOf(false) }
            if (avatar.isNotBlank() && !failed) {
                AsyncImage(
                    model = avatar,
                    contentDescription = sponsor.user.name,
                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                    contentScale = ContentScale.Crop,
                    onError = { failed = true }
                )
            } else {
                // 没有头像或加载失败时回退成名字首字，不显示空白圆
                Text(
                    text = sponsor.initial,
                    color = EnvelopeColors.Ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = sponsor.user.name,
            color = EnvelopeColors.Ink,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "¥" + String.format(Locale.ROOT, "%.2f", sponsor.plan.totalAmount),
            color = EnvelopeColors.Ink,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

// ---------------------------------------------------------------- 星空入口

/**
 * 左下角的星空入口：与信封同一套纸感配色（米白纸条提示 + 牛皮纸按钮 + 火漆红星）。
 * 上方纸条写明「赞助者星图已经准备好了」，按钮上的星带一圈与火漆印同手法的呼吸圈暗示可点。
 */
@Composable
private fun StarMapEntryButton(
    enabled: Boolean,
    /** 呼吸相位（0..1 循环）；放在 lambda 里读，只走绘制阶段，不触发重组 */
    pulse: () -> Float,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.Start) {
        Box(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(EnvelopeColors.Paper)
                .border(1.dp, EnvelopeColors.Line.copy(alpha = 0.28f), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = "赞助者星图已经准备好了，可以打开赞助者星图",
                color = EnvelopeColors.Ink,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(EnvelopeColors.Flap)
                .border(1.dp, EnvelopeColors.Line.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                .clickable(enabled = enabled) { onClick() }
                .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StarGlyph(pulse = pulse, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = "打开赞助者星图",
                color = EnvelopeColors.Ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/** 五角星 + 呼吸圈：与火漆印同一套提示手法，颜色用火漆红 */
@Composable
private fun StarGlyph(pulse: () -> Float, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension / 2f
        val phase = pulse()
        drawCircle(
            color = EnvelopeColors.Seal,
            radius = radius * (0.92f + 0.55f * phase),
            center = center,
            alpha = (1f - phase) * 0.45f,
            style = Stroke(1.2.dp.toPx())
        )
        drawPath(starPath(center, radius * 0.78f, radius * 0.32f), EnvelopeColors.Seal)
    }
}

/** 五角星路径：外接圆半径 [outer]、内凹点半径 [inner]，顶点朝上 */
private fun starPath(center: Offset, outer: Float, inner: Float): Path {
    val path = Path()
    for (i in 0 until 10) {
        val r = if (i % 2 == 0) outer else inner
        val angle = -PI.toFloat() / 2f + (PI.toFloat() / 5f) * i
        val x = center.x + r * cos(angle)
        val y = center.y + r * sin(angle)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

/** `2026-11` → `11 月` */
private fun monthLabel(month: String): String =
    month.split('-').takeIf { it.size >= 2 }?.let { "${it[1].trimStart('0')} 月" } ?: month
