package com.verse.explorer.app.horizon

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 派生包内容校验测试。
 *
 * 真机踩过的坑：早期版本在手机上自建过一份只有 registries/commands/items 的
 * `horizon-derived.zip`，它会一直躺在游戏目录里。只要判定是「文件存在且非空」，
 * 准备流程就会把这份残包交给引擎，引擎解包后报
 * "The derived pack lacks horizon-resources.json or facts.json"，
 * 而且每次启动都重演。所以必须按 zip 内容判定。
 */
class HorizonDerivedPackTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun zipOf(vararg names: String): File {
        val file = File(temp.newFolder(), "horizon-derived.zip")
        ZipOutputStream(file.outputStream()).use { out ->
            names.forEach { name ->
                out.putNextEntry(ZipEntry(name))
                out.write("{}".toByteArray())
                out.closeEntry()
            }
        }
        return file
    }

    @Test
    fun `含两个关键文件才算可用`() {
        val file = zipOf("horizon-resources.json", "facts.json", "registries.json")

        assertTrue(HorizonPrep.isValidDerivedPack(file))
    }

    @Test
    fun `带目录前缀也能认出来`() {
        val file = zipOf("derived/horizon-resources.json", "derived/facts.json")

        assertTrue(HorizonPrep.isValidDerivedPack(file))
    }

    @Test
    fun `只有原版 datagen 产物时判为不可用`() {
        // 这正是手机上自建那份包的样子：没有 facts.json / horizon-resources.json
        val file = zipOf("registries.json", "commands.json", "items.json")

        assertFalse(HorizonPrep.isValidDerivedPack(file))
    }

    @Test
    fun `缺一个关键文件也判为不可用`() {
        val file = zipOf("horizon-resources.json", "registries.json")

        assertFalse(HorizonPrep.isValidDerivedPack(file))
    }

    @Test
    fun `空文件与非 zip 内容都判为不可用`() {
        val empty = File(temp.newFolder(), "empty.zip").apply { createNewFile() }
        val html = File(temp.newFolder(), "error.zip").apply { writeText("<html>502 Bad Gateway</html>") }

        assertFalse(HorizonPrep.isValidDerivedPack(empty))
        assertFalse(HorizonPrep.isValidDerivedPack(html))
    }
}
