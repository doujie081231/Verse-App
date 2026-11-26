package com.verse.explorer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.verse.explorer.app.horizon.HorizonLauncher
import com.verse.explorer.app.horizon.HorizonPrep
import com.verse.explorer.app.ui.components.AssetIconCache
import com.verse.explorer.app.ui.components.navButtonAvoid
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * 「Rust 版」页签：只放一张 26.3 的版本卡片。
 *
 * 卡片样式与下载页的版本行完全一致（36dp 方块图标 + 名称 + 标签 + 右侧动作），
 * 这样它在版本列表里看起来就是「一个版本」，而不是另一种东西：
 * - 未安装：右侧「下载」→ 进入准备页（派生数据 + 游戏文件，带阶段进度）
 * - 已安装：右侧「已安装」→ 点击卡片直接进游戏
 */
@Composable
internal fun HorizonScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val meta = remember { HorizonLauncher.readMeta(context) }
    // 每次回到前台重算：准备页跑完回来、或文件被清掉，状态都能自愈
    var installed by remember { mutableStateOf(HorizonPrep.isInstalled(context)) }
    val engineOk = remember { HorizonLauncher.isEnginePackaged(context) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) installed = HorizonPrep.isInstalled(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
                .navButtonAvoid(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Rust 版 · Horizon（Java 26.3 原生重写）",
                fontSize = 11.sp,
                color = VerseColors.PcTextMuted
            )
        }

        Spacer(Modifier.height(6.dp))

        HorizonVersionCard(
            installed = installed,
            engineOk = engineOk,
            engineVersion = meta?.version.orEmpty(),
            onClick = {
                if (engineOk) {
                    if (installed) {
                        HorizonLauncher.startGame(context)
                    } else {
                        // 未安装：进准备页（派生数据 + 700MB 游戏文件，带阶段进度）
                        HorizonLauncher.start(context)
                    }
                    installed = HorizonPrep.isInstalled(context)
                }
            }
        )

        Spacer(Modifier.height(10.dp))

        // 实验通道：换成 Starling 的引擎（他们的平台层 + 触控），入口仍在我们的页面。
        // 只在 dex 注入成功时显示，避免给用户一个点了没反应的按钮。
        if (com.verse.explorer.app.horizon.HorizonStarling.isAvailable(context)) {
            TextButton(
                onClick = {
                    com.verse.explorer.app.horizon.HorizonStarling.launch(
                        context,
                        com.verse.explorer.app.horizon.HorizonPrep.home(context)
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "实验：改用 Starling 引擎启动（独立引擎与触控，首次需其自身初始化）",
                    fontSize = 12.sp,
                    color = VerseColors.RustBlue
                )
            }
            Spacer(Modifier.height(6.dp))
        }

        HorizonNoticeCard()
    }
}

/**
 * 26.3 版本卡片：与下载页 `VersionItem` 同一套尺寸与配色。
 *
 * 一行布局：36dp 图标块（绿底 + 草方块）/ 名称 + Rust 标签 + 说明 / 右侧状态。
 */
@Composable
private fun HorizonVersionCard(
    installed: Boolean,
    engineOk: Boolean,
    engineVersion: String,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val iconBitmap = remember {
        AssetIconCache.get(context, "icons/version_icon_grass.png")
    }
    val iconBg = VerseColors.PcGreen.copy(alpha = 0.15f)
    val badgeColor = VerseColors.RustBlue

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = engineOk) { onClick() },
        shape = RoundedCornerShape(8.dp),
        color = VerseColors.PcBgCard,
        border = BorderStroke(1.5.dp, VerseColors.RustBlue)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp, horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(iconBg),
                contentAlignment = Alignment.Center
            ) {
                if (iconBitmap != null) {
                    Image(
                        bitmap = iconBitmap,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                        contentScale = ContentScale.Fit
                    )
                }
            }
            Spacer(Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "26.3",
                    color = VerseColors.PcTextPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.sp,
                    maxLines = 1
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(3.dp),
                        color = badgeColor.copy(alpha = 0.15f)
                    ) {
                        Text(
                            text = "Rust",
                            fontSize = 9.sp,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when {
                            !engineOk -> "引擎缺失，请重装本版本启动器"
                            installed -> "已安装 · 引擎 ${engineVersion.ifBlank { "?" }}"
                            else -> "Horizon 原生重写 · 首次准备约 700MB"
                        },
                        color = VerseColors.PcTextMuted,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            if (installed) {
                Text(
                    text = "已安装",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = VerseColors.PcTextMuted
                )
            } else {
                Text(
                    text = "下载",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (engineOk) VerseColors.PcBgPrimary else VerseColors.PcTextMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            if (engineOk) VerseColors.PcTextPrimary else VerseColors.PcBgTertiary
                        )
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }
    }
}

/** 合规与预期说明：非官方项目、需要正版账号、Java 模组不运行 */
@Composable
private fun HorizonNoticeCard() {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(VerseColors.PcBgTertiary.copy(alpha = 0.6f))
            .border(1.dp, VerseColors.PcBorder, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            "什么是 Rust 版？",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = VerseColors.PcTextPrimary
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Horizon 是社区用 Rust 从零重写的 Minecraft Java 26.3（非官方、与 Mojang/微软无关）。" +
                "首次进入需要准备设备上的 26.3 数据（启动器内自动完成），单人不需要账号，" +
                "加入验证账号的服务器需要 Java Edition 正版。Fabric / Forge 模组不支持。",
            fontSize = 10.sp,
            color = VerseColors.PcTextSecondary
        )
        Spacer(Modifier.height(6.dp))
        Row {
            Text(
                text = "项目主页",
                fontSize = 10.sp,
                color = VerseColors.PcAccent,
                modifier = Modifier.clickable {
                    runCatching {
                        com.verse.explorer.app.util.IntentHelper.openUrl(
                            context, com.verse.explorer.app.horizon.HorizonCatalog.OFFICIAL_SITE_URL
                        )
                    }
                }
            )
        }
    }
}
