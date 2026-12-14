package com.verse.explorer.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.verse.explorer.app.data.LastMonthSponsors
import com.verse.explorer.app.data.MonthlySponsors
import com.verse.explorer.app.data.Sponsor
import com.verse.explorer.app.data.SponsorPlan
import com.verse.explorer.app.data.SponsorTier
import com.verse.explorer.app.ui.theme.VerseColors
import java.util.Locale

/** 弹窗展示的是当月名单还是上月结算 */
enum class SponsorsDialogMode { CURRENT, LAST_MONTH }

private val CARD_MAX_HEIGHT = 560.dp
private const val DISCOUNT_EPSILON = 0.005

/**
 * 赞助者弹窗：
 * 标题 + 副标 → 圆角卡片列表（每条按方案档位带动效背景）→ 底部双按钮。
 *
 * 配色收束到 Verse 的黑白灰，彩色渐变与粒子只保留灰阶层次。
 */
@Composable
fun SponsorsDialog(
    monthly: MonthlySponsors,
    mode: SponsorsDialogMode,
    onSupportClick: () -> Unit,
    onDismiss: () -> Unit,
    onRefresh: (() -> Unit)? = null
) {
    val showLastMonth = mode == SponsorsDialogMode.LAST_MONTH
    val report: LastMonthSponsors = monthly.lastMonth
    val entries: List<Sponsor> = if (showLastMonth) report.list else monthly.sponsors
    val month = if (showLastMonth) report.month else monthly.month
    val effectClock = rememberSponsorEffectClock()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            val cardWidth = minOf(maxWidth * 0.62f, 560.dp)
            Surface(
                modifier = Modifier
                    .width(cardWidth)
                    .heightIn(max = CARD_MAX_HEIGHT),
                shape = RoundedCornerShape(24.dp),
                color = VerseColors.PcBgCard,
                contentColor = VerseColors.PcTextPrimary,
                shadowElevation = 6.dp
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // ---------- 头部 ----------
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp)
                    ) {
                        Text(
                            text = if (showLastMonth) "上月赞助者" else "赞助者",
                            color = VerseColors.PcTextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (entries.isEmpty()) {
                                if (showLastMonth) "感谢上个月的每一份支持" else "感谢每一份支持"
                            } else {
                                "感谢 ${monthLabel(month)} 的 ${entries.size} 位赞助者"
                            },
                            color = VerseColors.PcTextSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }

                    // ---------- 列表 ----------
                    if (entries.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (showLastMonth) "上个月还没有赞助记录" else "这个月还没有赞助者",
                                color = VerseColors.PcTextMuted,
                                fontSize = 12.sp
                            )
                        }
                    } else {
                        val state = rememberLazyListState()
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                            state = state,
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(entries, key = { "${it.user.name}_${it.time}_${it.plan.id}" }) { sponsor ->
                                SponsorItem(sponsor = sponsor, effectClock = effectClock)
                            }
                        }
                    }

                    // ---------- 底部按钮 ----------
                    Row(
                        modifier = Modifier
                            .padding(bottom = 12.dp)
                            .padding(horizontal = 12.dp)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val secondaryText: String
                        val secondaryAction: () -> Unit
                        if (showLastMonth) {
                            secondaryText = "前往爱发电"
                            secondaryAction = onSupportClick
                        } else if (onRefresh != null) {
                            secondaryText = "刷新"
                            secondaryAction = onRefresh
                        } else {
                            secondaryText = "前往爱发电"
                            secondaryAction = onSupportClick
                        }
                        DialogButton(
                            modifier = Modifier.weight(1f),
                            text = secondaryText,
                            primary = false,
                            onClick = secondaryAction
                        )
                        DialogButton(
                            modifier = Modifier.weight(1f),
                            text = "关闭",
                            primary = true,
                            onClick = onDismiss
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SponsorItem(
    sponsor: Sponsor,
    effectClock: SponsorEffectClock
) {
    val tier = remember(sponsor.plan.id) { SponsorTier.of(sponsor.plan.id) }
    SponsorEffectBox(
        tier = tier,
        clock = effectClock,
        seed = sponsor.hashCode(),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
    ) {
        val contentColor = LocalSponsorContentColor.current
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SponsorAvatar(sponsor = sponsor, contentColor = contentColor)

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sponsor.user.name,
                    color = contentColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = sponsor.time,
                    color = contentColor.copy(alpha = 0.7f),
                    fontSize = 11.sp
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                if (sponsor.plan.displayName.isNotEmpty()) {
                    Text(
                        text = sponsor.plan.displayName,
                        color = contentColor.copy(alpha = 0.7f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = sponsorAmountText(sponsor.plan),
                    color = contentColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun SponsorAvatar(sponsor: Sponsor, contentColor: Color) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(contentColor.copy(alpha = 0.14f))
            .border(1.dp, contentColor.copy(alpha = 0.28f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (sponsor.user.avatar.isNotBlank()) {
            AsyncImage(
                model = sponsor.user.avatar,
                contentDescription = sponsor.user.name,
                modifier = Modifier.fillMaxSize().clip(CircleShape),
                contentScale = ContentScale.Crop
            )
        } else {
            Text(
                text = sponsor.initial,
                color = contentColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun DialogButton(
    modifier: Modifier,
    text: String,
    primary: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = modifier
            .height(42.dp)
            .clip(shape)
            .background(if (primary) VerseColors.PcAccent else VerseColors.PcBgHover)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (primary) VerseColors.PcAccentText else VerseColors.PcTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

/** 金额文本：实付低于标价应付时显示划线原价 + 实付 */
private fun sponsorAmountText(plan: SponsorPlan): AnnotatedString {
    val totalText = "¥" + formatAmount(plan.totalAmount)
    val price = plan.price ?: return AnnotatedString(totalText)

    val base = buildString {
        append("¥").append(formatAmount(price))
        if (plan.count > 1) {
            append(" × ").append(plan.count)
        }
    }
    if (price * plan.count - plan.totalAmount > DISCOUNT_EPSILON) {
        return buildAnnotatedString {
            withStyle(style = SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                append(base)
            }
            append(' ')
            append(totalText)
        }
    }
    return AnnotatedString(base)
}

private fun formatAmount(value: Double): String =
    String.format(Locale.ROOT, "%.2f", value)

/** `2026-11` → `11 月` */
private fun monthLabel(month: String): String =
    month.split('-').takeIf { it.size >= 2 }?.let { "${it[1].trimStart('0')} 月" } ?: month
