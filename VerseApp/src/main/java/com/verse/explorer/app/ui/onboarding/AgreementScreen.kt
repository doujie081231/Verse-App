package com.verse.explorer.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.verse.explorer.app.ui.AGREEMENT_VERSION
import com.verse.explorer.app.ui.DisplayNotch
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * 首次启动的协议门。
 *
 * 横屏 16:9 是启动器的主场景，可视高度只有约 390dp —— 原来那种「居中窄卡片 + 正文塞在卡片里」
 * 的布局在横屏下只能挤出一条滚动区，正文几乎不可读。这里改成左右分栏：
 *
 *   ┌──────────────┬───────────────────────────────┐
 *   │  图标 + 品牌  │  开始之前 / 两份协议入口      │
 *   │  三条底线    │  （右列可独立滚动，高度不够时）│
 *   └──────────────┴───────────────────────────────┘
 *   ┌──────────────────────────────────────────────┐
 *   │  ☐ 我已阅读并同意       不同意   同意并继续   │
 *   └──────────────────────────────────────────────┘
 *
 * 左栏负责「我们是谁 + 三条最重要的承诺」，右栏负责「要你同意什么」，底部固定动作区。
 * 勾选框和按钮永远在屏幕内，不会被正文顶出视口（这是上一版踩过的坑）。
 */
@Composable
internal fun AgreementScreen(
    onAgree: () -> Unit,
    onDisagree: () -> Unit,
    modifier: Modifier = Modifier
) {
    var checked by remember { mutableStateOf(false) }
    var openedDoc by remember { mutableStateOf<AgreementDoc?>(null) }

    val cutoutPadding = if (DisplayNotch.ignoreNotch) {
        Modifier
    } else {
        Modifier.windowInsetsPadding(WindowInsets.displayCutout)
    }

    BoxWithConstraints(
        modifier = modifier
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
                    BrandColumn(modifier = Modifier.weight(0.85f).fillMaxHeight())
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 22.dp)
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(VerseColors.PcBorderSubtle)
                    )
                    DocsColumn(
                        modifier = Modifier
                            .weight(1.55f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        onOpenDoc = { openedDoc = it }
                    )
                }
                Spacer(Modifier.height(14.dp))
                ActionBar(
                    checked = checked,
                    onToggleChecked = { checked = !checked },
                    onAgree = onAgree,
                    onDisagree = onDisagree
                )
            }
        } else {
            // 竖屏（少数机型 / 分屏）退回单列，整块内容可滚动，动作区仍固定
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
                    BrandColumn(modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(20.dp))
                    DocsColumn(modifier = Modifier.fillMaxWidth(), onOpenDoc = { openedDoc = it })
                }
                Spacer(Modifier.height(14.dp))
                ActionBar(
                    checked = checked,
                    onToggleChecked = { checked = !checked },
                    onAgree = onAgree,
                    onDisagree = onDisagree
                )
            }
        }
    }

    openedDoc?.let { doc ->
        AgreementDocDialog(doc = doc, onClose = { openedDoc = null })
    }
}

@Composable
private fun BrandColumn(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center
    ) {
        VerseMark(iconHeight = 54.dp)
        Spacer(Modifier.height(14.dp))
        Text(
            text = "Verse App",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = VerseColors.PcTextPrimary
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Minecraft 第三方启动器",
            fontSize = 12.sp,
            color = VerseColors.PcTextMuted
        )
        Spacer(Modifier.height(18.dp))
        listOf(
            "不修改游戏源代码，不内置游戏文件",
            "不提供账号，需要你自己的正版账号",
            "开源免费，按 GPLv3 分发"
        ).forEach { line ->
            Row(
                modifier = Modifier.padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .background(VerseColors.PcTextPrimary, RoundedCornerShape(2.dp))
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    text = line,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = VerseColors.PcTextSecondary
                )
            }
        }
    }
}

@Composable
private fun DocsColumn(
    modifier: Modifier = Modifier,
    onOpenDoc: (AgreementDoc) -> Unit
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "开始之前",
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = VerseColors.PcTextPrimary
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = "同意后可继续使用 Verse App。两份协议都能在应用内随时查看。",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = VerseColors.PcTextSecondary
        )
        Spacer(Modifier.height(14.dp))

        AGREEMENT_DOCS.forEach { doc ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(VerseColors.PcBgCard)
                    .border(0.5.dp, VerseColors.PcBorderSubtle, RoundedCornerShape(12.dp))
                    .clickable { onOpenDoc(doc) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = doc.title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = VerseColors.PcTextPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = doc.summary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = VerseColors.PcTextMuted
                    )
                }
                Text(
                    text = "查看",
                    fontSize = 12.sp,
                    color = VerseColors.PcTextPrimary
                )
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = VerseColors.PcTextMuted
                )
            }
            Spacer(Modifier.height(9.dp))
        }

        Spacer(Modifier.height(3.dp))
        Text(
            text = "不同意上述协议时，请卸载本应用。协议版本 $AGREEMENT_VERSION",
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = VerseColors.PcTextMuted
        )
    }
}

@Composable
private fun ActionBar(
    checked: Boolean,
    onToggleChecked: () -> Unit,
    onAgree: () -> Unit,
    onDisagree: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(10.dp))
                .clickable { onToggleChecked() }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = checked,
                // 点击由外层这一行统一处理：Checkbox 自己也接点击会和父级 clickable 叠成两次切换
                onCheckedChange = null,
                colors = CheckboxDefaults.colors(
                    checkedColor = VerseColors.PcTextPrimary,
                    checkmarkColor = VerseColors.PcBgPrimary,
                    uncheckedColor = VerseColors.PcTextMuted
                )
            )
            Text(
                text = "我已阅读并同意上述两份协议",
                fontSize = 12.sp,
                color = VerseColors.PcTextSecondary
            )
        }

        TextButton(onClick = onDisagree) {
            Text("不同意", fontSize = 13.sp, color = VerseColors.PcTextMuted)
        }
        Spacer(Modifier.width(10.dp))
        MonoButton(
            text = if (checked) "同意并继续" else "请先勾选同意",
            onClick = { if (checked) onAgree() },
            primary = checked,
            modifier = Modifier.widthIn(min = 156.dp)
        )
    }
}

// ------------------------------------------------------------------ 黑白按钮

/**
 * 首启链路专用按钮：只有「实心反相 / 描边」两种，不读主题强调色。
 *
 * 用 PcButton 的话，主色取的是 PcAccent —— 黑白主题下是墨色没问题，
 * 但用户之前选过彩色主题（清数据后设置还在）时，首启页会突然冒出彩色按钮，
 * 和纯灰度的协议页/安装页对不上。首启页统一走这套。
 */
@Composable
private fun MonoButton(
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
            .border(1.dp, if (primary) ink else VerseColors.PcTextMuted, RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (primary) paper else ink
        )
    }
}

// ------------------------------------------------------------------ 协议全文

private data class AgreementDoc(
    val title: String,
    val summary: String,
    val assetPath: String
)

private val AGREEMENT_DOCS = listOf(
    AgreementDoc(
        title = "《Verse App 用户协议》",
        summary = "适用范围、开源许可、免责与终止",
        assetPath = "legal/zh/user_agreement.md"
    ),
    AgreementDoc(
        title = "《Verse App 隐私政策》",
        summary = "本地数据、网络请求与第三方服务",
        assetPath = "legal/zh/privacy_policy.md"
    )
)

/** 协议全文阅读页：读 assets 内的 markdown，按标题层级做轻量排版 */
@Composable
private fun AgreementDocDialog(doc: AgreementDoc, onClose: () -> Unit) {
    val context = LocalContext.current
    val content = remember(doc.assetPath) {
        runCatching {
            context.assets.open(doc.assetPath).bufferedReader().use { it.readText() }
        }.getOrDefault("协议文本读取失败，请重新安装应用后再试。")
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(VerseColors.PcBgPrimary)
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(horizontal = 28.dp, vertical = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = doc.title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = VerseColors.PcTextPrimary,
                    modifier = Modifier.weight(1f)
                )
                MonoButton(text = "返回", onClick = onClose, primary = false)
            }
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(VerseColors.PcBgCard)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                content.lineSequence().forEach { raw ->
                    val line = raw.trim().replace("**", "")
                    when {
                        line.isEmpty() -> Spacer(Modifier.height(7.dp))
                        line.startsWith("### ") -> Text(
                            text = line.removePrefix("### "),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = VerseColors.PcTextSecondary
                        )
                        line.startsWith("## ") -> Text(
                            text = line.removePrefix("## "),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = VerseColors.PcTextPrimary,
                            modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                        )
                        line.startsWith("# ") -> Text(
                            text = line.removePrefix("# "),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = VerseColors.PcTextPrimary
                        )
                        else -> Text(
                            text = line,
                            fontSize = 12.5.sp,
                            lineHeight = 20.sp,
                            color = VerseColors.PcTextSecondary
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = "可返回协议摘要页，勾选同意后继续。",
                fontSize = 11.sp,
                color = VerseColors.PcTextMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
