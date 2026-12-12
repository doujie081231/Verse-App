package com.verse.explorer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.domain.model.setup.ComponentState
import com.verse.explorer.app.setup.RuntimeSetupManager
import com.verse.explorer.app.setup.RuntimeSetupManager.RuntimeComponent
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.app.ui.theme.VerseColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 首次启动的「安装前置环境」页。
 *
 * 布局按横屏重新排过：
 * - 卡片列表改为自适应网格（横屏手机 2 列 / 平板 3 列 / 竖屏 1 列）。
 *   原来是一整条 LazyColumn 里塞一个 item，8 张卡片被拉到满屏宽，
 *   文字贴左、状态贴右，中间几百 dp 全是空的。
 * - 头部把「已就绪 x/y」从正文边角提到右侧状态胶囊。
 * - 安装时给出**确定进度**：进度条按「已处理组件 / 待装组件」推进，
 *   并标出当前正在装哪个（原来只有一个转圈，用户不知道装到第几项、还要多久）。
 * - 底部动作区在横屏改为「左侧说明 + 右侧定宽按钮」，
 *   不再把按钮拉成整屏宽的一条长条。
 *
 * （JAVA_11 已移除：MC 1.16-1.17 实际使用 Java 8/17 兼容，无需单独 JRE 11）
 */
@Composable
fun RuntimeSetupScreen(
    onSetupComplete: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val componentStates = remember {
        mutableStateMapOf<RuntimeComponent, ComponentState>()
    }

    var isChecking by remember { mutableStateOf(true) }
    var isInstallingAll by remember { mutableStateOf(false) }
    var allCompleted by remember { mutableStateOf(false) }

    // 本轮安装的目标组件 + 当前正在装的组件，用于推进确定进度
    var installTargets by remember { mutableStateOf<List<RuntimeComponent>>(emptyList()) }
    var currentComponent by remember { mutableStateOf<RuntimeComponent?>(null) }

    // 首次检查所有组件状态
    LaunchedEffect(Unit) {
        try {
            withContext(Dispatchers.IO) {
                RuntimeSetupManager.loadPaths(context)
                val status = RuntimeSetupManager.checkAllComponents(context)
                status.forEach { (component, ready) ->
                    componentStates[component] = ComponentState(
                        isReady = ready,
                        isCompleted = ready
                    )
                }
            }
            isChecking = false

            val requiredReady = componentStates.all { (component, state) ->
                component.isOptional || state.isReady
            }
            if (requiredReady) {
                allCompleted = true
            }
        } catch (e: Exception) {
            isChecking = false
        }
    }

    // 安装所有缺失组件
    fun installAll() {
        val pending = RuntimeComponent.entries.filter { componentStates[it]?.isReady != true }
        if (pending.isEmpty()) return

        installTargets = pending
        currentComponent = null
        isInstallingAll = true

        scope.launch(Dispatchers.IO) {
            RuntimeSetupManager.installMissingComponents(
                context,
                componentStates.mapValues { it.value.isReady }
            ) { component, status ->
                when {
                    status == "正在安装..." -> {
                        currentComponent = component
                        componentStates[component] = ComponentState(isInstalling = true)
                    }
                    status == "安装完成" -> {
                        componentStates[component] = ComponentState(isReady = true, isCompleted = true)
                    }
                    status.startsWith("安装失败") -> {
                        componentStates[component] = ComponentState(errorMessage = status)
                    }
                }
            }

            val verifyStatus = RuntimeSetupManager.checkAllComponents(context)
            verifyStatus.forEach { (component, ready) ->
                val prev = componentStates[component]
                componentStates[component] = when {
                    ready -> ComponentState(isReady = true, isCompleted = true)
                    // 复核后仍未就绪：保留失败原因，否则「失败」标签会在复核后被抹成「待安装」，
                    // 用户看不出到底哪几项真的失败了
                    prev?.errorMessage != null -> ComponentState(errorMessage = prev.errorMessage)
                    else -> ComponentState()
                }
            }

            val requiredReady = verifyStatus.all { (component, ready) ->
                component.isOptional || ready
            }

            currentComponent = null
            isInstallingAll = false
            allCompleted = requiredReady
        }
    }

    // 环境就绪 → 短暂停留让用户看到「已就绪」的确认，再交接给主界面
    LaunchedEffect(allCompleted) {
        if (allCompleted) {
            delay(650)
            onSetupComplete()
        }
    }

    val requiredComponents = RuntimeComponent.entries.filter { !it.isOptional }
    val requiredReady = requiredComponents.count { componentStates[it]?.isReady == true }
    val missingCount = RuntimeComponent.entries.count { componentStates[it]?.isReady != true }
    val failureCount = componentStates.values.count { it.errorMessage != null }
    val handledInRun = installTargets.count { c ->
        componentStates[c]?.isReady == true || componentStates[c]?.errorMessage != null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VerseColors.PcBgPrimary)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val columns = when {
                maxWidth >= 900.dp -> 3
                maxWidth >= 560.dp -> 2
                else -> 1
            }
            val wide = maxWidth > maxHeight
            val hPad = if (columns > 1) 20.dp else 12.dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = hPad)
            ) {
                Spacer(modifier = Modifier.height(if (wide) 12.dp else 18.dp))

                SetupHeader(
                    isChecking = isChecking,
                    requiredReady = requiredReady,
                    requiredTotal = requiredComponents.size
                )

                // 安装中的确定进度：当前组件 + 已处理/总数
                if (isInstallingAll) {
                    Spacer(modifier = Modifier.height(10.dp))
                    InstallProgress(
                        current = currentComponent,
                        handled = handledInRun,
                        total = installTargets.size
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 2.dp)
                ) {
                    items(RuntimeComponent.entries.toList(), key = { it.name }) { component ->
                        RuntimeComponentCard(
                            component = component,
                            state = componentStates[component] ?: ComponentState(),
                            isChecking = isChecking
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                SetupActionBar(
                    wide = wide,
                    isChecking = isChecking,
                    isInstallingAll = isInstallingAll,
                    allCompleted = allCompleted,
                    missingCount = missingCount,
                    failureCount = failureCount,
                    onInstall = { installAll() }
                )

                Spacer(modifier = Modifier.height(if (wide) 10.dp else 14.dp))
            }
        }
    }
}

// ==================== 头部 ====================

@Composable
private fun SetupHeader(
    isChecking: Boolean,
    requiredReady: Int,
    requiredTotal: Int
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "安装前置环境",
                color = VerseColors.PcTextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (isChecking) {
                    "正在扫描本机已安装的运行时组件"
                } else {
                    "首次使用需要准备 Minecraft 的运行时组件"
                },
                color = VerseColors.PcTextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        val allReady = !isChecking && requiredReady == requiredTotal
        // 黑白版：就绪用「反相实心」（墨色底 + 背景色字），未就绪用细描边，不引入橙/绿
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = if (allReady) VerseColors.PcTextPrimary else Color.Transparent,
            border = if (allReady) null else BorderStroke(1.dp, VerseColors.PcBorder)
        ) {
            Text(
                text = if (isChecking) "检查中" else "必备 $requiredReady/$requiredTotal",
                color = when {
                    allReady -> VerseColors.PcBgPrimary
                    isChecking -> VerseColors.PcTextMuted
                    else -> VerseColors.PcTextPrimary
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }
    }
}

// ==================== 安装进度 ====================

@Composable
private fun InstallProgress(
    current: RuntimeComponent?,
    handled: Int,
    total: Int
) {
    val fraction = if (total <= 0) 0f else (handled.toFloat() / total).coerceIn(0f, 1f)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RoseLoader(
                modifier = Modifier.size(12.dp),
                size = 12.dp,
                color = VerseColors.PcTextPrimary
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = current?.let { "正在安装 · ${it.displayName}" } ?: "正在准备安装",
                color = VerseColors.PcTextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "$handled/${total.coerceAtLeast(1)}",
                color = VerseColors.PcTextMuted,
                fontSize = 11.sp
            )
        }
        Spacer(modifier = Modifier.height(5.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = VerseColors.PcTextPrimary,
            trackColor = VerseColors.PcTextPrimary.copy(alpha = 0.12f)
        )
    }
}

// ==================== 组件卡片 ====================

@Composable
private fun RuntimeComponentCard(
    component: RuntimeComponent,
    state: ComponentState,
    isChecking: Boolean
) {
    val installing = state.isInstalling
    val ready = state.isReady || state.isCompleted
    val hasError = state.errorMessage != null && !ready

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = VerseColors.PcBgCard,
        border = BorderStroke(
            1.dp,
            if (installing) VerseColors.PcTextPrimary.copy(alpha = 0.55f) else VerseColors.PcBorder
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
    // 黑白版的四种状态靠「墨色权重」区分，不靠颜色：
    //   已就绪 = 反相实心方块（最重）；失败 = 细描边方块 + 笔画重的 ! ；安装中 = 中等底 + 转圈；待安装 = 最淡
    val ink = VerseColors.PcTextPrimary
    val paper = VerseColors.PcBgPrimary
    val (icon, iconTint, bgColor) = when {
        isChecking -> Triple(
            Icons.Outlined.HourglassEmpty,
            VerseColors.PcTextMuted,
            VerseColors.PcBgHover
        )
        installing -> Triple(
            Icons.Filled.Sync,
            ink,
            ink.copy(alpha = 0.10f)
        )
        ready -> Triple(
            Icons.Filled.CheckCircle,
            paper,
            ink
        )
        hasError -> Triple(
            Icons.Filled.Error,
            ink,
            paper
        )
        else -> Triple(
            Icons.Outlined.RadioButtonUnchecked,
            VerseColors.PcTextMuted,
            VerseColors.PcBgHover
        )
    }
    val badgeBorder = if (hasError) BorderStroke(1.dp, ink) else null

    Surface(
        modifier = Modifier.size(30.dp),
        shape = RoundedCornerShape(8.dp),
        color = bgColor,
        border = badgeBorder
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (installing) {
                RoseLoader(
                    modifier = Modifier.size(15.dp),
                    size = 15.dp,
                    color = ink
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }

                Spacer(modifier = Modifier.width(9.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = component.displayName,
                            color = VerseColors.PcTextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (component.isOptional) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = VerseColors.PcTextMuted.copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = "可选",
                                    color = VerseColors.PcTextMuted,
                                    fontSize = 9.sp,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = state.errorMessage ?: component.description,
                        color = if (hasError) VerseColors.PcTextPrimary else VerseColors.PcTextSecondary,
                        fontSize = if (hasError) 10.sp else 11.sp,
                        maxLines = if (hasError) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = if (hasError) FontWeight.Medium else null
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                StatusPill(
                    isChecking = isChecking,
                    installing = installing,
                    ready = ready,
                    hasError = hasError
                )
            }

            // 正在安装的这一项：卡片底边一条不确定进度，明确「这一项还在动」
            if (installing) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = VerseColors.PcTextPrimary,
                    trackColor = VerseColors.PcTextPrimary.copy(alpha = 0.12f)
                )
            }
        }
    }
}

@Composable
private fun StatusPill(
    isChecking: Boolean,
    installing: Boolean,
    ready: Boolean,
    hasError: Boolean
) {
    val ink = VerseColors.PcTextPrimary
    val paper = VerseColors.PcBgPrimary

    // 四种状态只差「填充/描边/墨色浓度」，没有任何色相：
    //   已就绪 反相实心、失败 1dp 描边、安装中 半透描边、待安装 无描边浅字
    val text = when {
        isChecking -> "检查中"
        installing -> "安装中"
        ready -> "已就绪"
        hasError -> "失败"
        else -> "待安装"
    }
    val filled = ready
    val border = when {
        ready -> null
        hasError -> BorderStroke(1.dp, ink)
        installing -> BorderStroke(1.dp, ink.copy(alpha = 0.30f))
        else -> null
    }
    val textColor = when {
        ready -> paper
        isChecking -> VerseColors.PcTextMuted
        hasError || installing -> ink
        else -> VerseColors.PcTextMuted
    }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (filled) ink else Color.Transparent,
        border = border
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 10.sp,
            fontWeight = if (hasError) FontWeight.Bold else FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

// ==================== 底部动作区 ====================

@Composable
private fun SetupActionBar(
    wide: Boolean,
    isChecking: Boolean,
    isInstallingAll: Boolean,
    allCompleted: Boolean,
    missingCount: Int,
    failureCount: Int,
    onInstall: () -> Unit
) {
    val ink = VerseColors.PcTextPrimary
    val paper = VerseColors.PcBgPrimary

    if (allCompleted) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp),
            shape = RoundedCornerShape(12.dp),
            color = ink,
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = paper,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    "环境就绪，正在进入启动器...",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = paper
                )
            }
        }
        return
    }

    val hint = when {
        isChecking -> "正在扫描已安装的运行时组件"
        isInstallingAll -> "安装过程中请保持网络连接，不要退出软件"
        failureCount > 0 -> "$failureCount 个组件安装失败，可重试（已就绪的不会重复安装）"
        else -> "缺失 $missingCount 项，仅下载尚未安装的组件"
    }

    val buttonLabel = when {
        isChecking -> "正在检查运行环境..."
        isInstallingAll -> "正在安装组件..."
        failureCount > 0 -> "重试失败项"
        else -> "安装缺失组件（$missingCount）"
    }

    val enabled = !isChecking && !isInstallingAll

    val button: @Composable (Modifier) -> Unit = { modifier ->
        Button(
            onClick = onInstall,
            enabled = enabled,
            modifier = modifier.height(46.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = ink,
                contentColor = paper,
                disabledContainerColor = VerseColors.PcBgCard,
                disabledContentColor = VerseColors.PcTextMuted
            )
        ) {
            if (isChecking || isInstallingAll) {
                RoseLoader(
                    modifier = Modifier.size(16.dp),
                    size = 16.dp,
                    color = if (isChecking) VerseColors.PcTextMuted else paper
                )
            } else {
                Icon(
                    imageVector = if (failureCount > 0) Icons.Filled.Sync else Icons.Filled.Download,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp)
                )
            }
            Spacer(modifier = Modifier.width(9.dp))
            Text(buttonLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }

    if (wide) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = hint,
                color = VerseColors.PcTextMuted,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(16.dp))
            button(Modifier.widthIn(min = 240.dp, max = 320.dp))
        }
    } else {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = hint,
                color = VerseColors.PcTextMuted,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(8.dp))
            button(Modifier.fillMaxWidth())
        }
    }
}
