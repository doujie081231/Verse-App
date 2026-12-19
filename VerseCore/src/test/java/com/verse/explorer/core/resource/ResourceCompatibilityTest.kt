package com.verse.explorer.core.resource

import com.verse.explorer.core.domain.model.version.LoaderVersionOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 兼容性判定行为锁（对齐 ZL2 isVersionAdapt / isCompatibleWith）：
 * 1.20.1-Forge 实例不能被 26.4 / Fabric 的模组命中；依赖找不到适配版本时必须返回 null，不回退到老版本。
 */
class ResourceCompatibilityTest {

    private fun version(
        id: String,
        gameVersions: List<String>,
        loaders: List<String>,
        date: String = "2026-01-01T00:00:00Z"
    ) = ResourceVersion(
        id = id,
        versionNumber = id,
        datePublished = date,
        gameVersions = gameVersions,
        loaders = loaders,
        primaryFile = ResourceFile(url = "https://example.com/$id.jar", filename = "$id.jar")
    )

    private val forge1201 = ResourceTarget("1.20.1-Forge", "1.20.1", setOf("forge"))
    private val fabric264 = ResourceTarget("26.4-Fabric", "26.4", setOf("fabric"))

    @Test
    fun rejectsModForOtherGameVersionOrLoader() {
        val mod264 = version("xaerominimap-26.4", listOf("26.4"), listOf("forge"))
        val modFabric1201 = version("mod-fabric-1.20.1", listOf("1.20.1"), listOf("fabric"))
        val modForge1201 = version("mod-forge-1.20.1", listOf("1.20.1"), listOf("forge"))

        assertFalse(ResourceCompatibility.isCompatible(mod264, forge1201, checkLoader = true))
        assertFalse(ResourceCompatibility.isCompatible(modFabric1201, forge1201, checkLoader = true))
        assertTrue(ResourceCompatibility.isCompatible(modForge1201, forge1201, checkLoader = true))
        // 模组文件也不能装进 26.4 Fabric 实例（版本不同）
        assertFalse(ResourceCompatibility.isCompatible(modForge1201, fabric264, checkLoader = true))
    }

    @Test
    fun vanillaInstanceRejectsLoaderMod() {
        val vanilla = ResourceTarget("1.20.1", "1.20.1", emptySet())
        val modForge = version("m", listOf("1.20.1"), listOf("forge"))
        assertFalse(ResourceCompatibility.isCompatible(modForge, vanilla, checkLoader = true))
        // 资源包/光影不校验加载器
        val pack = version("pack", listOf("1.20.1"), listOf("minecraft"))
        assertTrue(ResourceCompatibility.isCompatible(pack, vanilla, checkLoader = false))
    }

    @Test
    fun dependencyPickNeverFallsBackToIncompatibleVersion() {
        // 依赖只有 1.16.5 / 1.12.2 的构建：1.20.1 实例必须解析失败，而不是拿 1.16.5 凑数
        val onlyOld = listOf(
            version("lib-1.12.2", listOf("1.12.2"), listOf("forge"), "2026-05-01T00:00:00Z"),
            version("lib-1.16.5", listOf("1.16.5"), listOf("forge"), "2026-06-01T00:00:00Z")
        )
        assertNull(ResourceCompatibility.pickLatestCompatible(onlyOld, forge1201, modOnly = true))

        // 同一适配环境有多个构建时取最新发布的（datePublished 倒序第一个）
        val mixed = onlyOld + listOf(
            version("lib-1.20.1-old", listOf("1.20.1"), listOf("forge"), "2024-01-01T00:00:00Z"),
            version("lib-1.20.1-new", listOf("1.20.1"), listOf("forge"), "2026-02-01T00:00:00Z"),
            version("lib-1.20.1-fabric", listOf("1.20.1"), listOf("fabric"), "2026-03-01T00:00:00Z")
        )
        assertEquals(
            "lib-1.20.1-new",
            ResourceCompatibility.pickLatestCompatible(mixed, forge1201, modOnly = true)?.id
        )
    }

    @Test
    fun vanillaTargetStaysSelectableForModInstall() {
        // 原版实例（无加载器）装「支持同版本 MC 的模组」：适配标记仍为 false，
        // 但安装目标列表必须列出全部实例且默认仍能选中它，不能被「没有匹配实例」挡在安装之外
        val vanilla263 = ResourceTarget("26.3", "26.3", emptySet())
        val mod263fabric = version("mod-26.3-fabric", listOf("26.3"), listOf("fabric"))
        assertFalse(ResourceCompatibility.isCompatible(mod263fabric, vanilla263, checkLoader = true))

        val targets = listOf(vanilla263)
        val ordered = ResourceCompatibility.orderInstallTargets(
            targets = targets,
            id = { it.id },
            compatible = { ResourceCompatibility.isCompatible(mod263fabric, it, true) },
            hasLoader = { it.loaders.isNotEmpty() }
        )
        assertEquals(listOf("26.3"), ordered.map { it.id })
        val picked = ResourceCompatibility.pickDefaultInstallTarget(
            targets = ordered,
            id = { it.id },
            compatible = { ResourceCompatibility.isCompatible(mod263fabric, it, true) },
            preferredId = "26.3"
        )
        assertEquals("26.3", picked?.id)
    }

    @Test
    fun installTargetsKeepAllAndDefaultToCompatible() {
        // 26.4 Fabric 模组：最近使用的不兼容实例（1.20.1-Forge）不能当默认勾选，
        // 兼容的 26.4-Fabric 排前面并默认选中；不兼容实例仍保留在列表里可选
        val mod264 = version("mod-26.4-fabric", listOf("26.4"), listOf("fabric"))
        val targets = listOf(forge1201, fabric264)
        val ordered = ResourceCompatibility.orderInstallTargets(
            targets = targets,
            id = { it.id },
            compatible = { ResourceCompatibility.isCompatible(mod264, it, true) },
            hasLoader = { it.loaders.isNotEmpty() }
        )
        assertEquals(listOf("26.4-Fabric", "1.20.1-Forge"), ordered.map { it.id })
        val picked = ResourceCompatibility.pickDefaultInstallTarget(
            targets = ordered,
            id = { it.id },
            compatible = { ResourceCompatibility.isCompatible(mod264, it, true) },
            preferredId = "1.20.1-Forge"
        )
        assertEquals("26.4-Fabric", picked?.id)
    }

    @Test
    fun loaderVersionsSortNewestFirst() {
        val sorted = LoaderVersionOrder.sortDescendingStrings(
            listOf("47.0.1", "47.0.0", "47.4.29", "47.10.1", "47.4.9")
        )
        assertEquals(listOf("47.10.1", "47.4.29", "47.4.9", "47.0.1", "47.0.0"), sorted)
    }
}
