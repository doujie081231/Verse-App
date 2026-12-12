package com.verse.explorer.app.plugin

import android.content.Context
import com.verse.explorer.core.config.GameConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 插件侧读实例数据的唯一入口。
 *
 * 页面插件（[PluginPageActivity]）和脚本插件（[PluginScriptRunner]）都要看实例信息，
 * 如果各写一份，「加载器怎么判定」「日志从哪读」迟早会漂成两套行为 ——
 * 作者在页面上看到 forge、在脚本里看到 vanilla，这种 bug 最难解释。所以统一收在这里。
 *
 * 约定：
 *  - 只读，且只给特征（id / 加载器 / 版本 / 模组数），不给绝对路径；
 *  - 所有接受 id 的方法都会挡穿越，id 就是 versions 下的目录名。
 */
internal object PluginInstanceAccess {

    fun versionsDir(context: Context): File =
        GameConfig.getVersionsDir(GameConfig.getGameDir(context))

    /** 解析实例 id → 版本目录；不合法或不存在返回 null */
    fun resolveDir(context: Context, id: String?): File? {
        val wanted = id?.takeIf { it.isNotBlank() } ?: return null
        if (wanted.length > 96) return null
        if (wanted.contains('/') || wanted.contains('\\') || wanted.contains("..")) return null
        if (wanted.any { it.code < 0x20 }) return null
        val dir = File(versionsDir(context), wanted)
        return if (dir.isDirectory) dir else null
    }

    fun listDirs(context: Context): List<File> =
        versionsDir(context)
            .listFiles { f -> f.isDirectory && !f.name.endsWith("_removed") }
            .orEmpty()
            .sortedBy { it.name }

    /**
     * 实例摘要。加载器靠版本 json 里的库名判断 —— 只看目录名会把
     * 「1.20.1-forge」这种自定义命名误判成原版。
     */
    fun describe(dir: File, currentId: String? = null): JSONObject {
        val id = dir.name
        var loader = "vanilla"
        var mcVersion = ""
        val jsonFile = File(dir, "$id.json")
        if (jsonFile.isFile && jsonFile.length() <= 4L * 1024 * 1024) {
            val raw = runCatching { jsonFile.readText() }.getOrDefault("")
            if (raw.isNotEmpty()) {
                val t = raw.lowercase()
                // neoforge 名字里含 forge、quilt 的包也可能带 fabric 的库，
                // 所以顺序不能调
                loader = when {
                    t.contains("neoforge") -> "neoforge"
                    t.contains("quilt-loader") || t.contains("org.quiltmc") -> "quilt"
                    t.contains("fabric-loader") || t.contains("fabric_loader") -> "fabric"
                    t.contains("forge") -> "forge"
                    else -> "vanilla"
                }
                mcVersion = Regex("\"inheritsFrom\"\\s*:\\s*\"([^\"]+)\"")
                    .find(raw)?.groupValues?.getOrNull(1).orEmpty()
            }
        }
        if (mcVersion.isEmpty()) {
            mcVersion = Regex("\\d+\\.\\d+(?:\\.\\d+)?").find(id)?.value.orEmpty()
        }
        return JSONObject().apply {
            put("id", id)
            put("loader", loader)
            put("mcVersion", mcVersion)
            put("modCount", countMods(dir))
            put("current", id == currentId)
        }
    }

    fun countMods(dir: File): Int =
        File(dir, "mods").listFiles { f -> f.isFile && f.name.endsWith(".jar", true) }?.size ?: 0

    fun mods(dir: File): JSONArray {
        val arr = JSONArray()
        File(dir, "mods")
            .listFiles { f -> f.isFile && f.name.endsWith(".jar", true) }
            .orEmpty()
            .sortedBy { it.name.lowercase() }
            .forEach { f ->
                arr.put(
                    JSONObject().apply {
                        put("name", f.name)
                        put("size", f.length())
                    }
                )
            }
        return arr
    }

    /** 从文件尾部倒着取，避免把整个日志读进内存 */
    fun tail(file: File, maxLines: Int): String {
        if (!file.isFile) return ""
        val window = 256 * 1024L
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                val start = (len - window).coerceAtLeast(0L)
                val size = (len - start).toInt()
                if (size <= 0) return@use ""
                val buf = ByteArray(size)
                raf.seek(start)
                raf.readFully(buf)
                val lines = String(buf, Charsets.UTF_8).split('\n')
                // 从中间切进来时首行一定是半行，丢掉
                val usable = if (start > 0) lines.drop(1) else lines
                usable.takeLast(maxLines).joinToString("\n")
            }
        }.getOrDefault("")
    }

    fun head(file: File, maxLines: Int, maxBytes: Int): String {
        if (!file.isFile) return ""
        return runCatching {
            file.inputStream().use { input ->
                val cap = minOf(file.length(), maxBytes.toLong()).toInt()
                val buf = ByteArray(cap)
                var off = 0
                while (off < cap) {
                    val n = input.read(buf, off, cap - off)
                    if (n <= 0) break
                    off += n
                }
                String(buf, 0, off, Charsets.UTF_8).split('\n').take(maxLines).joinToString("\n")
            }
        }.getOrDefault("")
    }

    /** 最新一份崩溃报告（没有就 null） */
    fun newestCrash(dir: File): File? =
        File(dir, "crash-reports")
            .listFiles { f -> f.isFile && f.name.endsWith(".txt", true) }
            ?.maxByOrNull { it.lastModified() }
}
