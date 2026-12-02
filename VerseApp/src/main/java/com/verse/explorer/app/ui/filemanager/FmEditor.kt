package com.verse.explorer.app.ui.filemanager

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Redo
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verse.explorer.app.ui.VerseLogger
import com.verse.explorer.app.ui.theme.VerseColors
import com.verse.explorer.app.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private const val MAX_EDIT_BYTES = 4L * 1024 * 1024

/**
 * 内置文本编辑器（整页）。
 *
 * 功能对齐 ZL2 的编辑器：行号、自动换行、字号、只读保护、搜索（大小写/正则/全词）、
 * 替换与全部替换、跳转行、撤销/重做、未保存退出确认。
 * 没有做语法高亮与代码补全 —— 那需要完整的词法分析与补全引擎，对改配置/看日志帮助有限。
 */
@Composable
internal fun FmEditor(file: File, onClose: () -> Unit) {

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { FmPrefs(context) }

    var value by remember { mutableStateOf(TextFieldValue("")) }
    var saved by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var readOnly by remember { mutableStateOf(false) }
    var tooLarge by remember { mutableStateOf(false) }

    var wrap by remember { mutableStateOf(prefs.editorWrap) }
    var lineNumbers by remember { mutableStateOf(prefs.editorLineNumbers) }
    var fontSize by remember { mutableIntStateOf(prefs.editorFontSize) }

    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var matchCase by remember { mutableStateOf(false) }
    var wholeWord by remember { mutableStateOf(false) }
    var regex by remember { mutableStateOf(false) }
    var searchStatus by remember { mutableStateOf("") }

    var gotoOpen by remember { mutableStateOf(false) }
    var exitAsk by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    // 保存完成后再关闭：写入是异步的，直接 onClose() 会把协程所在的 scope 一起销毁
    var closeAfterSave by remember { mutableStateOf(false) }

    // 撤销/重做：存 (文本, 选区)，最多 80 步
    val undoStack = remember { mutableStateListOf<Pair<String, TextRange>>() }
    val redoStack = remember { mutableStateListOf<Pair<String, TextRange>>() }
    var lastPushAt by remember { mutableStateOf(0L) }

    LaunchedEffect(file) {
        val (text, isLarge) = withContext(Dispatchers.IO) {
            val length = runCatching { file.length() }.getOrDefault(0L)
            if (length > MAX_EDIT_BYTES) {
                "" to true
            } else {
                runCatching { file.readText() }.getOrElse { "（读取失败：${it.message}）" } to false
            }
        }
        value = TextFieldValue(text)
        saved = text
        tooLarge = isLarge
        readOnly = isLarge || !file.canWrite()
        loading = false
    }

    val dirty = !loading && !tooLarge && value.text != saved

    fun doSave() {
        if (readOnly || tooLarge || saving) return
        val snapshot = value.text
        scope.launch {
            saving = true
            val error = withContext(Dispatchers.IO) {
                runCatching { file.writeText(snapshot) }.exceptionOrNull()?.message
            }
            saving = false
            if (error == null) {
                saved = snapshot
                toast(context, "已保存")
                if (closeAfterSave) {
                    closeAfterSave = false
                    onClose()
                }
            } else {
                closeAfterSave = false
                toast(context, "保存失败：$error")
            }
        }
    }

    fun requestClose() {
        if (dirty) exitAsk = true else onClose()
    }

    BackHandler { requestClose() }

    fun pushUndo(previous: TextFieldValue) {
        val now = System.currentTimeMillis()
        if (now - lastPushAt < 700 && undoStack.isNotEmpty()) {
            lastPushAt = now
            return
        }
        lastPushAt = now
        if (undoStack.size >= 80) undoStack.removeAt(0)
        undoStack.add(previous.text to previous.selection)
        redoStack.clear()
    }

    fun findStart(from: Int): Int {
        val text = value.text
        if (query.isEmpty()) return -1
        return runCatching {
            if (regex) {
                val options = if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
                val pattern = if (wholeWord) "\\b(?:$query)\\b" else query
                Regex(pattern, options).find(text, from.coerceIn(0, text.length))?.range?.first ?: -1
            } else {
                text.indexOf(query, from.coerceIn(0, text.length), ignoreCase = !matchCase)
            }
        }.getOrElse { -1 }
    }

    fun findNext() {
        if (query.isEmpty()) return
        val text = value.text
        var start = value.selection.end
        if (start >= text.length) start = 0
        var index = findStart(start)
        if (index < 0 && start > 0) index = findStart(0)
        if (index < 0) {
            searchStatus = "没有匹配"
            return
        }
        val length = if (regex) {
            runCatching {
                val options = if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
                val pattern = if (wholeWord) "\\b(?:$query)\\b" else query
                Regex(pattern, options).find(text, index)?.value?.length ?: query.length
            }.getOrDefault(query.length)
        } else {
            query.length
        }
        value = value.copy(selection = TextRange(index, index + length))
        searchStatus = "匹配于 ${text.substring(0, index).count { it == '\n' } + 1} 行"
    }

    fun replaceCurrent(all: Boolean) {
        if (query.isEmpty() || readOnly) return
        val text = value.text
        val (result, count) = runCatching {
            if (regex) {
                val options = if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE)
                val pattern = if (wholeWord) "\\b(?:$query)\\b" else query
                val compiled = Regex(pattern, options)
                if (all) {
                    compiled.replace(text, replaceText) to compiled.findAll(text).count()
                } else {
                    val match = compiled.find(text, value.selection.start)
                    if (match == null) text to 0 else {
                        text.replaceRange(match.range, replaceText) to 1
                    }
                }
            } else {
                if (all) {
                    var count = 0
                    var cursor = 0
                    val builder = StringBuilder()
                    while (true) {
                        val index = text.indexOf(query, cursor, ignoreCase = !matchCase)
                        if (index < 0) {
                            builder.append(text, cursor, text.length)
                            break
                        }
                        builder.append(text, cursor, index).append(replaceText)
                        cursor = index + query.length
                        count++
                    }
                    builder.toString() to count
                } else {
                    val index = text.indexOf(query, value.selection.start, ignoreCase = !matchCase)
                    if (index < 0) text to 0 else {
                        text.replaceRange(index, index + query.length, replaceText) to 1
                    }
                }
            }
        }.getOrElse { searchStatus = "替换出错：${it.message}"; return }

        if (count == 0) {
            searchStatus = "没有可替换的匹配"
            return
        }
        pushUndo(value)
        value = TextFieldValue(result, selection = TextRange(0))
        searchStatus = "已替换 $count 处"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VerseColors.PcBgPrimary)
            .imePadding()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        // ── 顶部栏 ──
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { requestClose() }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Outlined.ArrowBack, "返回", Modifier.size(20.dp), tint = VerseColors.PcTextPrimary)
            }
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = file.name,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VerseColors.PcTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (dirty) {
                        Spacer(Modifier.width(6.dp))
                        Text("●", fontSize = 10.sp, color = VerseColors.PcOrange)
                    }
                }
                Text(
                    text = buildString {
                        append(FmIo.formatBytes(file.length()))
                        append(" · ")
                        append(if (readOnly) "只读" else "可编辑")
                        if (value.text.isNotEmpty()) {
                            append(" · ")
                            append(value.text.count { it == '\n' } + 1)
                            append(" 行")
                        }
                    },
                    fontSize = 10.sp,
                    color = VerseColors.PcTextMuted,
                    maxLines = 1
                )
            }
            EditorChip("撤销", enabled = undoStack.isNotEmpty()) {
                val last = undoStack.removeAt(undoStack.lastIndex)
                redoStack.add(value.text to value.selection)
                value = TextFieldValue(last.first, selection = last.second)
            }
            EditorChip("重做", enabled = redoStack.isNotEmpty()) {
                val last = redoStack.removeAt(redoStack.lastIndex)
                undoStack.add(value.text to value.selection)
                value = TextFieldValue(last.first, selection = last.second)
            }
            EditorChip("查找", active = searchOpen) { searchOpen = !searchOpen }
            EditorChip("跳转") { gotoOpen = true }
            EditorChip(if (wrap) "换行:开" else "换行:关") {
                wrap = !wrap
                prefs.editorWrap = wrap
            }
            EditorChip(if (lineNumbers) "行号:开" else "行号:关") {
                lineNumbers = !lineNumbers
                prefs.editorLineNumbers = lineNumbers
            }
            EditorChip("-") {
                if (fontSize > 9) {
                    fontSize--
                    prefs.editorFontSize = fontSize
                }
            }
            Text("$fontSize", fontSize = 11.sp, color = VerseColors.PcTextMuted)
            EditorChip("+") {
                if (fontSize < 22) {
                    fontSize++
                    prefs.editorFontSize = fontSize
                }
            }
            Spacer(Modifier.width(6.dp))
            IconButton(onClick = { doSave() }, enabled = !readOnly && !tooLarge, modifier = Modifier.size(34.dp)) {
                Icon(
                    Icons.Outlined.Save,
                    "保存",
                    Modifier.size(19.dp),
                    tint = if (!readOnly && !tooLarge) VerseColors.PcAccent else VerseColors.PcTextMuted
                )
            }
        }

        // ── 查找替换 ──
        if (searchOpen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(VerseColors.PcBgCard)
                    .border(1.dp, VerseColors.PcBorder, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text("查找", fontSize = 10.sp) },
                    textStyle = TextStyle(fontSize = 12.sp),
                    modifier = Modifier.width(180.dp)
                )
                OutlinedTextField(
                    value = replaceText,
                    onValueChange = { replaceText = it },
                    singleLine = true,
                    label = { Text("替换为", fontSize = 10.sp) },
                    textStyle = TextStyle(fontSize = 12.sp),
                    modifier = Modifier.width(180.dp)
                )
                EditorChip(if (matchCase) "Aa" else "aa", active = matchCase) { matchCase = !matchCase }
                EditorChip("全词", active = wholeWord) { wholeWord = !wholeWord }
                EditorChip("正则", active = regex) { regex = !regex }
                TextButton(onClick = { findNext() }) { Text("下一个", fontSize = 12.sp) }
                TextButton(onClick = { replaceCurrent(false) }) { Text("替换", fontSize = 12.sp) }
                TextButton(onClick = { replaceCurrent(true) }) { Text("全部替换", fontSize = 12.sp) }
                if (searchStatus.isNotEmpty()) {
                    Text(searchStatus, fontSize = 11.sp, color = VerseColors.PcTextMuted)
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // ── 编辑区 ──
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(10.dp))
                .background(VerseColors.PcBgCard)
                .border(1.dp, VerseColors.PcBorder, RoundedCornerShape(10.dp))
        ) {
            when {
                loading -> CenterHint("正在读取…")
                tooLarge -> CenterHint("文件超过 ${FmIo.formatBytes(MAX_EDIT_BYTES)}，只能查看不能编辑")
                else -> {
                    val vertical = rememberScrollState()
                    val horizontal = rememberScrollState()
                    // 关掉自动换行时按最长一行估算宽度，让编辑区横向滚动（BasicTextField 没有 softWrap 开关）
                    val longestLine = value.text.lineSequence().maxOfOrNull { it.length } ?: 0
                    val noWrapWidth = (longestLine * fontSize * 0.62f).coerceIn(360f, 8000f).dp
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(vertical)
                            .padding(10.dp)
                    ) {
                        // 自动换行开启时，一个逻辑行会折成多个视觉行，行号必然错位，
                        // 这种情况下直接不画行号（ZL2 是靠排版引擎逐行测量，代价太大）
                        if (lineNumbers && !wrap) {
                            Column {
                                val lineCount = value.text.count { it == '\n' } + 1
                                for (i in 1..lineCount) {
                                    Text(
                                        text = i.toString(),
                                        style = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = fontSize.sp,
                                            lineHeight = (fontSize + 7).sp,
                                            color = VerseColors.PcTextMuted
                                        ),
                                        maxLines = 1
                                    )
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .then(if (wrap) Modifier else Modifier.horizontalScroll(horizontal))
                        ) {
                            BasicTextField(
                                value = value,
                                onValueChange = { next ->
                                    if (readOnly) return@BasicTextField
                                    pushUndo(value)
                                    value = next
                                },
                                readOnly = readOnly,
                                textStyle = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = fontSize.sp,
                                    lineHeight = (fontSize + 7).sp,
                                    color = VerseColors.PcTextPrimary
                                ),
                                cursorBrush = SolidColor(VerseColors.PcAccent),
                                modifier = if (wrap) {
                                    Modifier.fillMaxWidth()
                                } else {
                                    Modifier.width(noWrapWidth)
                                }
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (dirty) "有未保存的修改" else "已保存",
                fontSize = 11.sp,
                color = if (dirty) VerseColors.PcOrange else VerseColors.PcTextMuted
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "行 ${value.text.substring(0, value.selection.start.coerceIn(0, value.text.length)).count { it == '\n' } + 1}，列 ${
                    value.text.substring(0, value.selection.start.coerceIn(0, value.text.length))
                        .substringAfterLast('\n').length + 1
                }",
                fontSize = 11.sp,
                color = VerseColors.PcTextMuted
            )
        }
    }

    if (gotoOpen) {
        var input by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { gotoOpen = false },
            containerColor = VerseColors.PcBgCard,
            titleContentColor = VerseColors.PcTextPrimary,
            title = { Text("跳转到行") },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter { ch -> ch.isDigit() }.take(7) },
                    singleLine = true,
                    label = { Text("行号（1 - ${value.text.count { it == '\n' } + 1}）") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val line = input.toIntOrNull()
                    val lines = value.text.split('\n')
                    if (line == null || line < 1 || line > lines.size) {
                        toast(context, "行号超出范围")
                    } else {
                        var offset = 0
                        for (i in 0 until line - 1) offset += lines[i].length + 1
                        value = value.copy(selection = TextRange(offset))
                        gotoOpen = false
                    }
                }) { Text("跳转") }
            },
            dismissButton = { TextButton(onClick = { gotoOpen = false }) { Text("取消") } }
        )
    }

    if (exitAsk) {
        AlertDialog(
            onDismissRequest = { exitAsk = false },
            containerColor = VerseColors.PcBgCard,
            titleContentColor = VerseColors.PcTextPrimary,
            title = { Text("未保存的修改") },
            text = { Text("「${file.name}」已修改，要保存后退出吗？", fontSize = 13.sp, color = VerseColors.PcTextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    exitAsk = false
                    closeAfterSave = true
                    doSave()
                }) { Text("保存并退出") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { exitAsk = false; onClose() }) {
                        Text("放弃修改", color = VerseColors.PcRed)
                    }
                    TextButton(onClick = { exitAsk = false }) { Text("取消") }
                }
            }
        )
    }
}

@Composable
private fun EditorChip(text: String, active: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .padding(horizontal = 3.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (active) VerseColors.PcAccent.copy(alpha = 0.18f) else VerseColors.PcBgTertiary)
            .border(
                1.dp,
                if (active) VerseColors.PcAccent else VerseColors.PcBorder,
                RoundedCornerShape(7.dp)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            color = when {
                !enabled -> VerseColors.PcTextMuted.copy(alpha = 0.5f)
                active -> VerseColors.PcAccent
                else -> VerseColors.PcTextSecondary
            }
        )
    }
}

@Composable
private fun CenterHint(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 12.sp, color = VerseColors.PcTextMuted)
    }
}
