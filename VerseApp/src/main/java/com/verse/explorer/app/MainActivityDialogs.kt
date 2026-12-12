package com.verse.explorer.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.DisplayNotch
import com.verse.explorer.app.ui.onboarding.VerseMark
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * 首次启动的存储权限页。
 *
 * 横屏 16:9 下可用高度只有约 390dp，原来那张 88% 宽、居中、上下堆叠的卡片
 * 在横屏里既偏窄又留白失衡（左右各空 6%，正文却挤成一列）。这里改成和协议页同款
 * 左右分栏：左边「是谁、要什么」，右边「拿权限做什么 + 怎么给」，底部固定动作区。
 *
 * 配色只用墨色/背景色两层，不加任何色相 —— 首启链路四张页统一灰度。
 */
@Composable
internal fun PermissionRequestDialog(
    onRequest: () -> Unit,
    onRecheck: () -> Unit,
    onCancel: () -> Unit
) {
    val cutoutPadding = if (DisplayNotch.ignoreNotch) {
        Modifier
    } else {
        Modifier.windowInsetsPadding(WindowInsets.displayCutout)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(VerseColors.PcBgPrimary)
            .then(cutoutPadding)
    ) {
        val landscape = maxWidth > maxHeight

        if (landscape) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 30.dp, vertical = 18.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    PermissionBrandColumn(
                        modifier = Modifier
                            .weight(0.85f)
                            .fillMaxHeight()
                    )
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 22.dp)
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(VerseColors.PcBorderSubtle)
                    )
                    PermissionDetailColumn(
                        modifier = Modifier
                            .weight(1.35f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                    )
                }
                Spacer(Modifier.height(14.dp))
                PermissionActionBar(
                    landscape = true,
                    onRequest = onRequest,
                    onRecheck = onRecheck,
                    onCancel = onCancel
                )
            }
        } else {
            // 竖屏 / 分屏：退回单列，正文可滚动，动作区固定在底部
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 22.dp, vertical = 16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                ) {
                    PermissionBrandColumn(modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(18.dp))
                    PermissionDetailColumn(modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(14.dp))
                PermissionActionBar(
                    landscape = false,
                    onRequest = onRequest,
                    onRecheck = onRecheck,
                    onCancel = onCancel
                )
            }
        }
    }
}

@Composable
private fun PermissionBrandColumn(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center
    ) {
        VerseMark(iconHeight = 54.dp)
        Spacer(Modifier.height(14.dp))
        Text(
            text = "存储权限",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = VerseColors.PcTextPrimary
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "最后一步，授权后即可开始",
            fontSize = 12.sp,
            color = VerseColors.PcTextMuted
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Verse 不会联网上传你的文件。所有读写都只发生在你选定的游戏目录内。",
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            color = VerseColors.PcTextSecondary
        )
    }
}

private data class PermissionUse(val title: String, val detail: String)

private val PERMISSION_USES = listOf(
    PermissionUse("存档与世界", "读写 .minecraft/saves，导入导出地图"),
    PermissionUse("模组与资源包", "安装、启用、删除 mods / resourcepacks"),
    PermissionUse("版本与运行时", "下载游戏版本，解压 Java 组件")
)

@Composable
private fun PermissionDetailColumn(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "需要访问文件来做这些事",
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = VerseColors.PcTextPrimary
        )
        Spacer(Modifier.height(10.dp))

        PERMISSION_USES.forEach { use ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(VerseColors.PcBgCard)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .background(VerseColors.PcTextPrimary, RoundedCornerShape(2.dp))
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = use.title,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = VerseColors.PcTextPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = use.detail,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = VerseColors.PcTextMuted
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        Spacer(Modifier.height(2.dp))
        Text(
            text = "请选择「所有文件访问权限」。若系统只给了媒体权限，游戏文件将无法读写。",
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = VerseColors.PcTextSecondary
        )
    }
}

@Composable
private fun PermissionActionBar(
    landscape: Boolean,
    onRequest: () -> Unit,
    onRecheck: () -> Unit,
    onCancel: () -> Unit
) {
    val recheck: @Composable () -> Unit = {
        TextButton(onClick = onRecheck) {
            Text(
                "已授权？重新检测",
                fontSize = 12.sp,
                color = VerseColors.PcTextMuted
            )
        }
    }

    if (landscape) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            recheck()
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onCancel) {
                Text("退出", fontSize = 13.sp, color = VerseColors.PcTextMuted)
            }
            Spacer(Modifier.width(10.dp))
            MonoActionButton(
                text = "授予权限",
                onClick = onRequest,
                primary = true,
                modifier = Modifier.widthIn(min = 156.dp)
            )
        }
    } else {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                recheck()
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onCancel) {
                    Text("退出", fontSize = 13.sp, color = VerseColors.PcTextMuted)
                }
            }
            Spacer(Modifier.height(4.dp))
            MonoActionButton(
                text = "授予权限",
                onClick = onRequest,
                primary = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun MonoActionButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean,
    modifier: Modifier = Modifier
) {
    val ink = VerseColors.PcTextPrimary
    val paper = VerseColors.PcBgPrimary
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (primary) ink else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (primary) paper else ink,
            textAlign = TextAlign.Center
        )
    }
}
