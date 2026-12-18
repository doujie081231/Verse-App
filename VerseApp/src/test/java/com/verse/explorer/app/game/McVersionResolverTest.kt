package com.verse.explorer.app.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 版本实例真实 MC 版本号解析测试。
 *
 * 反馈 14cfa79e635977f00f（1.7.8）：整合包实例 id 是包名，安装器保存的版本 json
 * 把游戏版本写在 patches 里，旧解析只读 clientVersion / inheritsFrom / id，
 * 结果 mcVersionMajor=0 → 跳过 Vulkan 环境注入 → 26.x 整合包报
 * `No supported graphics backend was found`。
 */
class McVersionResolverTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun writeVersion(id: String, json: String) {
        val dir = File(tmp.root, "versions/$id").apply { mkdirs() }
        File(dir, "$id.json").writeText(json)
    }

    @Test
    fun fclModpackPatches_resolvesGameVersion() {
        // 整合包安装器保存的版本 json：id 是包名，patches[0] 是 game 补丁
        writeVersion(
            "Fabulously Optimized",
            """{"id":"Fabulously Optimized","patches":[
                {"id":"game","version":"26.3","libraries":[]},
                {"id":"fabric","version":"0.18.3"}
            ]}"""
        )
        assertEquals("26.3", McVersionResolver.resolve(tmp.root, "Fabulously Optimized"))
    }

    @Test
    fun inheritsFromModpack_resolvesFromParentJson() {
        writeVersion(
            "FPS Modpack",
            """{"id":"FPS Modpack","inheritsFrom":"26.4","type":"release"}"""
        )
        writeVersion(
            "26.4",
            """{"id":"26.4","type":"release","libraries":[{"name":"net.minecraft:client:26.4"}]}"""
        )
        assertEquals("26.4", McVersionResolver.resolve(tmp.root, "FPS Modpack"))
    }

    @Test
    fun inheritsFromWithoutParentJson_resolvesTokenFromChain() {
        writeVersion(
            "MyPack",
            """{"id":"MyPack","inheritsFrom":"26.3"}"""
        )
        assertEquals("26.3", McVersionResolver.resolve(tmp.root, "MyPack"))
    }

    @Test
    fun clientVersion_resolves() {
        writeVersion(
            "PclPack",
            """{"id":"PclPack","clientVersion":"1.21.1"}"""
        )
        assertEquals("1.21.1", McVersionResolver.resolve(tmp.root, "PclPack"))
    }

    @Test
    fun launchFor_resolves() {
        writeVersion(
            "ZL Pack",
            """{"id":"ZL Pack","launchFor":{"infos":[{"name":"Minecraft","version":"26.2"}]}}"""
        )
        assertEquals("26.2", McVersionResolver.resolve(tmp.root, "ZL Pack"))
    }

    @Test
    fun minecraftLibrary_resolves() {
        writeVersion(
            "Library Pack",
            """{"id":"Library Pack","libraries":[{"name":"net.minecraft:client:1.21.4"}]}"""
        )
        assertEquals("1.21.4", McVersionResolver.resolve(tmp.root, "Library Pack"))
    }

    @Test
    fun fabricLoaderId_resolvesMcVersionNotLoaderVersion() {
        // 只有目录名时不能被 fabric-loader 的版本号 0.18.3 骗到
        val dir = File(tmp.root, "versions/fabric-loader-0.18.3-26.3").apply { mkdirs() }
        File(dir, "fabric-loader-0.18.3-26.3.json").writeText("""{}""")
        assertEquals("26.3", McVersionResolver.resolve(tmp.root, "fabric-loader-0.18.3-26.3"))
    }

    @Test
    fun legacyForgeId_resolves() {
        val id = "1.20.1-Forge"
        writeVersion(id, """{"id":"$id","inheritsFrom":"1.20.1"}""")
        writeVersion("1.20.1", """{"id":"1.20.1"}""")
        assertEquals("1.20.1", McVersionResolver.resolve(tmp.root, id))
        assertEquals(1, McVersionResolver.major("1.20.1"))
        assertEquals(26, McVersionResolver.major("26.3"))
    }

    @Test
    fun unknownId_returnsNull() {
        writeVersion("Fabulously Optimized", """{"id":"Fabulously Optimized"}""")
        assertNull(McVersionResolver.resolve(tmp.root, "Fabulously Optimized"))
    }
}
