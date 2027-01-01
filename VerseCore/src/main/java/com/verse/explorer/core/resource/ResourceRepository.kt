package com.verse.explorer.core.resource

import android.content.Context
import com.verse.explorer.core.config.GameConfig
import com.verse.explorer.core.download.SmartDownloadClient
import com.verse.explorer.core.util.FileUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * 统一的资源仓库：整合 Modrinth + CurseForge 双源，提供搜索、详情、版本、下载。
 *
 *  - [search]：双源搜索并合并（按下载量排序）
 *  - [getDetail]：双源详情
 *  - [getVersions]：双源版本列表
 *  - [downloadVersion]：下载资源文件到游戏对应目录
 */
class ResourceRepository(
    private val context: Context,
    private val useMirror: Boolean = true
) {

    private val smartClient = SmartDownloadClient(context = context)

    /**
     * 双源搜索。
     *
     * @param source 可选过滤："modrinth" / "curseforge" / ""（全部）
     */
    suspend fun search(
        query: String = "",
        projectType: String = "mod",
        categories: List<String> = emptyList(),
        gameVersions: List<String> = emptyList(),
        loaders: List<String> = emptyList(),
        sort: String = "downloads",
        limit: Int = 20,
        offset: Int = 0,
        source: String = "",
        categoryCfId: Int? = null
    ): ResourceSearchResult = withContext(Dispatchers.IO) {
        val allHits = mutableListOf<ModrinthSearchHit>()
        var total = 0
        // 分类映射按统一分类规则：某分类只在单侧存在（如 CurseForge 专有分类）时只搜那一侧；
        // 未选分类（categories 为空且 categoryCfId=null）时两侧都搜。
        val hasMrCategory = categories.isNotEmpty()
        val categorySelected = hasMrCategory || categoryCfId != null
        val allowCf = !categorySelected || categoryCfId != null
        val allowMr = !categorySelected || hasMrCategory
        // 旧实现两个源都用 runCatching 吞掉异常，接口挂了就静默返回空列表，
        // 界面显示「搜索 0 项」——用户只会以为真没结果（反馈 9f3404595e05 就是这个现象）
        var cfError: Throwable? = null
        var mrError: Throwable? = null
        var requested = 0

        // 避免 source=全部 时串行等待两个慢源（旧实现先 CF 后 MR，最坏 2 倍超时）。
        coroutineScope {
            val cfDeferred = if (allowCf && (source.isBlank() || source == "curseforge")) {
                requested++
                async {
                    runCatching {
                        CurseForgeApi.search(
                            query = query,
                            projectType = projectType,
                            loader = loaders.firstOrNull() ?: "",
                            gameVersion = gameVersions.firstOrNull() ?: "",
                            sort = if (query.isBlank()) "downloads" else sort,
                            limit = limit,
                            offset = offset,
                            categoryId = categoryCfId
                        )
                    }
                }
            } else null

            val mrDeferred = if (allowMr && projectType != "world" && (source.isBlank() || source == "modrinth")) {
                requested++
                async {
                    runCatching {
                        ModrinthApi.searchProjects(
                            query = query,
                            projectType = projectType,
                            categories = categories,
                            gameVersions = gameVersions,
                            loaders = loaders,
                            sort = if (query.isBlank()) "downloads" else sort,
                            limit = limit,
                            offset = offset,
                            useMirror = useMirror
                        )
                    }
                }
            } else null

            // 任一源失败不影响另一源（与旧逻辑 try/catch 语义一致）
            cfDeferred?.await()?.onSuccess {
                allHits.addAll(it.hits)
                total += it.total
            }?.onFailure { cfError = it }
            mrDeferred?.await()?.onSuccess {
                allHits.addAll(it.hits)
                total += it.totalHits
            }?.onFailure { mrError = it }
        }

        // 所有被请求的源都失败 → 抛出可读错误，让界面显示「搜索失败」而不是「0 项」
        val failed = listOfNotNull(cfError, mrError).count { true }
        if (allHits.isEmpty() && requested > 0 && failed >= requested) {
            val reasons = listOfNotNull(cfError?.message, mrError?.message).distinct()
            throw IllegalStateException("搜索失败：" + reasons.joinToString("；"))
        }

        if (allHits.size > 1) {
            allHits.sortByDescending { it.downloads }
        }
        ResourceSearchResult(hits = allHits, total = total)
    }

    /** 获取项目详情（按 source 路由） */
    suspend fun getDetail(projectId: String, source: String): ResourceDetail = withContext(Dispatchers.IO) {
        if (source == "curseforge") {
            CurseForgeApi.getProjectDetail(projectId)
        } else {
            val p = ModrinthApi.getProject(projectId, useMirror)
            ResourceDetail(
                id = p.id,
                slug = p.slug,
                title = p.title,
                description = p.description,
                body = p.body,
                iconUrl = p.iconUrl,
                downloads = p.downloads,
                followers = p.followers,
                categories = p.categories,
                loaders = p.loaders,
                gameVersions = p.gameVersions,
                license = p.license?.name ?: "",
                sourceUrl = p.sourceUrl ?: "",
                issuesUrl = p.issuesUrl ?: "",
                wikiUrl = p.wikiUrl ?: "",
                discordUrl = p.discordUrl ?: "",
                // gallery 的 url / title 都必须兜底：服务端存在 title: null 的项目，
                // 非空声明会在构造 ResourceGallery 时抛异常，整页加载失败
                gallery = (p.gallery ?: emptyList()).mapNotNull { g ->
                    val url = g.url?.trim().orEmpty()
                    if (url.isEmpty()) null else ResourceGallery(url, g.title.orEmpty())
                },
                dateCreated = p.dateCreated,
                dateModified = p.dateModified,
                source = "modrinth",
                projectType = ""
            )
        }
    }

    /** 获取版本列表（按 source 路由） */
    suspend fun getVersions(
        projectId: String,
        source: String,
        loader: String = "",
        gameVersion: String = ""
    ): List<ResourceVersion> = withContext(Dispatchers.IO) {
        if (source == "curseforge") {
            CurseForgeApi.getProjectFiles(projectId, loader, gameVersion)
        } else {
            // Gson 用 Unsafe 实例化 Kotlin data class，缺失/为 null 的字段会被注入 null（绕过默认值），
            // 任何一处未兜底都会在映射时抛"message 为 null 的 NPE"导致整批版本加载失败（详见 ModDetail 日志）。
            // 因此对所有字段兜底，并按版本粒度 try 单条失败不拖垮整批。
            val rawVersions = ModrinthApi.getProjectVersions(projectId, useMirror) ?: emptyList()
            rawVersions.mapNotNull { v ->
                val files = v.files.orEmpty()
                val primary = files.firstOrNull { it.primary } ?: files.firstOrNull()
                runCatching {
                    ResourceVersion(
                        id = v.id ?: "",
                        name = v.name ?: "",
                        versionNumber = v.versionNumber ?: "",
                        datePublished = v.datePublished ?: "",
                        // 与 CurseForge 一致：没有可识别版本时兜底「未知版本」，避免在标签过滤里消失
                        gameVersions = v.gameVersions.orEmpty().ifEmpty {
                            listOf(McVersionGroups.UNKNOWN)
                        },
                        loaders = v.loaders.orEmpty(),
                        releaseType = v.versionType ?: "release",
                        downloads = v.downloads.toLong(),
                        changelog = v.changelog ?: "",
                        primaryFile = primary?.let {
                            ResourceFile(
                                it.url ?: "",
                                it.filename ?: "",
                                it.size,
                                it.primary,
                                it.hashes?.get("sha1") ?: ""
                            )
                        },
                        files = files.map {
                            ResourceFile(
                                it.url ?: "",
                                it.filename ?: "",
                                it.size,
                                it.primary,
                                it.hashes?.get("sha1") ?: ""
                            )
                        },
                        dependencies = v.dependencies.orEmpty().map {
                            ResourceDependency(
                                projectId = it.projectId ?: "",
                                versionId = it.versionId ?: "",
                                fileName = it.fileName ?: "",
                                type = it.dependencyType ?: "required",
                                source = "modrinth"
                            )
                        },
                        source = "modrinth"
                    )
                }.getOrNull()
            }
        }
    }

    /**
     * 下载指定版本到游戏对应目录。
     *
     * @param isCancelled 取消轮询：返回 true 时下载尽快终止（半截 .part 保留供续传）
     * @return 下载完成后的文件路径
     */
    suspend fun downloadVersion(
        projectType: String,
        version: ResourceVersion,
        isCancelled: () -> Boolean = { false },
        onProgress: (downloaded: Long, total: Long, speed: Long) -> Unit = { _, _, _ -> }
    ): Result<File> = withContext(Dispatchers.IO) {
        val primaryFile = version.primaryFile ?: version.files.firstOrNull()
            ?: return@withContext Result.failure(Exception("该版本没有可下载的文件"))

        if (primaryFile.url.isBlank()) {
            return@withContext Result.failure(Exception("下载链接为空，该资源可能暂时不可用"))
        }

        val gameDir = GameConfig.getGameDir(context)
        val destDir = when (projectType) {
            "resourcepack" -> File(gameDir, "resourcepacks")
            "shader" -> File(gameDir, "shaderpacks")
            "datapack" -> File(gameDir, "datapacks")
            "modpack" -> File(gameDir, "modpacks")
            else -> GameConfig.getModsDir(gameDir)
        }
        destDir.mkdirs()

        val safeName = (primaryFile.filename.ifBlank { "${version.id}.jar" })
            .replace(Regex("""[^a-zA-Z0-9._\-]"""), "_")
        val destFile = File(destDir, safeName)

        // 若其他版本目录的 mods 已存在同名同 sha1 的文件，直接复制，避免重复下载
        if (projectType == "mod" && destFile.name.endsWith(".jar") && primaryFile.sha1.isNotBlank()) {
            val versionsDir = GameConfig.getVersionsDir(gameDir)
            val reuseTarget = findExistingMod(versionsDir, destFile.name, primaryFile.sha1)
            if (reuseTarget != null) {
                try {
                    destFile.parentFile?.mkdirs()
                    reuseTarget.copyTo(destFile, overwrite = true)
                    onProgress(primaryFile.size, primaryFile.size, 0)
                    return@withContext Result.success(destFile)
                } catch (_: Exception) {
                    // 复制失败则回退到正常下载
                }
            }
        }

        // 下载走 .part 临时文件，成功后改名到位：失败/取消保留 .part 供下次续传
        // （目标文件只有校验通过后才会生成，不会有坏文件混入游戏目录）
        val partFile = File(destDir, "$safeName.part")
        try {
            smartClient.download(
                originalUrl = primaryFile.url,
                targetFile = partFile,
                expectedSha1 = primaryFile.sha1.ifBlank { null },
                knownSize = primaryFile.size,
                isCancelled = isCancelled,
                onProgress = {
                    onProgress(it.downloaded, it.total, it.speed)
                }
            )
            if (destFile.exists()) destFile.delete()
            if (!partFile.renameTo(destFile)) {
                throw Exception("下载完成但写入失败: $safeName")
            }
            Result.success(destFile)
        } catch (e: Throwable) {
            // 取消不删除 .part（续传）；其余失败也保留半截文件，重试时从断点继续
            throw e
        }
    }

    /** 获取游戏 mods 目录（供 UI 展示下载落点） */
    fun getModsDir(): File = GameConfig.getModsDir(GameConfig.getGameDir(context))

    /**
     * 下载整合包项目图标到指定缓存文件（安装完成后写入版本图标）。
     * 整合包文件下载完成后立即取项目图标，
     * 安装包内没有图标时仍能显示整合包作者提供的图标。
     * 失败返回 null（图标缺失不影响安装）。
     */
    suspend fun downloadIcon(
        url: String,
        destFile: File,
        isCancelled: () -> Boolean = { false }
    ): File? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        try {
            destFile.parentFile?.mkdirs()
            destFile.delete()
            val result = smartClient.download(
                originalUrl = url,
                targetFile = destFile,
                isCancelled = isCancelled
            )
            destFile.takeIf { result.isSuccess && it.isFile && it.length() > 0 }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 查询某资源文件是否已安装在任一版本的 [folder]（mods/resourcepacks 等）目录：
     * 文件名 + SHA1 双重匹配，命中返回已有文件（用于前置模组等批量下载的本地去重）。
     */
    fun findInstalledFile(folder: String, fileName: String, expectedSha1: String): File? =
        findExistingFileInVersions(
            GameConfig.getVersionsDir(GameConfig.getGameDir(context)),
            folder, fileName, expectedSha1
        )

    fun versionFolderFor(projectType: String): String? = when (projectType) {
        "resourcepack" -> "resourcepacks"
        "shader" -> "shaderpacks"
        "datapack" -> "datapacks"
        "world" -> "saves"
        "modpack" -> null
        else -> "mods"
    }

    /**
     * 安装地图（世界）到选中的多个版本：
     *
     * CurseForge 的 world 文件是 zip 存档包，不能像资源包那样原样丢进 `saves/`——
     * 游戏只认 `saves/<世界名>/level.dat` 这样的目录。这里下载并校验 zip 后，
     * 按版本隔离规则解压到 `versions/<id>/saves` 或全局 `saves`，重名自动编号不覆盖。
     *
     * @return 各版本写入的世界目录
     */
    suspend fun installWorldForVersions(
        version: ResourceVersion,
        targetVersionIds: List<String>,
        isCancelled: () -> Boolean = { false },
        onProgress: (downloaded: Long, total: Long, speed: Long) -> Unit = { _, _, _ -> }
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        runCatching {
            val primaryFile = version.primaryFile ?: version.files.firstOrNull()
                ?: throw Exception("该版本没有可下载的文件")
            if (primaryFile.url.isBlank()) {
                throw Exception("下载链接为空，该资源可能暂时不可用")
            }
            if (targetVersionIds.isEmpty()) throw Exception("没有选择安装到的版本")
            val safeName = (primaryFile.filename.ifBlank { "${version.id}.zip" })
                .replace(Regex("""[^a-zA-Z0-9._\-]"""), "_")
            val cacheDir = File(context.cacheDir, "assets").apply { mkdirs() }
            val cacheFile = File(cacheDir, "world_${primaryFile.sha1.ifBlank { safeName }}")
            try {
                val download = smartClient.download(
                    originalUrl = primaryFile.url,
                    targetFile = cacheFile,
                    expectedSha1 = primaryFile.sha1.ifBlank { null },
                    knownSize = primaryFile.size,
                    isCancelled = isCancelled,
                    onProgress = { onProgress(it.downloaded, it.total, it.speed) }
                )
                if (download.isFailure) {
                    cacheFile.delete()
                    throw download.exceptionOrNull() ?: IOException("下载失败: ${primaryFile.filename.ifBlank { safeName }}")
                }
                if (!isValidZip(cacheFile)) {
                    cacheFile.delete()
                    throw IOException("下载的文件不是有效的 zip 存档包: ${primaryFile.filename.ifBlank { safeName }}")
                }
                val versionsDir = GameConfig.getVersionsDir(GameConfig.getGameDir(context))
                val gameDir = GameConfig.getGameDir(context)
                val worldNameHint = safeName
                    .removeSuffix(".zip").removeSuffix(".ZIP")
                    .ifBlank { version.versionNumber.ifBlank { version.name } }
                val installed = mutableListOf<File>()
                targetVersionIds.forEach { versionId ->
                    val isolated = runCatching {
                        val s = com.verse.explorer.core.data.VersionSettingsRepository(context)
                            .getVersionSettings(versionId)
                        s.usesGlobal || s.isolateGameDir
                    }.getOrDefault(true)
                    val savesDir = if (isolated) {
                        File(versionsDir, "$versionId/saves")
                    } else {
                        File(gameDir, "saves")
                    }
                    val manager = com.verse.explorer.core.world.WorldManager(
                        savesDir = savesDir,
                        backupsDir = File(context.cacheDir, "world_backups")
                    )
                    val name = manager.importWorldArchive(cacheFile, preferredName = worldNameHint)
                        ?: throw IOException("地图解压失败：压缩包内未找到 level.dat")
                    installed.add(File(savesDir, name))
                }
                installed
            } finally {
                cacheFile.delete()
            }
        }
    }

    /**
     * 先下载到应用缓存，再复制到每个选中版本的 versions/<id>/<folder> 内，目标同名文件先删除。
     * 隔离安装：不写入全局目录。
     *
     * @param targetVersionIds 选中的游戏版本 id 列表
     * @return 各版本目录内的安装结果
     */
    /**
     * @param skipIfModIdInstalled 为 true 时（前置模组专用）：下载完成后先看目标版本里
     *        是否已有**同 ModID** 的 jar（文件名/版本不同也算已装），有就不再复制，
     *        避免同一个模组被装成两个文件。手动下载模组时保持 false，允许装新版本。
     */
    suspend fun downloadVersionForVersions(
        projectType: String,
        version: ResourceVersion,
        targetVersionIds: List<String>,
        isCancelled: () -> Boolean = { false },
        onProgress: (downloaded: Long, total: Long, speed: Long) -> Unit = { _, _, _ -> },
        skipIfModIdInstalled: Boolean = false
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        runCatching {
            val primaryFile = version.primaryFile ?: version.files.firstOrNull()
                ?: throw Exception("该版本没有可下载的文件")
            if (primaryFile.url.isBlank()) {
                throw Exception("下载链接为空，该资源可能暂时不可用")
            }
            val folder = versionFolderFor(projectType)
                ?: throw Exception("该资源类型不支持按版本安装")

            val safeName = (primaryFile.filename.ifBlank { "${version.id}.jar" })
                .replace(Regex("""[^a-zA-Z0-9._\-]"""), "_")
            val gameDir = GameConfig.getGameDir(context)

            val cacheDir = File(context.cacheDir, "assets")
            cacheDir.mkdirs()
            val cacheFile = File(cacheDir, primaryFile.sha1.ifBlank { safeName })

            try {
                // 版本内复用：任一版本的对应文件夹里
                // 已有同名同 SHA1 的文件时直接复制，避免重复下载
                var reused = false
                if (primaryFile.sha1.isNotBlank()) {
                    val reuseSource = findExistingFileInVersions(
                        GameConfig.getVersionsDir(gameDir), folder, safeName, primaryFile.sha1
                    )
                    if (reuseSource != null) {
                        runCatching {
                            reuseSource.copyTo(cacheFile, overwrite = true)
                            onProgress(primaryFile.size, primaryFile.size, 0)
                            reused = true
                        }
                    }
                }
                if (!reused) {
                    val result = smartClient.download(
                        originalUrl = primaryFile.url,
                        targetFile = cacheFile,
                        expectedSha1 = primaryFile.sha1.ifBlank { null },
                        knownSize = primaryFile.size,
                        isCancelled = isCancelled,
                        onProgress = {
                            onProgress(it.downloaded, it.total, it.speed)
                        }
                    )
                    // 结果必须判！旧实现丢弃了返回值：下载失败（所有镜像不可用 / SHA1 不符）
                    // 也照样往下走，把残缺的 .part 拷进 mods 并回报「下载完成」。
                    // 用户侧表现是「下载完成但游戏起不来」，日志里那次失败之后紧跟着一条
                    // `zip END header not found`——整个 mods 目录被一个半截 jar 拖崩
                    // （1.6.8 反馈「不装 MOD 也报冲突/原版也崩」）。
                    if (result.isFailure) {
                        cacheFile.delete()
                        throw result.exceptionOrNull()
                            ?: IOException("下载失败: ${primaryFile.filename.ifBlank { safeName }}")
                    }
                    // 双保险：JAR 类资源落盘前必须能当 zip 打开
                    if (safeName.endsWith(".jar", ignoreCase = true) && !isValidZip(cacheFile)) {
                        cacheFile.delete()
                        throw IOException("下载的文件不完整（不是有效 jar）: $safeName")
                    }
                }

                val versionsDir = GameConfig.getVersionsDir(gameDir)
                val installed = mutableListOf<File>()
                // 前置模组：按 ModID 判「这个模组是否已在该版本里」，避免同名模组装两份
                val newModIds = if (skipIfModIdInstalled && projectType == "mod") {
                    ModJarInspector.readModIds(cacheFile)
                } else {
                    emptySet()
                }
                targetVersionIds.forEach { versionId ->
                    // 落盘目录必须与启动时的 runDir 语义一致（见 LaunchDirectoryPolicy）：
                    // 版本隔离 → versions/<id>/mods；共享目录 → <gameDir>/mods。
                    // 旧实现一律写 versions/<id>/mods，关闭隔离的实例里游戏读的是
                    // gameDir/mods，于是「下载成功但模组装不上」（用户反馈的模组安装问题）。
                    val isolated = runCatching {
                        val s = com.verse.explorer.core.data.VersionSettingsRepository(context)
                            .getVersionSettings(versionId)
                        s.usesGlobal || s.isolateGameDir
                    }.getOrDefault(true)
                    val targetFolder = if (isolated) {
                        File(File(versionsDir, versionId), folder)
                    } else {
                        File(gameDir, folder)
                    }
                    targetFolder.mkdirs()
                    val targetFile = File(targetFolder, safeName)
                    if (newModIds.isNotEmpty()) {
                        val already = newModIds.any { id ->
                            ModJarInspector.hasModId(targetFolder, id, excludeFile = targetFile)
                        }
                        if (already) {
                            // 目标版本已有同一 ModID 的其它版本文件：保留原文件，不再复制
                            return@forEach
                        }
                    }
                    if (targetFile.exists() && !targetFile.delete()) {
                        throw IOException("无法覆盖已存在的文件: ${targetFile.absolutePath}")
                    }
                    cacheFile.copyTo(targetFile)
                    installed.add(targetFile)
                }
                installed
            } finally {
                cacheFile.delete()
            }
        }
    }

    /**
     * 下载单个资源文件并复制到任意目标文件夹。
     *
     * 用于 Rust 版（Horizon）这类不按 `versions/<id>/<folder>` 布局的实例：那里的材质包
     * 固定读 `<家目录>/resourcepacks`，光影读 `<家目录>/shaderpacks`，没有版本子目录。
     * 下载、SHA1 校验、同名覆盖、进度回调与 [downloadVersionForVersions] 共用同一套实现，
     * 避免两处逻辑漂移（一边能续传一边不能这种）。
     *
     * @param targetFolders 目标目录列表，不存在会自动创建
     * @return 实际写入的文件列表
     */
    suspend fun downloadVersionToFolders(
        version: ResourceVersion,
        targetFolders: List<File>,
        isCancelled: () -> Boolean = { false },
        onProgress: (downloaded: Long, total: Long, speed: Long) -> Unit = { _, _, _ -> }
    ): Result<List<File>> = withContext(Dispatchers.IO) {
        runCatching {
            val primaryFile = version.primaryFile ?: version.files.firstOrNull()
                ?: throw Exception("该版本没有可下载的文件")
            if (primaryFile.url.isBlank()) {
                throw Exception("下载链接为空，该资源可能暂时不可用")
            }
            if (targetFolders.isEmpty()) throw Exception("没有可写入的目标目录")

            val safeName = (primaryFile.filename.ifBlank { "${version.id}.zip" })
                .replace(Regex("""[^a-zA-Z0-9._\-]"""), "_")
            val cacheDir = File(context.cacheDir, "assets").apply { mkdirs() }
            val cacheFile = File(cacheDir, primaryFile.sha1.ifBlank { safeName })

            try {
                // 目标目录里已有同名同 SHA1 的文件就直接复用，装第二遍时不必重下
                var reused = false
                if (primaryFile.sha1.isNotBlank()) {
                    val found = targetFolders.firstNotNullOfOrNull { dir ->
                        val candidate = File(dir, safeName)
                        if (!candidate.isFile || candidate.length() == 0L) return@firstNotNullOfOrNull null
                        runCatching {
                            if (FileUtils.calculateSha1(candidate)
                                    .equals(primaryFile.sha1, ignoreCase = true)) candidate else null
                        }.getOrNull()
                    }
                    if (found != null) {
                        runCatching {
                            found.copyTo(cacheFile, overwrite = true)
                            onProgress(primaryFile.size, primaryFile.size, 0)
                            reused = true
                        }
                    }
                }
                if (!reused) {
                    val result = smartClient.download(
                        originalUrl = primaryFile.url,
                        targetFile = cacheFile,
                        expectedSha1 = primaryFile.sha1.ifBlank { null },
                        knownSize = primaryFile.size,
                        isCancelled = isCancelled,
                        onProgress = { onProgress(it.downloaded, it.total, it.speed) }
                    )
                    // 同 downloadVersionForVersions：失败必须中断，不能拿半截文件落盘
                    if (result.isFailure) {
                        cacheFile.delete()
                        throw result.exceptionOrNull()
                            ?: IOException("下载失败: ${primaryFile.filename.ifBlank { safeName }}")
                    }
                    if (safeName.endsWith(".jar", ignoreCase = true) && !isValidZip(cacheFile)) {
                        cacheFile.delete()
                        throw IOException("下载的文件不完整（不是有效 jar）: $safeName")
                    }
                }

                val installed = mutableListOf<File>()
                targetFolders.forEach { dir ->
                    if (!dir.isDirectory && !dir.mkdirs()) {
                        throw IOException("无法创建目录: ${dir.absolutePath}")
                    }
                    val target = File(dir, safeName)
                    if (target.exists() && !target.delete()) {
                        throw IOException("无法覆盖已存在的文件: ${target.absolutePath}")
                    }
                    cacheFile.copyTo(target, overwrite = true)
                    installed.add(target)
                }
                installed
            } finally {
                cacheFile.delete()
            }
        }
    }

    /**
     * 在 VERSIONS_DIR 下所有版本目录的 mods 子目录中查找同名且同 SHA1 的 mod 文件
     */
    private fun findExistingMod(versionsDir: File, fileName: String, expectedSha1: String): File? =
        findExistingFileInVersions(versionsDir, "mods", fileName, expectedSha1)

    /**
     * 能否作为 zip 打开（中心目录可读）。
     *
     * 半截下载的文件长度可能看着正常，但缺少 zip 结尾的中心目录 —— Fabric/Forge
     * 扫描模组时会直接抛 `zip END header not found` 并让整个游戏起不来。
     */
    private fun isValidZip(file: File): Boolean = runCatching {
        java.util.zip.ZipFile(file).use { zip -> zip.entries().hasMoreElements() }
    }.getOrDefault(false)

    /** 在所有版本目录的 [folder] 子目录中查找同名且同 SHA1 的文件，找到则返回，否则返回 null */
    private fun findExistingFileInVersions(
        versionsDir: File,
        folder: String,
        fileName: String,
        expectedSha1: String
    ): File? {
        val versionDirs = versionsDir.listFiles { f -> f.isDirectory } ?: return null
        for (dir in versionDirs) {
            val candidate = File(File(dir, folder), fileName)
            if (!candidate.isFile || candidate.length() == 0L) continue
            try {
                val actualSha1 = FileUtils.calculateSha1(candidate)
                if (actualSha1.equals(expectedSha1, ignoreCase = true)) {
                    return candidate
                }
            } catch (_: Exception) {
                continue
            }
        }
        return null
    }
}