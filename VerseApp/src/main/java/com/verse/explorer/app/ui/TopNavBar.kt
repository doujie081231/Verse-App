package com.verse.explorer.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.guide.GuideAnchors
import com.verse.explorer.app.ui.guide.guideAnchor
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * 顶部横向导航条。
 *
 * 设计取舍：
 * - 只保留图标，选中项才展开文字。七个入口全带文字要占掉半屏宽，横屏手机上会把页面顶部的
 *   操作按钮挤走；选中项带文字既标明当前位置，又不常年占宽。
 * - 黑白：底色用卡片色 + 1dp 描边，选中项做「前景色填充 + 底色文字」的反相，不引入强调色。
 * - 固定停靠右上角，不做拖动：位置可预期，页面标题行按实测宽度让位即可。
 */
@Composable
internal fun TopNavBar(
    items: List<NavItem>,
    currentRoute: String?,
    onSelect: (NavItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    var barSize by remember { mutableStateOf(IntSize.Zero) }
    // 收起态：切页后只留当前页面对应的那一个入口，点它再展开回整条。
    // 入口有七个，全带文字会占掉半屏宽，所以默认收着。
    var collapsed by remember { mutableStateOf(false) }
    // 收起动作要等路由真的切换后再做：切页瞬间 currentRoute 还是旧页面，
    // 立刻收起会先把「旧页面的胶囊」摆出来、再用 animateContentSize 缩一遍，
    // 这段时间里每个入口的位置都在动，用户在动画中再点一下就会点到相邻的入口
    // （1.6.7 反馈「点主页跳到账户、点账户变成皮肤」）。
    var pendingCollapse by remember { mutableStateOf(false) }
    val activeItem = items.firstOrNull { it.route.isNotEmpty() && it.route == currentRoute }
    LaunchedEffect(currentRoute) {
        if (pendingCollapse) {
            pendingCollapse = false
            collapsed = true
        } else {
            // 非导航栏触发的切页（如主页头像进入账户）展开导航条，
            // 否则收起态只剩当前页签，用户找不到回主页的入口
            collapsed = false
        }
    }
    // active 为空（当前在版本设置这类子页面）时保持展开，否则会剩一条空白导航
    val visibleItems = if (collapsed && activeItem != null) listOf(activeItem) else items

    Row(
        modifier = modifier
            .animateContentSize()
            .onSizeChanged {
                barSize = it
                // 选中项展开文字后宽度会变，标题行按实测宽度让位才不会被挡住
                val measured = with(density) { it.width.toDp() } + 14.dp
                if (measured > 0.dp) TopNavMetrics.reservedWidth = measured
            }
            .background(VerseColors.PcBgCard.copy(alpha = 0.94f), RoundedCornerShape(50))
            .border(1.dp, VerseColors.PcBorder, RoundedCornerShape(50))
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        visibleItems.forEach { item ->
            val screen = item.screen
            val active = screen != null && screen.route == currentRoute
            NavPillItem(
                icon = item.icon,
                label = item.label,
                active = active,
                showLabel = active,
                onClick = {
                    if (active) {
                        // 当前页签只负责展开，不再切换收起。
                        // 原来这里写成 `collapsed = !collapsed`：展开态下点一次当前页签就收成
                        // 一个胶囊，用户看到导航缩起来、页面没动，再点又展开，于是在
                        // 「收起—展开」之间反复打转，始终切不到别的页面（1.6.6 反馈「登上去
                        // 后无法切换界面」）。收起只跟随切页发生，点当前页签永远保持展开。
                        collapsed = false
                    } else if (item.plugin != null) {
                        // 插件入口打开的是独立页面，宿主路由不变，
                        // 所以不走 pendingCollapse（否则导航收起了却没有切页可等）
                        onSelect(item)
                    } else {
                        // 切页面并收起：收起要等路由切换后再落地（见 pendingCollapse 注释），
                        // 否则动画期间入口位置漂移，紧接着的第二次点击会落到隔壁入口上
                        screen?.let {
                            pendingCollapse = true
                            onSelect(item)
                        }
                    }
                },
                // 引导要逐个入口挖洞讲解，所以每个入口单独登记一个锚点
                modifier = Modifier.guideAnchor(
                    GuideAnchors.navItem(item.route.ifEmpty { item.label })
                )
            )
        }
    }
}

/** 导航条实测宽度，供页面标题行做右侧让位（选中项展开文字后会变宽） */
internal object TopNavMetrics {
    var reservedWidth by mutableStateOf(236.dp)
}

/**
 * 导航条占用的宽度（含 4dp 内边距与 10dp 右边距的粗略值）。
 *
 * 页面标题行用它做 `padding(end = ...)`，让右对齐的刷新/操作按钮躲开导航条；
 * 这里保持**常驻图标、不展开文字**，宽度才可预测，标题行不必按展开态留两套间距。
 */
internal val TopNavBarReservedWidth = 236.dp

/** 单个入口：选中时反相填充（不展开文字，保证整条宽度可预测） */
@Composable
private fun NavPillItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    showLabel: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val background = if (active) VerseColors.PcTextPrimary else Color.Transparent
    val foreground = if (active) VerseColors.PcBgPrimary else VerseColors.PcTextSecondary
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = if (showLabel) 12.dp else 9.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, label, Modifier.size(18.dp), tint = foreground)
        if (showLabel) {
            Text(
                text = label,
                color = foreground,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}
