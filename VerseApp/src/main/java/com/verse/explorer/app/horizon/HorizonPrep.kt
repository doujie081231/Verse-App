package com.verse.explorer.app.horizon

import android.content.Context
import com.google.gson.JsonParser
import com.verse.explorer.core.java.JavaRuntimeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Rust 版前置准备：在手机上把 Horizon 需要的派生包生成出来。
 *
 * 上游 prepare 是 Rust 桌面二进制，手机跑不了，但它做的只是「下 server.jar → 跑官方数据生成器
 * → 挑四样产物打包」。启动器自带 java25 与下载能力，所以这段可以完整复刻，用户不需要电脑。
 *
 * 流程：26.3 版本 JSON → server.jar(62MB) → datagen（Java 25）→ horizon-derived.zip
 *      → 交给引擎 nativeStart 下载约 700MB 游戏文件。
 */
object HorizonPrep {

    enum class Stage { CHECK, VERSION_JSON, SERVER_JAR, DATAGEN, PACK, ENGINE, READY }

    data class Progress(
        val stage: Stage,
        val text: String,
        val fraction: Float
    )

    private const val MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
    private const val TARGET_VERSION = "26.3"

    /**
     * GitHub 资产的加速前缀（仅用于兜底；主地址已改走官网静态托管，国内直连）。
     * 内容仍是 GitHub release 的原始文件，前缀只是传输通道。
     */
    private val MIRRORS = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        "https://ghproxy.cc/",
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /**
     * 下载用客户端：强制 HTTP/1.1。
     * GitHub 走 h2 时，弱网/代理环境下会抛 "Required SETTINGS preface not received"，
     * 降级到 1.1 立刻正常；同时开自动重试，断流能自愈。
     */
    private val downloadClient = OkHttpClient.Builder()
        .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * Horizon 的游戏家目录。
     *
     * 必须与壳层 `Storage.home()` 完全一致：用户可以在档案页把家目录搬到存储根的 Horizon 文件夹，
     * 那边一旦不同步，就会出现「引擎写在 A、启动器去 B 看」——表现为刚下到一半就显示已安装，
     * 或者已经装好却每次都要重下。
     */
    fun home(context: Context): File =
        runCatching { dev.horizonlab.horizon.Storage.home(context) }
            .getOrElse {
                val base = context.getExternalFilesDir(null) ?: context.filesDir
                File(base, "horizon").apply { mkdirs() }
            }

    fun derivedZip(context: Context): File = File(home(context), "horizon-derived.zip")

    private const val PREFS = "horizon_state"
    private const val KEY_INSTALLED = "installed"

    /** 准备流程跑完一次后置位，避免每次都重新探测（探测要加载引擎 so） */
    fun markInstalled(context: Context, installed: Boolean = true) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_INSTALLED, installed).apply()
    }

    fun isMarkedInstalled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_INSTALLED, false)

    /**
     * 是否已安装（可直接启动）。
     *
     * 只认磁盘上的就绪标记，**不再加载引擎 so**：早先的实现调 `nativeReady()` 判断，
     * 那是把 81MB 的引擎 so 加载进 UI 进程再问一句，既慢又有失败风险；一旦它返回 0，
     * 界面就以为没装过，于是每次进软件点「下载」都会把 700MB 重下一遍。
     */
    fun isInstalled(context: Context): Boolean = isEngineReady(context)

    /**
     * 把随包的中文语言表放进引擎的资源根。
     *
     * 引擎的文案从 `resources/assets/<命名空间>/lang/<语言>.json` 读取，而 Mojang 的资源包里
     * 没有 horizon 命名空间，所以中文环境下引擎自己的界面（设置、对话框、提示）仍是英文。
     * 这里补一份 `assets/horizon/lang/zh_cn.json`（上游语言表的简体中文版），只写一次。
     */
    fun ensureLangPack(context: Context): Boolean {
        val dest = File(File(File(home(context), "resources"), "assets/horizon/lang"), "zh_cn.json")
        val bytes = runCatching {
            context.assets.open("horizon/lang/zh_cn.json").use { it.readBytes() }
        }.getOrNull() ?: return false
        if (dest.isFile && dest.length() == bytes.size.toLong()) return true
        return runCatching {
            dest.parentFile?.mkdirs()
            if (dest.isFile) dest.delete()
            dest.writeBytes(bytes)
            HorizonPrepLog.append(context, "已写入中文语言表 ${bytes.size} B")
            true
        }.getOrDefault(false)
    }

    /**
     * 派生包是否可用：必须是含 `horizon-resources.json` 与 `facts.json` 的 zip。
     *
     * 只看「文件存在且非空」会踩坑：早期版本在手机上自建过一份只有 registries/commands/items
     * 的包，它会一直躺在这儿被当成可用，引擎解包后报
     * "The derived pack lacks horizon-resources.json or facts.json"。
     */
    fun isValidDerivedPack(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() == 0L) return false
        java.util.zip.ZipFile(file).use { zip ->
            var res = false
            var facts = false
            val it = zip.entries()
            while (it.hasMoreElements()) {
                val name = it.nextElement().name
                if (name == "horizon-resources.json" || name.endsWith("/horizon-resources.json")) res = true
                if (name == "facts.json" || name.endsWith("/facts.json")) facts = true
                if (res && facts) break
            }
            res && facts
        }
    }.getOrDefault(false)

    /** 派生包已就绪（引擎 nativeStart 会用它） */
    fun hasDerivedPack(context: Context): Boolean = isValidDerivedPack(derivedZip(context))

    /**
     * 引擎侧是否已准备完毕（游戏文件齐了）。
     *
     * 与引擎 `android_setup::ready()` 的判定完全一致，纯看文件，不碰 native：
     * `resources/horizon-resources.json` + `resources/facts.json` 都在，
     * 且没有 `.horizon-setup-incomplete`（引擎在准备开始写、结束时最后删）。
     */
    fun isEngineReady(context: Context): Boolean {
        val resources = File(home(context), "resources")
        return File(resources, "horizon-resources.json").isFile &&
            File(resources, "facts.json").isFile &&
            // asset-index.json 是 index 阶段落的，用来排除「只有派生包、还没下资源」的半成品
            File(resources, "asset-index.json").isFile &&
            !File(resources, ".horizon-setup-incomplete").exists()
    }

    /**
     * 删除 Rust 版时保留的条目：存档、模组、光影、资源包、截图，以及派生包
     * （派生包是共享数据，重装时再用，不必重新下载）。
     */
    private val KEEP_ON_DELETE = setOf(
        "worlds", "saves", "mods", "shaderpacks", "resourcepacks", "screenshots",
        "horizon-derived.zip"
    )

    /**
     * 删除 Rust 版下载的游戏文件（引擎资源、库、版本目录等，约 700 MB）。
     *
     * 「已安装版本」里的删除对 Rust 版走这里：它没有 versions/\<id\> 目录，走通用的
     * removeVersionFromDisk 只会失败。删除后 isEngineReady 自然变 false，列表里这条消失，
     * 下次启动重新走准备流程。
     *
     * @return 是否全部删成功；部分文件被占用时返回 false，让界面如实提示。
     */
    suspend fun deleteGameFiles(context: Context): Boolean = withContext(Dispatchers.IO) {
        val dir = home(context)
        if (!dir.isDirectory) {
            runCatching { markInstalled(context, false) }
            return@withContext true
        }
        var ok = true
        dir.listFiles().orEmpty().forEach { child ->
            if (child.name in KEEP_ON_DELETE) return@forEach
            val deleted = runCatching { child.deleteRecursively() }.getOrDefault(false)
            if (!deleted && child.exists()) ok = false
        }
        runCatching { markInstalled(context, false) }
        // 引擎的资源索引还留在 resources 里的话删干净，避免「删了还显示已安装」
        if (ok && isEngineReady(context)) ok = false
        ok
    }

    /**
     * 生成派生包。已存在则直接返回。
     */
    /**
     * 准备派生包。
     *
     * 派生包里有 facts.json / horizon-resources.json，这两个由 Horizon 自己的 Java 导出器
     * 生成（不是原版数据生成器能产的），所以手机端无法自建，只能：本地已有 → 官网下载 → 引导导入。
     */
    suspend fun ensureDerivedPack(
        context: Context,
        onProgress: (Progress) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val zip = derivedZip(context)
            if (zip.isFile) {
                if (isValidDerivedPack(zip)) {
                    onProgress(Progress(Stage.PACK, "派生包已就绪（${zip.length() / 1048576}MB）", 1f))
                    return@runCatching zip
                }
                // 旧的/残缺的包必须先删，否则引擎每次都会拿它解包然后报缺文件
                HorizonPrepLog.append(
                    context,
                    "旧派生包不完整（${zip.length()} B，缺 horizon-resources.json 或 facts.json），删除后重新获取"
                )
                zip.delete()
            }

            val candidates = derivedCandidates(context)
            if (candidates.isEmpty()) {
                HorizonPrepLog.append(context, "没有配置派生包下载地址")
                error("缺少派生包：请点下方「导入」选择 horizon-derived.zip")
            }

            HorizonPrepLog.append(context, "派生包通道: ${candidates.first()}")
            onProgress(Progress(Stage.SERVER_JAR, "下载派生包…", 0f))
            try {
                downloadTo(candidates, zip) { done, total ->
                    val fraction = if (total > 0) done.toFloat() / total else 0f
                    onProgress(
                        Progress(
                            Stage.SERVER_JAR,
                            "下载派生包 ${done / 1048576} / ${if (total > 0) total / 1048576 else 0} MB",
                            fraction
                        )
                    )
                }
                HorizonPrepLog.append(context, "派生包下载完成 size=${zip.length()}")
            } catch (t: Throwable) {
                // 所有通道都失败：用随包内置的那份（与内置引擎同一次收编，版本必然匹配）
                HorizonPrepLog.append(context, "全部通道失败（${t.message}），改用随包内置派生包")
                onProgress(Progress(Stage.PACK, "使用随包内置派生数据…", 0.5f))
                copyBundledDerivedPack(context, zip)
                HorizonPrepLog.append(context, "内置派生包 size=${zip.length()}")
            }
            if (!isValidDerivedPack(zip)) {
                zip.delete()
                error(
                    "下载到的派生包不完整（缺 horizon-resources.json 或 facts.json），" +
                        "可能是加速通道返回了错误页面。请重试，或点下方「导入」选择本地 zip"
                )
            }
            onProgress(Progress(Stage.PACK, "派生包已就绪（${zip.length() / 1048576}MB）", 1f))
            zip
        }
    }

    /** 随包内置的派生数据（4MB，与内置引擎同版本收编），断网时也能把流程走完 */
    private fun copyBundledDerivedPack(context: Context, dest: File) {
        val bytes = context.assets.open("horizon/horizon-derived.zip").use { it.readBytes() }
        dest.parentFile?.mkdirs()
        if (dest.isFile) dest.delete()
        dest.writeBytes(bytes)
    }

    /**
     * 派生包的下载通道，按「快 → 慢」排序：
     * 1. 官网静态地址（国内直连，实测 4MB 约 0.5 秒）
     * 2. GitHub 原始资产（弱网常失败，但作为权威来源保留）
     * 3. GitHub 资产 + 公共加速前缀（前面几条全挂时的兜底）
     */
    private fun derivedCandidates(context: Context): List<String> {
        val meta = runCatching { HorizonLauncher.readMeta(context) }.getOrNull()
        val primary = meta?.derivedUrl?.trim().orEmpty()
        val fallback = meta?.derivedUrlFallback?.trim().orEmpty()
        return buildList {
            if (primary.isNotEmpty()) add(primary)
            if (fallback.isNotEmpty()) {
                add(fallback)
                MIRRORS.forEach { prefix -> add(prefix + fallback) }
            }
            // 主地址就是 GitHub 且没配 fallback 时，至少用镜像兜一下
            if (fallback.isEmpty() && primary.startsWith("https://github.com/")) {
                MIRRORS.forEach { prefix -> add(prefix + primary) }
            }
        }.distinct()
    }

    private fun downloadTo(candidates: List<String>, dest: File, onProgress: (Long, Long) -> Unit) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, "${dest.name}.part")
        var lastError: Throwable? = null
        for ((index, candidate) in candidates.withIndex()) {
            for (attempt in 1..2) {
                try {
                    HorizonPrepLog.append("下载尝试 ${index + 1}.$attempt: ${candidate.take(60)}…")
                    fetchTo(candidate, tmp, onProgress)
                    if (dest.exists()) dest.delete()
                    tmp.renameTo(dest)
                    HorizonPrepLog.append("下载成功: ${dest.length()} B")
                    return
                } catch (t: Throwable) {
                    lastError = t
                    HorizonPrepLog.append("失败(${t.javaClass.simpleName}): ${t.message}")
                    runCatching { tmp.delete() }
                    Thread.sleep(400L * attempt)
                }
            }
        }
        throw IllegalStateException("下载失败（已尝试 ${candidates.size} 个通道）：${lastError?.message}", lastError)
    }

    private fun fetchTo(url: String, dest: File, onProgress: (Long, Long) -> Unit) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "VerseLauncher/Android")
            // 不要压缩：zip 本身已压缩，解码只会多耗 CPU
            .header("Accept-Encoding", "identity")
            .build()
        downloadClient.newCall(request).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            val body = resp.body ?: error("空响应")
            val total = body.contentLength()
            var done = 0L
            var last = 0L
            body.byteStream().use { input ->
                dest.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (done - last >= 1024 * 1024) {
                            last = done
                            onProgress(done, total)
                        }
                    }
                    onProgress(done, total)
                }
            }
            if (total > 0 && dest.length() != total) error("下载不完整：${dest.length()}/$total")
        }
    }

    /** 交给引擎下载/解包约 700MB 游戏文件，进度来自 nativeStatus() */
    suspend fun runEngineSetup(
        context: Context,
        onProgress: (Progress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val home = home(context)
            if (isEngineReady(context)) {
                onProgress(Progress(Stage.READY, "游戏文件已就绪", 1f))
                return@runCatching
            }
            onProgress(Progress(Stage.ENGINE, "正在准备游戏文件（约 700MB）…", 0f))
            HorizonPrepLog.append(context, "调用引擎 nativeStart…")
            // nativeStart 会阻塞到准备结束；进度靠 nativeStatus 轮询
            Thread {
                runCatching {
                    dev.horizonlab.horizon.SetupActivity.nativeStart(home.absolutePath, "")
                }
            }.start()

            while (true) {
                val status = runCatching {
                    dev.horizonlab.horizon.SetupActivity.nativeStatus()
                }.getOrNull()
                val parsed = parseStatus(status)
                if (parsed != null) {
                    val (stageLabel, fraction, state, error) = parsed
                    when (state) {
                        "done" -> {
                            onProgress(Progress(Stage.READY, "游戏文件已就绪", 1f))
                            return@runCatching
                        }
                        "error" -> {
                            HorizonPrepLog.append(context, "引擎错误: ${error ?: stageLabel}")
                            error(error ?: "准备失败：$stageLabel")
                        }
                        else -> onProgress(Progress(Stage.ENGINE, stageLabel, fraction))
                    }
                }
                Thread.sleep(400)
                if (isEngineReady(context)) {
                    onProgress(Progress(Stage.READY, "游戏文件已就绪", 1f))
                    return@runCatching
                }
            }
            @Suppress("UNREACHABLE_CODE")
            Unit
        }
    }

    /** nativeStatus 的制表符格式：stage / files / filesTotal / bytes / bytesTotal / state / error */
    internal fun parseStatus(raw: String?): StatusSnapshot? {
        val parts = raw?.split("\t") ?: return null
        if (parts.size < 7) return null
        val files = parts[1].toLongOrNull() ?: 0L
        val filesTotal = parts[2].toLongOrNull() ?: 0L
        val bytes = parts[3].toLongOrNull() ?: 0L
        val bytesTotal = parts[4].toLongOrNull() ?: 0L
        val fraction = when {
            bytesTotal > 0 -> (bytes.toFloat() / bytesTotal).coerceIn(0f, 1f)
            filesTotal > 0 -> (files.toFloat() / filesTotal).coerceIn(0f, 1f)
            else -> 0f
        }
        val label = when (parts[0]) {
            "preparing" -> "准备中"
            "download" -> "下载游戏文件"
            "unpack" -> "解包"
            "sounds" -> "音效、字体与语言"
            "derived" -> "Horizon 数据"
            "ready" -> "就绪"
            else -> parts[0]
        }
        val detail = when {
            bytesTotal > 0 -> "$label ${bytes / 1048576} / ${bytesTotal / 1048576} MB"
            filesTotal > 0 -> "$label $files / $filesTotal 个文件"
            else -> label
        }
        return StatusSnapshot(detail, fraction, parts[5], parts[6].takeIf { it.isNotBlank() })
    }

    data class StatusSnapshot(
        val label: String,
        val fraction: Float,
        val state: String,
        val error: String?
    )

    // ---------- 内部 ----------

    private fun fetchVersionJson(): com.google.gson.JsonObject {
        val manifest = get(MANIFEST_URL)
        val versions = JsonParser.parseString(manifest).asJsonObject.getAsJsonArray("versions")
        val entry = versions.map { it.asJsonObject }
            .firstOrNull { it.get("id")?.asString == TARGET_VERSION }
            ?: error("官方清单里没有 $TARGET_VERSION")
        val url = entry.get("url")?.asString ?: error("版本条目缺少 json 地址")
        return JsonParser.parseString(get(url)).asJsonObject
    }

    private fun get(url: String): String {
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            return resp.body?.string() ?: error("空响应")
        }
    }

    private fun downloadServerJar(
        info: HorizonDataPack.ServerJar,
        dest: File,
        onProgress: (Long, Long) -> Unit
    ) {
        dest.parentFile?.mkdirs()
        val request = Request.Builder().url(info.url).build()
        client.newCall(request).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            val body = resp.body ?: error("空响应")
            val total = body.contentLength().takeIf { it > 0 } ?: info.size
            body.byteStream().use { input ->
                dest.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var done = 0L
                    var lastTick = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        if (done - lastTick >= 1024 * 1024) {
                            lastTick = done
                            onProgress(done, total)
                        }
                    }
                    onProgress(done, total)
                }
            }
        }
    }

    /**
     * 解包 Mojang bundler 到 gameDir/libraries，返回相对路径列表（供合成版本引用）。
     * 内层服务端 jar 落到 libraries/net/minecraft/server/26.3/server.jar。
     */
    /**
     * 在已安装版本里找 26.3：目录名可能是 26.3，也可能带后缀。
     * 找不到返回 null，由调用方退化成独立版本——不能因为这一步卡住整个准备流程。
     */
    internal fun detectParentVersion(versionsDir: java.io.File): String? {
        val candidates = versionsDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        candidates.firstOrNull { it.name == HorizonDatagenVersion.PARENT_ID }?.let { return it.name }
        for (dir in candidates) {
            val json = File(dir, "${dir.name}.json").takeIf { it.isFile } ?: continue
            val id = runCatching {
                com.google.gson.JsonParser.parseString(json.readText())
                    .asJsonObject.get("id")?.asString
            }.getOrNull() ?: continue
            if (id == HorizonDatagenVersion.PARENT_ID) return dir.name
        }
        return candidates.firstOrNull { it.name.startsWith("${HorizonDatagenVersion.PARENT_ID}-") }?.name
    }

    private fun extractBundlerToLibraries(context: Context, serverJar: File): List<String> {
        val gameDir = com.verse.explorer.core.config.GameConfig.getGameDir(context)
        val librariesDir = com.verse.explorer.core.config.GameConfig.getLibrariesDir(gameDir)
        val out = mutableListOf<String>()
        java.util.zip.ZipFile(serverJar).use { zip ->
            for (entry in zip.entries()) {
                val name = entry.name
                if (entry.isDirectory) continue
                when {
                    name.startsWith("META-INF/libraries/") -> {
                        val rel = name.removePrefix("META-INF/")
                        val dest = File(gameDir, rel)
                        dest.parentFile?.mkdirs()
                        zip.getInputStream(entry).use { input ->
                            dest.outputStream().use { input.copyTo(it) }
                        }
                        out += rel
                    }
                    name.startsWith("META-INF/versions/") && name.endsWith(".jar") -> {
                        val rel = "libraries/net/minecraft/server/${HorizonDatagenVersion.PARENT_ID}/server.jar"
                        val dest = File(gameDir, rel)
                        dest.parentFile?.mkdirs()
                        zip.getInputStream(entry).use { input ->
                            dest.outputStream().use { input.copyTo(it) }
                        }
                        out += rel
                    }
                }
            }
        }
        // 包装 jar：丢弃启动器注入的游戏参数（否则 jopt-simple 直接抛 UnrecognizedOptionException）
        runCatching {
            val wrapperDest = File(gameDir, HorizonDatagenVersion.WRAPPER_LIB_PATH)
            wrapperDest.parentFile?.mkdirs()
            context.assets.open(HorizonDatagenVersion.WRAPPER_ASSET).use { input ->
                wrapperDest.outputStream().use { input.copyTo(it) }
            }
            out += HorizonDatagenVersion.WRAPPER_LIB_PATH
        }.onFailure {
            HorizonPrepLog.append("包装 jar 拷贝失败: ${it.message}")
            error("包装 jar 写入失败：${it.message}")
        }
        HorizonPrepLog.append("libraries 目录: ${librariesDir.absolutePath}，写入 ${out.size} 个 jar")
        return out
    }
}
