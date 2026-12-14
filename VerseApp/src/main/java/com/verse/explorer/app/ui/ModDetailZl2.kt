package com.verse.explorer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.verse.explorer.app.ui.components.PcButton
import com.verse.explorer.app.ui.components.PcButtonVariant
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.core.resource.ResourceDependency
import com.verse.explorer.core.resource.ResourceDetail

/**
 * 版本栏顶部筛选：
 * 「只显示正式版」勾选 + MC 版本搜索框。
 *
 * 两个控件横排：勾选在左、搜索在右。
 */
@Composable
internal fun MdVersionFilterBar(
    onlyRelease: Boolean,
    onToggleRelease: () -> Unit,
    search: String,
    onSearchChange: (String) -> Unit,
    count: Int,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = if (onlyRelease) VerseColors.PcAccent.copy(alpha = 0.15f) else VerseColors.PcBgSecondary,
            border = BorderStroke(
                1.dp,
                if (onlyRelease) VerseColors.PcAccent.copy(alpha = 0.5f) else VerseColors.PcBorder
            ),
            modifier = Modifier.clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                onClick = onToggleRelease
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    if (onlyRelease) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = if (onlyRelease) VerseColors.PcAccent else VerseColors.PcTextMuted
                )
                Text(
                    "只显示正式版",
                    fontSize = 11.sp,
                    color = if (onlyRelease) VerseColors.PcAccent else VerseColors.PcTextSecondary
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(6.dp),
            color = VerseColors.PcBgSecondary,
            border = BorderStroke(1.dp, VerseColors.PcBorder),
            modifier = Modifier.weight(1f)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicTextField(
                    value = search,
                    onValueChange = onSearchChange,
                    singleLine = true,
                    textStyle = TextStyle(color = VerseColors.PcTextPrimary, fontSize = 11.sp),
                    cursorBrush = SolidColor(VerseColors.PcAccent),
                    modifier = Modifier.weight(1f)
                )
                if (search.isEmpty()) {
                    Text("搜索 MC 版本，如 1.21", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                }
            }
        }

        if (search.isNotEmpty()) {
            IconButton(onClick = { onSearchChange("") }, modifier = Modifier.size(22.dp)) {
                Icon(Icons.Filled.Close, "清空搜索", Modifier.size(14.dp), tint = VerseColors.PcTextMuted)
            }
        }

        Text("$count 个", fontSize = 11.sp, color = VerseColors.PcTextMuted)
    }
}

/**
 * 右栏项目信息卡：
 * 图标 / 标题 / 简介 / 统计居中排布，下面依次是相关链接、前置、完整描述、截图、兼容性。
 *
 * 「完整描述」与「兼容性与详情」两段在卡片内折叠展示：汉化正文不能丢，也不该再单开标签页。
 */
@Composable
internal fun MdInfoCard(
    project: ResourceDetail,
    title: String,
    typeLabel: String,
    sourceLabel: String,
    isFavorite: Boolean,
    onToggleFavorite: () -> Unit,
    installLabel: String,
    installEnabled: Boolean,
    onInstall: () -> Unit,
    deps: List<ResourceDependency>,
    depDetails: Map<String, ResourceDetail>,
    showDeps: Boolean,
    onOpenDependency: (ResourceDependency) -> Unit,
    onOpenGallery: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var bodyExpanded by remember(project.id) { mutableStateOf(false) }
    var metaExpanded by remember(project.id) { mutableStateOf(false) }
    var depsExpanded by remember(project.id) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(VerseColors.PcBgCard)
            .then(Modifier.verticalScroll(rememberScrollState()))
            .padding(12.dp)
    ) {
        // 顶部：类型/加载器标签 + 收藏开关
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            MdTag(typeLabel, VerseColors.PcAccent)
            MdTag(sourceLabel, if (project.source == "curseforge") VerseColors.PcOrange else VerseColors.PcPurple)
            project.loaders.take(2).forEach { MdTag(it, VerseColors.PcOrange) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onToggleFavorite, modifier = Modifier.size(26.dp)) {
                Icon(
                    if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    contentDescription = if (isFavorite) "取消收藏" else "收藏",
                    modifier = Modifier.size(16.dp),
                    tint = if (isFavorite) VerseColors.PcAccent else VerseColors.PcTextMuted
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // 居中身份区
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = VerseColors.PcBgActive,
            modifier = Modifier.size(64.dp).align(Alignment.CenterHorizontally)
        ) {
            if (!project.iconUrl.isNullOrBlank()) {
                AsyncImage(
                    model = project.iconUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            title,
            color = VerseColors.PcTextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        if (project.description.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                project.description,
                color = VerseColors.PcTextSecondary,
                fontSize = 11.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatChip(Icons.Filled.Download, formatCount(project.downloads))
            Spacer(Modifier.width(10.dp))
            StatChip(Icons.Filled.Favorite, formatCount(project.followers))
            if (project.dateModified.isNotBlank()) {
                Spacer(Modifier.width(10.dp))
                Text(mdFormatDate(project.dateModified), fontSize = 11.sp, color = VerseColors.PcTextMuted)
            }
        }

        Spacer(Modifier.height(10.dp))
        PcButton(
            text = installLabel,
            onClick = onInstall,
            variant = PcButtonVariant.PRIMARY,
            icon = Icons.Filled.Download,
            enabled = installEnabled,
            modifier = Modifier.fillMaxWidth()
        )

        MdCardDivider()
        MdCardSection("相关链接") {
            MdSidebarLinks(
                listOfNotNull(
                    if (project.sourceUrl.isNotBlank()) "源代码" to project.sourceUrl else null,
                    if (project.issuesUrl.isNotBlank()) "问题反馈" to project.issuesUrl else null,
                    if (project.wikiUrl.isNotBlank()) "Wiki" to project.wikiUrl else null,
                    if (project.discordUrl.isNotBlank()) "Discord" to project.discordUrl else null
                )
            )
        }

        if (showDeps && deps.isNotEmpty()) {
            MdCardDivider()
            MdFoldHeader(
                title = "前置模组",
                hint = "${deps.count { it.type == "required" }} 必需 · ${deps.size} 项",
                expanded = depsExpanded,
                onToggle = { depsExpanded = !depsExpanded }
            )
            if (depsExpanded) {
                Column {
                    listOf(
                        "必需" to deps.filter { it.type == "required" },
                        "可选" to deps.filter { it.type == "optional" },
                        "其它" to deps.filter { it.type != "required" && it.type != "optional" }
                    ).forEach { (groupName, group) ->
                        if (group.isEmpty()) return@forEach
                        Text(
                            groupName,
                            fontSize = 10.sp,
                            color = VerseColors.PcTextMuted,
                            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                        )
                        group.forEach { dep ->
                            val info = depDetails[dep.projectId]
                            DependencyRow(
                                title = info?.title?.ifEmpty { null } ?: dep.projectId,
                                iconUrl = info?.iconUrl,
                                badge = when (dep.type) {
                                    "required" -> "必需"
                                    "optional" -> "可选"
                                    "incompatible" -> "不兼容"
                                    "embedded" -> "内嵌"
                                    "tool" -> "工具"
                                    "include" -> "包含"
                                    else -> dep.type
                                },
                                badgeColor = when (dep.type) {
                                    "required" -> VerseColors.PcGreen
                                    "optional" -> VerseColors.PcOrange
                                    "incompatible" -> VerseColors.PcRed
                                    else -> VerseColors.PcTextMuted
                                },
                                meta = info?.let { "${formatCount(it.downloads)} 下载" } ?: "",
                                onClick = { onOpenDependency(dep) }
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                    }
                }
            }
        }

        MdCardDivider()
        MdFoldHeader(
            title = "完整描述",
            hint = if (project.body.isBlank()) "暂无" else "来自 ${sourceLabel}",
            expanded = bodyExpanded,
            onToggle = { bodyExpanded = !bodyExpanded }
        )
        if (bodyExpanded) {
            if (project.body.isBlank()) {
                Text(
                    "暂无描述",
                    color = VerseColors.PcTextMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            } else {
                MarkdownBody(
                    body = project.body,
                    textColor = VerseColors.PcTextSecondary,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                )
            }
        }

        if (project.gallery.isNotEmpty()) {
            MdCardDivider()
            MdCardSection("截图 · ${project.gallery.size}") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    project.gallery.take(12).forEach { shot ->
                        Box(
                            modifier = Modifier
                                .size(width = 112.dp, height = 63.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(VerseColors.PcBgActive)
                                .clickable(
                                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                    indication = null
                                ) { onOpenGallery(shot.url) }
                        ) {
                            AsyncImage(
                                model = shot.url,
                                contentDescription = shot.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }

        MdCardDivider()
        MdFoldHeader(
            title = "兼容性与详情",
            hint = "${project.loaders.size} 加载器 · ${project.gameVersions.size} 个游戏版本",
            expanded = metaExpanded,
            onToggle = { metaExpanded = !metaExpanded }
        )
        if (metaExpanded) {
            Column {
                MdSidebarSection("兼容性") {
                    MdSidebarTags(project.loaders, emptyAsDash = true)
                    Spacer(Modifier.height(4.dp))
                    val gvs = project.gameVersions
                    MdSidebarTags(
                        gvs.take(16) + if (gvs.size > 16) listOf("+${gvs.size - 16}") else emptyList(),
                        emptyAsDash = true
                    )
                }
                MdSidebarSection("分类") {
                    MdSidebarTags(project.categories, emptyAsDash = true)
                }
                MdSidebarSection("详情") {
                    val rows = mutableListOf<Pair<String, String>>()
                    if (project.dateCreated.isNotBlank()) rows.add("创建" to mdFormatDate(project.dateCreated))
                    if (project.dateModified.isNotBlank()) rows.add("更新" to mdFormatDate(project.dateModified))
                    rows.forEach { (k, v) -> MdSidebarDetailRow(k, v) }
                }
                MdSidebarSection("许可证") {
                    MdSidebarDetailRow("许可证", project.license.ifBlank { "未知" })
                }
            }
        }

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun MdCardDivider() {
    Spacer(Modifier.height(10.dp))
    HorizontalDivider(thickness = 1.dp, color = VerseColors.PcBorder)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun MdCardSection(title: String, content: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(title, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = VerseColors.PcTextPrimary)
        Spacer(Modifier.height(4.dp))
        content()
    }
}

@Composable
private fun MdFoldHeader(
    title: String,
    hint: String,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                onClick = onToggle
            )
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = VerseColors.PcTextPrimary)
        Spacer(Modifier.width(6.dp))
        Text(
            hint,
            fontSize = 10.sp,
            color = VerseColors.PcTextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(Modifier.weight(1f))
        Icon(
            Icons.Filled.KeyboardArrowDown,
            contentDescription = if (expanded) "收起" else "展开",
            tint = VerseColors.PcTextMuted,
            modifier = Modifier.size(16.dp).rotate(if (expanded) 180f else 0f)
        )
    }
}

@Composable
private fun MdTag(text: String, color: androidx.compose.ui.graphics.Color) {
    Surface(shape = RoundedCornerShape(4.dp), color = color.copy(alpha = 0.12f)) {
        Text(
            text,
            color = color,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

/** 版本栏空态 */
@Composable
internal fun MdVersionEmpty(
    text: String,
    isError: Boolean,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text,
                fontSize = 12.sp,
                color = if (isError) MaterialTheme.colorScheme.error else VerseColors.PcTextMuted
            )
            if (onRetry != null) {
                com.verse.explorer.app.ui.components.PcButton(
                    text = "重试",
                    onClick = onRetry,
                    variant = PcButtonVariant.OUTLINE
                )
            }
        }
    }
}
