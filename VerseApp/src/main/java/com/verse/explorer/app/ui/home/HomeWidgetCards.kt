package com.verse.explorer.app.ui.home

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.components.effects.ConfettiBurst
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.cardgrid.model.CardState
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.sin

private val WEEKDAY_LABELS = listOf("一", "二", "三", "四", "五", "六", "日")

/** 时钟卡片：实时时分秒 + 日期星期，底部细进度条表示当前秒数 */
@Composable
fun CardState.ClockCardContent() {
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalDateTime.now()
            delay(1000L - System.currentTimeMillis() % 1000L)
        }
    }
    val primary = LocalCellTextPrimary.current
    val muted = LocalCellTextMuted.current
    val accent = VerseColors.PcAccent
    val weekday = now.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.CHINA)
    val dateText = "${now.monthValue}月${now.dayOfMonth}日 $weekday"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = String.format(Locale.US, "%02d:%02d", now.hour, now.minute),
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                color = primary,
                maxLines = 1
            )
            Spacer(Modifier.width(3.dp))
            Text(
                text = String.format(Locale.US, ":%02d", now.second),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = accent,
                modifier = Modifier.padding(bottom = 5.dp)
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = dateText,
            fontSize = 11.sp,
            color = muted,
            maxLines = 1
        )
        Spacer(Modifier.height(6.dp))
        // 当前分钟/秒的细进度条，给静止的时钟一点呼吸感
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accent.copy(alpha = 0.12f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(now.second / 60f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent)
            )
        }
    }
}

/** 签到日历卡片：月历、已签标记、连续天数与今日签到按钮 */
@Composable
fun CardState.CheckinCardContent() {
    val context = LocalContext.current
    val today = LocalDate.now()
    var month by remember { mutableStateOf(YearMonth.from(today)) }
    var justChecked by remember { mutableStateOf(false) }
    LaunchedEffect(justChecked) {
        if (justChecked) {
            delay(1800)
            justChecked = false
        }
    }
    val checked = HomeCheckinStore.checkedDays
    val checkedToday = today.toString() in checked
    val streak = remember(checked, today) { HomeCheckinStore.streak(today) }
    val primary = LocalCellTextPrimary.current
    val muted = LocalCellTextMuted.current
    val accent = VerseColors.PcAccent
    val orange = VerseColors.PcOrange

    val firstDay = month.atDay(1)
    val daysInMonth = month.lengthOfMonth()
    // 周一为第一列（DayOfWeek: MONDAY=1）
    val leading = firstDay.dayOfWeek.value - 1
    val cellCount = leading + daysInMonth
    val rowCount = (cellCount + 6) / 7

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        val compactCell = maxHeight < 130.dp
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.ChevronLeft, "上个月",
                    tint = muted,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .homeCardTap { month = month.minusMonths(1) }
                        .padding(2.dp)
                )
                Text(
                    text = "${month.year}年${month.monthValue}月",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    Icons.Filled.ChevronRight, "下个月",
                    tint = muted,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .homeCardTap { month = month.plusMonths(1) }
                        .padding(2.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (streak > 0) "连续 $streak 天" else "尚未签到",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (streak > 0) orange else muted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(orange.copy(alpha = if (streak > 0) 0.14f else 0.06f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth()) {
                WEEKDAY_LABELS.forEach { label ->
                    Text(
                        text = label,
                        fontSize = 9.sp,
                        color = muted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                for (row in 0 until rowCount) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        for (col in 0 until 7) {
                            val index = row * 7 + col
                            val day = index - leading + 1
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.Center
                            ) {
                                if (day in 1..daysInMonth) {
                                    val date = month.atDay(day)
                                    val dateKey = date.toString()
                                    val isToday = date == today
                                    val isChecked = dateKey in checked
                                    val cellBg = when {
                                        isToday -> accent
                                        isChecked -> accent.copy(alpha = 0.16f)
                                        else -> Color.Transparent
                                    }
                                    val cellText = when {
                                        isToday -> Color.White
                                        isChecked -> accent
                                        date.isAfter(today) -> muted.copy(alpha = 0.45f)
                                        else -> primary
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(if (compactCell) 18.dp else 22.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(cellBg),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = day.toString(),
                                            fontSize = 9.sp,
                                            fontWeight = if (isToday || isChecked) FontWeight.SemiBold else FontWeight.Normal,
                                            color = cellText,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (checkedToday) accent.copy(alpha = 0.10f) else accent)
                    .homeCardTap {
                        if (!checkedToday) {
                            HomeCheckinStore.checkInToday(context)
                            justChecked = true
                        }
                    }
                    .padding(vertical = 5.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (checkedToday) {
                    Icon(Icons.Filled.Check, null, tint = accent, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(3.dp))
                }
                Text(
                    text = when {
                        checkedToday && justChecked -> "签到成功，已连续 $streak 天"
                        checkedToday -> "今日已签到"
                        else -> "今日签到"
                    },
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (checkedToday) accent else Color.White,
                    maxLines = 1
                )
            }
        }
        // 签到成功时在卡片内放一小束彩带（1.2s 自动结束）
        if (justChecked) {
            ConfettiBurst(play = true, modifier = Modifier.matchParentSize())
        }
    }
}

/** 主页氛围粒子：低密度缓慢上浮的光点，纯 Canvas 绘制，不拦截手势 */
@Composable
fun HomeAmbientParticles(modifier: Modifier = Modifier) {
    val accent = VerseColors.PcAccent
    val orange = VerseColors.PcOrange
    val transition = rememberInfiniteTransition(label = "homeParticles")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 18000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "particleProgress"
    )
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val count = 26
        val density = density
        for (i in 0 until count) {
            val seed = ((i * 37) % 100) / 100f
            val p = (progress + seed) % 1f
            val baseX = (((i * 53) % 100) / 100f) * w
            val sway = sin(progress * 6.283f * (1 + i % 3) + i * 1.7f) * 14f * density
            val x = baseX + sway
            val y = h * (1.05f - p * 1.1f)
            val radius = (1.1f + (i % 3) * 0.8f) * density
            val twinkle = 0.5f + 0.5f * sin(p * 6.283f + i)
            val alpha = 0.08f + 0.10f * twinkle
            drawCircle(
                color = if (i % 3 == 0) orange else accent,
                radius = radius,
                center = Offset(x, y),
                alpha = alpha
            )
        }
    }
}
