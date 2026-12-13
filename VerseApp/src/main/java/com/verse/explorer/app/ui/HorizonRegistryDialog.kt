package com.verse.explorer.app.ui

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.Locale
import coil.compose.AsyncImage
import com.verse.explorer.app.horizon.HorizonRegistry
import com.verse.explorer.app.horizon.RegistryProject
import com.verse.explorer.app.horizon.RegistryState
import com.verse.explorer.app.ui.components.PcCompactSearchField
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.app.ui.theme.VerseColors
import kotlinx.coroutines.launch

/** 单个项目的安装状态 */
internal sealed interface InstallUi {
    data object Idle : InstallUi
    data class Running(val progress: Float) : InstallUi
    data object Done : InstallUi
    data class Failed(val message: String) : InstallUi
}

/**
 * Horizon 官方模组目录。
 *
 * 数据来自 [HorizonRegistry.INDEX_URL]，装完落到 `horizon-mods/`。目录拉不到时不进这个弹窗，
 * 模组页上会直接说明并只留「导入 .hmod」。
 */
@Composable
fun HorizonRegistryDialog(
    state: RegistryState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val main = remember { Handler(Looper.getMainLooper()) }

    var query by remember { mutableStateOf("") }
    val installs = remember { mutableStateMapOf<String, InstallUi>() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = VerseColors.PcBgCard,
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f)
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp)) {

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Extension, null, Modifier.size(16.dp), VerseColors.PcOrange)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Horizon 在线目录",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VerseColors.PcTextPrimary
                    )
                    Spacer(Modifier.weight(1f))
                    Icon(
                        Icons.Outlined.Refresh, "刷新", Modifier
                            .size(18.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onRetry() },
                        VerseColors.PcTextSecondary
                    )
                    Spacer(Modifier.width(10.dp))
                    Icon(
                        Icons.Filled.Close, "关闭", Modifier
                            .size(18.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onDismiss() },
                        VerseColors.PcTextSecondary
                    )
                }

                Spacer(Modifier.height(2.dp))
                Text(
                    when (state) {
                        is RegistryState.Available -> {
                            val n = state.projects.size
                            if (state.fromCache) "已缓存 $n 个模组 · 注册表暂不可达"
                            else "来自官方注册表 · 共 $n 个模组"
                        }
                        else -> "正在连接注册表…"
                    },
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted
                )

                Spacer(Modifier.height(8.dp))

                when (state) {
                    is RegistryState.Checking -> Box(
                        Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        RoseLoader(modifier = Modifier.size(28.dp), size = 28.dp, color = VerseColors.PcAccent)
                    }

                    is RegistryState.Unavailable -> Box(
                        Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                Icons.Outlined.CloudOff, null, Modifier.size(38.dp),
                                VerseColors.PcTextMuted
                            )
                            Text(
                                state.reason,
                                fontSize = 12.sp,
                                color = VerseColors.PcTextMuted
                            )
                            Text(
                                "注册表下线期间，请从 playhorizon.dev/mods 下载 .hmod 后用「导入」安装",
                                fontSize = 10.sp,
                                color = VerseColors.PcTextMuted,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                            OutlinedButton(
                                onClick = onRetry,
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = VerseColors.PcAccent
                                )
                            ) {
                                Icon(Icons.Outlined.Refresh, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("重试", fontSize = 12.sp)
                            }
                        }
                    }

                    is RegistryState.Available -> {
                        PcCompactSearchField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = "搜索模组…",
                            onSearch = {},
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))

                        val q = query.trim().lowercase()
                        val shown = if (q.isEmpty()) state.projects else state.projects.filter {
                            it.name.lowercase().contains(q) ||
                                it.id.lowercase().contains(q) ||
                                it.summary.lowercase().contains(q) ||
                                it.tags.any { t -> t.lowercase().contains(q) }
                        }

                        if (shown.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        Icons.Outlined.SearchOff, null, Modifier.size(34.dp),
                                        VerseColors.PcTextMuted
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        if (state.projects.isEmpty()) "注册表里还没有模组" else "没有匹配的模组",
                                        fontSize = 12.sp,
                                        color = VerseColors.PcTextMuted
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                items(shown, key = { it.id }) { project ->
                                    RegistryRow(
                                        project = project,
                                        installState = installs[project.id] ?: InstallUi.Idle,
                                        onInstall = {
                                            val version = project.installable ?: return@RegistryRow
                                            installs[project.id] = InstallUi.Running(0f)
                                            scope.launch {
                                                val result = HorizonRegistry.install(
                                                    context, project, version
                                                ) { p ->
                                                    main.post {
                                                        installs[project.id] = InstallUi.Running(p)
                                                    }
                                                }
                                                main.post {
                                                    installs[project.id] = result.fold(
                                                        onSuccess = { InstallUi.Done },
                                                        onFailure = {
                                                            InstallUi.Failed(
                                                                it.message ?: "安装失败"
                                                            )
                                                        }
                                                    )
                                                    if (result.isSuccess) {
                                                        Toast.makeText(
                                                            context,
                                                            "${project.name} 已装到 Rust 版，重启游戏后生效",
                                                            Toast.LENGTH_LONG
                                                        ).show()
                                                    }
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RegistryRow(
    project: RegistryProject,
    installState: InstallUi,
    onInstall: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = VerseColors.PcBgTertiary,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(VerseColors.PcOrange.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                if (project.icon.isNotBlank()) {
                    AsyncImage(
                        model = project.icon,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        Icons.Outlined.Extension, null, Modifier.size(18.dp),
                        VerseColors.PcOrange
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        project.name,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = VerseColors.PcTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (project.isNative) {
                        Spacer(Modifier.width(4.dp))
                        SmallTag("原生")
                    }
                }
                Text(
                    project.summary.ifBlank { "—" },
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    buildString {
                        val authors = project.authors.take(2).joinToString(", ")
                        if (authors.isNotBlank()) append(authors)
                        if (project.downloads > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("${compact(project.downloads)} 次下载")
                        }
                        val v = project.installable?.version
                        if (!v.isNullOrBlank()) {
                            if (isNotEmpty()) append(" · v")
                            else append('v')
                            append(v)
                        }
                    },
                    fontSize = 9.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.width(8.dp))

            when (installState) {
                is InstallUi.Running -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.width(52.dp)
                ) {
                    LinearProgressIndicator(
                        progress = { installState.progress },
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = VerseColors.PcOrange,
                        trackColor = VerseColors.PcOrange.copy(alpha = 0.16f)
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "${(installState.progress * 100).toInt()}%",
                        fontSize = 9.sp,
                        color = VerseColors.PcTextMuted
                    )
                }

                is InstallUi.Done -> Text(
                    "已安装",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = VerseColors.PcGreen
                )

                is InstallUi.Failed -> Text(
                    "失败",
                    fontSize = 10.sp,
                    color = Color(0xFFE05A5A),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onInstall() }
                )

                InstallUi.Idle -> {
                    val enabled = project.installable != null && !project.isNative
                    Text(
                        if (project.isNative) "需编译" else "安装",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (enabled) VerseColors.PcOrange else VerseColors.PcTextMuted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (enabled) VerseColors.PcOrange.copy(alpha = 0.18f)
                                else VerseColors.PcBgTertiary
                            )
                            .clickable(enabled = enabled) { onInstall() }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SmallTag(text: String) {
    Text(
        text,
        fontSize = 8.sp,
        color = VerseColors.PcPurple,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(VerseColors.PcPurple.copy(alpha = 0.16f))
            .padding(horizontal = 4.dp, vertical = 1.dp)
    )
}

private fun compact(n: Long): String = when {
    n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1_000_000.0)
    n >= 1_000 -> String.format(Locale.US, "%.1fk", n / 1_000.0)
    else -> n.toString()
}
