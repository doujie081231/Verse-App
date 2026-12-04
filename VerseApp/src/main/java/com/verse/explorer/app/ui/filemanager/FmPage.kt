package com.verse.explorer.app.ui.filemanager

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowForward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.verse.explorer.app.ui.VerseLogger
import com.verse.explorer.app.ui.openFolderWithOtherApp
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.ui.toast
import com.verse.explorer.core.config.GameConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** 剪贴板：一组文件 + 是移动还是复制 */
private data class FmClip(val files: List<File>, val move: Boolean)

/** 长任务进度 */
private data class FmBusy(val label: String, val progress: Float?, val detail: String)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FmPage(title: String, startDir: File, onExit: () -> Unit) {

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { FmPrefs(context) }
    val trash = remember { FmTrash(context) }
    val ceiling = remember(startDir) { fmCeiling(context, startDir) }

    var current by remember {
        mutableStateOf(
            when {
                startDir.isDirectory -> startDir.absoluteFile
                startDir.parentFile?.isDirectory == true -> startDir.parentFile!!.absoluteFile
                else -> ceiling
            }
        )
    }
    var backStack by remember { mutableStateOf(listOf<File>()) }
    var forwardStack by remember { mutableStateOf(listOf<File>()) }

    var sort by remember { mutableStateOf(prefs.sort()) }
    var showHidden by remember { mutableStateOf(prefs.showHidden) }
    var entries by remember { mutableStateOf<List<File>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }

    var selecting by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var rangeAnchor by remember { mutableStateOf<String?>(null) }

    var clip by remember { mutableStateOf<FmClip?>(null) }
    var busy by remember { mutableStateOf<FmBusy?>(null) }
    var dialog by remember { mutableStateOf<FmAction?>(null) }
    var editing by remember { mutableStateOf<File?>(null) }
    var showTrash by remember { mutableStateOf(false) }

    var searchOpen by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }
    var searchMatchCase by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<File>?>(null) }
    var searching by remember { mutableStateOf(false) }
    // 每次搜索/关闭都自增，用来丢弃过期结果（协程里的搜索循环不是可挂起的，cancel 拦不住）
    var searchToken by remember { mutableIntStateOf(0) }

    LaunchedEffect(current, tick, sort, showHidden) {
        entries = withContext(Dispatchers.IO) { FmIo.list(current, showHidden, sort) }
    }

    val selectedFiles = remember(selection, entries) { entries.filter { it.absolutePath in selection } }

    fun refresh() {
        tick++
    }

    fun navigate(dir: File, keepHistory: Boolean = true) {
        if (!dir.isDirectory) {
            toast(context, "目录不存在或不可访问")
            return
        }
        if (keepHistory) {
            backStack = backStack + current
            forwardStack = emptyList()
        }
        current = dir.absoluteFile
        selection = emptySet()
        selecting = false
        rangeAnchor = null
        searchResults = null
        refresh()
    }

    fun goBack() {
        if (backStack.isEmpty()) {
            onExit()
            return
        }
        forwardStack = forwardStack + current
        current = backStack.last()
        backStack = backStack.dropLast(1)
        selection = emptySet()
        selecting = false
        refresh()
    }

    fun goForward() {
        if (forwardStack.isEmpty()) return
        backStack = backStack + current
        current = forwardStack.last()
        forwardStack = forwardStack.dropLast(1)
        refresh()
    }

    /** 统一执行器：IO 线程跑，结束后刷新列表 */
    fun perform(label: String, block: () -> String?) {
        if (busy != null) return
        scope.launch {
            busy = FmBusy(label, null, "")
            val error = withContext(Dispatchers.IO) {
                runCatching { block() }.getOrElse { it.message ?: "未知错误" }
            }
            busy = null
            refresh()
            if (error == null) toast(context, "$label 完成") else toast(context, "$label 失败：$error")
        }
    }

    /** 带字节进度的复制/移动 */
    fun performTransfer(label: String, clipItem: FmClip, targetDir: File, mode: FmConflictChoice) {
        if (busy != null) return
        scope.launch {
            val total = withContext(Dispatchers.IO) { clipItem.files.sumOf { FmIo.size(it) } }
            var done = 0L
            val started = SystemClock.elapsedRealtime()
            busy = FmBusy(label, 0f, "0 B / ${FmIo.formatBytes(total)}")
            val error = withContext(Dispatchers.IO) {
                runCatching {
                    for (source in clipItem.files) {
                        val existing = File(targetDir, source.name)
                        val target = when {
                            !existing.exists() -> existing
                            mode == FmConflictChoice.OVERWRITE -> existing
                            mode == FmConflictChoice.KEEP_BOTH -> File(targetDir, FmIo.uniqueName(targetDir, source.name))
                            else -> continue
                        }
                        if (target.exists() && mode == FmConflictChoice.OVERWRITE) FmIo.delete(target)
                        if (source.isDirectory && FmIo.contains(source, target)) {
                            return@runCatching "不能把文件夹放进它自己"
                        }
                        val error = if (clipItem.move) {
                            FmIo.moveTo(source, target) { bytes -> done += bytes }
                        } else {
                            runCatching { FmIo.copyTo(source, target) { bytes -> done += bytes } }
                                .exceptionOrNull()?.message
                        }
                        if (error != null) return@runCatching error
                        val elapsed = ((SystemClock.elapsedRealtime() - started) / 1000.0).coerceAtLeast(0.2)
                        busy = FmBusy(
                            label,
                            if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null,
                            "${FmIo.formatBytes(done)} / ${FmIo.formatBytes(total)} · ${
                                FmIo.formatSpeed((done / elapsed).toLong())
                            }"
                        )
                    }
                    null
                }.getOrElse { it.message ?: "操作失败" }
            }
            busy = null
            refresh()
            if (error == null) toast(context, "$label 完成") else toast(context, "$label 失败：$error")
            if (error == null && clipItem.move) clip = null
        }
    }

    fun toggleSelect(file: File) {
        val key = file.absolutePath
        selection = if (key in selection) selection - key else selection + key
    }

    fun selectRangeTo(file: File) {
        val anchor = rangeAnchor ?: return
        val from = entries.indexOfFirst { it.absolutePath == anchor }
        val to = entries.indexOfFirst { it.absolutePath == file.absolutePath }
        if (from < 0 || to < 0) return
        val range = if (from <= to) from..to else to..from
        selection = selection + entries.slice(range).map { it.absolutePath }
        rangeAnchor = null
    }

    fun openEntry(file: File) {
        when {
            file.isDirectory -> navigate(file)
            FmArchive.isArchive(file) -> dialog = FmAction.Extract(file)
            FmIo.isProbablyText(file) -> editing = file
            else -> dialog = FmAction.Properties(file)
        }
    }

    fun share(files: List<File>) {
        val shareable = files.filter { it.isFile }
        if (shareable.isEmpty()) {
            toast(context, "文件夹不能直接分享")
            return
        }
        runCatching {
            val uris = ArrayList<Uri>()
            for (file in shareable) {
                uris.add(
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file
                    )
                )
            }
            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = guessMimeType(shareable.first())
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                }
            }
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(
                Intent.createChooser(intent, "分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { toast(context, "分享失败：${it.message}") }
    }

    fun startSearch() {
        val keyword = searchText.trim()
        if (keyword.isEmpty()) {
            toast(context, "请输入关键字")
            return
        }
        val token = ++searchToken
        searching = true
        searchResults = emptyList()
        val root = current
        val matchCase = searchMatchCase
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                val list = mutableListOf<File>()
                FmIo.search(root, keyword, matchCase, { token != searchToken }) { list.add(it) }
                list
            }
            if (token == searchToken) {
                searchResults = found
                searching = false
            }
        }
    }

    fun closeSearch() {
        searchToken++
        searching = false
        searchOpen = false
        searchResults = null
        searchText = ""
    }

    // 系统返回键：优先退出选择/搜索/子页面，再逐层退目录，最后才离开文件管理
    BackHandler {
        when {
            showTrash -> showTrash = false
            searchResults != null -> closeSearch()
            selecting -> {
                selecting = false
                selection = emptySet()
                rangeAnchor = null
            }
            else -> goBack()
        }
    }

    // ── SAF 导入 ──
    val importFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        perform("导入文件") {
            var error: String? = null
            for (uri in uris) {
                val name = com.verse.explorer.app.ui.queryDisplayName(context, uri)
                val target = File(current, FmIo.uniqueName(current, name))
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output, 128 * 1024) }
                    } ?: throw IllegalStateException("无法读取所选文件")
                }.onFailure { error = "「$name」导入失败：${it.message}" }
            }
            error
        }
    }

    val importDirLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        perform("导入文件夹") {
            val name = DocumentsContract.getTreeDocumentId(uri)?.substringAfterLast(':')?.ifBlank { "导入的文件夹" }
                ?: "导入的文件夹"
            val target = File(current, FmIo.uniqueName(current, name))
            target.mkdirs()
            runCatching { copyDocumentTree(context, uri, target) }.exceptionOrNull()?.message
        }
    }

    // ── 页面 ──
    Box(modifier = Modifier.fillMaxSize().background(VerseColors.PcBgPrimary)) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {

            // 顶部：返回 / 上级 / 前进 / 标题 / 搜索 / 菜单
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (selecting) { selecting = false; selection = emptySet() } else goBack() }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        if (selecting) Icons.Outlined.ArrowBack else Icons.Outlined.ArrowUpward,
                        "返回",
                        Modifier.size(20.dp),
                        tint = VerseColors.PcTextPrimary
                    )
                }
                IconButton(
                    onClick = { current.parentFile?.let { navigate(it) } },
                    enabled = current.parentFile != null &&
                        current.absolutePath != ceiling.absolutePath &&
                        FmIo.contains(ceiling, current.parentFile!!),
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(Icons.Outlined.ArrowUpward, "上一级", Modifier.size(17.dp), tint = VerseColors.PcTextSecondary)
                }
                IconButton(onClick = { goForward() }, enabled = forwardStack.isNotEmpty(), modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Outlined.ArrowForward, "前进", Modifier.size(17.dp), tint = VerseColors.PcTextSecondary)
                }
                Spacer(Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VerseColors.PcTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = current.absolutePath,
                        fontSize = 10.sp,
                        color = VerseColors.PcTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) closeSearch() }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.Search, "搜索", Modifier.size(19.dp), tint = VerseColors.PcTextSecondary)
                }
                FmMenu(
                    sort = sort,
                    showHidden = showHidden,
                    onSort = { next ->
                        sort = next
                        prefs.saveSort(next)
                    },
                    onToggleHidden = {
                        showHidden = !showHidden
                        prefs.showHidden = showHidden
                    },
                    onNewFile = { dialog = FmAction.NewEntry(file = true) },
                    onNewFolder = { dialog = FmAction.NewEntry(file = false) },
                    onImportFiles = {
                        runCatching { importFilesLauncher.launch(arrayOf("*/*")) }
                            .onFailure { toast(context, "无法打开系统选择器：${it.message}") }
                    },
                    onImportDir = {
                        runCatching { importDirLauncher.launch(null) }
                            .onFailure { toast(context, "无法打开系统选择器：${it.message}") }
                    },
                    onOpenOther = { openFolderWithOtherApp(context, current) },
                    onTrash = { showTrash = true },
                    onJump = { dialog = FmAction.Jump },
                    onRefresh = { refresh() }
                )
            }

            // 搜索栏
            if (searchOpen) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = searchText,
                        onValueChange = { searchText = it },
                        singleLine = true,
                        placeholder = { Text("在当前目录及子目录搜索", fontSize = 12.sp) },
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    FmChip(if (searchMatchCase) "区分大小写" else "忽略大小写", active = searchMatchCase) {
                        searchMatchCase = !searchMatchCase
                    }
                    FmChip("搜索", active = true) { startSearch() }
                    if (searchResults != null) {
                        FmChip("退出搜索") { closeSearch() }
                    }
                }
            }

            // 操作条
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selecting) {
                    Text(
                        "已选 ${selection.size} 项",
                        fontSize = 12.sp,
                        color = VerseColors.PcAccent,
                        modifier = Modifier.padding(end = 4.dp)
                    )
                    FmChip("全选") { selection = entries.map { it.absolutePath }.toSet() }
                    FmChip("清空") { selection = emptySet(); rangeAnchor = null }
                    FmChip("区间", active = rangeAnchor != null) {
                        rangeAnchor = if (rangeAnchor == null) entries.firstOrNull { it.absolutePath in selection }?.absolutePath
                        else null
                    }
                    FmChip("复制") {
                        clip = FmClip(selectedFiles, move = false)
                        selecting = false
                        selection = emptySet()
                        toast(context, "已复制到剪贴板")
                    }
                    FmChip("剪切") {
                        clip = FmClip(selectedFiles, move = true)
                        selecting = false
                        selection = emptySet()
                        toast(context, "已剪切到剪贴板")
                    }
                    FmChip("删除", color = VerseColors.PcRed) { dialog = FmAction.Delete(selectedFiles) }
                    FmChip("压缩") { dialog = FmAction.Compress(selectedFiles) }
                    FmChip("分享") { share(selectedFiles) }
                    FmChip("完成") {
                        selecting = false
                        selection = emptySet()
                        rangeAnchor = null
                    }
                } else {
                    FmChip("新建文件夹") { dialog = FmAction.NewEntry(file = false) }
                    FmChip("新建文件") { dialog = FmAction.NewEntry(file = true) }
                    if (clip != null) {
                        FmChip(if (clip!!.move) "移动到这里" else "复制到这里", active = true) {
                            val item = clip ?: return@FmChip
                            val conflicts = item.files.count { File(current, it.name).exists() }
                            if (conflicts > 0) dialog = FmAction.Conflict(item, current, conflicts)
                            else performTransfer(if (item.move) "移动" else "复制", item, current, FmConflictChoice.SKIP)
                        }
                    }
                    FmChip("选择") {
                        selecting = true
                        selection = emptySet()
                    }
                    FmChip("导入") {
                        runCatching { importFilesLauncher.launch(arrayOf("*/*")) }
                            .onFailure { toast(context, "无法打开系统选择器：${it.message}") }
                    }
                    FmChip("刷新") { refresh() }
                }
            }

            Spacer(Modifier.height(6.dp))

            // 列表
            val list: List<File> = searchResults ?: entries
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    if (list.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = when {
                                        searching -> "正在搜索…"
                                        searchResults != null -> "没有匹配的结果"
                                        else -> "空目录"
                                    },
                                    fontSize = 12.sp,
                                    color = VerseColors.PcTextMuted
                                )
                            }
                        }
                    }
                    items(list, key = { it.absolutePath }) { entry ->
                        val checked = entry.absolutePath in selection
                        FmRow(
                            entry = entry,
                            checked = checked,
                            selecting = selecting,
                            showPath = searchResults != null,
                            onClick = {
                                when {
                                    selecting && rangeAnchor != null -> selectRangeTo(entry)
                                    selecting -> toggleSelect(entry)
                                    else -> openEntry(entry)
                                }
                            },
                            onLongClick = {
                                if (!selecting) {
                                    selecting = true
                                    selection = setOf(entry.absolutePath)
                                } else {
                                    toggleSelect(entry)
                                }
                            },
                            onRename = { dialog = FmAction.Rename(entry) },
                            onCopy = { clip = FmClip(listOf(entry), move = false); toast(context, "已复制") },
                            onCut = { clip = FmClip(listOf(entry), move = true); toast(context, "已剪切") },
                            onDelete = { dialog = FmAction.Delete(listOf(entry)) },
                            onExtract = if (FmArchive.isArchive(entry)) {
                                { dialog = FmAction.Extract(entry) }
                            } else null,
                            onCompress = { dialog = FmAction.Compress(listOf(entry)) },
                            onEdit = if (FmIo.isProbablyText(entry)) {
                                { editing = entry }
                            } else null,
                            onShare = { share(listOf(entry)) },
                            onProperties = { dialog = FmAction.Properties(entry) }
                        )
                    }
                }
            }

            // 底部状态
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val folders = list.count { it.isDirectory }
                val files = list.size - folders
                Text(
                    text = "${folders} 个文件夹 · ${files} 个文件",
                    fontSize = 11.sp,
                    color = VerseColors.PcTextMuted
                )
                if (searchResults != null) {
                    Spacer(Modifier.width(10.dp))
                    Text("搜索结果 ${list.size} 项", fontSize = 11.sp, color = VerseColors.PcAccent)
                }
                Spacer(Modifier.weight(1f))
                clip?.let { item ->
                    Text(
                        text = "剪贴板：${item.files.size} 项（${if (item.move) "移动" else "复制"}）",
                        fontSize = 11.sp,
                        color = VerseColors.PcAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "取消",
                        fontSize = 11.sp,
                        color = VerseColors.PcTextMuted,
                        modifier = Modifier.clickable { clip = null }.padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }

            // 进度条（自绘，避免不同 Material3 版本的进度条 API 差异）
            busy?.let { task ->
                Spacer(Modifier.height(4.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(task.label, fontSize = 11.sp, color = VerseColors.PcAccent)
                        Spacer(Modifier.width(8.dp))
                        Text(task.detail, fontSize = 10.sp, color = VerseColors.PcTextMuted, maxLines = 1)
                    }
                    Spacer(Modifier.height(3.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(VerseColors.PcBgTertiary)
                    ) {
                        val fraction = task.progress
                        if (fraction == null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.35f)
                                    .height(3.dp)
                                    .background(VerseColors.PcAccent)
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                                    .height(3.dp)
                                    .background(VerseColors.PcAccent)
                            )
                        }
                    }
                }
            }
        }

        // 子页面覆盖在文件列表之上，保留返回栈
        editing?.let { file ->
            FmEditor(file = file, onClose = { editing = null; refresh() })
        }
        if (showTrash) {
            FmTrashPage(onClose = { showTrash = false; refresh() })
        }
    }

    // ── 弹窗 ──
    when (val action = dialog) {
        null -> Unit

        is FmAction.NewEntry -> FmNameDialog(
            title = if (action.file) "新建文件" else "新建文件夹",
            initial = "",
            confirmText = "创建",
            onDismiss = { dialog = null }
        ) { name ->
            dialog = null
            perform(if (action.file) "新建文件" else "新建文件夹") {
                FmIo.validateName(name)?.let { return@perform it }
                val target = File(current, name)
                if (target.exists()) return@perform "同名文件已存在"
                if (action.file) {
                    runCatching {
                        target.parentFile?.mkdirs()
                        target.createNewFile()
                    }.exceptionOrNull()?.message.also { if (it == null) editing = target }
                } else {
                    if (target.mkdirs()) null else "创建失败，目录可能不可写"
                }
            }
        }

        is FmAction.Rename -> FmNameDialog(
            title = "重命名",
            initial = action.file.name,
            confirmText = "重命名",
            onDismiss = { dialog = null }
        ) { name ->
            dialog = null
            perform("重命名") {
                FmIo.validateName(name)?.let { return@perform it }
                if (name == action.file.name) return@perform null
                val parent = action.file.parentFile ?: return@perform "找不到上级目录"
                val target = File(parent, name)
                if (target.exists()) return@perform "同名文件已存在"
                if (action.file.renameTo(target)) null else "重命名失败，文件可能被占用"
            }
        }

        is FmAction.Delete -> FmDeleteDialog(
            files = action.files,
            onDismiss = { dialog = null },
            onTrash = {
                dialog = null
                val files = action.files
                perform("移到回收站") { trash.put(files) }
            },
            onPermanent = {
                dialog = null
                val files = action.files
                perform("删除") {
                    var error: String? = null
                    files.forEach { FmIo.delete(it)?.let { message -> error = message } }
                    error
                }
            }
        )

        is FmAction.Conflict -> FmConflictDialog(
            count = action.count,
            onDismiss = { dialog = null },
            onChoose = { mode ->
                dialog = null
                performTransfer(if (action.clip.move) "移动" else "复制", action.clip, action.dir, mode)
            }
        )

        is FmAction.Compress -> FmCompressDialog(
            sources = action.sources,
            currentDir = current,
            onDismiss = { dialog = null },
            onConfirm = { target, format, level, password ->
                dialog = null
                val sources = action.sources
                scope.launch {
                    val total = withContext(Dispatchers.IO) { sources.sumOf { FmIo.size(it) } }
                    busy = FmBusy("压缩中", 0f, "0%")
                    val error = withContext(Dispatchers.IO) {
                        runCatching {
                            FmArchive.compress(sources, target, format, level, password) { progress ->
                                busy = FmBusy(
                                    "压缩中",
                                    progress,
                                    "${(progress * 100).toInt()}% · ${FmIo.formatBytes(total)}"
                                )
                            }
                        }.exceptionOrNull()?.message
                    }
                    busy = null
                    refresh()
                    if (error == null) toast(context, "压缩完成：${target.name}") else toast(context, "压缩失败：$error")
                }
            }
        )

        is FmAction.Extract -> FmExtractDialog(
            archive = action.file,
            currentDir = current,
            onDismiss = { dialog = null },
            onConfirm = { destDir, password ->
                dialog = null
                val file = action.file
                scope.launch {
                    busy = FmBusy("解压中", 0f, file.name)
                    val error = withContext(Dispatchers.IO) {
                        runCatching {
                            FmArchive.extract(file, destDir, password) { progress ->
                                busy = FmBusy("解压中", progress, "${(progress * 100).toInt()}% · ${file.name}")
                            }
                        }.exceptionOrNull()?.message
                    }
                    busy = null
                    refresh()
                    if (error == null) toast(context, "解压完成") else toast(context, "解压失败：$error")
                }
            }
        )

        is FmAction.Properties -> FmPropertiesDialog(action.file, onDismiss = { dialog = null })

        FmAction.Jump -> FmJumpDialog(
            initial = current.absolutePath,
            onDismiss = { dialog = null },
            onConfirm = { path ->
                dialog = null
                val target = File(path.trim())
                when {
                    !target.isDirectory -> toast(context, "目录不存在")
                    !FmIo.contains(ceiling, target) -> toast(context, "超出可访问范围（最上层：${ceiling.absolutePath}）")
                    else -> navigate(target)
                }
            }
        )
    }
}

/* ─────────────────────────── 弹窗模型 ─────────────────────────── */

private sealed interface FmAction {
    data class NewEntry(val file: Boolean) : FmAction
    data class Rename(val file: File) : FmAction
    data class Delete(val files: List<File>) : FmAction
    data class Conflict(val clip: FmClip, val dir: File, val count: Int) : FmAction
    data class Compress(val sources: List<File>) : FmAction
    data class Extract(val file: File) : FmAction
    data class Properties(val file: File) : FmAction
    data object Jump : FmAction
}

/* ─────────────────────────── 组件 ─────────────────────────── */

@Composable
private fun FmChip(
    text: String,
    active: Boolean = false,
    color: androidx.compose.ui.graphics.Color = VerseColors.PcTextSecondary,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) VerseColors.PcAccent.copy(alpha = 0.16f) else VerseColors.PcBgTertiary)
            .border(
                1.dp,
                if (active) VerseColors.PcAccent else VerseColors.PcBorder,
                RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(text, fontSize = 11.sp, color = if (active) VerseColors.PcAccent else color)
    }
}

@Composable
private fun FmMenu(
    sort: FmSort,
    showHidden: Boolean,
    onSort: (FmSort) -> Unit,
    onToggleHidden: () -> Unit,
    onNewFile: () -> Unit,
    onNewFolder: () -> Unit,
    onImportFiles: () -> Unit,
    onImportDir: () -> Unit,
    onOpenOther: () -> Unit,
    onTrash: () -> Unit,
    onJump: () -> Unit,
    onRefresh: () -> Unit
) {
    var open by remember { mutableStateOf(false) }
    var sortOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Outlined.MoreVert, "更多", Modifier.size(19.dp), tint = VerseColors.PcTextSecondary)
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = VerseColors.PcBgCard,
            border = androidx.compose.foundation.BorderStroke(1.dp, VerseColors.PcBorder)
        ) {
            Box {
                DropdownMenuItem(
                    text = { Text("排序：${sort.field.label}${if (sort.ascending) " ↑" else " ↓"}", fontSize = 13.sp) },
                    onClick = { sortOpen = true }
                )
                DropdownMenu(
                    expanded = sortOpen,
                    onDismissRequest = { sortOpen = false },
                    containerColor = VerseColors.PcBgCard,
                    border = androidx.compose.foundation.BorderStroke(1.dp, VerseColors.PcBorder)
                ) {
                    for (field in FmSortField.entries) {
                        DropdownMenuItem(
                            text = { Text(field.label, fontSize = 13.sp) },
                            onClick = {
                                onSort(sort.copy(field = field))
                                sortOpen = false
                                open = false
                            }
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 3.dp))
                    DropdownMenuItem(
                        text = { Text(if (sort.ascending) "升序" else "降序", fontSize = 13.sp) },
                        onClick = { onSort(sort.copy(ascending = !sort.ascending)); sortOpen = false; open = false }
                    )
                    DropdownMenuItem(
                        text = { Text(if (sort.folderFirst) "文件夹优先：开" else "文件夹优先：关", fontSize = 13.sp) },
                        onClick = { onSort(sort.copy(folderFirst = !sort.folderFirst)); sortOpen = false; open = false }
                    )
                }
            }
            DropdownMenuItem(
                text = { Text(if (showHidden) "隐藏文件：显示" else "隐藏文件：不显示", fontSize = 13.sp) },
                onClick = { onToggleHidden(); open = false }
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 3.dp))
            DropdownMenuItem(text = { Text("新建文件", fontSize = 13.sp) }, onClick = { onNewFile(); open = false })
            DropdownMenuItem(text = { Text("新建文件夹", fontSize = 13.sp) }, onClick = { onNewFolder(); open = false })
            DropdownMenuItem(text = { Text("导入文件", fontSize = 13.sp) }, onClick = { onImportFiles(); open = false })
            DropdownMenuItem(text = { Text("导入文件夹", fontSize = 13.sp) }, onClick = { onImportDir(); open = false })
            HorizontalDivider(modifier = Modifier.padding(vertical = 3.dp))
            DropdownMenuItem(text = { Text("回收站", fontSize = 13.sp) }, onClick = { onTrash(); open = false })
            DropdownMenuItem(text = { Text("跳转到路径", fontSize = 13.sp) }, onClick = { onJump(); open = false })
            DropdownMenuItem(text = { Text("用其他应用浏览", fontSize = 13.sp) }, onClick = { onOpenOther(); open = false })
            DropdownMenuItem(text = { Text("刷新", fontSize = 13.sp) }, onClick = { onRefresh(); open = false })
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FmRow(
    entry: File,
    checked: Boolean,
    selecting: Boolean,
    showPath: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onRename: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onDelete: () -> Unit,
    onExtract: (() -> Unit)?,
    onCompress: () -> Unit,
    onEdit: (() -> Unit)?,
    onShare: () -> Unit,
    onProperties: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (checked) VerseColors.PcAccent.copy(alpha = 0.12f) else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 6.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selecting) {
            Box(
                modifier = Modifier
                    .size(15.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (checked) VerseColors.PcAccent else androidx.compose.ui.graphics.Color.Transparent)
                    .border(1.dp, if (checked) VerseColors.PcAccent else VerseColors.PcBorder, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (checked) {
                    // 用矢量勾代替字符「✓」：中文字体里该字形基线偏下、视觉重心落在右下角，
                    // 直接塞进小方框会明显不居中
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(11.dp),
                        tint = VerseColors.PcAccentText
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
        }
        Icon(
            imageVector = if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.InsertDriveFile,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = if (entry.isDirectory) VerseColors.PcAccent else VerseColors.PcTextMuted
        )
        Spacer(Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.name,
                fontSize = 13.sp,
                color = VerseColors.PcTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = buildString {
                    if (entry.isDirectory) append("文件夹") else append(FmIo.formatBytes(entry.length()))
                    append(" · ")
                    append(FmIo.formatTime(entry.lastModified()))
                    if (showPath) {
                        append(" · ")
                        append(entry.parentFile?.absolutePath ?: "")
                    }
                },
                fontSize = 10.sp,
                color = VerseColors.PcTextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!selecting) {
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Outlined.MoreVert, "更多操作", Modifier.size(17.dp), tint = VerseColors.PcTextMuted)
                }
                DropdownMenu(
                    expanded = menu,
                    onDismissRequest = { menu = false },
                    containerColor = VerseColors.PcBgCard,
                    border = androidx.compose.foundation.BorderStroke(1.dp, VerseColors.PcBorder)
                ) {
                    if (onEdit != null) {
                        FmMenuItem("编辑文本", Icons.Outlined.Edit) { menu = false; onEdit() }
                    }
                    if (entry.isFile) {
                        FmMenuItem("分享", Icons.Outlined.Share) { menu = false; onShare() }
                    }
                    if (onExtract != null) {
                        FmMenuItem("解压", Icons.Outlined.FolderZip) { menu = false; onExtract() }
                    }
                    FmMenuItem("压缩", Icons.Outlined.FolderZip) { menu = false; onCompress() }
                    FmMenuItem("属性", Icons.Outlined.Info) { menu = false; onProperties() }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 3.dp))
                    FmMenuItem("重命名", Icons.Outlined.DriveFileRenameOutline) { menu = false; onRename() }
                    FmMenuItem("复制", Icons.Outlined.ContentCopy) { menu = false; onCopy() }
                    FmMenuItem("剪切", Icons.Outlined.ContentCut) { menu = false; onCut() }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 3.dp))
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

/* ─────────────────────────── 各类弹窗 ─────────────────────────── */

@Composable
private fun FmNameDialog(
    title: String,
    initial: String,
    confirmText: String,
    onDismiss: () -> Unit = {},
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VerseColors.PcBgCard,
        titleContentColor = VerseColors.PcTextPrimary,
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
                enabled = text.isNotBlank(),
                onClick = { onConfirm(text.trim()) }
            ) { Text(confirmText) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
