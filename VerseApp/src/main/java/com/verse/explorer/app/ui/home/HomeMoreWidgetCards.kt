package com.verse.explorer.app.ui.home

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.components.effects.ConfettiBurst
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.cardgrid.model.CardState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** 与 homeCardTap 相同的不拦截点按判定，但把点按位置（局部坐标）传回，供 Canvas 卡片命中 */
internal fun Modifier.homeCardTapAt(onTap: (Offset) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.isConsumed) return@awaitEachGesture
        val startPosition = down.position
        val slopPx = viewConfiguration.touchSlop
        val longPressMillis = viewConfiguration.longPressTimeoutMillis
        var tapped = false
        try {
            withTimeout(longPressMillis) {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                    if ((change.position - startPosition).getDistance() > slopPx) return@withTimeout
                    if (!change.pressed) {
                        tapped = true
                        return@withTimeout
                    }
                }
            }
        } catch (_: PointerEventTimeoutCancellationException) {
            tapped = false
        }
        if (tapped) onTap(startPosition)
    }
}

private fun growthStage(streak: Int): Int = when {
    streak <= 0 -> 0
    streak == 1 -> 1
    streak < 4 -> 2
    streak < 8 -> 3
    streak < 15 -> 4
    else -> 5
}

private val GROWTH_LABELS = listOf("小种子", "发芽了", "小树苗", "小树", "茂盛", "参天大树")

/** 签到养树：连续签到天数决定成长阶段，进度条显示下一阶段还差几天 */
@Composable
fun CardState.GrowthCardContent() {
    val checked = HomeCheckinStore.checkedDays
    val streak = remember(checked) { HomeCheckinStore.streak() }
    val stage = growthStage(streak)
    val primary = LocalCellTextPrimary.current
    val muted = LocalCellTextMuted.current
    val accent = VerseColors.PcAccent
    val transition = rememberInfiniteTransition(label = "growthSway")
    val sway by transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Reverse),
        label = "sway"
    )
    val leafGreen = Color(0xFF43A047)
    val darkGreen = Color(0xFF2E7D32)
    val soil = Color(0xFF8D6E63)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = GROWTH_LABELS[stage],
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = primary,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "连续 $streak 天",
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = accent
            )
        }
        Canvas(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val w = size.width
            val h = size.height
            val groundY = h * 0.9f
            val centerX = w / 2f
            // 地面/花盆
            drawOval(
                color = soil.copy(alpha = 0.85f),
                topLeft = Offset(w * 0.18f, groundY),
                size = Size(w * 0.64f, h * 0.12f)
            )
            // 成长进度光晕
            drawCircle(
                color = accent.copy(alpha = 0.08f + stage * 0.02f),
                radius = h * (0.22f + stage * 0.035f),
                center = Offset(centerX, groundY - h * 0.2f)
            )
            val bend = sway * (2f + stage * 1.2f)
            val stemBase = Offset(centerX, groundY)
            val stemHeight = h * (0.10f + stage * 0.11f)
            val stemTop = Offset(centerX + bend * 0.4f, groundY - stemHeight)
            if (stage == 0) {
                // 种子
                drawOval(
                    color = Color(0xFFB08D57),
                    topLeft = Offset(centerX - w * 0.055f, groundY - h * 0.06f),
                    size = Size(w * 0.11f, h * 0.09f)
                )
            } else {
                drawLine(
                    color = darkGreen,
                    start = stemBase,
                    end = stemTop,
                    strokeWidth = (2f + stage * 0.5f) * density,
                    cap = StrokeCap.Round
                )
                // 叶片
                val leafCount = (stage + 1).coerceAtMost(5)
                for (i in 0 until leafCount) {
                    val t = (i + 1f) / (leafCount + 1f)
                    val y = stemBase.y + (stemTop.y - stemBase.y) * t
                    val x = stemBase.x + (stemTop.x - stemBase.x) * t
                    val side = if (i % 2 == 0) -1f else 1f
                    val leafW = (w * 0.17f) * (0.75f + stage * 0.05f)
                    val leafH = (h * 0.07f) * (0.8f + stage * 0.04f)
                    drawOval(
                        color = if (i % 2 == 0) leafGreen else darkGreen,
                        topLeft = Offset(
                            if (side < 0) x - leafW else x,
                            y - leafH / 2
                        ),
                        size = Size(leafW, leafH)
                    )
                }
                if (stage >= 3) {
                    val crownRadius = h * (0.10f + (stage - 3) * 0.035f)
                    drawCircle(color = leafGreen, radius = crownRadius, center = Offset(stemTop.x, stemTop.y))
                    drawCircle(
                        color = darkGreen.copy(alpha = 0.75f),
                        radius = crownRadius * 0.62f,
                        center = Offset(stemTop.x - crownRadius * 0.35f, stemTop.y - crownRadius * 0.15f)
                    )
                    drawCircle(
                        color = leafGreen,
                        radius = crownRadius * 0.55f,
                        center = Offset(stemTop.x + crownRadius * 0.45f, stemTop.y + crownRadius * 0.1f)
                    )
                }
            }
        }
        // 下一阶段进度
        val thresholds = listOf(0, 1, 4, 8, 15, 30)
        val nextAt = thresholds[(stage + 1).coerceAtMost(thresholds.lastIndex)]
        val prevAt = thresholds[stage]
        val progress = if (stage >= 5) 1f else ((streak - prevAt).toFloat() / (nextAt - prevAt).coerceAtLeast(1)).coerceIn(0f, 1f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accent.copy(alpha = 0.12f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent)
            )
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = if (stage >= 5) "已经长成参天大树啦" else "再签到 ${(nextAt - streak).coerceAtLeast(0)} 天长到下一阶段",
            fontSize = 9.sp,
            color = muted,
            maxLines = 1
        )
    }
}

/** 今日玩什么转盘：从本地版本里随机抽一个，点结果直接启动 */
@Composable
fun CardState.WheelCardContent() {
    val versions = LocalHomeVersions.current
    val actions = LocalHomeVersionActions.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val pool = remember(versions) { versions.take(8) }
    val rotation = remember { Animatable(0f) }
    var spinning by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Pair<String, String>?>(null) }
    val primary = LocalCellTextPrimary.current
    val muted = LocalCellTextMuted.current
    val accent = VerseColors.PcAccent
    val orange = VerseColors.PcOrange
    val palette = remember { listOf(accent, orange, accent.copy(alpha = 0.78f), orange.copy(alpha = 0.78f)) }

    fun spin() {
        if (spinning || pool.isEmpty()) return
        val index = Random.nextInt(pool.size)
        chosen = pool[index]
        spinning = true
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        scope.launch {
            val seg = 360f / pool.size
            val want = ((-(index + 0.5f) * seg) % 360f + 360f) % 360f
            val currentMod = ((rotation.value % 360f) + 360f) % 360f
            val delta = ((want - currentMod) % 360f + 360f) % 360f
            rotation.animateTo(
                targetValue = rotation.value + 360f * 5 + delta,
                animationSpec = tween(2200, easing = FastOutSlowInEasing)
            )
            spinning = false
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("今日玩什么", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = primary, modifier = Modifier.weight(1f))
            if (pool.isNotEmpty()) {
                Text("${pool.size} 个版本", fontSize = 9.sp, color = muted)
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            if (pool.isEmpty()) {
                Text("先安装一个版本再来抽", fontSize = 10.sp, color = muted, textAlign = TextAlign.Center)
            } else {
                Canvas(
                    modifier = Modifier
                        .size(104.dp)
                        .homeCardTap { spin() }
                ) {
                    val r = size.minDimension / 2f
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val sweep = 360f / pool.size
                    for (i in pool.indices) {
                        val start = -90f - sweep / 2f + i * sweep + rotation.value
                        drawArc(
                            color = palette[i % palette.size].copy(alpha = if (chosen == pool[i]) 0.95f else 0.55f),
                            startAngle = start,
                            sweepAngle = sweep - 2f,
                            useCenter = true,
                            topLeft = Offset(c.x - r, c.y - r),
                            size = Size(r * 2, r * 2)
                        )
                    }
                    drawCircle(color = Color.White, radius = r * 0.28f, center = c)
                    drawCircle(color = accent, radius = r * 0.20f, center = c)
                    // 顶部指针
                    val pointer = Path().apply {
                        moveTo(c.x, c.y - r - 2f)
                        lineTo(c.x - r * 0.13f, c.y - r + r * 0.20f)
                        lineTo(c.x + r * 0.13f, c.y - r + r * 0.20f)
                        close()
                    }
                    drawPath(pointer, color = primary)
                }
            }
        }
        val result = chosen
        when {
            pool.isEmpty() -> Unit
            spinning -> Text("转动中…", fontSize = 10.sp, color = muted)
            result == null -> Text(
                "点转盘随机挑一个",
                fontSize = 10.sp,
                color = muted,
                modifier = Modifier.homeCardTap { spin() }
            )
            else -> Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = result.second,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "再转",
                    fontSize = 9.sp,
                    color = muted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(muted.copy(alpha = 0.12f))
                        .homeCardTap { spin() }
                        .padding(horizontal = 6.dp, vertical = 3.dp)
                )
                Text(
                    text = "就玩这个",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(accent)
                        .homeCardTap { actions.onLaunch(result.first) }
                        .padding(horizontal = 6.dp, vertical = 3.dp)
                )
            }
        }
    }
}

private val PET_PHRASES = listOf("戳我干嘛~", "喵！", "快去启动游戏", "今天也要开心", "再戳一下试试", "好舒服…")

/** 桌面小宠物：会眨眼、轻晃、戳一下跳起来并说话 */
@Composable
fun CardState.PetCardContent() {
    val haptic = LocalHapticFeedback.current
    var taps by remember { mutableIntStateOf(0) }
    var jumpToken by remember { mutableIntStateOf(0) }
    val offsetY = remember { Animatable(0f) }
    val scale = remember { Animatable(1f) }
    var blink by remember { mutableStateOf(false) }
    val primary = LocalCellTextPrimary.current
    val accent = VerseColors.PcAccent
    val orange = VerseColors.PcOrange

    LaunchedEffect(jumpToken) {
        if (jumpToken == 0) return@LaunchedEffect
        offsetY.snapTo(0f)
        offsetY.animateTo(-26f, tween(130, easing = FastOutSlowInEasing))
        offsetY.animateTo(0f, spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium))
        scale.snapTo(1f)
        scale.animateTo(0.88f, tween(60))
        scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow))
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay((2400 + Random.nextInt(1500)).toLong())
            blink = true
            delay(120)
            blink = false
        }
    }
    val idle by rememberInfiniteTransition(label = "petIdle").animateFloat(
        initialValue = -2f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Reverse),
        label = "petIdleY"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .homeCardTap {
                taps++
                jumpToken++
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            .padding(8.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = if (taps == 0) "戳我一下" else PET_PHRASES[(taps - 1) % PET_PHRASES.size],
                fontSize = 9.sp,
                color = primary.copy(alpha = 0.75f),
                maxLines = 1
            )
            Spacer(Modifier.height(2.dp))
            Canvas(
                modifier = Modifier
                    .size(72.dp)
                    .graphicsLayer {
                        translationY = offsetY.value + idle
                        scaleX = scale.value
                        scaleY = scale.value
                    }
            ) {
                val w = size.width
                val h = size.height
                val cx = w / 2f
                // 耳朵
                val ear = Path().apply {
                    moveTo(cx - w * 0.28f, h * 0.30f)
                    lineTo(cx - w * 0.20f, h * 0.04f)
                    lineTo(cx - w * 0.04f, h * 0.22f)
                    close()
                }
                drawPath(ear, color = orange)
                val ear2 = Path().apply {
                    moveTo(cx + w * 0.28f, h * 0.30f)
                    lineTo(cx + w * 0.20f, h * 0.04f)
                    lineTo(cx + w * 0.04f, h * 0.22f)
                    close()
                }
                drawPath(ear2, color = orange)
                // 身体
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(w * 0.16f, h * 0.22f),
                    size = Size(w * 0.68f, h * 0.68f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.26f)
                )
                // 肚皮
                drawOval(
                    color = Color.White.copy(alpha = 0.28f),
                    topLeft = Offset(w * 0.31f, h * 0.54f),
                    size = Size(w * 0.38f, h * 0.30f)
                )
                // 眼睛
                val eyeH = if (blink) h * 0.025f else h * 0.085f
                drawOval(
                    color = primary,
                    topLeft = Offset(cx - w * 0.18f, h * 0.42f),
                    size = Size(w * 0.065f, eyeH)
                )
                drawOval(
                    color = primary,
                    topLeft = Offset(cx + w * 0.115f, h * 0.42f),
                    size = Size(w * 0.065f, eyeH)
                )
                // 腮红
                drawCircle(color = orange.copy(alpha = 0.35f), radius = w * 0.05f, center = Offset(cx - w * 0.24f, h * 0.55f))
                drawCircle(color = orange.copy(alpha = 0.35f), radius = w * 0.05f, center = Offset(cx + w * 0.24f, h * 0.55f))
                // 嘴
                drawArc(
                    color = primary,
                    startAngle = 20f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(cx - w * 0.07f, h * 0.52f),
                    size = Size(w * 0.14f, h * 0.10f),
                    style = Stroke(width = 2f * density, cap = StrokeCap.Round)
                )
            }
        }
    }
}

private data class Fortune(
    val level: String,
    val color: Color,
    val good: String,
    val bad: String
)

private val FORTUNES = listOf(
    Fortune("大吉", Color(0xFFE53935), "开新世界", "犹豫不决"),
    Fortune("中吉", Color(0xFFFB8C00), "挖矿探险", "熬夜爆肝"),
    Fortune("小吉", Color(0xFF43A047), "整理箱子", "乱丢钻石"),
    Fortune("吉", Color(0xFF1E88E5), "联机合作", "单人硬刚"),
    Fortune("末吉", Color(0xFF8E24AA), "慢慢建家", "冲动下矿"),
    Fortune("平", Color(0xFF757575), "摸鱼观景", "贪心挖矿")
)

/** 每日抽签：每天可翻一张，结果按日期存在本机 */
@Composable
fun CardState.FortuneCardContent() {
    val context = LocalContext.current
    val today = LocalDate.now()
    val haptic = LocalHapticFeedback.current
    var index by remember { mutableStateOf(HomeGameStore.fortuneFor(context, today)) }
    val flip = remember { Animatable(if (index != null) 180f else 0f) }
    val scope = rememberCoroutineScope()
    val primary = LocalCellTextPrimary.current
    val muted = LocalCellTextMuted.current
    val density = LocalDensity.current
    val fortune = index?.let { FORTUNES[it % FORTUNES.size] }

    fun draw() {
        if (index != null) return
        val picked = Random.nextInt(FORTUNES.size)
        index = picked
        HomeGameStore.saveFortune(context, today, picked)
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch {
            flip.animateTo(180f, tween(520, easing = FastOutSlowInEasing))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .homeCardTap { draw() }
            .padding(8.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("今日签", fontSize = 9.sp, color = muted, modifier = Modifier.padding(bottom = 4.dp))
            Box(
                modifier = Modifier
                    .size(width = 118.dp, height = 96.dp)
                    .graphicsLayer {
                        rotationY = if (flip.value > 90f) flip.value - 180f else flip.value
                        cameraDistance = 12f * density.density
                    }
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        brush = if (fortune == null) {
                            Brush.linearGradient(listOf(VerseColors.PcAccent, VerseColors.PcOrange))
                        } else {
                            Brush.linearGradient(
                                listOf(fortune.color, fortune.color.copy(alpha = 0.72f))
                            )
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (fortune == null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("?", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text("点击抽签", fontSize = 9.sp, color = Color.White.copy(alpha = 0.9f))
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(fortune.level, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Spacer(Modifier.height(2.dp))
                        Text("宜 ${fortune.good}", fontSize = 9.sp, color = Color.White, maxLines = 1)
                        Text("忌 ${fortune.bad}", fontSize = 9.sp, color = Color.White.copy(alpha = 0.85f), maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (fortune == null) "每天一张，明天重置" else "明天再来抽",
                fontSize = 9.sp,
                color = muted,
                maxLines = 1
            )
        }
    }
}

/** 番茄钟：圆环倒计时，点圆环开始/暂停，点数字切换时长 */
@Composable
fun CardState.PomodoroCardContent() {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var totalMinutes by remember { mutableIntStateOf(25) }
    var remaining by remember { mutableIntStateOf(25 * 60) }
    var running by remember { mutableStateOf(false) }
    var doneCount by remember { mutableIntStateOf(HomeGameStore.pomodoroCount(context)) }
    var justDone by remember { mutableStateOf(false) }
    val primary = LocalCellTextPrimary.current
    val muted = LocalCellTextMuted.current
    val accent = VerseColors.PcAccent

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        while (remaining > 0) {
            delay(1000)
            remaining -= 1
        }
        if (remaining <= 0) {
            running = false
            doneCount = HomeGameStore.incrementPomodoro(context)
            justDone = true
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            remaining = totalMinutes * 60
        }
    }
    LaunchedEffect(justDone) {
        if (justDone) {
            delay(1800)
            justDone = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .homeCardTap {
                if (remaining == 0) remaining = totalMinutes * 60
                running = !running
            }
            .padding(8.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.size(84.dp)) {
                    val stroke = 6.dp.toPx()
                    val inset = stroke / 2
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    drawArc(
                        color = accent.copy(alpha = 0.14f),
                        startAngle = -90f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round)
                    )
                    val fraction = if (totalMinutes <= 0) 0f else remaining.toFloat() / (totalMinutes * 60f)
                    drawArc(
                        color = accent,
                        startAngle = -90f,
                        sweepAngle = 360f * fraction.coerceIn(0f, 1f),
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round)
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = String.format(Locale.US, "%02d:%02d", remaining / 60, remaining % 60),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = primary
                    )
                    Text(
                        text = if (running) "专注中" else if (remaining == 0) "完成!" else "点一下${if (remaining == totalMinutes * 60) "开始" else "继续"}",
                        fontSize = 8.sp,
                        color = muted
                    )
                }
            }
            Spacer(Modifier.height(5.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(15, 25, 45).forEach { m ->
                    val selected = totalMinutes == m
                    Text(
                        text = "${m}m",
                        fontSize = 8.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) Color.White else muted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (selected) accent else accent.copy(alpha = 0.10f))
                            .homeCardTap {
                                totalMinutes = m
                                remaining = m * 60
                                running = false
                            }
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = "已 $doneCount",
                    fontSize = 8.sp,
                    color = muted,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
        }
        if (justDone) {
            ConfettiBurst(play = true, modifier = Modifier.matchParentSize())
        }
    }
}

/** 节奏打拍：点按记录节拍，实时算 BPM 与连击 */
@Composable
fun CardState.RhythmCardContent() {
    val haptic = LocalHapticFeedback.current
    val taps = remember { mutableStateListOf<Long>() }
    var combo by remember { mutableIntStateOf(0) }
    val pulse = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val primary = LocalCellTextPrimary.current
    val muted = LocalCellTextMuted.current
    val accent = VerseColors.PcAccent
    val orange = VerseColors.PcOrange
    val bpm = remember(taps.size) {
        if (taps.size < 2) 0
        else {
            val intervals = taps.zipWithNext { a, b -> b - a }.takeLast(4)
            val avg = intervals.average()
            if (avg <= 0.0) 0 else (60000.0 / avg).toInt()
        }
    }
    val pulseScale by animateFloatAsState(if (combo > 0) 1f else 1f, label = "rhythmScale")

    Box(
        modifier = Modifier
            .fillMaxSize()
            .homeCardTap {
                val now = SystemClock.uptimeMillis()
                if (taps.isNotEmpty() && now - taps.last() > 2000) {
                    taps.clear()
                    combo = 0
                }
                taps.add(now)
                while (taps.size > 6) taps.removeAt(0)
                combo++
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                scope.launch {
                    pulse.snapTo(1.22f)
                    pulse.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium))
                }
            }
            .padding(10.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = if (bpm > 0) "$bpm" else "--",
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                color = primary,
                modifier = Modifier.graphicsLayer {
                    scaleX = pulse.value
                    scaleY = pulse.value
                }
            )
            Text(
                text = if (bpm > 0) "BPM · 连击 $combo" else "点按打拍",
                fontSize = 9.sp,
                color = if (bpm > 0) accent else muted,
                maxLines = 1
            )
            Spacer(Modifier.height(5.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(5) { i ->
                    val active = taps.size > i
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(
                                when {
                                    active && i % 2 == 0 -> accent
                                    active -> orange
                                    else -> muted.copy(alpha = 0.18f)
                                }
                            )
                    )
                }
            }
        }
    }
}

private val DICE_ACTIVITIES = listOf("挖矿", "建家", "探险", "打 Boss", "钓鱼", "红石", "种田", "看风景")

/** 随机骰子：摇一摇决定今天干什么 */
@Composable
fun CardState.DiceCardContent() {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var face by remember { mutableIntStateOf(Random.nextInt(1, 7)) }
    var rolling by remember { mutableStateOf(false) }
    var activity by remember { mutableStateOf(DICE_ACTIVITIES[Random.nextInt(DICE_ACTIVITIES.size)]) }
    val shake = remember { Animatable(0f) }
    val primary = LocalCellTextPrimary.current
    val muted = LocalCellTextMuted.current
    val accent = VerseColors.PcAccent

    fun roll() {
        if (rolling) return
        rolling = true
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch {
            shake.animateTo(1f, tween(520, easing = FastOutSlowInEasing))
            repeat(8) {
                face = Random.nextInt(1, 7)
                activity = DICE_ACTIVITIES[Random.nextInt(DICE_ACTIVITIES.size)]
                delay(65)
            }
            face = Random.nextInt(1, 7)
            activity = DICE_ACTIVITIES[Random.nextInt(DICE_ACTIVITIES.size)]
            shake.snapTo(0f)
            rolling = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .homeCardTap { roll() }
            .padding(8.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Canvas(
                modifier = Modifier
                    .size(52.dp)
                    .graphicsLayer {
                        rotationZ = shake.value * 360f
                        scaleX = 1f + 0.08f * sin(shake.value * PI).toFloat()
                        scaleY = scaleX
                    }
            ) {
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(0f, 0f),
                    size = size,
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(10.dp.toPx())
                )
                drawRoundRect(
                    color = primary.copy(alpha = 0.25f),
                    topLeft = Offset(0f, 0f),
                    size = size,
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(10.dp.toPx()),
                    style = Stroke(width = 1.5.dp.toPx())
                )
                val positions = listOf(
                    Offset(0.27f, 0.27f), Offset(0.73f, 0.27f),
                    Offset(0.27f, 0.5f), Offset(0.73f, 0.5f),
                    Offset(0.5f, 0.5f),
                    Offset(0.27f, 0.73f), Offset(0.73f, 0.73f)
                )
                val pips = when (face) {
                    1 -> listOf(4)
                    2 -> listOf(0, 6)
                    3 -> listOf(0, 4, 6)
                    4 -> listOf(0, 1, 5, 6)
                    5 -> listOf(0, 1, 4, 5, 6)
                    else -> listOf(0, 1, 2, 3, 5, 6)
                }
                pips.forEach { idx ->
                    val pos = positions[idx]
                    drawCircle(
                        color = if (face == 1) VerseColors.PcOrange else primary,
                        radius = size.width * 0.075f,
                        center = Offset(size.width * pos.x, size.height * pos.y)
                    )
                }
            }
            Spacer(Modifier.height(5.dp))
            Text("点数 $face", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = primary)
            Text(
                text = "今天适合：$activity",
                fontSize = 9.sp,
                color = accent,
                maxLines = 1
            )
            Text(if (rolling) "摇骰子中…" else "点一下摇骰子", fontSize = 8.sp, color = muted)
        }
    }
}

/** 解压泡泡纸：5x4 个泡泡，点破有震动，全部戳完自动换新 */
@Composable
fun CardState.BubbleWrapCardContent() {
    val haptic = LocalHapticFeedback.current
    val popped = remember { mutableStateListOf<Boolean>().apply { repeat(20) { add(false) } } }
    var resetToken by remember { mutableIntStateOf(0) }
    val primary = LocalCellTextPrimary.current
    val muted = LocalCellTextMuted.current
    val accent = VerseColors.PcAccent
    val popCount = popped.count { it }

    LaunchedEffect(popCount) {
        if (popCount == popped.size) {
            delay(900)
            for (i in popped.indices) popped[i] = false
            resetToken++
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(8.dp)
    ) {
        val cols = 5
        val rows = 4
        var canvasSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("解压泡泡纸", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = primary, modifier = Modifier.weight(1f))
                Text("$popCount/20", fontSize = 9.sp, color = muted)
            }
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { canvasSize = it }
                    .homeCardTapAt { pos ->
                        if (canvasSize.width <= 0 || canvasSize.height <= 0) return@homeCardTapAt
                        val col = (pos.x / (canvasSize.width / cols)).toInt().coerceIn(0, cols - 1)
                        val row = (pos.y / (canvasSize.height / rows)).toInt().coerceIn(0, rows - 1)
                        val idx = (row * cols + col).coerceIn(0, popped.lastIndex)
                        if (!popped[idx]) {
                            popped[idx] = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
            ) {
                val cellW = size.width / cols
                val cellH = size.height / rows
                val maxR = minOf(cellW, cellH) * 0.42f
                for (row in 0 until rows) {
                    for (col in 0 until cols) {
                        val idx = row * cols + col
                        val center = Offset(cellW * (col + 0.5f), cellH * (row + 0.5f))
                        if (popped[idx]) {
                            drawCircle(
                                color = muted.copy(alpha = 0.16f),
                                radius = maxR * 0.55f,
                                center = center
                            )
                            drawCircle(
                                color = muted.copy(alpha = 0.22f),
                                radius = maxR * 0.86f,
                                center = center,
                                style = Stroke(width = 1.dp.toPx())
                            )
                        } else {
                            drawCircle(
                                color = accent.copy(alpha = 0.22f),
                                radius = maxR,
                                center = center
                            )
                            drawCircle(
                                color = accent.copy(alpha = 0.34f),
                                radius = maxR,
                                center = center,
                                style = Stroke(width = 1.dp.toPx())
                            )
                            drawCircle(
                                color = Color.White.copy(alpha = 0.55f),
                                radius = maxR * 0.22f,
                                center = Offset(center.x - maxR * 0.3f, center.y - maxR * 0.3f)
                            )
                        }
                    }
                }
            }
            Text(
                text = if (popCount == popped.size) "全部戳完，换一张新的…" else "点泡泡，停不下来",
                fontSize = 8.sp,
                color = muted,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}
