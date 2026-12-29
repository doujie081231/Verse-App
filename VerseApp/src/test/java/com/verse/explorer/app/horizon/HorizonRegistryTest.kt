package com.verse.explorer.app.horizon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Rust 模组目录解析：裁剪镜像与官方完整索引都能读出可安装版本 */
class HorizonRegistryTest {

    @Test
    fun `裁剪镜像索引解析出最新可下载版本`() {
        val json = """
            {"schema":1,"generated":"2026-12-29T17:11:34Z","mirror":true,"projects":[
              {"id":"zoom","kind":"native-mod","name":"Zoom","summary":"s",
               "authors":["a"],"license":"MIT","icon":"https://x/i.png","source":"https://x",
               "downloads":132300,"categories":["utility"],"tags":["port"],
               "versions":[{"version":"3.1.0","published":"2026-12-01","game":"26.4",
                 "file":{"name":"zoom-3.1.0.hmod",
                   "url":"https://github.com/horizon-rust/horizon-mods/releases/download/zoom-3.1.0/zoom-3.1.0.hmod",
                   "size":1234,"sha256":"abcd"}}]}
            ]}
        """.trimIndent()

        val projects = HorizonRegistry.parseIndex(json)!!
        assertEquals(1, projects.size)
        val p = projects[0]
        assertEquals("zoom", p.id)
        assertEquals(true, p.isNative)
        assertEquals("3.1.0", p.installable?.version)
        assertEquals("zoom-3.1.0.hmod", p.installable?.file?.name)
    }

    @Test
    fun `更高版本 schema 直接拒绝`() {
        assertNull(HorizonRegistry.parseIndex("""{"schema":2,"projects":[]}"""))
    }
}
