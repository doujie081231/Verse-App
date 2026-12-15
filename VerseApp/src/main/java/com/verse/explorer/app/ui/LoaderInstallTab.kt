package com.verse.explorer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.JsonParser
import com.verse.explorer.app.game.LoaderTypeResolver
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.app.ui.components.VerseProgressBar
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.domain.model.version.LoaderVersion
import com.verse.explorer.core.install.loader.FclLoaderInstaller
import com.verse.explorer.core.mod.ModLoader
import com.verse.explorer.core.mod.ModLoaderManager
import com.verse.explorer.core.mod.ModLoaderType
import com.verse.explorer.core.resource.ResourceRepository
import com.verse.explorer.core.resource.ResourceVersion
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
 * 页面结构与版本下载详情页保持一致：加载器以带图标的卡片纵向排列，
 * 选中后展开版本列表；选 Fabric 时在其卡片下方联动展开 Fabric API 选择。
 * 只开放安装器真正支持的五种（Forge / NeoForge / Fabric / Quilt / OptiFine）。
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
    val repository = remember { ResourceRepository(context.applicationContext as android.app.Application) }
    var fabricApiVersions by remember { mutableStateOf<List<ResourceVersion>>(emptyList()) }
    var fabricApiSelectedId by remember { mutableStateOf<String?>(null) }
    var fabricApiLoading by remember { mutableStateOf(false) }
    var fabricApiError by remember { mutableStateOf<String?>(null) }
    var fabricApiExpanded by remember { mutableStateOf(true) }
    var fabricApiExpandedAll by remember { mutableStateOf(false) }

    val installableTypes = remember {
        listOf(
            ModLoaderType.FORGE,
            ModLoaderType.NEOFORGE,
            ModLoaderType.FABRIC,
            ModLoaderType.QUILT,
            ModLoaderType.OPTIFINE
        )
    }
    val loaderOptions = remember {
        installableTypes.mapNotNull { type ->
            detailLoaderOptions.find { it.id == type.apiId }?.let { type to it }
        }
    }
    val fabricOption = remember { detailLoaderOptions.find { it.id == ModLoaderType.FABRIC.apiId } }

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
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // 当前版本信息
            item(key = "current_version") {
                VersionDetailSectionTitle("当前版本")
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Text(
                        "版本：$versionId",
                        fontSize = 13.sp,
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
                Spacer(Modifier.height(12.dp))
            }

            // 加载器选项：与版本下载详情页同一套卡片
            item(key = "loader_section") {
                VersionDetailSectionTitle("模组加载器")
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    loaderOptions.forEach { (type, option) ->
                        LoaderCard(
                            loader = option,
                            selected = selectedType == type,
                            loading = versionLoading && selectedType == type,
                            onClick = {
                                resultText = null
                                if (selectedType != type) selectedType = type
                                if (type == ModLoaderType.FABRIC) fabricApiExpanded = true
                            }
                        )
                        // Fabric API 和 Fabric 排在一起：直接挂在 Fabric 卡片下方，展开后选版本
                        if (type == ModLoaderType.FABRIC && selectedType == ModLoaderType.FABRIC && fabricOption != null) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(VerseColors.PcBgCard)
                                    .clickable(enabled = fabricApiVersions.isNotEmpty()) {
                                        fabricApiExpanded = !fabricApiExpanded
                                        if (!fabricApiExpanded) fabricApiExpandedAll = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "Fabric API",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = VerseColors.PcTextPrimary
                                        )
                                        val selectedApi = fabricApiVersions.firstOrNull { it.id == fabricApiSelectedId }
                                        Text(
                                            when {
                                                fabricApiLoading -> "正在获取适配 $baseVersionId 的版本..."
                                                fabricApiError != null -> fabricApiError!!
                                                fabricApiVersions.isEmpty() -> "没有适配 $baseVersionId 的 Fabric API 版本"
                                                selectedApi != null ->
                                                    "已选 ${selectedApi.versionNumber.ifBlank { selectedApi.name }} · 很多模组依赖，不装可能进不了游戏"
                                                else -> "不安装（部分模组可能无法启动）"
                                            },
                                            fontSize = 11.sp,
                                            color = if (fabricApiError != null) VerseColors.PcRed else VerseColors.PcTextMuted,
                                            modifier = Modifier.padding(top = 2.dp)
                                        )
                                    }
                                    if (fabricApiLoading) {
                                        RoseLoader(
                                            modifier = Modifier.size(16.dp),
                                            size = 16.dp,
                                            color = VerseColors.PcAccent
                                        )
                                    } else if (fabricApiVersions.isNotEmpty()) {
                                        Icon(
                                            imageVector = if (fabricApiExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                            contentDescription = if (fabricApiExpanded) "收起" else "展开",
                                            tint = VerseColors.PcTextSecondary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                if (fabricApiExpanded && fabricApiVersions.isNotEmpty()) {
                                    val shown = if (fabricApiExpandedAll) fabricApiVersions else fabricApiVersions.take(5)
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        LoaderVersionCard(
                                            loader = fabricOption,
                                            version = LoaderVersion(version = "不安装 Fabric API"),
                                            selected = fabricApiSelectedId == null,
                                            onClick = { fabricApiSelectedId = null }
                                        )
                                        shown.forEach { v ->
                                            LoaderVersionCard(
                                                loader = fabricOption,
                                                version = LoaderVersion(
                                                    version = v.versionNumber.ifBlank { v.name },
                                                    type = v.releaseType
                                                ),
                                                selected = fabricApiSelectedId == v.id,
                                                onClick = { fabricApiSelectedId = v.id }
                                            )
                                        }
                                    }
                                    if (fabricApiVersions.size > 5) {
                                        Text(
                                            text = if (fabricApiExpandedAll) "收起" else "展开全部 ${fabricApiVersions.size} 个版本",
                                            fontSize = 12.sp,
                                            color = VerseColors.PcAccent,
                                            modifier = Modifier
                                                .padding(top = 2.dp)
                                                .clickable { fabricApiExpandedAll = !fabricApiExpandedAll }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            // 选中加载器后的版本列表
            if (selectedType != null && versionLoading) {
                item(key = "loader_loading") {
                    Box(
                        Modifier.fillMaxWidth().padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RoseLoader(
                                modifier = Modifier.size(18.dp),
                                size = 18.dp,
                                color = VerseColors.PcAccent
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("正在获取版本列表...", fontSize = 13.sp, color = VerseColors.PcTextMuted)
                        }
                    }
                }
            }

            if (versionError != null) {
                item(key = "loader_error") {
                    Text(
                        versionError!!,
                        color = VerseColors.PcRed,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            if (selectedType != null && !versionLoading && versionError == null && versions.isNotEmpty()) {
                val currentOption = detailLoaderOptions.find { it.id == selectedType?.apiId }
                item(key = "loader_versions") {
                    VersionDetailSectionTitle("选择版本")
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(top = 8.dp)
                    ) {
                        if (currentOption != null) {
                            versions.take(20).forEach { loader ->
                                LoaderVersionCard(
                                    loader = currentOption,
                                    version = LoaderVersion(
                                        version = loader.version,
                                        type = if (!loader.stable) "测试版" else ""
                                    ),
                                    selected = selectedVersion == loader.version,
                                    onClick = { selectedVersion = loader.version }
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }

        // 底部操作区：与版本下载页同样式的底栏
        Surface(
            color = VerseColors.PcBgSecondary,
            shadowElevation = 4.dp,
            tonalElevation = 2.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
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
                val targetHint = selectedType?.let { type ->
                    selectedVersion?.let { v ->
                        LoaderTypeResolver.targetVersionId(baseVersionId, type.apiId, v)
                    }
                }
                Button(
                    onClick = { startInstall() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VerseColors.PcAccent,
                        contentColor = VerseColors.PcAccentText
                    ),
                    enabled = !installing && targetHint != null
                ) {
                    Text(
                        text = if (targetHint != null) "安装为新版本 $targetHint" else "请选择加载器与版本",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
