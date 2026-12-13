package com.verse.explorer.launcher.fcl.launch

import com.verse.explorer.launcher.fcl.util.versioning.GameVersionNumber

/**
 * LWJGL 栈版本选择。
 *
 * 契约：>= 3.4.1 用 3.4.1；其余用 3.3.3；< 3.3.3 额外启用 lwjglX 兼容层。
 *
 * 版本号必须先归一化再比较：26.4 起 Mojang 自编译 LWJGL，版本形如 `3.4.3-mojang`。
 * GameVersionNumber 只认纯数字段，带 `-mojang` 会被当成 Simple 版本，与 Release 比较时
 * 恒返回 -1（Simple < Release），于是 3.4.3-mojang 反被判成"低于 3.4.1"，落到 3.3.3 栈
 * （3.3.3 套件里没有 org.lwjgl.sdl，26.4 直接 ClassNotFoundException: org.lwjgl.sdl.SDL）。
 * 这里按 FCL 上游语义（VersionNumber/ComparableVersion）先剥掉 -qualifier / +build 再比。
 */
object LwjglVersionPolicy {

    data class Selection(val version: String, val useLwjglX: Boolean)

    /**
     * 取版本号的数字主干：`3.4.3-mojang` -> `3.4.3`，`3.3.3+1` -> `3.3.3`。
     * 无法识别时原样返回（交给比较器兜底），空值返回 null。
     */
    @JvmStatic
    fun numeric(version: String?): String? {
        if (version == null) return null
        val trimmed = version.trim()
        if (trimmed.isEmpty()) return null
        var end = trimmed.length
        val dash = trimmed.indexOf('-')
        if (dash >= 0) end = dash
        val plus = trimmed.indexOf('+')
        if (plus in 0 until end) end = plus
        val head = trimmed.substring(0, end)
        return head.ifEmpty { trimmed }
    }

    @JvmStatic
    fun select(detectedVersion: String?): Selection {
        val normalized = numeric(detectedVersion) ?: return Selection("3.3.3", useLwjglX = false)
        return try {
            Selection(
                version = if (GameVersionNumber.compare(normalized, "3.4.1") >= 0) {
                    "3.4.1"
                } else {
                    "3.3.3"
                },
                useLwjglX = GameVersionNumber.compare(normalized, "3.3.3") < 0
            )
        } catch (t: Throwable) {
            Selection("3.3.3", useLwjglX = false)
        }
    }
}
