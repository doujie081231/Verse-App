package com.verse.explorer.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import com.verse.explorer.app.ui.components.effects.verseItemAppear
import com.verse.explorer.app.ui.components.effects.verseReorderMotion
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.navigation.NavHostController
import com.verse.explorer.core.data.SettingsRepository
import com.verse.explorer.core.data.VersionMetaRepository
import com.verse.explorer.app.ui.components.BackgroundCard
import com.verse.explorer.app.ui.components.EdgeDirection
import com.verse.explorer.app.ui.components.IconTextButton
import com.verse.explorer.app.ui.components.MarqueeText
import com.verse.explorer.app.ui.components.ModpackImportFlow
import com.verse.explorer.app.ui.components.PcTextInput
import com.verse.explorer.app.ui.components.ScalingLabel
import com.verse.explorer.app.ui.components.VerseAlertDialog
import com.verse.explorer.app.ui.components.fadeEdge
import com.verse.explorer.app.ui.home.VersionOrderStore
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.ui.theme.cardColor
import com.verse.explorer.app.ui.theme.onCardColor
import com.verse.explorer.app.viewmodel.VersionsViewModel
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.version.MinecraftVersion
import java.io.File
import java.util.zip.ZipOutputStream

/**
 * 已安装版本管理页。
 *
 * 结构：
 *  - 顶部悬浮操作栏 = 左侧「刷新 / 安装」，右侧横向滚动的版本分类 ALL / 原版 / 模组
 *  - 列表条目 = 版本图标 + 名称/摘要/信息行 + 置顶 / 设置 / 更多菜单
 *  - 空列表 = 居中 ScalingLabel
 *
 * 数据层沿用 Verse 现有实现（VersionsViewModel / VersionMetaRepository / VersionCardManager），
 * 手机端为单一游戏目录语义。
 */

/** 版本分类 */
enum class VersionCategory(val label: String) {
    /** 全部 */
    ALL("全部"),

    /** 原版 */
    VANILLA("原版"),

    /** 带有模组加载器 */
    MODLOADER("模组")
}

@Composable
fun InstalledVersionsScreen(navController: NavHostController) {
    val context = LocalContext.current
    val viewModel = VersionsViewModel.shared(context.applicationContext as android.app.Application)
    val localVersions by viewModel.localVersions.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    // Rust 版（引擎内置 APK）：准备完成后作为一条已安装版本出现在列表里。
    // 必须在回到前台时重算——准备流程在另一个 Activity 里跑完，本页若只 remember 一次就会一直显示旧状态
    var horizonInstalled by remember { mutableStateOf(com.verse.explorer.app.horizon.HorizonPrep.isInstalled(context)) }
    val horizonLifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(horizonLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                horizonInstalled = com.verse.explorer.app.horizon.HorizonPrep.isInstalled(context)
            }
        }
        horizonLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { horizonLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val versionSource = remember(localVersions, horizonInstalled) {
        // horizon-datagen 是为生成派生数据造的内部版本（一次性的 Java 辅助步骤），
        // 不是玩家会启动的版本，列表里必须隐藏
        val visible = localVersions.filterNot {
            it.id == com.verse.explorer.app.horizon.HorizonDatagenVersion.VERSION_ID
        }
        if (horizonInstalled) {
            visible + com.verse.explorer.app.horizon.HorizonLauncher.syntheticVersion()
        } else {
            visible
        }
    }

    var currentLaunchVersionId by remember { mutableStateOf(settingsLastVersion() ?: "") }
    var showDeleteConfirm by remember { mutableStateOf<String?>(null) }
    var metaVersion by remember { mutableIntStateOf(0) }
    var renameTarget by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var exportTarget by remember { mutableStateOf<String?>(null) }
    var category by remember { mutableStateOf(VersionCategory.ALL) }
    // 当前激活的游戏目录（null = 内置默认目录）
    var activeDirPath by remember { mutableStateOf(GameConfig.activeDirPath(context)) }
    // 用户拖拽出的自定义顺序；空列表 = 还没拖过，沿用默认排序。按目录分别保存
    var customOrder by remember(activeDirPath) {
        mutableStateOf(VersionOrderStore.get(context, activeDirPath))
    }
    var cleanupPlan by remember { mutableStateOf<CleanupPlan?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val id = exportTarget
        exportTarget = null
        if (uri == null || id == null) return@rememberLauncherForActivityResult
        val gameDir = GameConfig.getGameDir(context)
        val versionDir = File(GameConfig.getVersionsDir(gameDir), id)
        runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                ZipOutputStream(out.buffered()).use { zip ->
                    zipDirectory(versionDir, versionDir, zip)
                }
            } ?: error("无法写入所选位置")
        }.onSuccess {
            android.widget.Toast.makeText(context, "已导出 $id", android.widget.Toast.LENGTH_SHORT).show()
        }.onFailure {
            android.widget.Toast.makeText(context, "导出失败：${it.message}", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // 元数据缓存：置顶 / 摘要 / 自定义信息，metaVersion 自增触发刷新
    val metaMap = remember(localVersions, metaVersion) {
        versionSource.associate { it.id to VersionMetaRepository.get(context, it.id) }
    }

    // 本地导入整合包：SAF 打开内部存储挑选 .zip/.mrpack 文件
    var importUri by remember { mutableStateOf<Uri?>(null) }
    val importPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importUri = uri
    }

    // 添加游戏目录：SAF 目录选择器。启动链按真实文件路径读写游戏文件，
    // 因此仅接受能还原成绝对路径的共享存储目录（内置默认目录始终可用）
    val dirPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val path = treeUriToPath(uri)
        when {
            path == null -> toast(context, "仅支持选择本机共享存储中的目录")
            !GameConfig.addGameDir(context, path) -> toast(context, "该目录不可用或已在列表中")
            else -> {
                activeDirPath = GameConfig.activeDirPath(context)
                viewModel.loadLocalVersions()
                // 目录结构校验：启动器按 <目录>/versions/<版本> 读取版本，
                // 选错层级（如选了 versions 的上一层或游戏根目录）时明确提示，而不是静默显示 0 个版本
                val versionsDir = java.io.File(path, "versions")
                when {
                    !versionsDir.isDirectory ->
                        toast(context, "该文件夹下没有 versions 目录，请选择 .minecraft 目录")
                    versionsDir.listFiles()?.any { it.isDirectory } != true ->
                        toast(context, "该目录下还没有已安装的版本")
                }
            }
        }
    }

    val allCount = versionSource.size
    val vanillaCount = remember(versionSource) { versionSource.count { !isModdedVersion(it) } }
    val modloaderCount = remember(versionSource) { versionSource.count { isModdedVersion(it) } }

    val displayedVersions = remember(versionSource, category, metaMap, customOrder) {
        val base = when (category) {
            VersionCategory.ALL -> versionSource
            VersionCategory.VANILLA -> versionSource.filterNot { isModdedVersion(it) }
            VersionCategory.MODLOADER -> versionSource.filter { isModdedVersion(it) }
        }
        if (customOrder.isNotEmpty()) {
            // 用户拖过顺序后以自定义顺序为准，置顶只保留徽章、不再强制把图钉项拉回最前，
            // 否则刚拖完立刻跳位会让人以为「拖动没生效」。
            val rank = customOrder.withIndex().associate { it.value to it.index }
            base.sortedWith(
                compareBy<MinecraftVersion> { rank[it.id] ?: Int.MAX_VALUE }
                    .thenBy { it.id.lowercase() }
            )
        } else {
            base.sortedWith(
                compareByDescending<MinecraftVersion> { metaMap[it.id]?.pinned == true }
                    .thenBy { it.id.lowercase() }
            )
        }
    }
    // 筛选分类下只显示子集，拖动会和全量顺序对不上，因此只在「全部」开放排序
    val reorderEnabled = category == VersionCategory.ALL && displayedVersions.size > 1

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶栏：返回 / 主页 / 标题
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(
                onClick = { navController.navigateUp() },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    modifier = Modifier.size(20.dp),
                    tint = VerseColors.PcTextPrimary
                )
            }
            IconButton(
                onClick = { navigateToTab(navController, Screen.Home.route) },
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Filled.Home,
                    contentDescription = "主页",
                    modifier = Modifier.size(20.dp),
                    tint = VerseColors.PcTextPrimary
                )
            }
            MarqueeText(
                modifier = Modifier.weight(1f),
                text = "版本列表",
                style = MaterialTheme.typography.titleMedium.copy(color = VerseColors.PcTextPrimary)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ══ 左栏：当前游戏目录 / 添加游戏目录 / 清理游戏文件 ══
            Column(
                modifier = Modifier
                    .width(200.dp)
                    .fillMaxHeight()
            ) {
                GameDirPill(
                    activePath = activeDirPath,
                    defaultPath = remember { GameConfig.getDefaultGameDir(context).absolutePath },
                    addedDirs = GameConfig.getAddedDirs(context),
                    onSwitch = { path ->
                        GameConfig.setActiveDirPath(context, path)
                        activeDirPath = GameConfig.activeDirPath(context)
                        viewModel.loadLocalVersions()
                    },
                    onRemove = { path ->
                        GameConfig.removeGameDir(context, path)
                        activeDirPath = GameConfig.activeDirPath(context)
                        viewModel.loadLocalVersions()
                    },
                    onOpen = {
                        FileManagerActivity.start(
                            context,
                            GameConfig.getGameDir(context),
                            "游戏目录"
                        )
                    }
                )

                Spacer(modifier = Modifier.weight(1f))

                RailPillButton(text = "添加游戏目录") { dirPicker.launch(null) }
                Spacer(modifier = Modifier.height(10.dp))
                RailPillButton(text = "清理游戏文件") {
                    cleanupPlan = buildCleanupPlan(GameConfig.getGameDir(context))
                }
            }

            // ══ 右侧卡片：工具条 + 版本列表 ══
            BackgroundCard(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                colors = CardDefaults.cardColors(
                    containerColor = VerseColors.PcBgCard,
                    contentColor = VerseColors.PcTextPrimary
                ),
                border = BorderStroke(1.dp, VerseColors.PcBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconTextButton(
                        onClick = { viewModel.loadLocalVersions() },
                        imageVector = Icons.Outlined.Refresh,
                        text = "刷新"
                    )
                    IconTextButton(
                        onClick = {
                            importPicker.launch(
                                arrayOf(
                                    "application/zip",
                                    "application/x-zip-compressed",
                                    "application/octet-stream",
                                    "*/*"
                                )
                            )
                        },
                        imageVector = Icons.Outlined.Download,
                        text = "导入整合包"
                    )

                    // 版本分类
                    val categoryScroll = rememberScrollState()
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fadeEdge(
                                state = categoryScroll,
                                length = 32.dp,
                                direction = EdgeDirection.Horizontal
                            )
                            .horizontalScroll(state = categoryScroll),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VersionCategoryItem(
                            value = VersionCategory.ALL,
                            versionsCount = allCount,
                            selected = category == VersionCategory.ALL,
                            onClick = { category = VersionCategory.ALL }
                        )
                        VersionCategoryItem(
                            value = VersionCategory.VANILLA,
                            versionsCount = vanillaCount,
                            selected = category == VersionCategory.VANILLA,
                            onClick = { category = VersionCategory.VANILLA }
                        )
                        VersionCategoryItem(
                            value = VersionCategory.MODLOADER,
                            versionsCount = modloaderCount,
                            selected = category == VersionCategory.MODLOADER,
                            onClick = { category = VersionCategory.MODLOADER }
                        )
                    }

                    // 排序状态提示 / 一键回到默认排序
                    if (customOrder.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                VersionOrderStore.clear(context, activeDirPath)
                                customOrder = emptyList()
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp)
                        ) {
                            Text(
                                "恢复默认",
                                fontSize = 10.sp,
                                color = VerseColors.PcTextMuted,
                                maxLines = 1
                            )
                        }
                    } else if (category == VersionCategory.ALL) {
                        Text(
                            "长按手柄拖动排序",
                            fontSize = 10.sp,
                            color = VerseColors.PcTextMuted,
                            maxLines = 1
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    val listState = rememberLazyListState()
                    // reorderable 会长期持有 onMove lambda，用 State 读最新值，
                    // 避免拖动时拿到过期的列表快照或游戏目录
                    val currentVersions = rememberUpdatedState(displayedVersions)
                    val canReorder = rememberUpdatedState(category == VersionCategory.ALL)
                    val currentDir = rememberUpdatedState(activeDirPath)
                    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
                        if (canReorder.value) {
                            val ids = currentVersions.value.map { it.id }.toMutableList()
                            if (from.index in ids.indices && to.index in ids.indices) {
                                ids.add(to.index, ids.removeAt(from.index))
                                customOrder = ids
                                VersionOrderStore.save(context, currentDir.value, ids)
                            }
                        }
                    }

                    if (displayedVersions.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .fadeEdge(state = listState, length = 32.dp),
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                top = 12.dp,
                                end = 12.dp,
                                bottom = 12.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            state = listState,
                        ) {
                            itemsIndexed(displayedVersions, key = { _, it -> it.id }) { index, version ->
                                ReorderableItem(state = reorderState, key = version.id) { isDragging ->
                                    VersionItemLayout(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            // 入场动画始终启用：拖动时若临时关掉，它内部的 remember
                                            // 会被销毁，松手后会重新播一次淡入，看起来像闪屏
                                            .verseItemAppear(index)
                                            .verseReorderMotion(isDragging),
                                        dragHandleModifier = if (reorderEnabled) Modifier.draggableHandle() else null,
                                        version = version,
                                        displayName = if (com.verse.explorer.app.horizon.HorizonLauncher
                                                .isHorizonVersion(version.id)) "26.3" else null,
                                        badge = if (com.verse.explorer.app.horizon.HorizonLauncher
                                                .isHorizonVersion(version.id)) "Rust" else null,
                                        // Rust 版：蓝色标签 + 蓝色描边，从一堆版本里一眼挑出来
                                        badgeColor = if (com.verse.explorer.app.horizon.HorizonLauncher
                                                .isHorizonVersion(version.id)) com.verse.explorer.app.ui.theme.VerseColors.RustBlue else null,
                                        borderColor = if (com.verse.explorer.app.horizon.HorizonLauncher
                                                .isHorizonVersion(version.id)) com.verse.explorer.app.ui.theme.VerseColors.RustBlue else null,
                                        selected = version.id == currentLaunchVersionId,
                                        meta = metaMap[version.id] ?: VersionMetaRepository.VersionMeta(),
                                        pinnedToHome = com.verse.explorer.app.ui.home.VersionCardManager.hasCard(version.id),
                                        onSelected = {
                                            SettingsRepository.setCustomSetting("last_version", version.id)
                                            currentLaunchVersionId = version.id
                                            // 选中即生效：直接回主页，主页会重读 last_version 刷新当前版本卡片
                                            navigateToTab(navController, Screen.Home.route)
                                        },
                                        onSettingsClick = {
                                            navController.navigate("version_settings/${version.id}")
                                        },
                                        onToggleHome = { pinned ->
                                            if (pinned) {
                                                com.verse.explorer.app.ui.home.VersionCardManager.addCard(context, version.id)
                                            } else {
                                                com.verse.explorer.app.ui.home.VersionCardManager.removeByVersionId(context, version.id)
                                            }
                                            // 记录变更后重算条目状态，「添加到主页卡片 / 从主页移除」文案即时切换
                                            metaVersion++
                                        },
                                        onRenameClick = {
                                            renameTarget = version.id
                                            renameText = version.id
                                        },
                                        onExportClick = {
                                            exportTarget = version.id
                                            exportLauncher.launch("${version.id}.zip")
                                        },
                                        onOpenFolder = { sub ->
                                            // Rust 版没有 versions/<id> 目录，它的家目录是 files/horizon
                                            val base = if (com.verse.explorer.app.horizon.HorizonLauncher
                                                    .isHorizonVersion(version.id)
                                            ) {
                                                com.verse.explorer.app.horizon.HorizonPrep.home(context)
                                            } else {
                                                File(GameConfig.getVersionsDir(GameConfig.getGameDir(context)), version.id)
                                            }
                                            val target = if (sub.isBlank()) base else File(base, sub)
                                            FileManagerActivity.start(
                                                context,
                                                target,
                                                if (com.verse.explorer.app.horizon.HorizonLauncher
                                                        .isHorizonVersion(version.id)
                                                ) "Rust 版文件" else version.id
                                            )
                                        },
                                        onTogglePin = { pinned ->
                                            VersionMetaRepository.setPinned(context, version.id, pinned)
                                            metaVersion++
                                        },
                                        onDeleteClick = { showDeleteConfirm = version.id }
                                    )
                                }
                            }
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxSize()) {
                            ScalingLabel(
                                modifier = Modifier.align(Alignment.Center),
                                text = "暂无已安装版本"
                            )
                        }
                    }

                }
            }
        }
    }

    ModpackImportFlow(
        importSource = importUri,
        onHandled = { importUri = null },
        onImported = { viewModel.loadLocalVersions() }
    )

    if (showDeleteConfirm != null) {
        val deletingId = showDeleteConfirm!!
        val rust = com.verse.explorer.app.horizon.HorizonLauncher.isHorizonVersion(deletingId)
        VerseAlertDialog(
            title = if (rust) "删除 Rust 版" else "删除版本",
            message = if (rust) {
                "将删除 Rust 版下载的游戏文件与引擎资源（约 700 MB）。worlds 存档、模组、光影与资源包会保留。"
            } else {
                "确定要删除 Minecraft $deletingId 吗？此操作不可撤销。"
            },
            confirmText = "删除",
            danger = true,
            onConfirm = {
                if (rust) {
                    // Rust 版没有 versions/<id> 目录：删家目录里的游戏文件，条目随 isEngineReady 消失
                    scope.launch {
                        val removed = com.verse.explorer.app.horizon.HorizonPrep.deleteGameFiles(context)
                        horizonInstalled = com.verse.explorer.app.horizon.HorizonPrep.isInstalled(context)
                        toast(
                            context,
                            if (removed) "已删除 Rust 版游戏文件"
                            else "部分文件删除失败，请关闭游戏后重试"
                        )
                    }
                } else {
                    val removed = viewModel.deleteVersion(deletingId)
                    if (removed) {
                        VersionMetaRepository.remove(context, deletingId)
                        toast(context, "已删除 $deletingId")
                    } else {
                        // 目录被占用时改名失败：不能假装删掉了，否则用户重下会撞「版本已存在」
                        toast(context, "删除失败：版本目录被占用，请关闭游戏后重试")
                    }
                }
                showDeleteConfirm = null
            },
            onDismiss = { showDeleteConfirm = null }
        )
    }

    // 重命名版本：目录、版本 json 文件名与 json 内 id 字段、当前选中记录、元数据一并迁移
    renameTarget?.let { oldId ->
        VerseAlertDialog(
            title = "重命名版本",
            message = "只改动版本名，文件与存档不受影响。",
            confirmText = "确定",
            onConfirm = {
                val newId = renameText.trim()
                if (newId.isNotEmpty() && newId != oldId && runCatching {
                        renameVersion(context, oldId, newId)
                    }.isSuccess
                ) {
                    if (settingsLastVersion() == oldId) {
                        SettingsRepository.setCustomSetting("last_version", newId)
                    }
                    if (currentLaunchVersionId == oldId) currentLaunchVersionId = newId
                    VersionMetaRepository.rename(context, oldId, newId)
                    viewModel.loadLocalVersions()
                }
                metaVersion++
                renameTarget = null
            },
            onDismiss = { renameTarget = null },
            body = {
                PcTextInput(
                    value = renameText,
                    onValueChange = { v -> renameText = v.filter { c -> !c.isWhitespace() }.take(64) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        )
    }

    // 清理游戏文件：只清理下载残留与缺少版本 json 的孤立版本目录，逐项列出后再删
    cleanupPlan?.let { plan ->
        val total = plan.residue.size + plan.orphanVersions.size
        VerseAlertDialog(
            title = "清理游戏文件",
            message = if (total == 0) {
                "没有可清理的文件"
            } else {
                buildString {
                    append("将删除 ${plan.residue.size} 项下载残留（.part / .tmp / 分块缓存）")
                    if (plan.orphanVersions.isNotEmpty()) {
                        append("，以及 ${plan.orphanVersions.size} 个缺少版本 json 的版本目录：")
                        append(plan.orphanVersions.take(8).joinToString("、") { it.name })
                    }
                }
            },
            confirmText = "清理",
            confirmEnabled = total > 0,
            danger = true,
            onConfirm = {
                plan.residue.forEach { runCatching { it.deleteRecursively() } }
                plan.orphanVersions.forEach { runCatching { it.deleteRecursively() } }
                toast(context, "已清理 $total 项")
                cleanupPlan = null
                viewModel.loadLocalVersions()
            },
            onDismiss = { cleanupPlan = null }
        )
    }
}
