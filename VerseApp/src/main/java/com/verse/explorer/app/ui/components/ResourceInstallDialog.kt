package com.verse.explorer.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.verse.explorer.app.ui.formatCount
import com.verse.explorer.app.ui.theme.VerseColors

/**
 * 安装对话框里的一个依赖条目。
 *
 * 与 ZL2 的 `DependencyEntry` 对齐：
 *  - [available] = false 表示项目信息没取到，展示占位行且不可勾选
 *  - [notFound] = true 表示该依赖在平台上已不存在
 *  - [installed] 标记目标版本目录里已有该项目（默认不勾选，避免重复安装）
 */
data class InstallDependencyItem(
    val projectId: String,
    val source: String = "modrinth",
    /** 依赖方指定的精确版本，为空表示按目标游戏版本挑最新 */
    val versionId: String = "",
    /** required / optional */
    val type: String = "required",
    val title: String = "",
    val summary: String = "",
    val iconUrl: String? = null,
    val authors: String = "",
    val downloads: Long = 0,
    val loaders: List<String> = emptyList(),
    val installed: Boolean = false,
    val available: Boolean = true,
    val notFound: Boolean = false
) {
    val key: String get() = "$source/$projectId/$versionId"

    val isRequired: Boolean get() = type == "required"

    /** 勾选状态是否有效：信息取不到的项目不可选 */
    val selectable: Boolean get() = available && !notFound
}

/**
 * 资源安装对话框（结构与交互完全对齐 ZL2 `_Download.Single.kt` 的 DownloadDialog）。
 *
 * 有依赖时左右两栏：左侧「前置项目 / 可选项目」清单，右侧游戏版本多选；
 * 没有依赖时只留版本选择一栏（宽度收窄）。底部固定「取消 / 安装」。
 *
 * 配色沿用本应用主题变量（黑白灰 + 强调色），不使用 Material 默认色。
 */
@Composable
fun ResourceInstallDialog(
    title: String,
    versions: List<VerseVersionItem>,
    defaultSelectedId: String?,
    dependencies: List<InstallDependencyItem>,
    onDependencyClick: (InstallDependencyItem) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (List<VerseVersionItem>, List<InstallDependencyItem>) -> Unit
) {
    val optionals = remember(dependencies) { dependencies.filter { !it.isRequired } }
    val requiredItems = remember(dependencies) { dependencies.filter { it.isRequired } }
    val hasDeps = requiredItems.isNotEmpty() || optionals.isNotEmpty()

    val selectedVersions = remember(versions) {
        mutableStateListOf<String>().apply {
            versions.firstOrNull { it.id == defaultSelectedId }?.let { add(it.id) }
        }
    }
    val selectedDepKeys = remember(dependencies) { mutableStateListOf<String>() }
    // 默认勾选必装依赖（可解析且本地未安装的）；用户手动改过之后不再覆盖
    var userChanged by remember(dependencies) { mutableStateOf(false) }
    LaunchedEffect(dependencies) {
        if (userChanged) return@LaunchedEffect
        selectedDepKeys.clear()
        selectedDepKeys.addAll(
            requiredItems.filter { it.selectable && !it.installed }.map { it.key }
        )
    }

    val toggleDep: (InstallDependencyItem, Boolean) -> Unit = { item, checked ->
        userChanged = true
        if (checked) {
            if (item.key !in selectedDepKeys) selectedDepKeys.add(item.key)
        } else {
            selectedDepKeys.remove(item.key)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(if (hasDeps) 0.96f else 0.62f)
                    .fillMaxHeight(if (hasDeps) 0.92f else 0.7f)
                    .heightIn(max = 560.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(VerseColors.PcBgCard)
                    .padding(14.dp)
            ) {
                Text(
                    text = title,
                    color = VerseColors.PcTextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (hasDeps) {
                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            Text(
                                text = "依赖项目",
                                color = VerseColors.PcTextMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(Modifier.height(6.dp))
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (requiredItems.isNotEmpty()) {
                                    item { GroupLabel("前置项目", requiredItems.size) }
                                    items(requiredItems, key = { "req-${it.key}" }) { item ->
                                        DependencyCard(
                                            item = item,
                                            checked = item.key in selectedDepKeys,
                                            onCheckedChange = { toggleDep(item, it) },
                                            onClick = { onDependencyClick(item) }
                                        )
                                    }
                                }
                                if (optionals.isNotEmpty()) {
                                    item { GroupLabel("可选项目", optionals.size) }
                                    items(optionals, key = { "opt-${it.key}" }) { item ->
                                        DependencyCard(
                                            item = item,
                                            checked = item.key in selectedDepKeys,
                                            onCheckedChange = { toggleDep(item, it) },
                                            onClick = { onDependencyClick(item) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        Text(
                            text = "安装到哪些游戏版本",
                            color = VerseColors.PcTextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(6.dp))
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(versions, key = { it.id }) { version ->
                                val checked = version.id in selectedVersions
                                VersionCheckRow(
                                    version = version,
                                    checked = checked,
                                    onToggle = {
                                        if (checked) selectedVersions.remove(version.id)
                                        else selectedVersions.add(version.id)
                                    }
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PcButton(
                        text = "取消",
                        onClick = onDismiss,
                        variant = PcButtonVariant.SECONDARY,
                        modifier = Modifier.weight(1f)
                    )
                    PcButton(
                        text = buildString {
                            append("安装")
                            if (selectedDepKeys.isNotEmpty()) append("（含 ${selectedDepKeys.size} 个前置）")
                        },
                        onClick = {
                            onConfirm(
                                versions.filter { it.id in selectedVersions },
                                dependencies.filter { it.key in selectedDepKeys }
                            )
                        },
                        variant = PcButtonVariant.PRIMARY,
                        enabled = selectedVersions.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupLabel(text: String, count: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = VerseColors.PcTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(6.dp))
        Text("$count", color = VerseColors.PcTextMuted, fontSize = 11.sp)
    }
}

/** 依赖条目：图标 + 勾选框 + 标题/作者/下载量/摘要/加载器 + 已安装徽标，整卡可点进详情 */
@Composable
private fun DependencyCard(
    item: InstallDependencyItem,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = VerseColors.PcBgTertiary,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.fillMaxHeight()) {
                Box(
                    modifier = Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)).background(VerseColors.PcBgActive),
                    contentAlignment = Alignment.Center
                ) {
                    if (!item.iconUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = item.iconUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Checkbox(
                    checked = checked,
                    onCheckedChange = { if (item.selectable) onCheckedChange(it) },
                    enabled = item.selectable,
                    colors = CheckboxDefaults.colors(
                        checkedColor = VerseColors.PcAccent,
                        checkmarkColor = VerseColors.PcAccentText,
                        uncheckedColor = VerseColors.PcTextMuted
                    ),
                    modifier = Modifier.size(24.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.title.ifBlank { item.projectId },
                        color = VerseColors.PcTextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(6.dp))
                    SmallBadge(
                        text = if (item.source == "curseforge") "CF" else "MR",
                        color = if (item.source == "curseforge") VerseColors.PcOrange else VerseColors.PcPurple
                    )
                }

                if (!item.selectable) {
                    Text(
                        text = if (item.notFound) "项目在平台上不存在" else "项目信息获取失败，无法安装",
                        color = VerseColors.PcRed,
                        fontSize = 10.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (item.authors.isNotBlank()) {
                            Text(
                                text = item.authors,
                                color = VerseColors.PcTextMuted,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            text = "⬇ ${formatCount(item.downloads)}",
                            color = VerseColors.PcTextMuted,
                            fontSize = 10.sp
                        )
                    }
                    if (item.summary.isNotBlank()) {
                        Text(
                            text = item.summary,
                            color = VerseColors.PcTextSecondary,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item.loaders.take(3).forEach { loader ->
                        Text(
                            text = loader,
                            color = VerseColors.PcTextMuted,
                            fontSize = 9.sp,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (item.installed) {
                        SmallBadge(text = "已安装", color = VerseColors.PcGreen)
                    }
                    Icon(
                        Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = VerseColors.PcTextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SmallBadge(text: String, color: androidx.compose.ui.graphics.Color) {
    Surface(shape = RoundedCornerShape(3.dp), color = color.copy(alpha = 0.12f)) {
        Text(
            text = text,
            color = color,
            fontSize = 9.sp,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

/** 游戏版本勾选行（与版本列表同款图标与配色） */
@Composable
private fun VersionCheckRow(
    version: VerseVersionItem,
    checked: Boolean,
    onToggle: () -> Unit
) {
    val context = LocalContext.current
    val iconBitmap = remember(version.iconAsset) {
        runCatching {
            if (version.iconAsset.isBlank()) {
                null
            } else {
                context.assets.open(version.iconAsset).use { stream ->
                    android.graphics.BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            }
        }.getOrNull()
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (checked) VerseColors.PcAccent.copy(alpha = 0.10f) else VerseColors.PcBgTertiary,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = { onToggle() },
                colors = CheckboxDefaults.colors(
                    checkedColor = VerseColors.PcAccent,
                    checkmarkColor = VerseColors.PcAccentText
                )
            )
            if (version.iconAsset.isNotBlank() || version.iconBg != null) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(version.iconBg ?: VerseColors.PcBgTertiary),
                    contentAlignment = Alignment.Center
                ) {
                    if (iconBitmap != null) {
                        Image(
                            bitmap = iconBitmap,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                            contentScale = ContentScale.Fit
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    version.id,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = VerseColors.PcTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (version.typeLabel.isNotBlank()) {
                    Text(version.typeLabel, fontSize = 10.sp, color = VerseColors.PcTextMuted)
                }
            }
        }
    }
}
