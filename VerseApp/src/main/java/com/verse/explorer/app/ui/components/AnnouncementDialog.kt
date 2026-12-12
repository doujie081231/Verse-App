package com.verse.explorer.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.verse.explorer.app.data.AnnouncementRepository
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * 公告弹窗（后台发布、当天有效）。
 *
 * 版式上的三条硬约束，都是为了让「内容永远待在弹窗里」：
 *
 * 1. 卡片高度有上限（[MAX_CARD_HEIGHT]），内容再多也只在卡片内部滚动，不会把卡片顶出屏幕；
 * 2. 正文与配图同处一个可滚动区，正文再长也只是把图片滚走，不会挤压按钮、更不会溢出卡片；
 * 3. 图片用 `Fit` + 高度上限 + 圆角裁切 —— 竖图、超宽图都等比缩进这条框里，
 *    宁可上下留白，也不允许出现「图片被裁一半」或「图片盖住标题」的情况。
 *
 * 弹窗不可点外部关闭：用户点「知道了」才算看过（返回键等同于知道了）。
 */
private val MAX_CARD_HEIGHT = 520.dp
private val MAX_IMAGE_HEIGHT = 240.dp

@Composable
fun AnnouncementDialog(
    notice: AnnouncementRepository.Notice,
    onConfirm: () -> Unit
) {
    Dialog(
        onDismissRequest = onConfirm,
        properties = DialogProperties(dismissOnClickOutside = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = MAX_CARD_HEIGHT)
                .clip(RoundedCornerShape(20.dp))
                .background(VerseColors.PcBgActive)
        ) {
            // ---------- 标题区（固定，不参与滚动） ----------
            Row(
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(VerseColors.PcAccent)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "公告",
                        color = VerseColors.PcTextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = notice.title,
                        color = VerseColors.PcTextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 22.sp
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            // ---------- 配图 + 正文（同一个滚动区，整体受卡片高度约束） ----------
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
            ) {
                notice.imageUrl?.let { url ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = MAX_IMAGE_HEIGHT)
                            .clip(RoundedCornerShape(12.dp))
                            .background(VerseColors.PcBgTertiary),
                        // 图未加载完时只留一层底色，加载完成后按 Fit 等比内缩，
                        // 任何比例都不会超出这条 240dp 的框
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = url,
                            contentDescription = "公告配图",
                            modifier = Modifier.fillMaxWidth(),
                            contentScale = ContentScale.Fit
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }

                if (notice.content.isNotBlank()) {
                    Text(
                        text = notice.content,
                        color = VerseColors.PcTextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 20.sp
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            // ---------- 底部（固定） ----------
            Column(modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 14.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(11.dp))
                        .background(VerseColors.PcAccent)
                        .clickable { onConfirm() }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "知道了",
                        color = if (isAccentLightForNotice()) Color.Black else Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "本条公告今天只提示一次，确认后不再弹出",
                    color = VerseColors.PcTextMuted,
                    fontSize = 10.sp,
                    lineHeight = 14.sp
                )
            }
        }
    }
}

/** 强调色偏亮时按钮文字改用深色，保证对比度 */
private fun isAccentLightForNotice(): Boolean {
    val c = VerseColors.PcAccent
    return (0.299 * c.red + 0.587 * c.green + 0.114 * c.blue) > 0.65
}
