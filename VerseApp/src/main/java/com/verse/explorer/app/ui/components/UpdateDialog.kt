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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * 检测到新版本时的提示弹窗。
 *
 * 应用内不再下载 APK（整包 180MB，自带下载器既占带宽，又常被系统杀后台导致装不上）；
 * 只展示更新内容，并给出两个手动下载入口：
 *  - GitHub Release 页面（手机浏览器打开即可下载）
 *  - 网盘（夸克，国内网络更稳）
 *
 * 布局取舍：卡片尺寸保持原样（不为了多放内容去撑大弹窗），改成把竖向空间重新分配——
 * 标题与「共 N 项」并到一行、三个按钮并成一行、底部提示压成一行小字，
 * 省下来的高度全部给正文列表：同样 460dp 的卡片，一屏能多看到四到五条。
 */
@Composable
fun UpdateDialog(
    versionName: String,
    releaseDate: String,
    items: List<String>,
    onIgnore: () -> Unit,
    onOpenGitHub: () -> Unit,
    onOpenPan: () -> Unit
) {
    Dialog(onDismissRequest = onIgnore) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(VerseColors.PcBgActive)
                .padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(VerseColors.PcAccent)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "检测到版本更新 $versionName",
                        color = VerseColors.PcTextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (releaseDate.isNotBlank()) {
                        Text(
                            text = "发布日期：$releaseDate",
                            color = VerseColors.PcTextMuted,
                            fontSize = 11.sp
                        )
                    }
                }
                // 条目数放在标题行右侧：既告知总长度，又不再单独占一整行
                if (items.isNotEmpty()) {
                    Text(
                        text = "共 ${items.size} 项",
                        color = VerseColors.PcTextMuted,
                        fontSize = 11.sp
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // 吃满标题与按钮之间的所有剩余高度（原来 fill=false 会按内容收缩）
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (items.isEmpty()) {
                    Text(
                        text = "本次更新包含若干问题修复与体验优化。",
                        color = VerseColors.PcTextSecondary,
                        fontSize = 13.sp
                    )
                } else {
                    items.forEachIndexed { index, item ->
                        Row {
                            Text(
                                text = "${index + 1}.",
                                color = VerseColors.PcAccent,
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = item,
                                color = VerseColors.PcTextSecondary,
                                fontSize = 13.sp,
                                lineHeight = 20.sp
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            // 三个入口并成一行：原先主按钮独占一行 + 下方两个按钮，光按钮就吃掉约 110dp
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .weight(1.5f)
                        .clip(RoundedCornerShape(11.dp))
                        .background(VerseColors.PcAccent)
                        .padding(vertical = 11.dp)
                        .clickable { onOpenGitHub() },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "下载安装包",
                        color = if (isAccentLight()) Color.Black else Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(11.dp))
                        .background(VerseColors.PcBgTertiary)
                        .padding(vertical = 11.dp)
                        .clickable { onOpenPan() },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "网盘",
                        color = VerseColors.PcTextSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(0.85f)
                        .clip(RoundedCornerShape(11.dp))
                        .background(VerseColors.PcBgTertiary)
                        .padding(vertical = 11.dp)
                        .clickable { onIgnore() },
                    contentAlignment = Alignment.Center
                ) {
                    // 对齐 ZL2：忽略当前版本（启动检查不再提示，手动检查仍会弹出）
                    Text(
                        text = "忽略",
                        color = VerseColors.PcTextSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            // 提示压成一行 10sp：原来两行 11sp 加间距要占约 44dp
            Text(
                text = "链接将用浏览器打开，下载后覆盖安装即可",
                color = VerseColors.PcTextMuted,
                fontSize = 10.sp,
                lineHeight = 14.sp
            )
        }
    }
}

/** 强调色偏亮时按钮文字改用深色，保证对比度 */
private fun isAccentLight(): Boolean {
    val c = VerseColors.PcAccent
    return (0.299 * c.red + 0.587 * c.green + 0.114 * c.blue) > 0.65
}
