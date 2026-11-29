package com.verse.explorer.app.ui.game

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.components.PcButton
import com.verse.explorer.app.ui.components.PcButtonVariant
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * 控件组面板（对齐 ZL2 的图层列表 + 图层属性 + 预览模式）：
 * 复杂布局导入后所有控件会同时铺满屏幕，这里按组开关显隐、设置可见场景
 * （游戏内 / 菜单内），并能聚焦某一组做半透明预览。
 */

/** 组的只读快照：控件组数据在 Java 侧，不是 Compose 状态，操作后由外层刷新 */
data class EditorGroupItem(
    val id: String,
    val name: String,
    val visibilityType: String,
    val visible: Boolean,
    val memberCount: Int,
    val hideWhenMouse: Boolean,
    val hideWhenGamepad: Boolean,
    val canMergeDown: Boolean
)

private val SCENARIO_ALWAYS = "always"
private val SCENARIO_IN_GAME = "in_game"
private val SCENARIO_IN_MENU = "in_menu"

private const val INPUT_TOUCH = 0
private const val INPUT_MOUSE = 1
private const val INPUT_GAMEPAD = 2

@Composable
fun ControlGroupPanel(
    groups: List<EditorGroupItem>,
    previewScenario: String?,
    previewInput: Int,
    focusedGroupId: String?,
    selectionGroupId: String?,
    hasSelection: Boolean,
    onClose: () -> Unit,
    onCreate: () -> Unit,
    onToggleVisible: (EditorGroupItem) -> Unit,
    onFocus: (String?) -> Unit,
    onScenarioChange: (EditorGroupItem, String) -> Unit,
    onRename: (EditorGroupItem, String) -> Unit,
    onDelete: (EditorGroupItem) -> Unit,
    onPreviewChange: (String?) -> Unit,
    onPreviewInputChange: (Int) -> Unit,
    onToggleHideMouse: (EditorGroupItem, Boolean) -> Unit,
    onToggleHideGamepad: (EditorGroupItem, Boolean) -> Unit,
    onMergeDown: (EditorGroupItem) -> Unit,
    onAssign: (EditorGroupItem) -> Unit,
    onUnassign: () -> Unit
) {
    var expandedId by remember { mutableStateOf<String?>(null) }
    val noRipple = remember { MutableInteractionSource() }

    // 返回键先关面板，避免直接触发编辑器的「退出并保存」确认
    androidx.activity.compose.BackHandler { onClose() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                interactionSource = noRipple,
                indication = null
            ) { onClose() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f)
                .background(VerseColors.PcBgCard, RoundedCornerShape(18.dp))
                .border(1.dp, VerseColors.PcBorder, RoundedCornerShape(18.dp))
                // 吃掉卡片区域的点击，避免穿透到遮罩把面板关掉
                .clickable(interactionSource = noRipple, indication = null) { }
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "控件组",
                    color = VerseColors.PcTextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                PcButton(text = "关闭", onClick = onClose, variant = PcButtonVariant.GHOST)
            }

            Text(
                text = "按组开关显示；点组名可聚焦预览（其它组半透明）",
                color = VerseColors.PcTextMuted,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
            )

            // 预览场景：对齐 ZL2 的「预览模式 + 预览场景」
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "预览",
                    color = VerseColors.PcTextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(end = 8.dp)
                )
                ScenarioChip(
                    text = "编辑",
                    selected = previewScenario == null,
                    onClick = { onPreviewChange(null) }
                )
                ScenarioChip(
                    text = "游戏内",
                    selected = previewScenario == SCENARIO_IN_GAME,
                    onClick = { onPreviewChange(SCENARIO_IN_GAME) }
                )
                ScenarioChip(
                    text = "菜单内",
                    selected = previewScenario == SCENARIO_IN_MENU,
                    onClick = { onPreviewChange(SCENARIO_IN_MENU) }
                )
            }

            // 预览操作来源：验证「鼠标 / 手柄操作时隐藏」的效果，不用真接外设
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "操作",
                    color = VerseColors.PcTextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(end = 8.dp)
                )
                ScenarioChip(
                    text = "触摸",
                    selected = previewInput == INPUT_TOUCH,
                    enabled = previewScenario != null,
                    onClick = { onPreviewInputChange(INPUT_TOUCH) }
                )
                ScenarioChip(
                    text = "鼠标",
                    selected = previewInput == INPUT_MOUSE,
                    enabled = previewScenario != null,
                    onClick = { onPreviewInputChange(INPUT_MOUSE) }
                )
                ScenarioChip(
                    text = "手柄",
                    selected = previewInput == INPUT_GAMEPAD,
                    enabled = previewScenario != null,
                    onClick = { onPreviewInputChange(INPUT_GAMEPAD) }
                )
            }

            if (groups.isEmpty()) {
                Text(
                    text = "这个布局没有控件组。新建一个组，再把选中的控件加进去。",
                    color = VerseColors.PcTextMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 18.dp)
                )
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(groups, key = { it.id }) { group ->
                    GroupRow(
                        group = group,
                        focused = focusedGroupId == group.id,
                        expanded = expandedId == group.id,
                        selectionGroupId = selectionGroupId,
                        hasSelection = hasSelection,
                        onToggleVisible = { onToggleVisible(group) },
                        onFocus = { onFocus(if (focusedGroupId == group.id) null else group.id) },
                        onToggleExpand = {
                            expandedId = if (expandedId == group.id) null else group.id
                        },
                        onScenarioChange = { onScenarioChange(group, it) },
                        onRename = { onRename(group, it) },
                        onDelete = { onDelete(group) },
                        onToggleHideMouse = { onToggleHideMouse(group, it) },
                        onToggleHideGamepad = { onToggleHideGamepad(group, it) },
                        onMergeDown = { onMergeDown(group) },
                        onAssign = { onAssign(group) },
                        onUnassign = onUnassign
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PcButton(
                    text = "新建控件组",
                    onClick = onCreate,
                    variant = PcButtonVariant.OUTLINE,
                    modifier = Modifier.weight(1f)
                )
                PcButton(
                    text = "完成",
                    onClick = onClose,
                    variant = PcButtonVariant.PRIMARY,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun GroupRow(
    group: EditorGroupItem,
    focused: Boolean,
    expanded: Boolean,
    selectionGroupId: String?,
    hasSelection: Boolean,
    onToggleVisible: () -> Unit,
    onFocus: () -> Unit,
    onToggleExpand: () -> Unit,
    onScenarioChange: (String) -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onToggleHideMouse: (Boolean) -> Unit,
    onToggleHideGamepad: (Boolean) -> Unit,
    onMergeDown: () -> Unit,
    onAssign: () -> Unit,
    onUnassign: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (focused) VerseColors.PcBgActive else VerseColors.PcBgTertiary,
                RoundedCornerShape(10.dp)
            )
            .border(
                width = if (focused) 1.dp else 0.dp,
                color = if (focused) VerseColors.PcAccent else Color.Transparent,
                shape = RoundedCornerShape(10.dp)
            )
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 眼睛：只影响编辑器里的显示（对齐 ZL2 的 editorHide，不写进布局）
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .background(
                        if (group.visible) VerseColors.PcBgHover else Color.Transparent,
                        CircleShape
                    )
                    .clickable { onToggleVisible() },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (group.visible) "◉" else "○",
                    color = if (group.visible) VerseColors.PcTextPrimary else VerseColors.PcTextMuted,
                    fontSize = 14.sp
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
                    .clickable { onFocus() }
            ) {
                Text(
                    text = group.name,
                    color = VerseColors.PcTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal
                )
                Text(
                    text = "${scenarioLabel(group.visibilityType)} · ${group.memberCount} 个控件",
                    color = VerseColors.PcTextMuted,
                    fontSize = 10.sp
                )
            }

            Text(
                text = if (expanded) "收起" else "设置",
                color = VerseColors.PcTextSecondary,
                fontSize = 11.sp,
                modifier = Modifier
                    .clickable { onToggleExpand() }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }

        if (expanded) {
            Column(modifier = Modifier.padding(top = 8.dp)) {
                var nameInput by remember(group.id, group.name) { mutableStateOf(group.name) }
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("组名称", fontSize = 11.sp) },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = VerseColors.PcTextPrimary,
                        unfocusedTextColor = VerseColors.PcTextPrimary,
                        focusedBorderColor = VerseColors.PcAccent,
                        unfocusedBorderColor = VerseColors.PcBorder,
                        focusedLabelColor = VerseColors.PcTextSecondary,
                        unfocusedLabelColor = VerseColors.PcTextMuted
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PcButton(
                        text = "保存名称",
                        onClick = { onRename(nameInput.trim()) },
                        variant = PcButtonVariant.SECONDARY,
                        enabled = nameInput.isNotBlank() && nameInput.trim() != group.name
                    )
                    PcButton(
                        text = "删除组",
                        onClick = onDelete,
                        variant = PcButtonVariant.DANGER
                    )
                }

                Text(
                    text = "可见场景",
                    color = VerseColors.PcTextSecondary,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ScenarioChip(
                        text = "始终",
                        selected = group.visibilityType == SCENARIO_ALWAYS,
                        onClick = { onScenarioChange(SCENARIO_ALWAYS) }
                    )
                    ScenarioChip(
                        text = "仅游戏内",
                        selected = group.visibilityType == SCENARIO_IN_GAME,
                        onClick = { onScenarioChange(SCENARIO_IN_GAME) }
                    )
                    ScenarioChip(
                        text = "仅菜单内",
                        selected = group.visibilityType == SCENARIO_IN_MENU,
                        onClick = { onScenarioChange(SCENARIO_IN_MENU) }
                    )
                }

                // 对齐 ZL2 的 hideWhenMouse / hideWhenGamepad
                Text(
                    text = "操作时自动隐藏",
                    color = VerseColors.PcTextSecondary,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ScenarioChip(
                        text = "用鼠标时",
                        selected = group.hideWhenMouse,
                        onClick = { onToggleHideMouse(!group.hideWhenMouse) }
                    )
                    ScenarioChip(
                        text = "用手柄时",
                        selected = group.hideWhenGamepad,
                        onClick = { onToggleHideGamepad(!group.hideWhenGamepad) }
                    )
                }
                Text(
                    text = "切回触摸会自动恢复；预览里选「鼠标 / 手柄」可看效果",
                    color = VerseColors.PcTextMuted,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )

                Text(
                    text = if (hasSelection) {
                        when (selectionGroupId) {
                            group.id -> "当前选中的控件属于这个组"
                            null -> "当前选中的控件还没有分组"
                            else -> "当前选中的控件属于其它组"
                        }
                    } else {
                        "先在画布上点一个控件，再归组"
                    },
                    color = VerseColors.PcTextMuted,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 10.dp)
                )
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PcButton(
                        text = "把选中控件加入此组",
                        onClick = onAssign,
                        variant = PcButtonVariant.OUTLINE,
                        enabled = hasSelection && selectionGroupId != group.id
                    )
                    if (selectionGroupId == group.id) {
                        PcButton(
                            text = "移出组",
                            onClick = onUnassign,
                            variant = PcButtonVariant.SECONDARY
                        )
                    }
                }

                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PcButton(
                        text = "合并到下层",
                        onClick = onMergeDown,
                        variant = PcButtonVariant.SECONDARY,
                        enabled = group.canMergeDown
                    )
                    Text(
                        text = if (group.canMergeDown) "控件并入下一组，本组删除" else "已在最下层，无法合并",
                        color = VerseColors.PcTextMuted,
                        fontSize = 10.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ScenarioChip(
    text: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.35f)
            .background(
                if (selected) VerseColors.PcAccent else VerseColors.PcBgTertiary,
                RoundedCornerShape(8.dp)
            )
            .border(
                width = 1.dp,
                color = if (selected) VerseColors.PcAccent else VerseColors.PcBorder,
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = text,
            color = if (selected) VerseColors.PcAccentText else VerseColors.PcTextSecondary,
            fontSize = 11.sp
        )
    }
}

private fun scenarioLabel(type: String): String = when (type) {
    SCENARIO_IN_GAME -> "仅游戏内"
    SCENARIO_IN_MENU -> "仅菜单内"
    else -> "始终显示"
}
