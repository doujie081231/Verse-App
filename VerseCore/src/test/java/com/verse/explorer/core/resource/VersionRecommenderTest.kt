package com.verse.explorer.core.resource

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 版本推荐分组的行为锁：与 ZL2 `mapWithVersions` / `isVersionAdapt` 语义一致。
 */
class VersionRecommenderTest {

    private fun version(
        id: String,
        gameVersions: List<String>,
        loaders: List<String>,
        published: String = "2025-01-01T00:00:00Z"
    ) = ResourceVersion(
        id = id,
        versionNumber = id,
        datePublished = published,
        gameVersions = gameVersions,
        loaders = loaders,
        primaryFile = ResourceFile(url = "https://example.com/$id.jar", filename = "$id.jar")
    )

    @Test
    fun groupSplitsByGameVersionAndLoader() {
        val groups = VersionRecommender.group(
            versions = listOf(
                version("a", listOf("1.20.1"), listOf("fabric")),
                version("b", listOf("1.20.1"), listOf("forge")),
                version("c", listOf("1.19.2"), listOf("fabric"))
            ),
            adaptGameVersion = null,
            adaptLoaders = emptySet()
        )
        assertEquals(3, groups.size)
        // 游戏版本从新到旧
        assertEquals(listOf("1.20.1", "1.20.1", "1.19.2"), groups.map { it.gameVersion })
        // 同一游戏版本下加载器按名称排序
        assertEquals(listOf("fabric", "forge"), groups.take(2).map { it.loader })
    }

    @Test
    fun versionWithMultipleGameVersionsAppearsInEachGroup() {
        val groups = VersionRecommender.group(
            versions = listOf(version("multi", listOf("1.20.1", "1.20.4"), listOf("fabric"))),
            adaptGameVersion = null,
            adaptLoaders = emptySet()
        )
        assertEquals(listOf("1.20.4", "1.20.1"), groups.map { it.gameVersion })
        assertTrue(groups.all { it.versions.single().id == "multi" })
    }

    @Test
    fun adaptedGroupMatchesCurrentGameVersionAndLoader() {
        val groups = VersionRecommender.group(
            versions = listOf(
                version("fabric-1201", listOf("1.20.1"), listOf("fabric")),
                version("forge-1201", listOf("1.20.1"), listOf("forge")),
                version("fabric-1192", listOf("1.19.2"), listOf("fabric"))
            ),
            adaptGameVersion = "1.20.1",
            adaptLoaders = setOf("Fabric")
        )
        val adapted = groups.filter { it.isAdapt }
        assertEquals(1, adapted.size)
        assertEquals("fabric", adapted.single().loader)
        assertEquals("1.20.1", adapted.single().gameVersion)
    }

    @Test
    fun loaderlessVersionIsAlwaysAdaptedOnMatchingGameVersion() {
        val groups = VersionRecommender.group(
            versions = listOf(version("plain", listOf("1.20.1"), emptyList())),
            adaptGameVersion = "1.20.1",
            adaptLoaders = setOf("fabric")
        )
        assertTrue(groups.single().isAdapt)
    }

    @Test
    fun loaderTaggedVersionIsNotAdaptedWhenLocalHasNoLoader() {
        val groups = VersionRecommender.group(
            versions = listOf(version("fabric-only", listOf("1.20.1"), listOf("fabric"))),
            adaptGameVersion = "1.20.1",
            adaptLoaders = emptySet()
        )
        assertFalse(groups.single().isAdapt)
    }

    @Test
    fun nothingIsAdaptedWithoutLocalVersion() {
        val groups = VersionRecommender.group(
            versions = listOf(version("a", listOf("1.20.1"), listOf("fabric"))),
            adaptGameVersion = null,
            adaptLoaders = setOf("fabric")
        )
        assertFalse(groups.single().isAdapt)
    }

    @Test
    fun gameVersionMustMatchExactly() {
        val groups = VersionRecommender.group(
            versions = listOf(version("a", listOf("1.20.1", "1.20.4"), listOf("fabric"))),
            adaptGameVersion = "1.20.1",
            adaptLoaders = setOf("fabric")
        )
        assertEquals(listOf("1.20.1"), groups.filter { it.isAdapt }.map { it.gameVersion })
    }

    @Test
    fun recommendPicksMatchingGameVersionAndLoaderNewestFirst() {
        val recommendation = VersionRecommender.recommend(
            versions = listOf(
                version("fabric-old", listOf("1.20.1"), listOf("fabric"), "2024-06-01T00:00:00Z"),
                version("fabric-new", listOf("1.20.1"), listOf("fabric"), "2025-03-01T00:00:00Z"),
                version("forge-1201", listOf("1.20.1"), listOf("forge"), "2025-04-01T00:00:00Z"),
                version("fabric-1192", listOf("1.19.2"), listOf("fabric"), "2025-05-01T00:00:00Z")
            ),
            adaptGameVersion = "1.20.1",
            adaptLoaders = setOf("fabric")
        )
        val recommended = recommendation.recommended!!
        // 只收 1.20.1 + fabric，最新的排最前
        assertEquals(listOf("fabric-new", "fabric-old"), recommended.versions.map { it.id })
        assertEquals("1.20.1", recommended.gameVersion)
        assertEquals("fabric", recommended.loader)
        assertTrue(recommended.isAdapt)
    }

    @Test
    fun recommendRemovesDuplicatesFromOthers() {
        val recommendation = VersionRecommender.recommend(
            versions = listOf(
                version("fabric-1201", listOf("1.20.1"), listOf("fabric")),
                version("forge-1201", listOf("1.20.1"), listOf("forge"))
            ),
            adaptGameVersion = "1.20.1",
            adaptLoaders = setOf("fabric")
        )
        assertEquals(listOf("fabric-1201"), recommendation.recommended!!.versions.map { it.id })
        // 推荐组已展示 fabric 那一条，其余分组里只剩 forge
        val remainingIds = recommendation.others.flatMap { group -> group.versions.map { it.id } }
        assertEquals(listOf("forge-1201"), remainingIds)
    }

    @Test
    fun recommendIsNullWhenNoCompatibleVersion() {
        val recommendation = VersionRecommender.recommend(
            versions = listOf(version("fabric-1192", listOf("1.19.2"), listOf("fabric"))),
            adaptGameVersion = "1.20.1",
            adaptLoaders = setOf("fabric")
        )
        assertNull(recommendation.recommended)
        // 没有推荐时仍保留全部普通分组
        assertEquals(1, recommendation.others.size)
    }

    @Test
    fun recommendIsNullWithoutLocalVersion() {
        val recommendation = VersionRecommender.recommend(
            versions = listOf(version("fabric-1201", listOf("1.20.1"), listOf("fabric"))),
            adaptGameVersion = null,
            adaptLoaders = setOf("fabric")
        )
        assertNull(recommendation.recommended)
        assertEquals(1, recommendation.others.size)
    }

    @Test
    fun recommendAcceptsLoaderlessVersionForResourcePack() {
        val recommendation = VersionRecommender.recommend(
            versions = listOf(
                version("pack-a", listOf("1.20.1"), emptyList(), "2025-02-01T00:00:00Z"),
                version("pack-b", listOf("1.20.1"), emptyList(), "2025-03-01T00:00:00Z")
            ),
            adaptGameVersion = "1.20.1",
            adaptLoaders = emptySet()
        )
        assertEquals(listOf("pack-b", "pack-a"), recommendation.recommended!!.versions.map { it.id })
        assertNull(recommendation.recommended!!.loader)
    }

    @Test
    fun emptyInputGivesEmptyGroups() {
        assertTrue(
            VersionRecommender.group(emptyList(), "1.20.1", setOf("fabric")).isEmpty()
        )
    }
}
