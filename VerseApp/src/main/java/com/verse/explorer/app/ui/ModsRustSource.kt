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
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.horizon.HorizonRegistry
import com.verse.explorer.app.horizon.RegistryState
import com.verse.explorer.app.ui.components.PcCompactSearchField
import com.verse.explorer.app.ui.components.RoseLoader
import com.verse.explorer.app.ui.theme.VerseColors
import kotlinx.coroutines.launch

/**
 * 模组页「Rust 版」数据源（.hmod）。
 *
 * Rust 引擎只认 `.hmod`：Modrinth/CurseForge 的 Fabric/Forge jar 既没有对应 API、
 * 也不被引擎解析，所以这一源不是「下载」而是「导入 + 官方目录安装」。
 * 入口在分类行右侧的「Rust 版」按钮，切换后整块列表替换为注册表条目。
 */
@Composable
internal fun RustModSource(
    state: RegistryState,
    onRetry: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val main = remember { Handler(Looper.getMainLooper()) }

    var query by remember { mutableStateOf("") }
    val installs = remember { mutableStateMapOf<String, InstallUi>() }

    Column(modifier = modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (state is RegistryState.Available) {
                PcCompactSearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "搜索 Rust 模组…",
                    onSearch = {},
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(6.dp))
            } else {
                Spacer(Modifier.weight(1f))
            }
            Text(
                text = "导入 .hmod",
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = VerseColors.PcOrange,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(VerseColors.PcOrange.copy(alpha = 0.18f))
                    .clickable { onImport() }
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            )
        }

        Spacer(Modifier.height(6.dp))

        when (state) {
            is RegistryState.Checking -> Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    RoseLoader(
                        modifier = Modifier.size(28.dp),
                        size = 28.dp,
                        color = VerseColors.PcAccent
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("正在加载 Rust 模组目录…", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                }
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
                    Text(state.reason, fontSize = 12.sp, color = VerseColors.PcTextMuted)
                    Text(
                        "请检查网络后点重试，也可以从 playhorizon.dev/mods 下载 .hmod 后点右上角「导入 .hmod」",
                        fontSize = 10.sp,
                        color = VerseColors.PcTextMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    OutlinedButton(
                        onClick = onRetry,
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = VerseColors.PcAccent)
                    ) {
                        Text("重试", fontSize = 12.sp)
                    }
                }
            }

            is RegistryState.Available -> {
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
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp)
                    ) {
                        items(shown, key = { it.id }) { project ->
                            RegistryRow(
                                project = project,
                                installState = installs[project.id] ?: InstallUi.Idle,
                                onInstall = {
                                    val version = project.installable ?: return@RegistryRow
                                    installs[project.id] = InstallUi.Running(0f)
                                    scope.launch {
                                        val result = HorizonRegistry.install(context, project, version) { p ->
                                            main.post { installs[project.id] = InstallUi.Running(p) }
                                        }
                                        main.post {
                                            installs[project.id] = result.fold(
                                                onSuccess = { InstallUi.Done },
                                                onFailure = { InstallUi.Failed(it.message ?: "安装失败") }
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
