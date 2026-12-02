package com.verse.explorer.app.ui.filemanager

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 回收站页面：删除默认进这里，可以恢复到原位置，也可以彻底删除。
 * 只存应用自己的 filesDir（不是外置卡），所以对游戏目录来说「删除」是移动而不是复制，
 * 跨分区时会自动退回复制 + 删除。
 */
@Composable
internal fun FmTrashPage(onClose: () -> Unit) {

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val trash = remember { FmTrash(context) }

    var items by remember { mutableStateOf<List<FmTrash.Item>>(emptyList()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var purgeTarget by remember { mutableStateOf<FmTrash.Item?>(null) }
    var clearAsk by remember { mutableStateOf(false) }

    LaunchedEffect(tick) {
        items = withContext(Dispatchers.IO) { trash.items() }
    }

    fun run(label: String, block: () -> String?) {
        if (busy != null) return
        scope.launch {
            busy = label
            val error = withContext(Dispatchers.IO) {
                runCatching { block() }.getOrElse { it.message ?: "未知错误" }
            }
            busy = null
            tick++
            if (error == null) toast(context, "$label 完成") else toast(context, "$label 失败：$error")
        }
    }

    BackHandler { onClose() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VerseColors.PcBgPrimary)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Outlined.ArrowBack, "返回", Modifier.size(20.dp), tint = VerseColors.PcTextPrimary)
            }
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(20.dp), tint = VerseColors.PcAccent)
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "回收站",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = VerseColors.PcTextPrimary
                )
                Text(
                    "${items.size} 项 · ${FmIo.formatBytes(trash.size())}",
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted
                )
            }
            if (busy != null) {
                Text(busy!!, fontSize = 11.sp, color = VerseColors.PcAccent)
                Spacer(Modifier.width(8.dp))
            }
            if (items.isNotEmpty()) {
                TextButton(
                    onClick = {
                        run("恢复全部") {
                            var error: String? = null
                            trash.items().forEach { item ->
                                trash.restore(item)?.let { error = it }
                            }
                            error
                        }
                    }
                ) { Text("全部恢复", fontSize = 12.sp) }
                TextButton(onClick = { clearAsk = true }) {
                    Text("清空", fontSize = 12.sp, color = VerseColors.PcRed)
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("回收站是空的", fontSize = 12.sp, color = VerseColors.PcTextMuted)
            }
            return@Column
        }

        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            items(items, key = { it.id }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(VerseColors.PcBgCard)
                        .border(1.dp, VerseColors.PcBorder, RoundedCornerShape(9.dp))
                        .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (item.directory) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = if (item.directory) VerseColors.PcAccent else VerseColors.PcTextMuted
                    )
                    Spacer(Modifier.width(9.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            item.name,
                            fontSize = 13.sp,
                            color = VerseColors.PcTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${FmIo.formatBytes(item.size)} · ${FmIo.formatTime(item.deletedAt)} · ${item.originalPath}",
                            fontSize = 10.sp,
                            color = VerseColors.PcTextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = { run("恢复") { trash.restore(item) } },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Outlined.Restore, "恢复", Modifier.size(18.dp), tint = VerseColors.PcAccent)
                    }
                    IconButton(
                        onClick = { purgeTarget = item },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Outlined.DeleteForever, "彻底删除", Modifier.size(18.dp), tint = VerseColors.PcRed)
                    }
                }
            }
        }
    }

    purgeTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { purgeTarget = null },
            containerColor = VerseColors.PcBgCard,
            titleContentColor = VerseColors.PcTextPrimary,
            title = { Text("彻底删除") },
            text = {
                Text(
                    "「${item.name}」将被永久删除，无法恢复。",
                    fontSize = 13.sp,
                    color = VerseColors.PcTextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    purgeTarget = null
                    run("彻底删除") { trash.purge(item) }
                }) { Text("删除", color = VerseColors.PcRed) }
            },
            dismissButton = { TextButton(onClick = { purgeTarget = null }) { Text("取消") } }
        )
    }

    if (clearAsk) {
        AlertDialog(
            onDismissRequest = { clearAsk = false },
            containerColor = VerseColors.PcBgCard,
            titleContentColor = VerseColors.PcTextPrimary,
            title = { Text("清空回收站") },
            text = {
                Text(
                    "回收站里的 ${items.size} 项将被永久删除，无法恢复。",
                    fontSize = 13.sp,
                    color = VerseColors.PcTextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    clearAsk = false
                    run("清空回收站") { trash.clear() }
                }) { Text("清空", color = VerseColors.PcRed) }
            },
            dismissButton = { TextButton(onClick = { clearAsk = false }) { Text("取消") } }
        )
    }
}
