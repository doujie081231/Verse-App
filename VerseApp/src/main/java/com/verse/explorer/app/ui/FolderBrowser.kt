package com.verse.explorer.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.verse.explorer.app.documents.GameFolderProvider
import com.verse.explorer.app.ui.components.MarqueeText
import com.verse.explorer.app.ui.components.PcButton
import com.verse.explorer.app.ui.components.PcButtonVariant
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.ui.theme.cardColor
import com.verse.explorer.app.ui.theme.onCardColor
import com.verse.explorer.core.config.GameConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * 应用内文件管理（整页，不是弹窗）。
 *
 * 游戏目录与 Rust 家目录都在 `Android/data/<包名>/files` 下，Android 11 起第三方文件管理器
 * 读不到那里，所以浏览和增删改必须由应用自己做。参照 ZL2 的做法做成一个独立页面：
 * 有自己的返回、能全屏铺开文件列表，比挤在一个对话框里好用得多。
 *
 * 能力范围：进入/返回目录、新建文件夹、重命名、复制/剪切+粘贴、删除、解压 zip、
 * 编辑文本文件（配置、日志、存档 json）。不做多选与批量操作——日常就是换 mod、
 * 清存档、改 options.txt，单文件操作够用，多选会把界面撑得很复杂。
 *
 * 边界：向上最多退到「当前游戏目录」这一层，不允许一路退到 /storage，避免误删游戏目录
 * 之外的东西；起始目录在游戏目录之外时，直接把起始目录本身作为边界。
 */
@Composable
internal fun FileManagerPage(title: String, startDir: File, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ceiling = remember(startDir) { browseCeiling(context, startDir) }

    var current by remember { mutableStateOf(startDir.absoluteFile) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<String?>(null) }
    var clip by remember { mutableStateOf<FmClip?>(null) }
    var op by remember { mutableStateOf<FmOp?>(null) }

    LaunchedEffect(current, tick) {
        entries = withContext(Dispatchers.IO) {
            current.listFiles()
                ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                ?: emptyList()
        }
    }

    /**
     * 统一的操作执行器：IO 线程跑，结束后刷新列表。
     * block 返回 null 表示成功，返回字符串表示失败原因。
     */
    fun perform(label: String, block: () -> String?) {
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VerseColors.PcBgPrimary)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // ── 标题行 ──
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Outlined.ArrowUpward,
                    contentDescription = "返回",
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(-90f),
                    tint = VerseColors.PcTextPrimary
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = VerseColors.PcAccent
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = VerseColors.PcTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (busy != null) {
                Text(
                    text = busy!!,
                    fontSize = 11.sp,
                    color = VerseColors.PcAccent,
                    maxLines = 1
                )
                Spacer(Modifier.width(8.dp))
            }
        }

                Spacer(Modifier.height(6.dp))
                Text(
                    text = current.absolutePath,
                    fontSize = 11.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))

                // ── 操作条：窄屏横向滚动，不被挤掉 ──
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PcButton(
                        text = "上一级",
                        enabled = current.parentFile != null && current.absolutePath != ceiling.absolutePath,
                        onClick = { current.parentFile?.let { current = it } },
                        variant = PcButtonVariant.OUTLINE
                    )
                    PcButton(
                        text = "新建文件夹",
                        onClick = { op = FmOp.NewFolder },
                        variant = PcButtonVariant.OUTLINE
                    )
                    if (clip != null) {
                        PcButton(
                            text = if (clip!!.move) "移动到这里" else "复制到这里",
                            onClick = {
                                val item = clip ?: return@PcButton
                                perform(if (item.move) "移动" else "复制") {
                                    pasteInto(item, current)
                                }
                                clip = null
                            },
                            variant = PcButtonVariant.OUTLINE
                        )
                    }
                    PcButton(
                        text = "刷新",
                        onClick = { tick++ },
                        variant = PcButtonVariant.OUTLINE
                    )
                    PcButton(
                        text = "用其他应用打开",
                        onClick = { openFolderWithOtherApp(context, current) },
                        variant = PcButtonVariant.OUTLINE
                    )
                }

                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = VerseColors.PcBorder, thickness = 1.dp)

                // ── 文件列表 ──
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    if (entries.isEmpty()) {
                        item {
                            Text(
                                text = if (current.isDirectory) "空目录" else "目录不存在",
                                fontSize = 12.sp,
                                color = VerseColors.PcTextMuted,
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                        }
                    }
                    items(entries, key = { it.absolutePath }) { entry ->
                        FmFileRow(
                            entry = entry,
                            onClick = { if (entry.isDirectory) current = entry },
                            onRename = { op = FmOp.Rename(entry) },
                            onCopy = { clip = FmClip(entry, move = false) },
                            onCut = { clip = FmClip(entry, move = true) },
                            onDelete = { op = FmOp.Delete(entry) },
                            onExtract = if (entry.isFile && entry.extension.equals("zip", true)) {
                                {
                                    perform("解压") { extractZip(entry, current) }
                                }
                            } else null,
                            onEdit = if (entry.isEditableText()) {
                                { op = FmOp.Edit(entry) }
                            } else null
                        )
                    }
                }

                // ── 底部：条目数与当前剪贴板 ──
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${entries.size} 项",
                        fontSize = 11.sp,
                        color = VerseColors.PcTextMuted
                    )
                    clip?.let { item ->
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "剪贴板：${item.file.name}（${if (item.move) "移动" else "复制"}）",
                            fontSize = 11.sp,
                            color = VerseColors.PcAccent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "取消",
                            fontSize = 11.sp,
                            color = VerseColors.PcTextMuted,
                            modifier = Modifier
                                .clickable { clip = null }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
    }

    // ── 各类操作弹窗 ──
    when (val action = op) {
        null -> Unit

        FmOp.NewFolder -> FmNameDialog(
            title = "新建文件夹",
            initial = "",
            onDismiss = { op = null },
            onConfirm = { name ->
                op = null
                perform("新建文件夹") { createFolder(current, name) }
            }
        )

        is FmOp.Rename -> FmNameDialog(
            title = "重命名",
            initial = action.file.name,
            onDismiss = { op = null },
            onConfirm = { name ->
                op = null
                perform("重命名") { renameEntry(action.file, name) }
            }
        )

        is FmOp.Delete -> AlertDialog(
            onDismissRequest = { op = null },
            containerColor = cardColor(),
            titleContentColor = onCardColor(),
            title = { Text("删除确认") },
            text = {
                Text(
                    text = if (action.file.isDirectory) {
                        "将递归删除「${action.file.name}」及其全部内容，此操作不可撤销。"
                    } else {
                        "确定删除「${action.file.name}」吗？此操作不可撤销。"
                    },
                    color = VerseColors.PcTextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = action.file
                    op = null
                    perform("删除") {
                        if (!target.deleteRecursively()) "文件被占用或没有权限" else null
                    }
                }) { Text("删除", color = VerseColors.PcRed) }
            },
            dismissButton = {
                TextButton(onClick = { op = null }) { Text("取消") }
            }
        )

        is FmOp.Edit -> FmTextEditor(
            file = action.file,
            onDismiss = { op = null },
            onSave = { text ->
                op = null
                perform("保存") {
                    runCatching { action.file.writeText(text) }.exceptionOrNull()?.message
                }
            }
        )
    }
}

/** 剪贴板条目：复制或剪切一个文件/目录，粘贴到目标目录 */
private data class FmClip(val file: File, val move: Boolean)

/** 文件管理弹窗要处理的单文件操作 */
private sealed interface FmOp {
    data object NewFolder : FmOp
    data class Rename(val file: File) : FmOp
    data class Delete(val file: File) : FmOp
    data class Edit(val file: File) : FmOp
}

/** 文件行：图标 + 名称 + 大小/时间 + 操作菜单 */
@Composable
private fun FmFileRow(
    entry: File,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onDelete: () -> Unit,
    onExtract: (() -> Unit)?,
    onEdit: (() -> Unit)?
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = entry.isDirectory, onClick = onClick)
            .padding(start = 4.dp, end = 0.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            modifier = Modifier.size(18.dp),
            imageVector = if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile,
            contentDescription = null,
            tint = if (entry.isDirectory) VerseColors.PcAccent else VerseColors.PcTextMuted
        )
        Spacer(Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.name,
                fontSize = 13.sp,
                color = onCardColor(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                modifier = Modifier.alpha(0.7f),
                text = if (entry.isDirectory) "文件夹" else "${formatFileSize(entry.length())} · ${formatTime(entry.lastModified())}",
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted,
                maxLines = 1
            )
        }

        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Outlined.MoreVert,
                    contentDescription = "更多操作",
                    modifier = Modifier.size(18.dp),
                    tint = VerseColors.PcTextMuted
                )
            }
            DropdownMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
                containerColor = VerseColors.PcBgCard,
                border = BorderStroke(1.dp, VerseColors.PcBorder),
                shape = MaterialTheme.shapes.medium
            ) {
                if (onEdit != null) {
                    FmMenuItem("编辑文本", Icons.Outlined.Edit) { menu = false; onEdit() }
                }
                if (onExtract != null) {
                    FmMenuItem("解压到当前目录", Icons.Outlined.FolderZip) { menu = false; onExtract() }
                }
                FmMenuItem("重命名", Icons.Outlined.DriveFileRenameOutline) { menu = false; onRename() }
                FmMenuItem("复制", Icons.Outlined.ContentCopy) { menu = false; onCopy() }
                FmMenuItem("剪切", Icons.Outlined.ContentCut) { menu = false; onCut() }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                DropdownMenuItem(
                    text = { Text("删除", color = VerseColors.PcRed, fontSize = 13.sp) },
                    leadingIcon = {
                        Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(18.dp), tint = VerseColors.PcRed)
                    },
                    onClick = { menu = false; onDelete() }
                )
            }
        }
    }
}

@Composable
private fun FmMenuItem(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    DropdownMenuItem(
        text = { Text(text, fontSize = 13.sp) },
        leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) },
        onClick = onClick
    )
}

/** 新建/重命名的统一输入框 */
@Composable
private fun FmNameDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = cardColor(),
        titleContentColor = onCardColor(),
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(128) },
                singleLine = true,
                label = { Text("名称") },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text.trim()) },
                enabled = text.isNotBlank() && text.trim() != "." && text.trim() != ".."
            ) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/** 文本编辑：占满可用高度，等宽字体，适合改配置和 json */
@Composable
private fun FmTextEditor(file: File, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(file) {
        text = withContext(Dispatchers.IO) {
            runCatching { file.readText() }.getOrElse { "（读取失败：${it.message}）" }
        }
        loaded = true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 920.dp)
                    .fillMaxWidth()
                    .fillMaxHeight(0.94f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(cardColor())
                    .padding(14.dp)
            ) {
                Text(
                    text = file.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = onCardColor(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = file.absolutePath,
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    ),
                    enabled = loaded
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    PcButton(
                        text = "保存",
                        enabled = loaded,
                        onClick = {
                            if (file.length() > MAX_EDIT_BYTES) {
                                toast(context, "文件超过 2 MB，已拒绝保存")
                            } else {
                                onSave(text)
                            }
                        }
                    )
                }
            }
        }
    }
}

// ────────────────────────── 文件操作实现 ──────────────────────────

private const val MAX_EDIT_BYTES = 2L * 1024 * 1024

/** 可当文本编辑的扩展名 */
private val EDITABLE_EXTENSIONS = setOf(
    "txt", "json", "json5", "mcmeta", "cfg", "conf", "config", "toml",
    "properties", "yml", "yaml", "ini", "log", "sh", "bat", "xml"
)

private fun File.isEditableText(): Boolean =
    isFile && length() <= MAX_EDIT_BYTES && extension.lowercase(Locale.US) in EDITABLE_EXTENSIONS

/**
 * 浏览边界：向上最多退到所在的游戏目录。
 *
 * 起始目录在某个游戏目录里 → 边界就是那个游戏目录；否则（例如版本目录之外的临时浏览）
 * 边界是起始目录自身，禁止上溯。
 */
private fun browseCeiling(context: Context, startDir: File): File {
    val start = runCatching { startDir.canonicalFile }.getOrElse { return startDir.absoluteFile }
    val roots = buildList {
        runCatching { GameConfig.getGameDir(context).canonicalFile }.getOrNull()?.let(::add)
        GameConfig.getAddedDirs(context).forEach { path ->
            runCatching { File(path).canonicalFile }.getOrNull()?.let(::add)
        }
    }
    val hit = roots.firstOrNull { root ->
        start.absolutePath == root.absolutePath ||
            start.absolutePath.startsWith(root.absolutePath + File.separator)
    }
    return hit ?: start
}

/** 文件名合法性：不能为空、不能含路径分隔符、不能是 . 或 .. */
private fun validateName(name: String): String? = when {
    name.isBlank() -> "名称不能为空"
    name == "." || name == ".." -> "名称不合法"
    name.any { it in "/\\:*?\"<>|" } -> "名称不能包含 / \\ : * ? \" < > |"
    else -> null
}

private fun createFolder(current: File, name: String): String? {
    validateName(name)?.let { return it }
    val target = File(current, name)
    if (target.exists()) return "同名文件已存在"
    return if (target.mkdirs()) null else "创建失败，目录可能不可写"
}

private fun renameEntry(source: File, newName: String): String? {
    validateName(newName)?.let { return it }
    if (newName == source.name) return null
    val target = File(source.parentFile ?: return "找不到上级目录", newName)
    if (target.exists()) return "同名文件已存在"
    return if (source.renameTo(target)) null else "重命名失败，文件可能被占用"
}

private fun pasteInto(item: FmClip, targetDir: File): String? {
    val source = runCatching { item.file.canonicalFile }.getOrNull() ?: return "源文件不可用"
    val target = File(targetDir, source.name)
    if (target.exists()) return "当前目录已有同名文件"
    // 把目录粘进它自己（或子目录）会无限递归
    if (item.file.isDirectory &&
        (target.absolutePath == source.absolutePath ||
            target.absolutePath.startsWith(source.absolutePath + File.separator))
    ) {
        return "不能把文件夹放进它自己"
    }
    if (item.move) {
        if (source.renameTo(target)) return null
        // 跨分区 rename 会失败，退回「复制 + 删除」
        runCatching { copyRecursively(source, target) }.onFailure { return it.message ?: "移动失败" }
        return if (source.deleteRecursively()) null else "已复制，但源文件删除失败"
    }
    return runCatching { copyRecursively(source, target) }.exceptionOrNull()?.message
}

private fun copyRecursively(source: File, target: File) {
    if (source.isDirectory) {
        target.mkdirs()
        source.listFiles()?.forEach { child ->
            copyRecursively(child, File(target, child.name))
        }
    } else {
        target.parentFile?.mkdirs()
        source.inputStream().use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }
}

/** 解压 zip 到目标目录，条目路径越出目标目录时跳过（防 zip 路径穿越） */
private fun extractZip(zipFile: File, targetDir: File): String? {
    return runCatching {
        targetDir.mkdirs()
        val root = targetDir.canonicalPath + File.separator
        ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val out = File(targetDir, entry.name)
                if (out.canonicalPath.startsWith(root)) {
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        null
    }.getOrElse { it.message ?: "解压失败" }
}

private fun formatTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))

// ────────────────────────── 与外部应用交互（原实现保留） ──────────────────────────

/**
 * 用其他应用打开目录。
 *
 * Android 11 起第三方文件管理器读不到 `Android/data`，而我们的游戏目录与 Rust 家目录都在里面，
 * 所以按下面的顺序退让，任何一步成功就停：
 *  1. 目录 MIME 的 ACTION_VIEW（正常由系统文件界面浏览该目录，文档 URI 走本应用的提供器）；
 *  2. 系统「选择文件夹」界面（DocumentsUI 一定存在，且能直接定位到该目录）；
 *  3. 都没有：把路径复制到剪贴板，至少能贴到别处。
 */
internal fun openFolderWithOtherApp(context: Context, folder: File) {
    val target = folder.absoluteFile
    if (!target.isDirectory) {
        toast(context, "目录不存在")
        return
    }
    val uri = folderDocumentUri(context, target)

    if (uri != null) {
        val browse = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
            clipData = android.content.ClipData.newRawUri("folder", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        // 只投给明确声明能处理目录 MIME 的应用，避免 chooser 里空列表
        if (context.packageManager.queryIntentActivities(browse, 0).isNotEmpty() &&
            startQuietly(context, browse)
        ) {
            return
        }
    }

    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        if (uri != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, uri)
        }
    }
    if (startQuietly(context, picker)) {
        toast(context, "已打开系统文件界面，当前目录：${target.absolutePath}")
        return
    }

    runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("路径", target.absolutePath))
    }
    toast(context, "没有可用的文件管理器，路径已复制：${target.absolutePath}")
}

/** 起不来自带异常，这里统一吞掉并返回是否成功 */
private fun startQuietly(context: Context, intent: Intent): Boolean =
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

/**
 * 目录 → 可交给外部应用的文档 URI。
 *
 * 应用自己的目录（游戏目录 / `Android/data/<包名>/files` 下的 Rust 家目录）系统外部存储
 * 提供器看不到，必须走本应用的 [GameFolderProvider]；其余外部路径仍走系统提供器，
 * 但 `Android/data`、`Android/obb` 直接放弃（给了也读不出来）。
 */
private fun folderDocumentUri(context: Context, folder: File): Uri? {
    val target = runCatching { folder.canonicalFile }.getOrNull() ?: return null
    val path = target.absolutePath

    val ownRoots = listOfNotNull(
        runCatching { GameConfig.getGameDir(context).canonicalFile }.getOrNull(),
        runCatching { context.getExternalFilesDir(null)?.canonicalFile }.getOrNull()
    )
    val insideOwn = ownRoots.any { root ->
        path == root.absolutePath || path.startsWith(root.absolutePath + File.separator)
    }
    if (insideOwn) return GameFolderProvider.documentUri(context, target)

    val primaryRoot = Environment.getExternalStorageDirectory().absolutePath
    if (path == primaryRoot || path.startsWith("$primaryRoot/")) {
        val rel = path.removePrefix("$primaryRoot/")
        if (rel == "Android/data" || rel.startsWith("Android/data/") ||
            rel == "Android/obb" || rel.startsWith("Android/obb/")
        ) {
            return null
        }
        return DocumentsContract.buildDocumentUri(
            EXTERNAL_STORAGE_AUTHORITY,
            if (rel.isEmpty()) "primary:" else "primary:$rel"
        )
    }
    Regex("^/storage/([^/]+)/").find(path)?.let { match ->
        return DocumentsContract.buildDocumentUri(
            EXTERNAL_STORAGE_AUTHORITY,
            match.groupValues[1] + ":" + path.substring(match.range.last + 1)
        )
    }
    return null
}

private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

/** 目录条目行：图标 + 名称 + 大小 + 删除（版本设置页的导入列表在用） */
@Composable
internal fun FolderEntryRow(entry: File, onDelete: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = VerseColors.PcBgCard,
        border = BorderStroke(1.dp, VerseColors.PcBorder)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                modifier = Modifier.size(20.dp),
                imageVector = if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile,
                contentDescription = null,
                tint = if (entry.isDirectory) VerseColors.PcAccent else VerseColors.PcTextMuted
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                MarqueeText(text = entry.name, style = MaterialTheme.typography.bodyMedium)
                Text(
                    modifier = Modifier.alpha(0.7f),
                    text = if (entry.isDirectory) "文件夹" else formatFileSize(entry.length()),
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    modifier = Modifier.size(20.dp),
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "删除",
                    tint = VerseColors.PcOrange
                )
            }
        }
    }
}

/** 读取 SAF 所选文件的显示名 */
internal fun queryDisplayName(context: Context, uri: Uri): String {
    var name: String? = null
    runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) name = cursor.getString(index)
        }
    }
    return name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "imported"
}

/** 解压 zip 到目标目录；条目路径越出目标目录时跳过 */
internal fun unzipInto(input: java.io.InputStream, targetDir: File) {
    targetDir.mkdirs()
    val canonicalRoot = targetDir.canonicalPath + File.separator
    ZipInputStream(input.buffered()).use { zip ->
        var entry = zip.nextEntry
        while (entry != null) {
            val outFile = File(targetDir, entry.name)
            if (outFile.canonicalPath.startsWith(canonicalRoot)) {
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { zip.copyTo(it) }
                }
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }
    }
}

/** 文件大小缩写 */
private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "${bytes / (1024L * 1024 * 1024)} GB"
    bytes >= 1024L * 1024 -> "${bytes / (1024L * 1024)} MB"
    bytes >= 1024L -> "${bytes / 1024} KB"
    else -> "$bytes B"
}
