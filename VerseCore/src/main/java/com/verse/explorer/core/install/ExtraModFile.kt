package com.verse.explorer.core.install

/**
 * 随版本安装一起落盘的额外模组文件（典型场景：选 Fabric 时顺带装 Fabric API）。
 *
 * 只描述「下什么、校验什么、落到哪」，来源可以是 Modrinth / CurseForge 的任一文件；
 * 安装器只负责按 SHA1 校验后写入实例 mods 目录，不做平台相关逻辑。
 */
data class ExtraModFile(
    /** 直链下载地址 */
    val url: String,
    /** 目标文件名（保留平台给的原始文件名，避免重名覆盖） */
    val fileName: String,
    /** SHA1，空串表示不校验 */
    val sha1: String = "",
    /** 展示用名称（进度文案里出现，例如 "Fabric API 0.92.6+1.21.4"） */
    val label: String = "",
    /** 来源平台标识，"modrinth" / "curseforge"，用于日志 */
    val source: String = "modrinth"
)
