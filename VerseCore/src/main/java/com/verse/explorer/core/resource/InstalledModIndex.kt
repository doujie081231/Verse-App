package com.verse.explorer.core.resource

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * 本地已装模组的「平台项目 id」索引。
 *
 * 为什么需要它：判断「某个前置是不是已经装了」必须用平台的项目 id 做键。
 * 按文件名判会因版本号变化而失效；按 jar 内 ModID 判也不可靠——Modrinth 的项目 slug
 * 与 fabric.mod.json 的 id 经常不是同一个词（项目 architectury-api / modid architectury、
 * 项目 cloth-config / modid cloth-config 之类），于是出现「已经装了还一直在推荐」。
 *
 * 做法：对 mods 目录里的 jar 算 SHA1，批量丢给 Modrinth `/version_files` 换回权威 project_id，
 * 结果按 hash 长期缓存（同一份文件不必重复查）。
 */
object InstalledModIndex {

    /** sha1 -> projectId；命中但平台没有该项目时记成空串，避免反复查询 */
    private val hashToProject = ConcurrentHashMap<String, String>()
    /** 文件路径|大小|改时间 -> sha1 */
    private val fileToSha1 = ConcurrentHashMap<String, String>()

    private const val LOOKUP_BATCH = 25

    fun sha1Of(file: File): String? {
        if (!file.isFile || file.length() == 0L) return null
        val key = "${file.absolutePath}|${file.length()}|${file.lastModified()}"
        fileToSha1[key]?.let { return it }
        val digest = runCatching {
            val md = MessageDigest.getInstance("SHA-1")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull() ?: return null
        fileToSha1[key] = digest
        return digest
    }

    /** 目录下所有 jar 的 (文件 -> sha1) */
    fun modHashes(modsDir: File?): List<Pair<File, String>> {
        if (modsDir == null || !modsDir.isDirectory) return emptyList()
        val jars = modsDir.listFiles { f ->
            f.isFile && (f.name.endsWith(".jar", true) || f.name.endsWith(".jar.disabled", true))
        } ?: return emptyList()
        return jars.mapNotNull { jar -> sha1Of(jar)?.let { jar to it } }
    }

    /**
     * 目录里已装模组对应的平台项目 id 集合（Modrinth）。
     * 查询失败时只返回已缓存的部分，不抛异常（依赖推荐降级为「按 ModID 兜底」）。
     */
    suspend fun projectIds(modsDir: File?): Set<String> {
        val hashes = modHashes(modsDir).map { it.second }
        if (hashes.isEmpty()) return emptySet()
        val unknown = hashes.filter { !hashToProject.containsKey(it) }.distinct()
        if (unknown.isNotEmpty()) {
            unknown.chunked(LOOKUP_BATCH).forEach { chunk ->
                val result = runCatching { ModrinthApi.getProjectIdsBySha1(chunk) }.getOrNull() ?: return@forEach
                chunk.forEach { h ->
                    // 平台没返回的也算查过了，记空串；成功命中的写 projectId
                    hashToProject[h] = result[h] ?: ""
                }
            }
        }
        return hashes.mapNotNull { hashToProject[it]?.takeIf { pid -> pid.isNotBlank() } }.toSet()
    }
}
