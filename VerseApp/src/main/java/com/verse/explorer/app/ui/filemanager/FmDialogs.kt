package com.verse.explorer.app.ui.filemanager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.ui.toast
import com.verse.explorer.core.config.GameConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/* ─────────────────────────── 删除 ─────────────────────────── */

@Composable
internal fun FmDeleteDialog(
    files: List<File>,
    onDismiss: () -> Unit,
    onTrash: () -> Unit,
    onPermanent: () -> Unit
) {
    val preview = files.take(3).joinToString("、") { it.name } + if (files.size > 3) " 等 ${files.size} 项" else ""
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VerseColors.PcBgCard,
        titleContentColor = VerseColors.PcTextPrimary,
        title = { Text("删除") },
        text = {
            Column {
                Text(
                    "要删除「$preview」吗？",
                    fontSize = 13.sp,
                    color = VerseColors.PcTextSecondary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "移到回收站可以再恢复；永久删除无法撤销。",
                    fontSize = 11.sp,
                    color = VerseColors.PcTextMuted
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onTrash) { Text("移到回收站") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onPermanent) { Text("永久删除", color = VerseColors.PcRed) }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

/* ─────────────────────────── 粘贴冲突 ─────────────────────────── */

@Composable
internal fun FmConflictDialog(
    count: Int,
    onDismiss: () -> Unit,
    onChoose: (FmConflictChoice) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VerseColors.PcBgCard,
        titleContentColor = VerseColors.PcTextPrimary,
        title = { Text("同名冲突") },
        text = {
            Text(
                "目标目录里已有 $count 个同名项目，要怎么处理？",
                fontSize = 13.sp,
                color = VerseColors.PcTextSecondary
            )
        },
        confirmButton = {
            TextButton(onClick = { onChoose(FmConflictChoice.OVERWRITE) }) { Text("覆盖") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onChoose(FmConflictChoice.KEEP_BOTH) }) { Text("保留两者") }
                TextButton(onClick = { onChoose(FmConflictChoice.SKIP) }) { Text("跳过") }
            }
        }
    )
}

/** 与 FmPage 内部枚举对应的公开选择类型 */
internal enum class FmConflictChoice { OVERWRITE, KEEP_BOTH, SKIP }

/* ─────────────────────────── 压缩 ─────────────────────────── */

@Composable
internal fun FmCompressDialog(
    sources: List<File>,
    currentDir: File,
    onDismiss: () -> Unit,
    onConfirm: (File, FmArchiveFormat, Int, String?) -> Unit
) {
    var format by remember { mutableStateOf(FmArchiveFormat.ZIP) }
    var level by remember { mutableIntStateOf(6) }
    var password by remember { mutableStateOf("") }
    var name by remember {
        mutableStateOf(
            (if (sources.size == 1) sources.first().nameWithoutExtension else currentDir.name)
                .ifBlank { "archive" } + "." + FmArchiveFormat.ZIP.extension
        )
    }

    fun baseName(): String = name.substringBeforeLast('.').ifBlank { "archive" }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VerseColors.PcBgCard,
        titleContentColor = VerseColors.PcTextPrimary,
        title = { Text("压缩 ${sources.size} 项") },
        text = {
            Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (option in FmArchiveFormat.entries) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (format == option) VerseColors.PcAccent.copy(alpha = 0.18f) else VerseColors.PcBgTertiary)
                                .border(
                                    1.dp,
                                    if (format == option) VerseColors.PcAccent else VerseColors.PcBorder,
                                    RoundedCornerShape(8.dp)
                                )
                                .clickable {
                                    format = option
                                    name = baseName() + "." + option.extension
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(
                                option.label,
                                fontSize = 12.sp,
                                color = if (format == option) VerseColors.PcAccent else VerseColors.PcTextSecondary
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(120) },
                    singleLine = true,
                    label = { Text("文件名") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Text("压缩级别：$level（1 最快，9 最小）", fontSize = 11.sp, color = VerseColors.PcTextMuted)
                Slider(
                    value = level.toFloat(),
                    onValueChange = { level = it.roundToInt() },
                    valueRange = 1f..9f,
                    steps = 7
                )
                if (format.password) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it.take(64) },
                        singleLine = true,
                        label = { Text("密码（可选）") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "ZIP 用 AES-256 加密；密码留空则不加密。",
                        fontSize = 10.sp,
                        color = VerseColors.PcTextMuted
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "输出到：${currentDir.absolutePath}",
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    val trimmed = name.trim()
                    val withExt = if (trimmed.lowercase(Locale.US).endsWith("." + format.extension)) {
                        trimmed
                    } else {
                        "$trimmed.${format.extension}"
                    }
                    onConfirm(
                        File(currentDir, withExt),
                        format,
                        level,
                        password.ifBlank { null }
                    )
                }
            ) { Text("压缩") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/* ─────────────────────────── 解压 ─────────────────────────── */

@Composable
internal fun FmExtractDialog(
    archive: File,
    currentDir: File,
    onDismiss: () -> Unit,
    onConfirm: (File, String?) -> Unit
) {
    var independent by remember { mutableStateOf(true) }
    var password by remember { mutableStateOf("") }
    val folderName = archive.name
        .removeSuffix(".tar.gz")
        .removeSuffix(".tgz")
        .substringBeforeLast('.')
        .ifBlank { archive.name }
    val dest = if (independent) File(currentDir, folderName) else currentDir

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VerseColors.PcBgCard,
        titleContentColor = VerseColors.PcTextPrimary,
        title = { Text("解压") },
        text = {
            Column {
                Text(
                    archive.name,
                    fontSize = 13.sp,
                    color = VerseColors.PcTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    FmIo.formatBytes(archive.length()),
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(VerseColors.PcBgTertiary)
                        .clickable { independent = !independent }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .height(16.dp)
                            .width(16.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (independent) VerseColors.PcAccent else VerseColors.PcBgCard)
                            .border(1.dp, VerseColors.PcBorder, RoundedCornerShape(4.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (independent) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(12.dp),
                                tint = VerseColors.PcAccentText
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("解压到独立文件夹「$folderName」", fontSize = 12.sp, color = VerseColors.PcTextSecondary)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "目标：${dest.absolutePath}",
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it.take(64) },
                    singleLine = true,
                    label = { Text("密码（加密包才需要）") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "支持 ZIP / 7Z / TAR / GZ / XZ / BZ2；RAR 不支持。",
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(dest, password.ifBlank { null }) }) { Text("解压") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/* ─────────────────────────── 属性 ─────────────────────────── */

@Composable
internal fun FmPropertiesDialog(file: File, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var size by remember { mutableStateOf(-1L) }
    var count by remember { mutableStateOf(-1) }

    LaunchedEffect(file) {
        val (computedSize, computedCount) = withContext(Dispatchers.IO) {
            FmIo.size(file) to FmIo.countEntries(file)
        }
        size = computedSize
        count = computedCount
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VerseColors.PcBgCard,
        titleContentColor = VerseColors.PcTextPrimary,
        title = { Text("属性") },
        text = {
            Column(modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                PropertyRow("名称", file.name)
                PropertyRow("类型", if (file.isDirectory) "文件夹" else (file.extension.ifBlank { "文件" }))
                PropertyRow("路径", file.absolutePath)
                PropertyRow("大小", if (size < 0) "计算中…" else FmIo.formatBytes(size))
                if (file.isDirectory) {
                    PropertyRow("项目数", if (count < 0) "计算中…" else "$count 项")
                }
                PropertyRow("修改时间", FmIo.formatTime(file.lastModified()))
                PropertyRow("权限", FmIo.permissions(file))
                PropertyRow("可读 / 可写", "${if (file.canRead()) "是" else "否"} / ${if (file.canWrite()) "是" else "否"}")
                if (FmArchive.isArchive(file)) {
                    PropertyRow("格式", file.name.substringAfterLast('.').uppercase(Locale.US))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("路径", file.absolutePath))
                    toast(context, "路径已复制")
                }
            }) { Text("复制路径") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

@Composable
private fun PropertyRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            label,
            fontSize = 11.sp,
            color = VerseColors.PcTextMuted,
            modifier = Modifier.width(74.dp)
        )
        Text(
            value,
            fontSize = 11.sp,
            color = VerseColors.PcTextSecondary,
            modifier = Modifier.weight(1f)
        )
    }
}

/* ─────────────────────────── 跳转 ─────────────────────────── */

@Composable
internal fun FmJumpDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var path by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VerseColors.PcBgCard,
        titleContentColor = VerseColors.PcTextPrimary,
        title = { Text("跳转到路径") },
        text = {
            OutlinedTextField(
                value = path,
                onValueChange = { path = it },
                singleLine = true,
                label = { Text("目录路径") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(path) }) { Text("跳转") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/* ─────────────────────────── 工具 ─────────────────────────── */

/**
 * 浏览边界：向上最多退到游戏目录 / 应用外部文件根 / 应用内部根中的最近一层。
 * 起始目录不在任何根之下时，边界就是起始目录自身（禁止上溯）。
 */
internal fun fmCeiling(context: Context, startDir: File): File {
    val start = runCatching { startDir.canonicalFile }.getOrElse { return startDir.absoluteFile }
    val roots = buildList {
        runCatching { GameConfig.getGameDir(context).canonicalFile }.getOrNull()?.let(::add)
        GameConfig.getAddedDirs(context).forEach { path ->
            runCatching { File(path).canonicalFile }.getOrNull()?.let(::add)
        }
        runCatching { context.getExternalFilesDir(null)?.canonicalFile }.getOrNull()?.let(::add)
        runCatching { context.filesDir.canonicalFile }.getOrNull()?.let(::add)
    }
    val hit = roots.firstOrNull { root ->
        start.absolutePath == root.absolutePath ||
            start.absolutePath.startsWith(root.absolutePath + File.separator)
    }
    return hit ?: start
}

/** 把 SAF 选中的目录整棵树复制进 destDir（系统选择器没有直接给 File 的途径） */
internal fun copyDocumentTree(context: Context, treeUri: Uri, destDir: File) {
    val resolver = context.contentResolver

    fun walk(treeDocument: Uri, target: File) {
        val documentId = DocumentsContract.getDocumentId(treeDocument)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        resolver.query(children, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                val mime = cursor.getString(2)
                val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                val out = File(target, name)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    out.mkdirs()
                    walk(childUri, out)
                } else {
                    out.parentFile?.mkdirs()
                    resolver.openInputStream(childUri)?.use { input ->
                        out.outputStream().use { output -> input.copyTo(output, 128 * 1024) }
                    }
                }
            }
        }
    }

    walk(treeUri, destDir)
}

/** 分享时的 MIME 推测，够用即可 */
internal fun guessMimeType(file: File): String = when (file.extension.lowercase(Locale.US)) {
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "mp4" -> "video/mp4"
    "mp3" -> "audio/mpeg"
    "ogg" -> "audio/ogg"
    "txt", "log", "cfg", "toml", "json", "properties", "yml", "yaml", "ini", "md" -> "text/plain"
    "zip" -> "application/zip"
    "7z" -> "application/x-7z-compressed"
    "gz", "tgz" -> "application/gzip"
    "apk" -> "application/vnd.android.package-archive"
    "jar" -> "application/java-archive"
    else -> "application/octet-stream"
}
