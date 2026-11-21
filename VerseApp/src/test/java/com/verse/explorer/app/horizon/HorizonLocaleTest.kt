package com.verse.explorer.app.horizon

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * options.txt 语言行改写。
 *
 * 引擎（`game/options.rs`）只认 `lang:<code>` 这一行，缺省 en_us；
 * 改写时必须保留用户其它设置，否则会把视距、按键、音量全清掉。
 */
class HorizonLocaleTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun options(content: String?): File {
        val file = File(temp.root, "options.txt")
        if (content != null) file.writeText(content)
        return file
    }

    @Test
    fun `文件不存在时只写语言行`() {
        val file = options(null)

        HorizonLocale.applyLanguageToFile(file, "zh_cn")

        assertEquals("lang:zh_cn\n", file.readText())
    }

    @Test
    fun `替换已有的语言行并保留其它设置`() {
        val file = options("version:3955\nlang:en_us\nfov:0.5\nrenderDistance:12\n")

        HorizonLocale.applyLanguageToFile(file, "zh_cn")

        val lines = file.readLines()
        assertTrue(lines.contains("lang:zh_cn"))
        assertTrue("不应出现旧的 en_us", lines.none { it == "lang:en_us" })
        assertEquals(4, lines.size)
        assertTrue(lines.contains("fov:0.5"))
        assertTrue(lines.contains("renderDistance:12"))
    }

    @Test
    fun `没有语言行时追加到末尾`() {
        val file = options("fov:0.5\n")

        HorizonLocale.applyLanguageToFile(file, "zh_cn")

        assertEquals(listOf("fov:0.5", "lang:zh_cn"), file.readLines())
    }

    @Test
    fun `重复调用保持幂等`() {
        val file = options("lang:en_us\nfov:0.5\n")

        HorizonLocale.applyLanguageToFile(file, "zh_cn")
        HorizonLocale.applyLanguageToFile(file, "zh_cn")

        assertEquals(listOf("lang:zh_cn", "fov:0.5"), file.readLines())
    }
}
