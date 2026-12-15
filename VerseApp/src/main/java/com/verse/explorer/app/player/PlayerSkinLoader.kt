package com.verse.explorer.app.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.verse.explorer.core.account.Account
import com.verse.explorer.core.data.account.AvatarRepository
import com.verse.explorer.core.data.account.CapeRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 主页玩家模型的皮肤与披风数据加载：
 * 皮肤复用账号头像的解析顺序（本地皮肤 → 皮肤直链 → 外置验证服务器 → 正版纹理），
 * 披风优先本地披风库，其次账号披风直链。
 */
object PlayerSkinLoader {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    /** 加载账号完整皮肤 PNG 字节；无可用皮肤时返回 null（由视图回退默认皮肤） */
    suspend fun loadSkin(context: Context, account: Account?): ByteArray? {
        if (account == null) return null
        return withContext(Dispatchers.IO) {
            val bitmap = runCatching { AvatarRepository.getFullSkin(context, account) }.getOrNull()
            bitmap?.let { encodePng(it) }
        }
    }

    /** 加载披风 PNG 字节；无披风时返回 null */
    suspend fun loadCape(context: Context, account: Account?): ByteArray? {
        if (account == null) return null
        return withContext(Dispatchers.IO) {
            // 本地装备披风（披风库选中项）
            val selected = runCatching { CapeRepository.selected(context, account.id) }.getOrNull()
            if (selected != null && selected.file.exists()) {
                runCatching { selected.file.readBytes() }.getOrNull()?.let { return@withContext it }
            }
            // 账号记录的披风直链
            val capeUrl = account.capeUrl
            if (!capeUrl.isNullOrBlank()) {
                runCatching {
                    client.newCall(Request.Builder().url(capeUrl).build()).execute().use { response ->
                        if (!response.isSuccessful) return@use null
                        response.body?.bytes()
                    }
                }.getOrNull()?.let { return@withContext it }
            }
            null
        }
    }

    /** 解析本地皮肤文件（自定义皮肤或内置资产） */
    private fun resolveSkinFile(context: Context, skinFile: String): File? {
        if (skinFile.startsWith("custom_")) {
            return File(context.filesDir, "skins/$skinFile")
        }
        return try {
            val dest = File(context.cacheDir, "skins/asset_$skinFile")
            if (!dest.exists()) {
                dest.parentFile?.mkdirs()
                context.assets.open("skins/$skinFile").use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
            }
            dest
        } catch (_: Exception) {
            null
        }
    }

    private fun encodePng(bitmap: Bitmap): ByteArray? = try {
        val out = ByteArrayOutputStream()
        if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else null
    } catch (_: Exception) {
        null
    }

    internal fun decodeSkinFile(context: Context, skinFile: String): ByteArray? {
        val file = resolveSkinFile(context, skinFile) ?: return null
        if (!file.exists()) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    internal fun defaultSkinAsset(arm: ArmModel?): String =
        if (arm == ArmModel.Slim) "skins/alex.png" else "skins/steve.png"

    internal fun loadDefaultSkin(context: Context, arm: ArmModel?): ByteArray =
        context.assets.open(defaultSkinAsset(arm)).use { it.readBytes() }

    internal fun decodeBytes(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < 8) return false
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            opts.outWidth > 0 && opts.outHeight > 0
        }.getOrDefault(false)
    }
}
