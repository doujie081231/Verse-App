package com.verse.explorer.app.util

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import com.verse.explorer.core.config.GameConfig
import java.io.File

/**
 * 让「游戏与启动器的文件」不出现在系统相册里。
 *
 * 原因：游戏资源是一堆 PNG（`assets/minecraft/textures` 下的纹理上万张），皮肤、截图、模组图标也都是图。
 * 只要这些文件落在**公共存储**且没有 `.nomedia`，系统媒体库就会把它们全收进相册，看起来就是
 * 「相册里一堆莫名其妙的图片」。
 *
 * 处理方式：在会写图片的根目录放一个 `.nomedia`，媒体扫描器就会跳过整棵子树。覆盖：
 * 1. 应用专属外部根 `Android/data/<包名>/files`（截图 Pictures/、Horizon 家目录、游戏目录都在它下面）
 * 2. 用户在设置里改到别处的游戏目录（自定义路径不在上面那棵树里）
 * 3. Horizon 壳层的「存储根目录 /Horizon」（首次启动会问用户，接受后资源就落在公共存储）
 *
 * 只放标记文件、不搬动任何用户文件；已存在的 `.nomedia` 不重写。
 */
object MediaHygiene {

    private const val NOMEDIA = ".nomedia"

    /** 幂等：每次应用启动调用一次即可（只做 exists 检查，开销可忽略） */
    fun ensure(context: Context) {
        val appContext = context.applicationContext
        val roots = buildList {
            // ① 应用专属外部目录根：一次就覆盖 Pictures / horizon / VerseExplorerX
            appContext.getExternalFilesDir(null)?.let { add(it) }
            // ② 自定义游戏目录（用户可能在设置里指到别的地方）
            runCatching { GameConfig.getGameDir(appContext) }.getOrNull()?.let { add(it) }
            // ③ Horizon 壳层可能把家目录放在存储根（需要「所有文件访问」；没权限时写入会失败，忽略）
            runCatching {
                File(Environment.getExternalStorageDirectory(), "Horizon")
            }.getOrNull()?.let { add(it) }
        }

        roots.forEach { root -> runCatching { putMarker(appContext, root) } }
    }

    /** 在 [root] 下写 `.nomedia`；返回是否新写了标记（用于触发一次重扫） */
    private fun putMarker(context: Context, root: File): Boolean {
        if (!root.isDirectory) return false
        val marker = File(root, NOMEDIA)
        if (marker.isFile) return false
        if (!marker.createNewFile()) return false
        // 已经进过相册的旧条目不会自己消失，通知媒体库重扫这一棵（多数 ROM 会按 .nomedia 移除）
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(marker.absolutePath), null, null)
        }
        return true
    }
}
