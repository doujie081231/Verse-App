package com.verse.explorer.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.version.VersionManager
import com.verse.explorer.core.version.VersionType

/**
 * 模组 / 整合包筛选用的 MC 版本列表。
 *
 * 版本清单来自游戏目录里的 Mojang manifest（10 分钟缓存，失败时用内置热门版本兜底），
 * 不再硬编码到 1.21；热门版本按常见模组支持顺序排在前面，其余正式版按 manifest 顺序补全。
 */
@Composable
fun rememberMcVersionFilterOptions(
    leading: List<String> = listOf("全部")
): List<String> {
    val context = LocalContext.current
    var releaseVersions by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(Unit) {
        releaseVersions = runCatching {
            VersionManager(GameConfig.getGameDir(context))
                .fetchRemoteVersions()
                .versions
                .filter { it.type == VersionType.RELEASE }
                .map { it.id }
        }.getOrDefault(emptyList())
    }

    val fallback = listOf(
        "26.4", "26.3", "26.2", "26.1",
        "1.21.11", "1.21.4", "1.21.1",
        "1.20.6", "1.20.4", "1.20.1",
        "1.19.4", "1.19.2",
        "1.18.2",
        "1.16.5",
        "1.12.2",
        "1.8.9",
        "1.7.10"
    )
    val all = releaseVersions.ifEmpty { fallback }
    val popular = listOf(
        "26.4", "26.3", "26.2", "26.1",
        "1.21.11", "1.21.4", "1.21.1",
        "1.20.4", "1.20.1",
        "1.19.4", "1.19.2",
        "1.18.2",
        "1.16.5",
        "1.12.2",
        "1.8.9",
        "1.7.10"
    )
    return remember(all) {
        leading + (popular.filter { it in all } + all.filter { it !in popular }).distinct()
    }
}
