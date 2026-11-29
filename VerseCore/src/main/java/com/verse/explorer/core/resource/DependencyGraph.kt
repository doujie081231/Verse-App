package com.verse.explorer.core.resource

import kotlinx.coroutines.CancellationException

/**
 * 资源依赖边（对齐 Modrinth `version.dependencies[]` / CurseForge `file.dependencies[]`）。
 *
 * [type] 取值与平台一致：
 *  - required      必需前置，安装主资源时自动带上
 *  - optional      可选补全，由用户在安装对话框里自行勾选
 *  - incompatible  不兼容，仅在清单里提示，不参与安装
 *  - embedded      已内嵌在资源里，不参与安装
 */
data class DependencyEdge(
    val projectId: String,
    val versionId: String = "",
    val source: String = "modrinth",
    val type: String = TYPE_REQUIRED
) {
    companion object {
        const val TYPE_REQUIRED = "required"
        const val TYPE_OPTIONAL = "optional"
        const val TYPE_INCOMPATIBLE = "incompatible"
        const val TYPE_EMBEDDED = "embedded"
    }
}

/** 安装对话框里的两组清单 */
data class DependencyGroups(
    val required: List<DependencyEdge>,
    val optional: List<DependencyEdge>
) {
    val isEmpty: Boolean get() = required.isEmpty() && optional.isEmpty()
}

/** 依赖项目解析出的具体版本 */
data class PlannedDependency(
    val projectId: String,
    val source: String,
    /** 根依赖的标注类型；递归出来的子依赖一律按 required 处理 */
    val type: String,
    val version: ResourceVersion,
    /** 0 = 主资源直接依赖，1 = 前置的前置 */
    val depth: Int
) {
    val fileName: String
        get() {
            val primary = version.primaryFile ?: version.files.firstOrNull()
            val raw = primary?.filename?.takeIf { it.isNotBlank() } ?: "${version.id}.jar"
            return raw.replace(Regex("""[^a-zA-Z0-9._\-]"""), "_")
        }

    val sha1: String
        get() = (version.primaryFile ?: version.files.firstOrNull())?.sha1.orEmpty()
}

/** 解析失败的依赖（找不到适配版本 / 项目信息取不到） */
data class DependencyFailure(
    val projectId: String,
    val reason: String
)

data class DependencyPlan(
    /** 按解析顺序排列，前置的前置排在前面 */
    val items: List<PlannedDependency>,
    val failures: List<DependencyFailure>
)

/**
 * 资源依赖图：分组、去重、递归展开。
 *
 * 行为对齐 ZL2 `_Download.Dependency.Tasks.kt`：
 *  - 只有 REQUIRED 会被自动展开；OPTIONAL 只有用户勾选后才会作为根被处理
 *  - 同一个项目在整张依赖图里只处理一次（同时阻断依赖成环）
 *  - 本地已安装的项目不再重复安装，也不再展开它的前置
 *  - 展开数量有上限，异常元数据不会让依赖无限膨胀
 *  - 解析失败只记录、不中断整条依赖链
 */
object DependencyGraph {

    /** 单次安装允许处理的依赖项目上限 */
    const val MAX_PROJECTS = 64

    /**
     * 把依赖边分成「前置项目」「可选项目」两组。
     *
     * 同一项目在不同版本里可能一处标 required、一处标 optional，这里按最严合并：
     * 只要有一处标必需就按必需处理，避免把必装前置显示成可选、或反过来漏装。
     * 空 projectId 的边不可用（Modrinth 偶发只带 versionId），直接丢弃。
     */
    fun group(edges: List<DependencyEdge>): DependencyGroups {
        val usable = edges.filter { it.projectId.isNotBlank() }
        val requiredIds = usable.filter { it.type == DependencyEdge.TYPE_REQUIRED }.map { it.projectId }.toSet()
        val required = mutableListOf<DependencyEdge>()
        val optional = mutableListOf<DependencyEdge>()
        val seen = HashSet<String>()
        usable.forEach { edge ->
            if (!seen.add(edge.projectId)) return@forEach
            val normalized = if (edge.projectId in requiredIds) {
                edge.copy(type = DependencyEdge.TYPE_REQUIRED)
            } else {
                edge
            }
            when (normalized.type) {
                DependencyEdge.TYPE_REQUIRED -> required.add(normalized)
                DependencyEdge.TYPE_OPTIONAL -> optional.add(normalized)
            }
        }
        return DependencyGroups(required, optional)
    }

    /**
     * 递归展开依赖。
     *
     * @param roots 用户勾选的依赖（必装默认全选，可选按勾选）
     * @param lookup 取某个项目的全部版本（已按发布时间倒序）
     * @param pick 从版本列表里挑出适配当前目标游戏版本的版本
     * @param isInstalled 该项目是否已经装在目标版本的目录里
     */
    suspend fun expand(
        roots: List<DependencyEdge>,
        lookup: suspend (projectId: String, source: String) -> List<ResourceVersion>,
        pick: (List<ResourceVersion>) -> ResourceVersion?,
        isInstalled: (projectId: String) -> Boolean = { false },
        maxProjects: Int = MAX_PROJECTS
    ): DependencyPlan {
        val visited = HashSet<String>()
        val items = mutableListOf<PlannedDependency>()
        val failures = mutableListOf<DependencyFailure>()

        suspend fun visit(edge: DependencyEdge, depth: Int) {
            val projectId = edge.projectId
            if (projectId.isBlank()) return
            if (!visited.add(projectId)) return
            if (visited.size > maxProjects) {
                failures.add(DependencyFailure(projectId, "依赖数量超过上限（$maxProjects）"))
                return
            }
            // 已安装的项目不再重复装，也不再展开它的前置（ZL2 同策略）
            if (runCatching { isInstalled(projectId) }.getOrDefault(false)) return

            val versions = try {
                lookup(projectId, edge.source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failures.add(DependencyFailure(projectId, e.message ?: "版本列表获取失败"))
                return
            }

            // 主资源可能指定了精确的依赖版本，优先用它；取不到再按目标游戏版本挑选
            val picked = edge.versionId
                .takeIf { it.isNotBlank() }
                ?.let { id -> versions.firstOrNull { it.id == id } }
                ?: pick(versions)

            if (picked == null || (picked.primaryFile == null && picked.files.isEmpty())) {
                failures.add(DependencyFailure(projectId, "没有适配当前游戏版本的版本"))
                return
            }

            items.add(
                PlannedDependency(
                    projectId = projectId,
                    source = picked.source.ifBlank { edge.source },
                    type = edge.type,
                    version = picked,
                    depth = depth
                )
            )

            // 只有 REQUIRED 子依赖会被自动展开；顺序上先登记父级，结果里按依赖深度排序
            picked.dependencies
                .asSequence()
                .filter { it.type == DependencyEdge.TYPE_REQUIRED && it.projectId.isNotBlank() }
                .forEach { child ->
                    visit(
                        DependencyEdge(
                            projectId = child.projectId,
                            versionId = child.versionId,
                            source = child.source.ifBlank { picked.source.ifBlank { edge.source } },
                            type = DependencyEdge.TYPE_REQUIRED
                        ),
                        depth + 1
                    )
                }
        }

        roots.forEach { visit(it, 0) }

        // 前置的前置排在前面，安装/提示顺序更符合直觉
        return DependencyPlan(
            items = items.sortedByDescending { it.depth },
            failures = failures
        )
    }
}
