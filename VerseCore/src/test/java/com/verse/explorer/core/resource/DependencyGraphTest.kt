package com.verse.explorer.core.resource

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 依赖图展开的行为锁：与 ZL2 `_Download.Dependency.Tasks.kt` 的语义保持一致。
 */
class DependencyGraphTest {

    private fun version(
        id: String,
        projectId: String = "",
        deps: List<ResourceDependency> = emptyList()
    ) = ResourceVersion(
        id = id,
        versionNumber = id,
        primaryFile = ResourceFile(url = "https://example.com/$id.jar", filename = "$id.jar"),
        dependencies = deps,
        source = "modrinth"
    )

    private fun req(projectId: String, versionId: String = "") =
        ResourceDependency(projectId = projectId, versionId = versionId, type = "required")

    private fun opt(projectId: String) =
        ResourceDependency(projectId = projectId, type = "optional")

    @Test
    fun groupKeepsRequiredWhenProjectMarkedBothWays() {
        val groups = DependencyGraph.group(
            listOf(
                DependencyEdge("cloth-config", type = "optional"),
                DependencyEdge("fabric-api", type = "required"),
                DependencyEdge("cloth-config", type = "required"),
                DependencyEdge("", type = "required"),
                DependencyEdge("sodium", type = "incompatible")
            )
        )
        // 同时被标可选/必需的按必需处理，且只出现一次；空 projectId 与 incompatible 不进清单
        assertEquals(listOf("cloth-config", "fabric-api"), groups.required.map { it.projectId })
        assertTrue(groups.optional.isEmpty())
    }

    @Test
    fun groupSplitsOptionalSeparately() {
        val groups = DependencyGraph.group(
            listOf(
                DependencyEdge("fabric-api", type = "required"),
                DependencyEdge("indium", type = "optional")
            )
        )
        assertEquals(listOf("fabric-api"), groups.required.map { it.projectId })
        assertEquals(listOf("indium"), groups.optional.map { it.projectId })
    }

    @Test
    fun expandWalksRequiredChildrenRecursively() = runBlocking {
        val table = mapOf(
            "indium" to listOf(version("indium-1", deps = listOf(req("fabric-api")))),
            "fabric-api" to listOf(version("fabric-api-1", deps = listOf(req("fabric-language-kotlin")))),
            "fabric-language-kotlin" to listOf(version("flk-1"))
        )
        val plan = DependencyGraph.expand(
            roots = listOf(DependencyEdge("indium")),
            lookup = { id, _ -> table[id].orEmpty() },
            pick = { it.firstOrNull() }
        )
        assertEquals(
            listOf("fabric-language-kotlin", "fabric-api", "indium"),
            plan.items.map { it.projectId }
        )
        // 深层依赖排前面，主依赖在最后
        assertEquals(listOf(2, 1, 0), plan.items.map { it.depth })
        assertTrue(plan.failures.isEmpty())
    }

    @Test
    fun expandDoesNotFollowOptionalChildren() = runBlocking {
        val table = mapOf(
            "indium" to listOf(version("indium-1", deps = listOf(req("fabric-api"), opt("sodium")))),
            "fabric-api" to listOf(version("fabric-api-1")),
            "sodium" to listOf(version("sodium-1"))
        )
        val plan = DependencyGraph.expand(
            roots = listOf(DependencyEdge("indium")),
            lookup = { id, _ -> table[id].orEmpty() },
            pick = { it.firstOrNull() }
        )
        assertEquals(listOf("fabric-api", "indium"), plan.items.map { it.projectId })
    }

    @Test
    fun expandBreaksDependencyCycle() = runBlocking {
        val table = mapOf(
            "a" to listOf(version("a-1", deps = listOf(req("b")))),
            "b" to listOf(version("b-1", deps = listOf(req("a"))))
        )
        val plan = DependencyGraph.expand(
            roots = listOf(DependencyEdge("a")),
            lookup = { id, _ -> table[id].orEmpty() },
            pick = { it.firstOrNull() }
        )
        // 成环时每个项目只处理一次，不会无限递归
        assertEquals(listOf("b", "a"), plan.items.map { it.projectId })
    }

    @Test
    fun expandSkipsInstalledProjectsAndTheirChildren() = runBlocking {
        val table = mapOf(
            "indium" to listOf(version("indium-1", deps = listOf(req("fabric-api")))),
            "fabric-api" to listOf(version("fabric-api-1"))
        )
        val plan = DependencyGraph.expand(
            roots = listOf(DependencyEdge("indium"), DependencyEdge("fabric-api")),
            lookup = { id, _ -> table[id].orEmpty() },
            pick = { it.firstOrNull() },
            isInstalled = { it == "fabric-api" }
        )
        assertEquals(listOf("indium"), plan.items.map { it.projectId })
    }

    @Test
    fun expandHonoursExactVersionId() = runBlocking {
        val table = mapOf(
            "indium" to listOf(version("indium-new"), version("indium-old"))
        )
        val plan = DependencyGraph.expand(
            roots = listOf(DependencyEdge("indium", versionId = "indium-old")),
            lookup = { id, _ -> table[id].orEmpty() },
            // pick 会取最新版，指定了精确版本时不应走到这里
            pick = { it.firstOrNull() }
        )
        assertEquals(listOf("indium-old"), plan.items.map { it.version.id })
    }

    @Test
    fun expandRecordsFailureWhenNoCompatibleVersion() = runBlocking {
        val plan = DependencyGraph.expand(
            roots = listOf(DependencyEdge("missing")),
            lookup = { _, _ -> emptyList() },
            pick = { it.firstOrNull() }
        )
        assertTrue(plan.items.isEmpty())
        assertEquals(listOf("missing"), plan.failures.map { it.projectId })
    }

    @Test
    fun expandStopsAtProjectBudget() = runBlocking {
        // 一条长链：p0 -> p1 -> ... -> p9，上限设 3 时只处理 3 个
        val table = (0 until 10).associate { i ->
            "p$i" to listOf(
                version(
                    "p$i-v1",
                    deps = if (i < 9) listOf(req("p${i + 1}")) else emptyList()
                )
            )
        }
        val plan = DependencyGraph.expand(
            roots = listOf(DependencyEdge("p0")),
            lookup = { id, _ -> table[id].orEmpty() },
            pick = { it.firstOrNull() },
            maxProjects = 3
        )
        assertEquals(3, plan.items.size)
    }
}
