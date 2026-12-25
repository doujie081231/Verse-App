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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 主页玩家模型的皮肤与披风数据加载：
 * 皮肤复用账号头像的解析顺序（本地皮肤 → 皮肤直链 → 外置验证服务器 → 正版纹理），
 * 披风优先本地披风库，其次账号披风直链。
 *
 * 速度优化（对齐 ZL2 AccountSkinStore：优先读本地，皮肤不每次重复走网络）：
 *  - 内存缓存：切换 2D/3D 模型、重新进入组合时同步命中，不再出现默认史蒂夫过渡帧；
 *  - 磁盘缓存：网络解析出的完整皮肤 PNG 落到 cacheDir，冷启动直接读本地
 *    （本地皮肤存在时直接读文件，不下载、不重编码）；
 *  - 主页展示 2D 头像期间后台预加载，点开 3D 模型时数据已就绪。
 */
object PlayerSkinLoader {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val skinMemory = ConcurrentHashMap<String, ByteArray>()
    private val capeMemory = ConcurrentHashMap<String, ByteArray>()

    /** 磁盘皮肤缓存有效期：过期后刷新一次，失败仍回退旧缓存 */
    private const val CACHE_TTL_MS = 24L * 60 * 60 * 1000

    private fun skinKey(account: Account): String =
        "${account.id}|${account.skinFile.orEmpty()}|${account.skinUrl.orEmpty()}|${account.type.name}|${account.uuid}"

    private fun capeDiskKey(account: Account): String =
        "${account.id}|${account.capeUrl.orEmpty()}"

    private fun cacheDir(context: Context): File =
        File(context.cacheDir, "player_skin_cache").apply { mkdirs() }

    private fun skinDiskFile(context: Context, account: Account): File =
        File(cacheDir(context), "skin_${account.id}_${Integer.toHexString(skinKey(account).hashCode())}.png")

    private fun capeDiskFile(context: Context, account: Account): File =
        File(cacheDir(context), "cape_${account.id}_${Integer.toHexString(capeDiskKey(account).hashCode())}.png")

    /**
     * 同步读取可直接使用的皮肤（内存缓存 / 本地皮肤文件 / 磁盘缓存），不做网络请求。
     * 供组合首帧初始化与模型视图使用，避免默认史蒂夫皮肤闪一下。
     */
    fun peekSkin(context: Context, account: Account?): ByteArray? {
        if (account == null) return null
        val key = skinKey(account)
        skinMemory[key]?.let { return it }
        readLocalSkinBytes(context, account)?.let {
            skinMemory[key] = it
            return it
        }
        val disk = skinDiskFile(context, account)
        if (disk.isFile) {
            runCatching { disk.readBytes() }.getOrNull()?.let {
                skinMemory[key] = it
                return it
            }
        }
        return null
    }

    /** 加载账号完整皮肤 PNG 字节；无可用皮肤时返回 null（由视图回退默认皮肤） */
    suspend fun loadSkin(context: Context, account: Account?): ByteArray? {
        if (account == null) return null
        return withContext(Dispatchers.IO) {
            val key = skinKey(account)
            // 本地皮肤文件永远是最新且读取最快，直接返回
            readLocalSkinBytes(context, account)?.let {
                skinMemory[key] = it
                return@withContext it
            }
            val disk = skinDiskFile(context, account)
            val cached = skinMemory[key]
                ?: if (disk.isFile) runCatching { disk.readBytes() }.getOrNull() else null
            if (cached != null) {
                skinMemory[key] = cached
                if (System.currentTimeMillis() - disk.lastModified() < CACHE_TTL_MS) {
                    return@withContext cached
                }
            }
            // 缓存缺失或过期：经统一解析链（直链/外置/正版纹理）刷新，失败回退旧缓存
            val fresh = runCatching { AvatarRepository.getFullSkin(context, account) }
                .getOrNull()?.let { encodePng(it) }
            if (fresh != null) {
                skinMemory[key] = fresh
                runCatching {
                    disk.parentFile?.mkdirs()
                    disk.writeBytes(fresh)
                }
            }
            fresh ?: cached
        }
    }

    private fun capeKey(account: Account, selectedId: String?): String =
        "${account.id}|${account.capeUrl.orEmpty()}|${selectedId.orEmpty()}"

    /** 同步读取可直接使用的披风（内存缓存 / 本地已装备披风 / 磁盘缓存） */
    fun peekCape(context: Context, account: Account?): ByteArray? {
        if (account == null) return null
        val selected = runCatching { CapeRepository.selected(context, account.id) }.getOrNull()
        val key = capeKey(account, selected?.id)
        capeMemory[key]?.let { return it }
        if (selected != null && selected.file.exists()) {
            runCatching { selected.file.readBytes() }.getOrNull()?.let {
                capeMemory[key] = it
                return it
            }
        }
        val disk = capeDiskFile(context, account)
        if (disk.isFile) {
            runCatching { disk.readBytes() }.getOrNull()?.let {
                capeMemory[key] = it
                return it
            }
        }
        return null
    }

    /** 加载披风 PNG 字节；无披风时返回 null */
    suspend fun loadCape(context: Context, account: Account?): ByteArray? {
        if (account == null) return null
        return withContext(Dispatchers.IO) {
            val selected = runCatching { CapeRepository.selected(context, account.id) }.getOrNull()
            val key = capeKey(account, selected?.id)
            // 本地装备披风（披风库选中项）
            if (selected != null && selected.file.exists()) {
                runCatching { selected.file.readBytes() }.getOrNull()?.let {
                    capeMemory[key] = it
                    return@withContext it
                }
            }
            // 内存缓存 / 磁盘缓存
            val disk = capeDiskFile(context, account)
            val cached = capeMemory[key]
                ?: if (disk.isFile) runCatching { disk.readBytes() }.getOrNull() else null
            if (cached != null) {
                capeMemory[key] = cached
                if (System.currentTimeMillis() - disk.lastModified() < CACHE_TTL_MS) {
                    return@withContext cached
                }
            }
            // 账号记录的披风直链
            val capeUrl = account.capeUrl
            if (!capeUrl.isNullOrBlank()) {
                val fresh = runCatching {
                    client.newCall(Request.Builder().url(capeUrl).build()).execute().use { response ->
                        if (!response.isSuccessful) return@use null
                        response.body?.bytes()
                    }
                }.getOrNull()
                if (fresh != null) {
                    capeMemory[key] = fresh
                    runCatching {
                        disk.parentFile?.mkdirs()
                        disk.writeBytes(fresh)
                    }
                    return@withContext fresh
                }
            }
            cached
        }
    }

    /** 主页展示 2D 头像期间后台预加载皮肤与披风，切 3D 模型时即时可用 */
    suspend fun preload(context: Context, account: Account?) {
        if (account == null) return
        runCatching { loadSkin(context, account) }
        runCatching { loadCape(context, account) }
    }

    /** 读取账号本地皮肤文件/内置皮肤资产字节（与 AvatarRepository 同一解析规则） */
    private fun readLocalSkinBytes(context: Context, account: Account): ByteArray? {
        val skinFile = account.skinFile?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            if (skinFile.startsWith("custom_")) {
                val file = File(context.filesDir, "skins/$skinFile")
                if (file.isFile) file.readBytes() else null
            } else {
                context.assets.open("skins/$skinFile").use { it.readBytes() }
            }
        }.getOrNull()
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
