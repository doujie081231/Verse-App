package com.verse.explorer.app.horizon

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException

/**
 * Rust 版（Horizon）的资源落点。
 *
 * 与 Java 版最大的差别：Java 版按 `versions/<id>/<folder>` 隔离存放，Rust 版没有版本子目录，
 * 引擎固定在家目录下读 `resourcepacks/`、`shaderpacks/`、`horizon-mods/`
 * （`libhorizon.so` 里的原文提示：`saves/`、`options.txt`、`resourcepacks/`、`horizon-mods/`）。
 * 家目录还能被用户在档案页改到存储根，所以路径必须每次现算，不能缓存成常量。
 */
object HorizonInstall {

    /** 该资源类型当前是否可以装进 Rust 版（要求 Rust 版已安装） */
    fun supportsRustTarget(context: Context, projectType: String): Boolean =
        folderNameFor(projectType) != null && HorizonPrep.isInstalled(context)

    /**
     * 资源类型 → Rust 版目录名。
     *
     * 模组返回 null：Modrinth 上的模组都是 Fabric/Forge 的 jar，而 0.4.9 引擎里既没有
     * `fabric.mod.json` 也没有 `mods.toml` 的解析代码，只认 `.hmod`；放进去只会得到一句
     * "can't run it. Use the mod's .hmod file if it has one, or play it on a PC."
     * 模组走 [modsFolder] 的导入通道。
     */
    fun folderNameFor(projectType: String): String? = when (projectType) {
        "resourcepack" -> "resourcepacks"
        "shader" -> "shaderpacks"
        "datapack" -> "datapacks"
        else -> null
    }

    /**
     * 目标目录（不存在时由下载仓库负责创建）。
     *
     * 走壳层 `Storage.userFile`：0.4.9.7 起授予「所有文件访问」后，saves / mods /
     * resourcepacks / shaderpacks / horizon-mods 等用户目录会实际落在
     * `/sdcard/Horizon/<name>`，直接拼 home 会写到引擎不读的应用目录。
     */
    fun folder(context: Context, projectType: String): File? =
        folderNameFor(projectType)?.let { userDir(context, it) }

    /** 内容模组目录 `horizon-mods` */
    fun modsFolder(context: Context): File = userDir(context, "horizon-mods")

    private fun userDir(context: Context, name: String): File =
        runCatching { dev.horizonlab.horizon.Storage.userFile(context, name) }
            .getOrElse { File(HorizonPrep.home(context), name) }

    /**
     * 把用户选中的 `.hmod` 复制进 `horizon-mods`。
     *
     * 为什么是「导入」而不是像材质包那样「下载」：Modrinth 没有 Horizon 的 loader
     * （它的 loader 列表只有 fabric/forge/neoforge/quilt 这些），引擎也不解析 jar，
     * 所以模组只能从 playhorizon.dev/mods 或作者仓库拿 `.hmod`，再从这里进来。
     *
     * @return 写入后的文件；扩展名不对、读不到内容都会返回失败并带可读原因
     */
    fun importMod(context: Context, uri: Uri): Result<File> = runCatching {
        val dir = modsFolder(context)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("无法创建目录: ${dir.absolutePath}")
        }
        val rawName = displayName(context, uri) ?: "mod.hmod"
        // 只去掉文件名非法字符，保留中文和空格——引擎按文件名登记，改得太狠反而认不出
        val safeName = rawName.replace(Regex("""[\\/:*?"<>|]"""), "_")
        if (!safeName.endsWith(".hmod", ignoreCase = true)) {
            throw IOException("只支持 .hmod 文件，当前选的是 $safeName")
        }
        val target = File(dir, safeName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { out -> input.copyTo(out) }
        } ?: throw IOException("无法读取所选文件")
        if (target.length() == 0L) {
            target.delete()
            throw IOException("文件内容为空")
        }
        target
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()
}
