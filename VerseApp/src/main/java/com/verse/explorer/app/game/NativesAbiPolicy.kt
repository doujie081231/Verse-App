package com.verse.explorer.app.game

/**
 * APK 原生库目标 ABI 与 JNA 条目选择。
 *
 * 纯逻辑：设备 ABI 列表由调用方从 Build 读取后传入。
 */
internal object NativesAbiPolicy {

    private val packagedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

    /** 按设备顺序挑第一个 APK 实际打包的 ABI；未知设备按 arm64 处理 */
    fun resolve(supportedAbis: List<String>): String =
        supportedAbis.firstOrNull { it in packagedAbis } ?: "arm64-v8a"

    /**
     * jna.jar 内的原生库条目，**只列 Android 目标**。
     *
     * 通用 Maven 产物里的 `com/sun/jna/linux-*` 是 glibc 链接版本，在 Android 上
     * `dlopen` 会因缺少 `libc.so.6` 失败，报
     * `UnsatisfiedLinkError: library "libc.so.6" not found`。
     * 因此这里不做 linux 回退：宁可让调用方退到 APK 自带 so 或 assets，
     * 也不要把 glibc 版写进 `jna.boot.library.path`。
     */
    fun jnaEntries(abi: String): List<String> = when (abi) {
        "armeabi-v7a" -> listOf("com/sun/jna/android-arm/libjnidispatch.so")
        "x86_64" -> listOf("com/sun/jna/android-x86-64/libjnidispatch.so")
        "x86" -> listOf("com/sun/jna/android-x86/libjnidispatch.so")
        // arm64 与未知设备统一按 android-aarch64 处理
        else -> listOf("com/sun/jna/android-aarch64/libjnidispatch.so")
    }
}
