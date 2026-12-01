package com.verse.explorer.app.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import coil.compose.AsyncImage
import com.verse.explorer.app.horizon.HorizonInstall
import com.verse.explorer.app.horizon.HorizonPrep
import com.verse.explorer.app.horizon.HorizonRegistry
import com.verse.explorer.app.horizon.RegistryState
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.app.ui.components.effects.verseItemAppear
import com.verse.explorer.app.ui.components.GlassCard
import com.verse.explorer.app.ui.components.PageHeader
import com.verse.explorer.app.ui.components.navButtonAvoid
import com.verse.explorer.app.ui.components.PcCompactSearchField
import com.verse.explorer.app.ui.components.PcCompactFilterBar
import com.verse.explorer.app.ui.components.PcFilterSelect
import com.verse.explorer.app.ui.components.PcPagination
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.viewmodel.ResourceViewModel
import com.verse.explorer.core.resource.ModrinthApi
import com.verse.explorer.core.resource.ModrinthProject
import com.verse.explorer.core.resource.ModrinthSearchHit
import com.verse.explorer.core.resource.ModrinthVersion
import kotlinx.coroutines.launch

@Composable
fun ModsScreen(
    navController: NavHostController
) {
    val context = LocalContext.current
    val viewModel = ResourceViewModel.shared(context.applicationContext as android.app.Application, "mod")
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()

    var searchQuery by remember { mutableStateOf("") }
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()

    // Rust 版模组只认 .hmod：Modrinth 的 Fabric/Forge jar 既没有对应 API、也不被引擎解析，
    // 所以这里不是「下载」而是「导入」——用户在 playhorizon.dev/mods 或作者仓库拿到文件后塞进来
    val horizonInstalled = remember { HorizonPrep.isInstalled(context) }

    // 在线目录：官方注册表（horizon-rust.github.io/horizon-mods/index.json）2026-11 起 404，
    // 所以先探测再决定界面怎么显示，不让用户对着一个点不动的入口猜
    var registryState by remember { mutableStateOf<RegistryState>(RegistryState.Checking) }
    var showRegistry by remember { mutableStateOf(false) }
    LaunchedEffect(horizonInstalled) {
        if (!horizonInstalled) return@LaunchedEffect
        registryState = HorizonRegistry.probe(context)
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                HorizonInstall.importMod(context, uri)
            }
            Toast.makeText(
                context,
                result.fold(
                    onSuccess = { "已导入 ${it.name}，重启游戏后生效" },
                    onFailure = { it.message ?: "导入失败" }
                ),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    var favOnly by remember { mutableStateOf(false) }
    val favHits = remember(favOnly) {
        com.verse.explorer.core.data.FavoritesRepository.list(context).map { f ->
            ModrinthSearchHit(
                projectId = f.id,
                title = f.title,
                description = f.description,
                downloads = f.downloads,
                iconUrl = f.iconUrl,
                source = f.source,
                loaders = f.loaders,
                gameVersions = f.gameVersions,
                author = f.source
            )
        }
    }

    val loaders = listOf("自动", "全部", "Fabric", "Forge", "NeoForge", "Quilt")
    val gameVersions = listOf("自动", "全部", "1.21", "1.20.6", "1.20.4", "1.20.1", "1.19.4", "1.19.2", "1.18.2", "1.16.5")

    // 「自动」筛选用当前实例的 MC 版本 + 已装加载器
    LaunchedEffect(Unit) {
        val versionId = settingsLastVersion()
        if (versionId.isNullOrBlank()) return@LaunchedEffect
        val filter = com.verse.explorer.app.game.ModFilterResolver.forVersion(
            context.applicationContext, versionId
        )
        viewModel.setAutoFilter(filter.mcVersion, filter.loaders)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp)
                .padding(top = 8.dp)
        ) {

            // 搜索与筛选合并为单行；点开筛选时选项列表内联展开把底部顶下去
            // 筛选栏上移贴顶，start 缩进避开左上角悬浮导航钮，给列表腾出更多展示空间
            PcCompactFilterBar(
                selects = listOf(
                    PcFilterSelect(uiState.selectedLoader, loaders.map { it to it }) { viewModel.setSelectedLoader(it) },
                    PcFilterSelect(uiState.selectedVersion, gameVersions.map { it to it }) { viewModel.setSelectedVersion(it) },
                    PcFilterSelect(uiState.selectedSource, listOf("" to "全部", "modrinth" to "Modrinth", "curseforge" to "CurseForge")) { viewModel.setSelectedSource(it) }
                ),
                modifier = Modifier.fillMaxWidth().navButtonAvoid()
            ) {
                PcCompactSearchField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = "搜索模组...",
                    onSearch = { viewModel.search(searchQuery) },
                    modifier = Modifier.weight(1.2f)
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (favOnly) "我的收藏 (${favHits.size})" else "共 ${uiState.totalHits} 个模组",
                    style = MaterialTheme.typography.labelSmall,
                    color = VerseColors.PcTextMuted,
                    fontSize = 11.sp
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (favOnly) VerseColors.PcOrange.copy(alpha = 0.16f) else VerseColors.PcBgCard,
                    border = if (favOnly) androidx.compose.foundation.BorderStroke(1.dp, VerseColors.PcOrange.copy(alpha = 0.35f)) else null,
                    modifier = Modifier.clickable { favOnly = !favOnly }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)) {
                        Icon(Icons.Filled.Favorite, null, Modifier.size(11.dp), if (favOnly) VerseColors.PcOrange else VerseColors.PcTextMuted)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (favOnly) "查看全部" else "收藏",
                            fontSize = 10.sp,
                            color = if (favOnly) VerseColors.PcOrange else VerseColors.PcTextMuted
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Rust 版的模组入口：在线目录可用就给「在线目录」，不可用就只留导入
            if (horizonInstalled) {
                val online = registryState as? RegistryState.Available
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = VerseColors.PcOrange.copy(alpha = 0.10f),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp, VerseColors.PcOrange.copy(alpha = 0.30f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.Info, null, Modifier.size(13.dp), VerseColors.PcOrange)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when {
                                online != null ->
                                    "在线目录可用，共 ${online.projects.size} 个 .hmod 模组"
                                registryState is RegistryState.Checking ->
                                    "正在检查在线目录…"
                                else ->
                                    "在线目录暂不可用，请下载 .hmod 后导入"
                            },
                            fontSize = 10.sp,
                            color = VerseColors.PcTextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        if (online != null) {
                            Text(
                                text = "在线目录",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = VerseColors.PcOrange,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(VerseColors.PcOrange.copy(alpha = 0.18f))
                                    .clickable { showRegistry = true }
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            text = "导入 .hmod",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = VerseColors.PcOrange,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(VerseColors.PcOrange.copy(alpha = 0.18f))
                                .clickable { importLauncher.launch(arrayOf("*/*")) }
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }

            val display = if (favOnly) favHits else results
            when {
                uiState.isLoading && results.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        RoseLoader(
                            modifier = Modifier.size(32.dp),
                            size = 32.dp,
                            color = VerseColors.PcAccent
                        )
                    }
                }
                uiState.error != null && results.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Outlined.CloudOff, null, Modifier.size(40.dp), VerseColors.PcTextMuted)
                            Text(uiState.error ?: "加载失败", fontSize = 13.sp, color = VerseColors.PcTextMuted)
                            OutlinedButton(
                                onClick = { viewModel.search(searchQuery) },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = VerseColors.PcAccent)
                            ) {
                                Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("重试", fontSize = 13.sp)
                            }
                        }
                    }
                }
                display.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                if (favOnly) Icons.Filled.Favorite else Icons.Outlined.SearchOff,
                                null,
                                Modifier.size(40.dp),
                                VerseColors.PcTextMuted
                            )
                            Text(
                                if (favOnly) "暂无收藏模组，去详情页点击" else "未找到模组",
                                fontSize = 13.sp,
                                color = VerseColors.PcTextMuted
                            )
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp)
                    ) {
                        itemsIndexed(display, key = { _, it -> it.projectId }) { index, hit ->
                            ModListItem(
                                hit = hit,
                                modifier = Modifier.verseItemAppear(index),
                                onClick = { navController.navigate("mod_detail/${hit.projectId}?source=${hit.source}") }
                            )
                        }
                        if (uiState.isLoading) {
                            item {
                                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                    RoseLoader(
                                        modifier = Modifier.size(24.dp),
                                        size = 24.dp,
                                        color = VerseColors.PcAccent
                                    )
                                }
                            }
                        }
                        if (!favOnly) {
                            item {
                                PcPagination(
                                    currentPage = uiState.currentPage,
                                    totalHits = uiState.totalHits,
                                    pageSize = 15,
                                    onPrev = { viewModel.goToPage(uiState.currentPage - 1) },
                                    onNext = { viewModel.goToPage(uiState.currentPage + 1) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRegistry) {
        HorizonRegistryDialog(
            state = registryState,
            onDismiss = { showRegistry = false },
            onRetry = {
                registryState = RegistryState.Checking
                scope.launch { registryState = HorizonRegistry.probe(context, force = true) }
            }
        )
    }
    }

@Composable
private fun ModListItem(
    hit: ModrinthSearchHit,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    ResourceSearchCard(
        hit = hit,
        modifier = modifier,
        onClick = onClick
    )
}

internal fun formatDownloadCount(count: Long): String = when {
    count >= 1_000_000 -> oneDecimal(count, 1_000_000, "M")
    count >= 1_000 -> oneDecimal(count, 1_000, "K")
    else -> count.toString()
}

/** 一位小数缩写：整数运算完成四舍五入，避免 String.format 的 Formatter 分配 */
private fun oneDecimal(count: Long, unit: Long, suffix: String): String {
    val tenths = (count + unit / 20) / (unit / 10)
    return "${tenths / 10}.${tenths % 10}$suffix"
}
