package com.verse.explorer.app.ui.home

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.player.PlayerSkinLoader
import com.verse.explorer.app.ui.HomeAvatar
import com.verse.explorer.app.ui.LoaderBadge
import com.verse.explorer.app.ui.VersionIcon
import com.verse.explorer.app.ui.guide.GuideAnchors
import com.verse.explorer.app.ui.guide.guideAnchor
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.cardgrid.model.CardInteraction
import com.verse.explorer.cardgrid.model.CardSizeClass
import com.verse.explorer.cardgrid.model.CardState

/** 主页固定卡片的共享状态与操作回调（账户、当前版本、启动入口） */
data class HomeHubState(
    val account: com.verse.explorer.core.account.Account? = null,
    val currentVersion: com.verse.explorer.core.version.MinecraftVersion? = null,
    val currentVersionId: String? = null,
    val launching: Boolean = false,
    /** 头像卡片当前是否展示三维模型（双击头像切换） */
    val accountModelShown: Boolean = false,
    val onGoAccounts: () -> Unit = {},
    val onOpenVersions: () -> Unit = {},
    val onLaunch: () -> Unit = {},
    val onToggleAccountModel: () -> Unit = {}
)

val LocalHomeHub = staticCompositionLocalOf { HomeHubState() }

/**
 * 账户卡片：默认铺满 2D 头像（未登录为添加账号虚线框），
 * 单击进入账户管理，双击在 2D 头像与 3D 模型之间切换（带缩放渐隐过渡）；
 * 3D 模型透明无底色，调整态只显示选中框，卡片本身仍由网格长按拖动。
 */
@Composable
fun CardState.AccountCardContent() {
    val hub = LocalHomeHub.current
    val context = LocalContext.current
    val currentInteraction by rememberUpdatedCardInteraction()
    val account = hub.account
    // 首帧优先同步命中内存/本地皮肤（ZL2 的优先读本地策略），加载期间保持 2D 头像，
    // 皮肤就绪后再淡入 3D 模型，避免先用默认史蒂夫模型闪一下
    val skinBytes by produceState<ByteArray?>(
        initialValue = PlayerSkinLoader.peekSkin(context, account),
        account?.id, account?.skinFile, account?.skinUrl, account?.type, account?.uuid
    ) {
        value = PlayerSkinLoader.loadSkin(context, account)
    }
    val capeBytes by produceState<ByteArray?>(
        initialValue = PlayerSkinLoader.peekCape(context, account),
        account?.id, account?.capeUrl
    ) {
        value = PlayerSkinLoader.loadCape(context, account)
    }
    val showModel = hub.accountModelShown && account != null && skinBytes != null
    val modelProgress by animateFloatAsState(
        targetValue = if (showModel) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.86f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "accountModelProgress"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .guideAnchor(GuideAnchors.Account)
            .homeCardTapOrDoubleTap(
                onTap = {
                    if (currentInteraction == CardInteraction.Idle) hub.onGoAccounts()
                },
                onDoubleTap = {
                    if (currentInteraction == CardInteraction.Idle && hub.account != null) {
                        hub.onToggleAccountModel()
                    }
                }
            )
    ) {
        if (modelProgress < 0.999f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = modelProgress.coerceIn(0f, 1f)
                        scaleX = 1f - 0.35f * p
                        scaleY = 1f - 0.35f * p
                        alpha = 1f - p
                    }
            ) {
                HomeAvatar(account = account)
            }
        }
        if (showModel || modelProgress > 0.002f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = modelProgress.coerceIn(0f, 1f)
                        val scale = 0.55f + 0.45f * p
                        scaleX = scale
                        scaleY = scale
                        alpha = p
                    }
            ) {
                AccountModelContent(
                    account = account,
                    skinBytes = skinBytes,
                    capeBytes = capeBytes,
                    dragYaw = showModel && interaction == CardInteraction.Idle
                )
            }
        }
    }
}

/**
 * 当前版本卡片：版本图标 + 名称 + 加载器徽章，点按进入版本选择
 */
@Composable
fun CardState.CurrentVersionCardContent() {
    val hub = LocalHomeHub.current
    val currentInteraction by rememberUpdatedCardInteraction()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .guideAnchor(GuideAnchors.Version)
            .homeCardTap {
                if (currentInteraction == CardInteraction.Idle) hub.onOpenVersions()
            }
            .padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (hub.currentVersion != null) {
                VersionIcon(version = hub.currentVersion, size = 34.dp)
            } else {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(VerseColors.PcBgTertiary),
                    contentAlignment = Alignment.Center
                ) {
                    Text("+", fontSize = 16.sp, color = LocalCellTextMuted.current, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.width(2.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    // Rust 版内部 id 是 horizon-rust-26.3，主页显示成「26.3」才和版本页一致
                    text = hub.currentVersion?.let {
                        if (com.verse.explorer.app.horizon.HorizonLauncher.isHorizonVersion(it.id)) "26.3"
                        else it.id
                    } ?: "点击选择版本",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = LocalCellTextPrimary.current,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                if (hub.currentVersion != null) {
                    LoaderBadge(version = hub.currentVersion)
                } else {
                    Text("选择要启动的版本", fontSize = 10.sp, color = LocalCellTextMuted.current)
                }
            }
            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = LocalCellTextMuted.current,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

/**
 * 启动卡片：主启动按钮（与原主页启动按钮同款渐变按钮，无卡片装饰）
 */
@Composable
fun CardState.LaunchCardContent() {
    val hub = LocalHomeHub.current
    val enabled = hub.currentVersionId != null && !hub.launching
    val textColor = if (enabled) VerseColors.PcAccentText else VerseColors.PcAccentText.copy(alpha = 0.45f)
    // 个性化「启动按钮连点充能」开启后：3 秒内连点 5 次才触发启动
    val chargeEnabled = HomeWidgets.isEnabled(HomeWidget.LAUNCH_CHARGE)
    var charge by remember { mutableIntStateOf(0) }
    LaunchedEffect(charge) {
        if (charge > 0) {
            delay(3000)
            charge = 0
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .guideAnchor(GuideAnchors.Launch),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(
                    brush = Brush.linearGradient(
                        listOf(VerseColors.PcLaunchGradientStart, VerseColors.PcLaunchGradientEnd)
                    )
                )
                .homeCardTap(onTap = {
                    if (!enabled) return@homeCardTap
                    if (!chargeEnabled) {
                        hub.onLaunch()
                    } else {
                        val next = charge + 1
                        if (next >= 5) {
                            charge = 0
                            hub.onLaunch()
                        } else {
                            charge = next
                        }
                    }
                })
                .padding(horizontal = 22.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = when {
                    hub.launching -> "启动中..."
                    chargeEnabled -> "连点充能 $charge/5"
                    else -> "启动游戏"
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = textColor
            )
        }
    }
}
