package com.verse.explorer.core.install.loader

import android.util.Log
import com.tungsten.fclcore.download.DefaultCacheRepository
import com.tungsten.fclcore.download.DefaultDependencyManager
import com.tungsten.fclcore.download.RemoteVersion
import com.tungsten.fclcore.download.fabric.FabricRemoteVersions
import com.tungsten.fclcore.download.forge.ForgeRemoteVersion
import com.tungsten.fclcore.download.optifine.OptiFineRemoteVersion
import com.tungsten.fclcore.game.DefaultGameRepository
import com.tungsten.fclcore.task.AsyncTaskExecutor
import com.tungsten.fclcore.task.TaskListener
import com.tungsten.fclcore.util.gson.JsonUtils
import com.verse.explorer.core.install.modpack.VerseDownloadProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * download 模块任务：ForgeInstallTask(新/旧版分派) / NeoForgeInstallTask /
 * FabricInstallTask / OptiFineInstallTask。
 *
 * - 安装器下载源用 BMCLAPI（BMCLAPIDownloadProvider）；
 * - 完成后把安装任务产出的补丁版本原样写回 versions/<id>/<id>.json（仅 id 改实命名、
 *   inheritsFrom 指向基础原版），库/参数/游戏JAR沿继承链由启动侧 resolve 合并——
 */
object FclLoaderInstaller {

    private const val BMCL = "https://bmclapi2.bangbang93.com"
    private const val FABRIC_META = "https://meta.fabricmc.net/v2/versions/loader"

    /**
     * Forge 安装器的候选下载地址（镜像优先，官方兜底）。
     *
     * `FileDownloadTask` 只在当前地址抛 IOException 时才换下一个候选，所以候选表里必须
     * 同时有官方地址；只给镜像时，镜像节点一 reset 就是硬失败。
     * 1.7.10 等老版本走的是 universal jar，文件名规则不同（取不到会 404），
     * 这条链路一直由 BMCLAPI 提供且实测可用，这里只补现代版的 installer 坐标。
     */
    private fun forgeInstallerUrls(mcVersion: String, loaderVersion: String): List<String> {
        val coord = "$mcVersion-$loaderVersion"
        return listOf(
            "$BMCL/forge/download?mcversion=$mcVersion&version=$loaderVersion" +
                "&branch=&category=installer&format=jar",
            "https://maven.minecraftforge.net/net/minecraftforge/forge/$coord/forge-$coord-installer.jar",
            "https://files.minecraftforge.net/maven/net/minecraftforge/forge/$coord/forge-$coord-installer.jar"
        )
    }

    suspend fun installFcl(
        gameDir: File,
        versionId: String,
        loaderType: String,
        loaderVersion: String,
        baseVersionId: String = versionId,
        newVersionId: String = "$versionId-$loaderType-$loaderVersion",
        progress: (String, Float) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            com.verse.explorer.core.log.DownloadLog.loader(
                "开始安装加载器: $loaderType $loaderVersion (版本=$versionId)"
            )
            progress("安装 $loaderType $loaderVersion...", 0.93f)

            val repo = DefaultGameRepository(gameDir)
            repo.refreshVersions()
            val base = repo.getVersion(baseVersionId)
                ?: throw IOException("版本 $baseVersionId 不存在")

            val dm = DefaultDependencyManager(
                repo,
                // 必须用多候选源：加载器的库（Fabric/Quilt 的 asm-*、sponge-mixin 等）
                // 全部由 LibraryDownloadTask → FileDownloadTask 下载，它只接受
                // DownloadProvider.injectURLWithCandidates 给出的候选列表并按序回退。
                // 直接用 BMCLAPIDownloadProvider 时只有一个 BMCLAPI 地址，
                // 该地址 403/404 或 302 到不可达的境外分发节点时，
                // 整条安装会以「Unable to download library ...」失败且没有任何兜底。
                // 与 ZL2 的 orderCandidates(official, mirror) 语义对齐。
                VerseDownloadProvider(BMCL),
                DefaultCacheRepository(File(com.tungsten.fclauncher.utils.FCLPath.CACHE_DIR).toPath())
            )

            val remote: RemoteVersion = when (loaderType) {
                "forge" -> ForgeRemoteVersion(
                    versionId,
                    loaderVersion,
                    Instant.now(),
                    // 安装器候选必须是「官方 + 镜像」两条，镜像只是加速而非唯一来源。
                    // 旧实现只给 BMCLAPI 的 /forge/download：镜像节点 Connection reset 时
                    // 整条安装立刻以「Unable to download ... Connection reset」失败，
                    // 用户看到的就是「所有版本的 Forge/NeoForge 都下不了」
                    // （1.6.7 反馈 + download.log 原文）。对齐 ZL2 的
                    // orderCandidates(official, mirror) 语义：官方地址始终留在候选里。
                    forgeInstallerUrls(versionId, loaderVersion)
                )
                "neoforge" -> {
                    // 与 FCL 一致：经 NeoForgeBMCLVersionList 按 MC 版本取远程版本
                    // （含 1.20.1 的 normalize 处理与正确的 BMCL 安装器 URL），
                    // 不再手工拼 installer.jar 路径。
                    val list = com.tungsten.fclcore.download.neoforge.NeoForgeBMCLVersionList(BMCL)
                    list.refreshAsync(versionId).join()
                    list.getVersion(versionId, loaderVersion).orElse(null)
                        ?: throw IOException("NeoForge $loaderVersion 不适用于 MC $versionId")
                }
                "fabric" -> FabricRemoteVersions.of(
                    versionId,
                    loaderVersion,
                    listOf("$FABRIC_META/$versionId/$loaderVersion")
                )
                "quilt" -> {
                    // Quilt 的远程版本类构造器是包内可见，只能经版本列表取：
                    // 列表会从 meta 拉全量组合（游戏版本 × 加载器版本）后按坐标精确命中。
                    // 拿不到说明该 Quilt 版本不适用于当前 MC 版本，直接给可读错误，
                    // 不要让用户误以为是网络问题。
                    val list = com.tungsten.fclcore.download.quilt.QuiltVersionList(dm.downloadProvider)
                    list.refreshAsync().join()
                    list.getVersion(versionId, loaderVersion).orElse(null)
                        ?: throw IOException("Quilt $loaderVersion 不适用于 MC $versionId")
                }
                "optifine" -> {
                    // 版本串 = type + "_" + patch（如 HD_U_I7 → type=HD_U, patch=I7），
                    // 拆分必须按最后一个下划线，否则拼成 /optifine/{mc}/HD/U_I7 404。
                    val type = loaderVersion.substringBeforeLast("_")
                    val patch = loaderVersion.substringAfterLast("_")
                    if (type.isBlank() || patch.isBlank() || patch == loaderVersion) {
                        throw IOException("OptiFine 版本格式错误: $loaderVersion")
                    }
                    OptiFineRemoteVersion(
                        versionId,
                        loaderVersion,
                        listOf("$BMCL/optifine/$versionId/$type/$patch"),
                        false
                    )
                }
                else -> throw IllegalArgumentException("不支持的加载器类型: $loaderType")
            }

            val installTask = remote.getInstallTask(dm, base)
            val executor = AsyncTaskExecutor(installTask)
            // Forge/NeoForge 的安装图包含大量库下载与处理器任务；只报开始/结束会让进度
            // 长时间停在 93%~97%。这里按任务完成数推进进度，并显示当前任务名。
            val totalTasks = AtomicInteger(0)
            val doneTasks = AtomicInteger(0)
            var lastReport = 0L
            executor.addTaskListener(object : TaskListener() {
                override fun onReady(task: com.tungsten.fclcore.task.Task<*>) {
                    totalTasks.incrementAndGet()
                }

                override fun onRunning(task: com.tungsten.fclcore.task.Task<*>) {
                    task.name?.let { Log.i("FclLoaderInstaller", it) }
                    progress(currentTaskText(task), 0.93f)
                }

                override fun onFinished(task: com.tungsten.fclcore.task.Task<*>) {
                    val total = totalTasks.get().coerceAtLeast(1)
                    val done = doneTasks.incrementAndGet().coerceAtMost(total)
                    progress(
                        currentTaskText(task),
                        (0.93f + 0.04f * done.toFloat() / total).coerceAtMost(0.97f)
                    )
                }

                override fun onPropertiesUpdate(task: com.tungsten.fclcore.task.Task<*>) {
                    val p = task.progressProperty().get()
                    if (p < 0.0 || p > 1.0) return
                    val total = totalTasks.get().coerceAtLeast(1)
                    val base = 0.93f + 0.04f * doneTasks.get().toFloat() / total
                    val now = System.currentTimeMillis()
                    if (now - lastReport < 250) return
                    lastReport = now
                    progress(
                        currentTaskText(task),
                        (base + 0.04f * p.toFloat()).coerceAtMost(0.97f)
                    )
                }
            })
            // 关键：本 fork 的 AsyncTaskExecutor.test() 内部会无条件 start()（重跑整个任务图），
            // 绝不能像旧实现那样 start() 后轮询 test()——那会让每条安装链路被并发重跑 N 次，
            // 处理器重复执行、安装器并发下载互相截断为 0 字节（zip END header not found）。
            executor.test()
            executor.getException()?.let { throw it }

            // 仅把 id 改为实命名（命名弹窗结果）、inheritsFrom 指向基础原版版本目录
            // （如官方 Forge/NeoForge 安装器内嵌 JSON 已带 inheritsFrom 则原样保留，
            //
            // 不再在此预合并库列表/参数/游戏JAR：全部沿继承链由启动侧 resolve() 合并
            //   { id, inheritsFrom: <原版>, libraries: [仅加载器库], arguments, mainClass, ... }
            //
            // 注意：安装任务返回的补丁 id 是 patch id（如 "forge"/"fabric-loader"），
            // 写盘时必须替换为 newId，否则版本列表会出现 patch 名的孤立条目。
            val patch = installTask.getResult()
                ?: throw IOException("安装器未返回补丁版本")
            val newId = newVersionId.ifBlank { "$versionId-$loaderType-$loaderVersion" }
            val written = if (patch.inheritsFrom.isNullOrEmpty() && patch.id != baseVersionId) {
                patch.setInheritsFrom(baseVersionId)
            } else {
                patch
            }.setId(newId)
            val dir = File(File(gameDir, "versions"), newId)
            if (!dir.exists()) dir.mkdirs()
            File(dir, "$newId.json").writeText(JsonUtils.GSON.toJson(written))
            // Forge 安装器已把所有加载器库放进 libraries/ 公共目录，无需复制 JAR；
            // 游戏 JAR 沿 inheritsFrom 继承链由启动器 resolve 后定位。
            Log.i("FclLoaderInstaller", "加载器版本已写入(继承式): $newId (inheritsFrom=${written.inheritsFrom ?: "无"}, libraries=${(written.libraries ?: emptyList()).size})")
            com.verse.explorer.core.log.DownloadLog.loader("加载器安装完成: $newId")

            progress("$loaderType 安装完成", 0.98f)
        }.onFailure { e ->
            com.verse.explorer.core.log.DownloadLog.loader(
                "加载器安装失败: $loaderType $loaderVersion — ${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    /**
     * 进度消息文案：优先用任务自己上报的 message（处理器会把安装器实时日志
     * 写进 message，如 "Running installertools ..."），没有则退回任务名。
     * 加载器安装阶段动辄 1~5 分钟，只显示任务名会让用户以为卡死。
     */
    private fun currentTaskText(task: com.tungsten.fclcore.task.Task<*>): String {
        // Task.message 是私有字段，只能经 messageProperty() 读
        val msg = runCatching { task.messageProperty().get() }.getOrNull()
        if (!msg.isNullOrBlank()) {
            return msg.lineSequence().lastOrNull { it.isNotBlank() }?.take(160) ?: msg.take(160)
        }
        return task.name ?: "安装中…"
    }
}