package com.verse.explorer.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * Verse 统一样式的确认弹窗（黑白）。
 *
 * 不用 Material AlertDialog：后者吃 colorScheme（黑白主题下 primary 仍是蓝紫），
 * 会让弹窗按钮、标题带上 zl2 那套 Material You 颜色。这里全部走 Pc* 语义色，
 * 与主页的黑色主按钮、白色胶囊卡片保持一致。
 *
 * @param danger 确认操作是破坏性的（删除等），确认按钮改为红色
 * @param body 正文下方的自定义内容（输入框等），正文为空时可不传 message
 */
@Composable
fun VerseAlertDialog(
    title: String,
    onDismiss: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    message: String = "",
    dismissText: String = "取消",
    danger: Boolean = false,
    confirmEnabled: Boolean = true,
    body: (@Composable ColumnScope.() -> Unit)? = null
) {
    val shape = RoundedCornerShape(16.dp)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = modifier
                    .widthIn(max = 380.dp)
                    .fillMaxWidth()
                    .clip(shape)
                    .background(VerseColors.PcBgCard)
                    .border(BorderStroke(1.dp, VerseColors.PcBorder), shape)
                    .padding(horizontal = 20.dp, vertical = 18.dp)
            ) {
                Text(
                    text = title,
                    color = VerseColors.PcTextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )

                if (message.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = message,
                        color = VerseColors.PcTextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                }

                if (body != null) {
                    Spacer(Modifier.height(12.dp))
                    body()
                }

                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DialogTextAction(
                        text = dismissText,
                        color = VerseColors.PcTextSecondary,
                        onClick = onDismiss
                    )
                    DialogFilledAction(
                        text = confirmText,
                        enabled = confirmEnabled,
                        container = if (danger) VerseColors.PcRed else VerseColors.PcAccent,
                        content = if (danger) Color.White else VerseColors.PcAccentText,
                        onClick = onConfirm
                    )
                }
            }
        }
    }
}

/** 弹窗次要操作：纯文字按钮 */
@Composable
private fun DialogTextAction(text: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Text(text = text, color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

/** 弹窗主操作：胶囊实心按钮（黑白主题下为黑底白字 / 白底黑字） */
@Composable
private fun DialogFilledAction(
    text: String,
    enabled: Boolean,
    container: Color,
    content: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .heightIn(min = 34.dp)
            .clip(RoundedCornerShape(50))
            .background(if (enabled) container else container.copy(alpha = 0.35f))
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 18.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = content,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
