package com.verse.explorer.app.ui.filemanager

import android.content.Context
import com.verse.explorer.app.ui.VerseLogger
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

/* ─────────────────────────── 排序与偏好 ─────────────────────────── */

internal enum class FmSortField(val label: String, val storage: String) {
    NAME("名称", "name"),
    SIZE("大小", "size"),
    MODIFIED("修改时间", "modified");

    companion object {
        fun from(value: String?): FmSortField =
            entries.firstOrNull { it.storage == value } ?: NAME
    }
}

internal data class FmSort(
    val field: FmSortField = FmSortField.NAME,
    val ascending: Boolean = true,
    val folderFirst: Boolean = true
)

/** 文件管理器的持久化偏好。单独一份 prefs，不混进业务设置键。 */
internal class FmPrefs(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("verse_file_manager", Context.MODE_PRIVATE)

    var showHidden: Boolean
        get() = sp.getBoolean("show_hidden", false)
        set(value) = sp.edit().putBoolean("show_hidden", value).apply()

    var sortField: FmSortField
        get() = FmSortField.from(sp.getString("sort_field", null))
        set(value) = sp.edit().putString("sort_field", value.storage).apply()

    var sortAscending: Boolean
        get() = sp.getBoolean("sort_ascending", true)
        set(value) = sp.edit().putBoolean("sort_ascending", value).apply()

    var folderFirst: Boolean
        get() = sp.getBoolean("folder_first", true)
        set(value) = sp.edit().putBoolean("folder_first", value).apply()

    var editorWrap: Boolean
        get() = sp.getBoolean("editor_wrap", false)
        set(value) = sp.edit().putBoolean("editor_wrap", value).apply()

    var editorLineNumbers: Boolean
        get() = sp.getBoolean("editor_line_number", true)
        set(value) = sp.edit().putBoolean("editor_line_number", value).apply()

    var editorFontSize: Int
        get() = sp.getInt("editor_font_size", 12)
        set(value) = sp.edit().putInt("editor_font_size", value).apply()

    fun sort(): FmSort = FmSort(sortField, sortAscending, folderFirst)

    fun saveSort(sort: FmSort) {
        sortField = sort.field
        sortAscending = sort.ascending
        folderFirst = sort.folderFirst
    }
}

/* ─────────────────────────── 基础 IO ─────────────────────────── */

internal object FmIo {

    private val TIME_FORMAT = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1L shl 40 -> String.format(Locale.US, "%.1f TB", bytes.toDouble() / (1L shl 40))
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", bytes.toDouble() / (1L shl 30))
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1L shl 20))
        bytes >= 1L shl 10 -> String.format(Locale.US, "%.1f KB", bytes.toDouble() / (1L shl 10))
        else -> "$bytes B"
    }

    fun formatTime(millis: Long): String = TIME_FORMAT.format(Date(millis))

    fun formatSpeed(bytesPerSecond: Long): String = formatBytes(bytesPerSecond) + "/s"

    /** 列出目录并按偏好排序；无权限时返回空表 */
    fun list(dir: File, showHidden: Boolean, sort: FmSort): List<File> {
        val all = runCatching { dir.listFiles() }.getOrNull() ?: return emptyList()
        val visible = if (showHidden) all.asList() else all.filter { !it.name.startsWith(".") }
        // 大小排序要预先算一次，不能放进 comparator 里（会比较一次列一次目录）
        val sizes: Map<String, Long> = if (sort.field == FmSortField.SIZE) {
            visible.associate { it.absolutePath to (if (it.isDirectory) dirSizeShallow(it) else it.length()) }
        } else {
            emptyMap()
        }
        val comparator: Comparator<File> = when (sort.field) {
            FmSortField.NAME -> compareBy { it.name.lowercase(Locale.getDefault()) }
            FmSortField.SIZE -> compareBy { sizes[it.absolutePath] ?: 0L }
            FmSortField.MODIFIED -> compareBy { it.lastModified() }
        }
        val sorted = if (sort.ascending) visible.sortedWith(comparator) else visible.sortedWith(comparator.reversed())
        return if (sort.folderFirst) sorted.sortedBy { !it.isDirectory } else sorted
    }

    /** 目录大小（递归求和，失败项按 0 计）——只用于排序，浅尝辄止 */
    private fun dirSizeShallow(dir: File): Long =
        runCatching { dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L }.getOrDefault(0L)

    fun size(file: File): Long = runCatching {
        if (file.isDirectory) {
            file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        } else {
            file.length()
        }
    }.getOrDefault(0L)

    fun countEntries(file: File): Int = runCatching {
        if (file.isDirectory) file.walkTopDown().count() - 1 else 1
    }.getOrDefault(0)

    fun permissions(file: File): String = runCatching {
        val readable = if (file.canRead()) "r" else "-"
        val writable = if (file.canWrite()) "w" else "-"
        val executable = if (file.canExecute()) "x" else "-"
        "$readable$writable$executable"
    }.getOrDefault("---")

    /** 名称合法性校验，返回 null 表示可用 */
    fun validateName(name: String): String? = when {
        name.isBlank() -> "名称不能为空"
        name == "." || name == ".." -> "名称不合法"
        name.length > 128 -> "名称过长"
        name.any { it in "/\\:*?\"<>|\u0000" } -> "名称不能包含 / \\ : * ? \" < > |"
        else -> null
    }

    /** 目标目录下不重名的文件名：「a.txt」→「a (1).txt」 */
    fun uniqueName(dir: File, name: String): String {
        if (!File(dir, name).exists()) return name
        val dot = if (name.startsWith(".")) -1 else name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (index < 10000) {
            val candidate = "$base ($index)$ext"
            if (!File(dir, candidate).exists()) return candidate
            index++
        }
        return "$base-${System.currentTimeMillis()}$ext"
    }

    /** 把「源文件」复制到「目标完整路径」；onBytes 汇报已复制字节 */
    fun copyTo(src: File, dst: File, onBytes: (Long) -> Unit = {}) {
        if (src.isDirectory) {
            dst.mkdirs()
            src.listFiles()?.forEach { copyTo(it, File(dst, it.name), onBytes) }
            dst.setLastModified(src.lastModified())
        } else {
            dst.parentFile?.mkdirs()
            src.inputStream().use { input ->
                dst.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        onBytes(read.toLong())
                    }
                }
            }
            dst.setLastModified(src.lastModified())
        }
    }

    /**
     * 移动：先尝试 rename（同分区瞬时完成），失败则退回复制 + 删除（跨分区）。
     * 返回 null 表示成功，否则为失败原因。
     */
    fun moveTo(src: File, dst: File, onBytes: (Long) -> Unit = {}): String? {
        if (runCatching { src.renameTo(dst) }.getOrDefault(false)) return null
        runCatching { copyTo(src, dst, onBytes) }.exceptionOrNull()?.let { return it.message ?: "复制失败" }
        return if (src.deleteRecursively()) null else "已复制，但源文件删除失败"
    }

    /** 递归删除；返回 null 表示成功 */
    fun delete(file: File): String? = if (file.deleteRecursively()) null else "文件被占用或没有权限"

    /** 目录是否包含某条路径（含自身） */
    fun contains(parent: File, child: File): Boolean {
        val p = runCatching { parent.canonicalPath }.getOrElse { parent.absolutePath }
        val c = runCatching { child.canonicalPath }.getOrElse { child.absolutePath }
        return c == p || c.startsWith(p + File.separator)
    }

    /** 递归搜索；cancelled 返回 true 时提前结束 */
    fun search(
        root: File,
        keyword: String,
        matchCase: Boolean,
        cancelled: () -> Boolean,
        onFound: (File) -> Unit
    ) {
        if (keyword.isBlank()) return
        val needle = if (matchCase) keyword else keyword.lowercase(Locale.getDefault())
        var visited = 0
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            if (cancelled()) return
            val dir = stack.removeLast()
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                if (cancelled()) return
                val haystack = if (matchCase) child.name else child.name.lowercase(Locale.getDefault())
                if (haystack.contains(needle)) onFound(child)
                if (child.isDirectory) stack.addLast(child)
                if (++visited > 20000) return
            }
        }
    }

    private val TEXT_EXT = setOf(
        "txt", "json", "json5", "mcmeta", "cfg", "conf", "config", "toml", "properties",
        "yml", "yaml", "ini", "log", "sh", "bat", "xml", "csv", "md", "html", "htm",
        "js", "ts", "css", "java", "kt", "py", "lang", "mcfunction", "nbt.txt"
    )

    fun isProbablyText(file: File): Boolean {
        if (!file.isFile) return false
        val ext = file.extension.lowercase(Locale.US)
        if (ext in TEXT_EXT) return true
        if (file.length() == 0L) return true
        // 没有扩展名（如 options、servers）时嗅探前 4 KB 是否含 NUL
        return runCatching {
            file.inputStream().use { input ->
                val buffer = ByteArray(4096)
                val read = input.read(buffer)
                if (read <= 0) return@use true
                (0 until read).none { buffer[it] == 0.toByte() }
            }
        }.getOrDefault(false)
    }
}

/* ─────────────────────────── 压缩与解压 ─────────────────────────── */

internal enum class FmArchiveFormat(
    val label: String,
    val extension: String,
    val password: Boolean
) {
    ZIP("ZIP", "zip", true),
    SEVEN_Z("7Z", "7z", true),
    TAR_GZ("TAR.GZ", "tar.gz", false)
}

internal object FmArchive {

    private val ARCHIVE_EXT = setOf("zip", "7z", "tar", "gz", "tgz", "xz", "bz2", "jar")

    fun isArchive(file: File): Boolean {
        val name = file.name.lowercase(Locale.US)
        return file.isFile && ARCHIVE_EXT.any { name.endsWith(".$it") }
    }

    /** 解压后是否应放进独立文件夹（单层目录的包直接摊平） */
    fun defaultIndependentFolder(file: File): Boolean = true

    /**
     * 压缩。sources 为选中的文件/目录，target 为最终压缩包（含扩展名）。
     * 归档内路径相对 sources 的共同父目录，保持目录结构。
     */
    fun compress(
        sources: List<File>,
        target: File,
        format: FmArchiveFormat,
        level: Int,
        password: String?,
        onProgress: (Float) -> Unit
    ) {
        require(sources.isNotEmpty()) { "没有要压缩的内容" }
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        val base = commonParent(sources)
        val entries = ArrayList<Pair<File, String>>()
        for (source in sources) {
            val rel = source.absolutePath.removePrefix(base.absolutePath).trimStart(File.separatorChar)
            collect(source, rel, entries)
        }
        val total = entries.size.coerceAtLeast(1)
        var done = 0
        try {
            when (format) {
                FmArchiveFormat.ZIP -> {
                    val zip = if (password.isNullOrEmpty()) ZipFile(target) else ZipFile(target, password.toCharArray())
                    for ((file, rel) in entries) {
                        val params = ZipParameters().apply {
                            compressionMethod = CompressionMethod.DEFLATE
                            compressionLevel = levelEnum(level)
                            fileNameInZip = if (file.isDirectory) "$rel/" else rel
                            isEncryptFiles = file.isFile && !password.isNullOrEmpty()
                            if (isEncryptFiles) {
                                encryptionMethod = EncryptionMethod.AES
                                aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                            }
                        }
                        if (file.isDirectory) {
                            zip.addStream(java.io.ByteArrayInputStream(ByteArray(0)), params)
                        } else {
                            file.inputStream().use { zip.addStream(it, params) }
                        }
                        onProgress(++done / total.toFloat())
                    }
                }

                FmArchiveFormat.SEVEN_Z -> {
                    val sevenZ = if (password.isNullOrEmpty()) SevenZOutputFile(target)
                    else SevenZOutputFile(target, password.toCharArray())
                    sevenZ.use { out ->
                        for ((file, rel) in entries) {
                            val entry = out.createArchiveEntry(file, rel)
                            out.putArchiveEntry(entry)
                            if (file.isFile) file.inputStream().use { input -> out.write(input) }
                            out.closeArchiveEntry()
                            onProgress(++done / total.toFloat())
                        }
                        out.finish()
                    }
                }

                FmArchiveFormat.TAR_GZ -> {
                    GzipCompressorOutputStream(target.outputStream().buffered()).use { gzip ->
                        TarArchiveOutputStream(gzip).use { tar ->
                            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                            for ((file, rel) in entries) {
                                val entry = TarArchiveEntry(file, rel)
                                tar.putArchiveEntry(entry)
                                if (file.isFile) file.inputStream().use { input -> tar.write(input.readBytes()) }
                                tar.closeArchiveEntry()
                                onProgress(++done / total.toFloat())
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            runCatching { target.delete() }
            throw t
        }
        onProgress(1f)
    }

    private fun levelEnum(level: Int): CompressionLevel = when {
        level <= 3 -> CompressionLevel.FASTEST
        level <= 6 -> CompressionLevel.NORMAL
        level <= 8 -> CompressionLevel.FAST
        else -> CompressionLevel.MAXIMUM
    }

    private fun collect(file: File, rel: String, sink: MutableList<Pair<File, String>>) {
        sink.add(file to rel)
        if (file.isDirectory) {
            file.listFiles()?.forEach { child ->
                collect(child, "$rel/${child.name}", sink)
            }
        }
    }

    /** 所有选中项的共同父目录，作为归档内相对路径的基准 */
    private fun commonParent(sources: List<File>): File {
        var base = sources.first().absoluteFile.parentFile ?: sources.first()
        for (source in sources.drop(1)) {
            val parent = source.absoluteFile.parentFile ?: continue
            while (!FmIo.contains(base, parent)) {
                base = base.parentFile ?: break
            }
        }
        return base
    }

    /**
     * 解压。按扩展名分派；destDir 不存在会自动创建。
     * password 仅 ZIP / 7Z 有效；为空时按无密码读取。
     */
    fun extract(
        archive: File,
        destDir: File,
        password: String?,
        onProgress: (Float) -> Unit
    ) {
        destDir.mkdirs()
        val name = archive.name.lowercase(Locale.US)
        when {
            name.endsWith(".zip") || name.endsWith(".jar") -> extractZip(archive, destDir, password, onProgress)
            name.endsWith(".7z") -> extractSevenZ(archive, destDir, password, onProgress)
            name.endsWith(".tar.gz") || name.endsWith(".tgz") -> extractTar(
                GzipCompressorInputStream(archive.inputStream().buffered()), destDir, onProgress
            )
            name.endsWith(".tar.xz") || name.endsWith(".txz") -> extractTar(
                XZCompressorInputStream(archive.inputStream().buffered()), destDir, onProgress
            )
            name.endsWith(".tar.bz2") || name.endsWith(".tbz2") -> extractTar(
                BZip2CompressorInputStream(archive.inputStream().buffered()), destDir, onProgress
            )
            name.endsWith(".tar") -> extractTar(archive.inputStream().buffered(), destDir, onProgress)
            name.endsWith(".gz") -> extractSingleStream(
                GzipCompressorInputStream(archive.inputStream().buffered()), archive, destDir
            )
            name.endsWith(".xz") -> extractSingleStream(
                XZCompressorInputStream(archive.inputStream().buffered()), archive, destDir
            )
            name.endsWith(".bz2") -> extractSingleStream(
                BZip2CompressorInputStream(archive.inputStream().buffered()), archive, destDir
            )
            else -> throw IllegalArgumentException("不支持的压缩格式：${archive.name}")
        }
        onProgress(1f)
    }

    private fun extractZip(archive: File, destDir: File, password: String?, onProgress: (Float) -> Unit) {
        val zip = if (password.isNullOrEmpty()) ZipFile(archive) else ZipFile(archive, password.toCharArray())
        val headers = zip.fileHeaders.ifEmpty { throw IllegalArgumentException("压缩包为空") }
        val total = headers.size.toFloat()
        var done = 0
        for (header in headers) {
            val target = safeTarget(destDir, header.fileName)
            if (header.isDirectory) {
                target.mkdirs()
            } else {
                target.parentFile?.mkdirs()
                // zip4j 的 extractFile 会自行处理加密与编码
                zip.extractFile(header, destDir.absolutePath)
                if (!target.exists()) {
                    // 某些条目名含反斜杠或编码差异，按实际解出的文件再兜一次
                    val fallback = File(destDir, header.fileName.replace('\\', '/'))
                    if (!fallback.exists()) throw IllegalStateException("解压失败：${header.fileName}")
                }
            }
            onProgress(++done / total)
        }
    }

    private fun extractSevenZ(archive: File, destDir: File, password: String?, onProgress: (Float) -> Unit) {
        val sevenZ = SevenZFile.builder()
            .setFile(archive)
            .apply { if (!password.isNullOrEmpty()) setPassword(password) }
            .get()
        sevenZ.use { input ->
            var entry = input.nextEntry
            var index = 0
            while (entry != null) {
                val target = safeTarget(destDir, entry.name)
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    input.getInputStream(entry).use { stream ->
                        target.outputStream().use { output -> stream.copyTo(output, 128 * 1024) }
                    }
                }
                index++
                onProgress((index % 64) / 64f)
                entry = input.nextEntry
            }
        }
    }

    private fun extractTar(stream: InputStream, destDir: File, onProgress: (Float) -> Unit) {
        TarArchiveInputStream(stream.buffered()).use { tar ->
            var entry = tar.nextEntry
            var index = 0
            while (entry != null) {
                val target = safeTarget(destDir, entry.name)
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { output -> tar.copyTo(output, 128 * 1024) }
                }
                index++
                onProgress((index % 64) / 64f)
                entry = tar.nextEntry
            }
        }
    }

    private fun extractSingleStream(stream: InputStream, archive: File, destDir: File) {
        val base = archive.name.substringBeforeLast('.')
        val target = File(destDir, base.ifBlank { "extracted" })
        stream.use { input ->
            target.outputStream().use { output -> input.copyTo(output, 128 * 1024) }
        }
    }

    /** 防路径穿越：条目解析后必须仍在目标目录内 */
    private fun safeTarget(destDir: File, entryName: String): File {
        val normalized = entryName.replace('\\', '/').trimStart('/')
        val target = File(destDir, normalized)
        if (!FmIo.contains(destDir, target.canonicalFile)) {
            throw SecurityException("压缩包条目越界：$entryName")
        }
        return target
    }
}

/* ─────────────────────────── 回收站 ─────────────────────────── */

internal class FmTrash(context: Context) {

    data class Item(
        val id: String,
        val name: String,
        val originalPath: String,
        val deletedAt: Long,
        val size: Long,
        val directory: Boolean
    )

    private val root = File(context.applicationContext.filesDir, "file_trash")
    private val indexFile = File(root, "index.json")

    fun items(): List<Item> {
        if (!indexFile.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(indexFile.readText())
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val id = obj.optString("id")
                if (id.isBlank() || !File(root, id).exists()) return@mapNotNull null
                Item(
                    id = id,
                    name = obj.optString("name"),
                    originalPath = obj.optString("original"),
                    deletedAt = obj.optLong("deletedAt"),
                    size = obj.optLong("size"),
                    directory = obj.optBoolean("directory")
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun write(list: List<Item>) {
        val array = JSONArray()
        for (item in list) {
            array.put(JSONObject().apply {
                put("id", item.id)
                put("name", item.name)
                put("original", item.originalPath)
                put("deletedAt", item.deletedAt)
                put("size", item.size)
                put("directory", item.directory)
            })
        }
        runCatching {
            root.mkdirs()
            indexFile.writeText(array.toString())
        }
    }

    /** 移入回收站；返回 null 表示全部成功，否则为失败原因 */
    fun put(files: List<File>): String? {
        if (files.isEmpty()) return null
        root.mkdirs()
        val list = items().toMutableList()
        for (file in files) {
            val id = "${System.currentTimeMillis()}-${file.name.hashCode().toUInt()}"
            val stored = File(root, id)
            val error = FmIo.moveTo(file, stored)
            if (error != null) return "「${file.name}」移入回收站失败：$error"
            list.add(
                Item(
                    id = id,
                    name = file.name,
                    originalPath = file.absolutePath,
                    deletedAt = System.currentTimeMillis(),
                    size = FmIo.size(stored),
                    directory = stored.isDirectory
                )
            )
        }
        write(list)
        return null
    }

    /** 恢复到原位置；同名时自动加序号 */
    fun restore(item: Item): String? {
        val stored = File(root, item.id)
        if (!stored.exists()) return "回收站中的文件已丢失"
        val original = File(item.originalPath)
        val parent = original.parentFile ?: return "找不到原目录"
        parent.mkdirs()
        val target = File(parent, FmIo.uniqueName(parent, original.name))
        val error = FmIo.moveTo(stored, target)
        if (error != null) return error
        write(items().filterNot { it.id == item.id })
        return null
    }

    /** 彻底删除一项 */
    fun purge(item: Item): String? {
        val stored = File(root, item.id)
        if (stored.exists()) FmIo.delete(stored)?.let { return it }
        write(items().filterNot { it.id == item.id })
        return null
    }

    /** 清空回收站 */
    fun clear(): String? {
        var error: String? = null
        for (item in items()) {
            val stored = File(root, item.id)
            if (stored.exists()) {
                FmIo.delete(stored)?.let { error = it }
            }
        }
        write(emptyList())
        return error
    }

    fun size(): Long = items().sumOf { it.size }
}
