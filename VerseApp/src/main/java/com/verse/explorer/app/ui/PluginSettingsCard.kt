package com.verse.explorer.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.plugin.PluginContributions
import com.verse.explorer.app.plugin.PluginSlot
import com.verse.explorer.app.plugin.PluginStore
import com.verse.explorer.app.ui.components.PcCard
import com.verse.explorer.app.ui.components.PcSwitchRow
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * 设置页的「插件设置」卡片。
 *
 * 两个作用：
 *  1. 展示插件注入的设置项（`contributes.settings`，需要 `ui.settings` 权限）；
 *  2. 提供界面扩展的总开关 —— 怀疑某个插件把界面改坏时，一键关掉，
 *     不用挨个卸载再去猜是哪个。
 *
 * 全部没有时也显示这张卡（只有开关），否则用户找不到「关掉插件界面注入」的入口。
 */
@Composable
internal fun PluginSettingsCard() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(PluginStore.uiExtensionsEnabled(context)) }
    val contributions = PluginContributions.rememberPluginContributions(context)
    // 开关关闭时槽位为空是预期行为，这里要如实反映「现在生效的有哪些」
    val slots = remember(enabled, contributions) {
        if (enabled) contributions.settings else emptyList()
    }

    PcCard(title = "插件设置") {
        Column {
            if (slots.isEmpty()) {
                Text(
                    text = if (enabled) {
                        "还没有插件提供设置项。插件在 plugin.json 的 contributes.settings 里声明，并申请 ui.settings 权限后，会出现在这里。"
                    } else {
                        "插件界面扩展已关闭，所有插件入口都已隐藏。"
                    },
                    fontSize = 11.sp,
                    color = VerseColors.PcTextMuted
                )
            } else {
                slots.forEach { slot ->
                    PluginSettingRow(slot)
                }
            }

            Spacer(Modifier.height(if (slots.isEmpty()) 10.dp else 4.dp))

            PcSwitchRow(
                label = "允许插件修改界面",
                description = "关闭后，插件往顶栏 / 资源分类 / 设置里加的入口全部隐藏（插件本身的页面仍可打开）",
                checked = enabled,
                onToggle = {
                    enabled = it
                    PluginStore.setUiExtensionsEnabled(context, it)
                    // 其他页面（顶栏、资源左栏）也要立刻跟着收起/恢复
                    PluginContributions.invalidate()
                }
            )
        }
    }
}

@Composable
private fun PluginSettingRow(slot: PluginSlot) {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { slot.open(context) }
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = slot.icon,
            contentDescription = null,
            modifier = Modifier.size(17.dp),
            tint = VerseColors.PcTextSecondary
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = slot.title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = VerseColors.PcTextPrimary
            )
            val subtitle = slot.summary?.takeIf { it.isNotBlank() } ?: slot.pluginName
            Text(
                text = subtitle,
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted
            )
        }
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = VerseColors.PcTextMuted
        )
    }
}
