package com.verse.explorer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.JsonParser
import com.verse.explorer.app.game.LoaderTypeResolver
import com.verse.explorer.app.ui.components.PcButton
import com.verse.explorer.app.ui.components.PcButtonVariant
import com.verse.explorer.app.ui.components.PcCard
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.app.ui.components.VerseProgressBar
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.install.loader.FclLoaderInstaller
import com.verse.explorer.core.mod.ModLoader
import com.verse.explorer.core.mod.ModLoaderManager
import com.verse.explorer.core.mod.ModLoaderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 给已装实例安装/更换模组加载器。
 *
 * 实现方式是「在基础版本上新建一个加载器版本」（例如 `1.20.1-forge-47.2.0`），
 * **原版本目录原样保留**，不会原地改写玩家的实例，出错时可随时切回原版本。
 *
 * 只开放安装器真正支持的五种（Forge / NeoForge / Fabric / Quilt / OptiFine）；
 * Cleanroom 底层 `FclLoaderInstaller` 未实现，这里置灰而不是点了才报错。
 */
@Composable
internal fun LoaderInstallTab(
    versionId: String
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val gameDir = remember { GameConfig.getGameDir(context) }
    val (baseVersionId, currentLoader) = remember(versionId) {
        val jsonFile = File(File(GameConfig.getVersionsDir(gameDir), versionId), "$versionId.json")
        val json = runCatching {
            JsonParser.parseString(jsonFile.readText()).asJsonObject
        }.getOrNull()
        val info = LoaderTypeResolver.resolve(json, versionId)
        info.baseVersionId to info.loaderType
    }

    val loaderManager = remember { ModLoaderManager() }
    var selectedType by remember { mutableStateOf<ModLoaderType?>(null) }
    var versions by remember { mutableStateOf<List<ModLoader>>(emptyList()) }
    var versionLoading by remember { mutableStateOf(false) }
    var versionError by remember { mutableStateOf<String?>(null) }
    var selectedVersion by remember { mutableStateOf<String?>(null) }

    var installing by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var progressValue by remember { mutableStateOf(0f) }
    var resultText by remember { mutableStateOf<String?>(null) }

    // Fabric API（Modrinth P7dR8mSH）：和 Fabric 加载器排在一起，默认选最新适配版本，
    // 安装时一并下载进新版本的 mods；也可以选「不安装」
    val repository = remember { com.verse.explorer.core.resource.ResourceRepository(context.applicationContext as android.app.Application) }
    var fabricApiVersions by remember { mutableStateOf<List<com.verse.explorer.core.resource.ResourceVersion>>(emptyList()) }
    var fabricApiSelectedId by remember { mutableStateOf<String?>(null) }
    var fabricApiLoading by remember { mutableStateOf(false) }
    var fabricApiError by remember { mutableStateOf<String?>(null) }
    var fabricApiExpanded by remember { mutableStateOf(true) }
    var fabricApiExpandedAll by remember { mutableStateOf(false) }

    // 切换加载器即拉取该加载器对当前基础版本的可用版本
    LaunchedEffect(selectedType, baseVersionId) {
        val type = selectedType ?: return@LaunchedEffect
        versionLoading = true
        versionError = null
        versions = emptyList()
        selectedVersion = null
        runCatching {
            withContext(Dispatchers.IO) {
                loaderManager.fetchAvailableVersions(type, baseVersionId)
            }
        }.onSuccess {
            versions = it
            selectedVersion = it.firstOrNull { v -> v.stable }?.version ?: it.firstOrNull()?.version
            if (it.isEmpty()) versionError = "该加载器没有适用于 $baseVersionId 的版本"
        }.onFailure {
            versionError = "获取版本列表失败：${it.message ?: "网络错误"}"
        }
        versionLoading = false

        // Fabric 加载器旁边联动加载 Fabric API 可选版本
        if (type == ModLoaderType.FABRIC) {
            fabricApiLoading = true
            fabricApiError = null
            fabricApiVersions = emptyList()
            fabricApiSelectedId = null
            fabricApiExpanded = true
            runCatching {
                withContext(Dispatchers.IO) {
                    repository.getVersions("P7dR8mSH", "modrinth")
                }
            }.onSuccess { list ->
                val usable = list
                    .filter { v -> v.gameVersions.contains(baseVersionId) }
                    .filter { v -> v.primaryFile?.url?.isNotBlank() == true }
                    .sortedByDescending { it.datePublished }
                fabricApiVersions = usable
                fabricApiSelectedId = usable.firstOrNull()?.id
            }.onFailure {
                fabricApiError = "Fabric API 版本获取失败：${it.message ?: "网络错误"}"
            }
            fabricApiLoading = false
        } else {
            fabricApiVersions = emptyList()
            fabricApiSelectedId = null
            fabricApiError = null
            fabricApiLoading = false
        }
    }

    fun startInstall() {
        val type = selectedType ?: return
        val loaderVersion = selectedVersion ?: return
        val targetId = LoaderTypeResolver.targetVersionId(baseVersionId, type.apiId, loaderVersion)
        val targetDir = File(GameConfig.getVersionsDir(gameDir), targetId)
        val fabricApi = if (type == ModLoaderType.FABRIC) {
            fabricApiVersions.firstOrNull { it.id == fabricApiSelectedId }
        } else null

        resultText = null
        progressText = "准备安装…"
        progressValue = 0f
        installing = true
        scope.launch {
            // 已存在的同名加载器版本不重复安装，避免覆盖玩家可能已调好的配置
            if (targetDir.exists()) {
                installing = false
                resultText = "版本 $targetId 已存在，请直接在版本列表中切换使用"
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                FclLoaderInstaller.installFcl(
                    gameDir = gameDir,
                    versionId = baseVersionId,
                    loaderType = type.apiId,
                    loaderVersion = loaderVersion,
                    baseVersionId = baseVersionId,
                    newVersionId = targetId,
                    progress = { message, value ->
                        progressText = message
                        progressValue = value.coerceIn(0f, 1f)
                    }
                )
            }
            installing = false
            result.onSuccess {
                if (fabricApi != null) {
                    // 加载器建好后把 Fabric API 一起装进新版本的 mods
                    progressText = "正在下载 Fabric API..."
                    val apiResult = withContext(Dispatchers.IO) {
                        runCatching {
                            repository.downloadVersionToFolders(
                                version = fabricApi,
                                targetFolders = listOf(File(targetDir, "mods"))
                            )
                        }.getOrElse { Result.failure<List<File>>(it) }
                    }
                    resultText = if (apiResult.isSuccess) {
                        progressValue = 1f
                        "已创建版本 $targetId（含 Fabric API），可在版本列表中切换使用"
                    } else {
                        "已创建版本 $targetId，但 Fabric API 下载失败：${apiResult.exceptionOrNull()?.message ?: "未知错误"}"
                    }
                } else {
                    progressValue = 1f
                    resultText = "已创建版本 $targetId，可在版本列表中切换使用"
                }
            }.onFailure {
                resultText = "安装失败：${it.message ?: "未知错误"}"
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        PcCard(title = "当前版本") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "版本：$versionId",
                    fontSize = 12.sp,
                    color = VerseColors.PcTextPrimary
                )
                Text(
                    "基础版本：$baseVersionId · 已装加载器：${LoaderTypeResolver.displayName(currentLoader)}",
                    fontSize = 11.sp,
                    color = VerseColors.PcTextMuted
                )
                Text(
                    "安装会在基础版本上新建一个加载器版本，原版本与存档不受影响。",
                    fontSize = 11.sp,
                    color = VerseColors.PcTextMuted
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        PcCard(title = "选择加载器") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    ModLoaderType.FORGE,
                    ModLoaderType.NEOFORGE,
                    ModLoaderType.FABRIC,
                    ModLoaderType.QUILT,
                    ModLoaderType.OPTIFINE
                ).forEach { type ->
                    LoaderChip(
                        text = type.displayName,
                        selected = selectedType == type,
                        enabled = !installing,
                        onClick = { selectedType = type }
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Cleanroom 仅支持识别，暂不提供自动安装。",
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted
            )
        }

        Spacer(Modifier.height(10.dp))

        if (installing) {
            VerseProgressBar(
                progress = progressValue,
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                height = 6.dp,
                color = VerseColors.PcAccent
            )
            Text(progressText, fontSize = 11.sp, color = VerseColors.PcTextMuted)
            Spacer(Modifier.height(8.dp))
        }

        resultText?.let {
            Text(
                it,
                fontSize = 12.sp,
                color = if (it.startsWith("安装失败")) VerseColors.PcOrange else VerseColors.PcAccent
            )
            Spacer(Modifier.height(8.dp))
        }

        when {
            selectedType == null -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text("请选择要安装的加载器", fontSize = 13.sp, color = VerseColors.PcTextMuted)
            }

            versionLoading -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                RoseLoader(modifier = Modifier.size(28.dp), size = 28.dp, color = VerseColors.PcAccent)
            }

            versionError != null -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(versionError!!, fontSize = 12.sp, color = VerseColors.PcTextMuted)
            }

            else -> {
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // Fabric API 与 Fabric 加载器联动：选 Fabric 后紧挨着展示可选版本
                    if (selectedType == ModLoaderType.FABRIC) {
                        item(key = "fabric_api_section") {
                            FabricApiSection(
                                baseVersionId = baseVersionId,
                                loading = fabricApiLoading,
                                error = fabricApiError,
                                versions = fabricApiVersions,
                                selectedId = fabricApiSelectedId,
                                expanded = fabricApiExpanded,
                                expandedAll = fabricApiExpandedAll,
                                enabled = !installing,
                                onSelect = { fabricApiSelectedId = it },
                                onToggleExpand = {
                                    fabricApiExpanded = !fabricApiExpanded
                                    if (!fabricApiExpanded) fabricApiExpandedAll = false
                                },
                                onToggleAll = { fabricApiExpandedAll = !fabricApiExpandedAll }
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                    item(key = "loader_versions_label") {
                        Text(
                            "可选版本（${versions.size}）",
                            modifier = Modifier.padding(bottom = 2.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = VerseColors.PcTextMuted
                        )
                    }
                    items(versions, key = { "${it.type.apiId}-${it.version}" }) { loader ->
                        LoaderVersionRow(
                            loader = loader,
                            selected = selectedVersion == loader.version,
                            enabled = !installing,
                            onClick = { selectedVersion = loader.version }
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        val targetHint = selectedType?.let { type ->
            selectedVersion?.let { v ->
                LoaderTypeResolver.targetVersionId(baseVersionId, type.apiId, v)
            }
        }
        PcButton(
            modifier = Modifier.fillMaxWidth(),
            text = if (targetHint != null) "安装为新版本 $targetHint" else "请选择加载器与版本",
            onClick = { startInstall() },
            enabled = !installing && targetHint != null,
            variant = PcButtonVariant.PRIMARY
        )
    }
}

/**
 * Fabric API 选择区：和 Fabric 加载器一起出现，默认选最新适配版本，
 * 也可选「不安装」；安装时随 Fabric 一起写进新版本的 mods。
 */
@Composable
private fun FabricApiSection(
    baseVersionId: String,
    loading: Boolean,
    error: String?,
    versions: List<com.verse.explorer.core.resource.ResourceVersion>,
    selectedId: String?,
    expanded: Boolean,
    expandedAll: Boolean,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
    onToggleExpand: () -> Unit,
    onToggleAll: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = VerseColors.PcBgCard,
        border = BorderStroke(1.dp, VerseColors.PcBorder)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable(enabled = versions.isNotEmpty(), onClick = onToggleExpand),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Fabric API",
                        fontSize = 13.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        color = VerseColors.PcTextPrimary
                    )
                    val selectedVer = versions.firstOrNull { it.id == selectedId }
                    Text(
                        text = when {
                            loading -> "正在获取适配 $baseVersionId 的版本..."
                            error != null -> error
                            versions.isEmpty() -> "没有适配 $baseVersionId 的 Fabric API 版本"
                            selectedVer != null -> "已选 ${selectedVer.versionNumber.ifBlank { selectedVer.name }} · 很多模组依赖它"
                            else -> "不安装（部分模组可能无法启动）"
                        },
                        fontSize = 11.sp,
                        color = if (error != null) VerseColors.PcRed else VerseColors.PcTextMuted,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                when {
                    loading -> RoseLoader(modifier = Modifier.size(16.dp), size = 16.dp, color = VerseColors.PcAccent)
                    versions.isNotEmpty() -> Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = if (expanded) "收起" else "展开",
                        tint = VerseColors.PcTextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            if (expanded && versions.isNotEmpty()) {
                val shown = if (expandedAll) versions else versions.take(5)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LoaderOptionRow(
                        text = "不安装 Fabric API",
                        selected = selectedId == null,
                        enabled = enabled,
                        onClick = { onSelect(null) }
                    )
                    shown.forEach { v ->
                        LoaderOptionRow(
                            text = v.versionNumber.ifBlank { v.name },
                            selected = selectedId == v.id,
                            enabled = enabled,
                            onClick = { onSelect(v.id) }
                        )
                    }
                }
                if (versions.size > 5) {
                    Text(
                        text = if (expandedAll) "收起" else "展开全部 ${versions.size} 个版本",
                        fontSize = 12.sp,
                        color = VerseColors.PcAccent,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .clickable(onClick = onToggleAll)
                    )
                }
            }
        }
    }
}

@Composable
private fun LoaderOptionRow(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) VerseColors.PcAccent.copy(alpha = 0.12f) else VerseColors.PcBgCard,
        border = BorderStroke(
            1.dp,
            if (selected) VerseColors.PcAccent else VerseColors.PcBorder
        )
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            fontSize = 13.sp,
            color = VerseColors.PcTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LoaderChip(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) VerseColors.PcAccent.copy(alpha = 0.18f) else VerseColors.PcBgCard,
        border = BorderStroke(
            1.dp,
            if (selected) VerseColors.PcAccent else VerseColors.PcBorder
        )
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            fontSize = 12.sp,
            color = when {
                !enabled -> VerseColors.PcTextMuted
                selected -> VerseColors.PcAccent
                else -> VerseColors.PcTextSecondary
            }
        )
    }
}

@Composable
private fun LoaderVersionRow(
    loader: ModLoader,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) VerseColors.PcAccent.copy(alpha = 0.12f) else VerseColors.PcBgCard,
        border = BorderStroke(
            1.dp,
            if (selected) VerseColors.PcAccent else VerseColors.PcBorder
        )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                modifier = Modifier.weight(1f),
                text = loader.version,
                fontSize = 13.sp,
                color = VerseColors.PcTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!loader.stable) {
                Text(
                    "测试版",
                    fontSize = 10.sp,
                    color = VerseColors.PcOrange
                )
            }
        }
    }
}
