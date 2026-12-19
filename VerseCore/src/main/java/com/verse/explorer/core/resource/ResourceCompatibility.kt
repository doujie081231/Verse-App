package com.verse.explorer.core.resource

/**
 * 目标实例的兼容性上下文：一个本地游戏版本的 MC 版本 + 已装模组加载器。
 *
 * 由调用方（VerseApp 的 `ModFilterResolver`）解析版本 json 后传入，
 * 核心模块保持纯函数、不依赖 Android 与文件系统，便于单测。
 */
data class ResourceTarget(
    val id: String,
    val mcVersion: String?,
    val loaders: Set<String>
)

/**
 * 资源文件与目标实例的兼容性判定，规则对齐 ZL2：
 *
 *  - 安装校验 / 适配标记：`ui/screens/content/download/assets/elements/DownloadAssetsElements.kt` 的 `isVersionAdapt`
 *  - 依赖版本挑选：`game/download/assets/_Download.Dependency.Tasks.kt` 的 `isCompatibleWith`
 *
 * 关键语义：**找不到适配版本时绝不回退到任意版本**（ZL2 记录解析失败），
 * 否则 1.20.1 实例会被装进 26.4 的模组，或依赖被解析成 1.16.5 / 1.12.2 的老版本。
 */
object ResourceCompatibility {

    fun normalizeLoaders(loaders: Collection<String>): Set<String> =
        loaders.mapNotNull { raw ->
            raw.trim().lowercase().takeIf { it.isNotEmpty() }
        }.toSet()

    /**
     * 该资源文件能否装进目标实例（安装校验）。
     *
     * 1. 目标 MC 版本已知时，资源声明的 gameVersions 必须包含它；
     *    资源没声明游戏版本（`未知版本`）时不拦，避免平台元数据缺失导致误杀。
     * 2. 只有模组才校验加载器：资源包/光影/数据包在 Modrinth 上的 loaders 含义不同，不能按模组规则卡。
     * 3. 加载器规则（`isVersionAdapt`）：资源没标加载器 → 适配；资源标了加载器但目标实例没有加载器信息
     *    → 不适配（原版实例不能装 Forge/Fabric 模组）；否则任一加载器相同即适配。
     */
    fun isCompatible(version: ResourceVersion, target: ResourceTarget, checkLoader: Boolean): Boolean {
        if (!matchesGameVersion(version, target)) return false
        if (!checkLoader) return true
        val versionLoaders = normalizeLoaders(version.loaders)
        if (versionLoaders.isEmpty()) return true
        val targetLoaders = normalizeLoaders(target.loaders)
        if (targetLoaders.isEmpty()) return false
        return versionLoaders.any { it in targetLoaders }
    }

    /**
     * 该资源版本能否作为目标实例的依赖（`isCompatibleWith`）：
     * 与安装校验同样的游戏版本要求；加载器仅在 [modOnly] 时校验，
     * 且目标实例加载器未知时放行（ZL2 同规则，避免原版/整合实例误判）。
     */
    fun isCompatibleForDependency(version: ResourceVersion, target: ResourceTarget, modOnly: Boolean): Boolean {
        if (!matchesGameVersion(version, target)) return false
        if (!modOnly) return true
        val versionLoaders = normalizeLoaders(version.loaders)
        if (versionLoaders.isEmpty()) return true
        val targetLoaders = normalizeLoaders(target.loaders)
        if (targetLoaders.isEmpty()) return true
        return versionLoaders.any { it in targetLoaders }
    }

    /**
     * 挑出依赖在目标实例上应该装的最新版本：先按发布时间倒序（ZL2 `initAll`），
     * 再取第一个 `isCompatibleWith` 的版本。没有适配版本返回 null，由调用方记解析失败。
     */
    fun pickLatestCompatible(
        versions: List<ResourceVersion>,
        target: ResourceTarget,
        modOnly: Boolean
    ): ResourceVersion? {
        return versions
            .asSequence()
            .filter { it.primaryFile != null || it.files.isNotEmpty() }
            .sortedByDescending { it.datePublished.orEmpty() }
            .firstOrNull { isCompatibleForDependency(it, target, modOnly) }
    }

    /**
     * 安装对话框里的目标实例顺序：列出全部实例、不做过滤；
     * 与所选文件兼容的排最前，同为兼容/不兼容时带模组加载器的排前（仅模组需要排）。
     */
    fun <T> orderInstallTargets(
        targets: List<T>,
        id: (T) -> String,
        compatible: (T) -> Boolean,
        hasLoader: (T) -> Boolean = { true }
    ): List<T> = targets.sortedWith(
        compareByDescending<T> { compatible(it) }
            .thenByDescending { hasLoader(it) }
    )

    /**
     * 安装对话框的默认勾选实例：
     * 优先「最近使用且兼容」→ 任一兼容 → 最近使用（无兼容实例时，如原版实例装模组）→ 第一个实例。
     * 只影响默认勾选，不阻止用户手动选择其他实例。
     */
    fun <T> pickDefaultInstallTarget(
        targets: List<T>,
        id: (T) -> String,
        compatible: (T) -> Boolean,
        preferredId: String?
    ): T? = targets.firstOrNull { id(it) == preferredId && compatible(it) }
        ?: targets.firstOrNull { compatible(it) }
        ?: targets.firstOrNull { id(it) == preferredId }
        ?: targets.firstOrNull()

    private fun matchesGameVersion(version: ResourceVersion, target: ResourceTarget): Boolean {
        val targetMc = target.mcVersion?.trim().orEmpty()
        if (targetMc.isEmpty()) return true
        val declared = version.gameVersions.filter { it.isNotBlank() && it != McVersionGroups.UNKNOWN }
        if (declared.isEmpty()) return true
        return declared.any { it.equals(targetMc, ignoreCase = true) }
    }
}
