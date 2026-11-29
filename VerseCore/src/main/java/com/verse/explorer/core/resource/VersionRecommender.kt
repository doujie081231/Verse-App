package com.verse.explorer.core.resource

/**
 * 资源版本的推荐分组：同一个「游戏版本 + 模组加载器」下的所有版本聚在一起，
 * [isAdapt] 表示这一组是否适配当前选择的本地游戏版本。
 *
 * 对齐 ZL2 的 `VersionInfoMap`：详情页把版本按这两维分组，适配当前版本的那组
 * 打星标并默认展开，其余折叠——这就是它所谓的「版本推荐」。
 */
data class VersionGroup(
    val gameVersion: String,
    /** 该组对应的加载器（原样保留大小写）；null 表示资源没有标注加载器 */
    val loader: String?,
    val versions: List<ResourceVersion>,
    val isAdapt: Boolean
) {
    val key: String get() = "$gameVersion|${loader.orEmpty()}"
}

/**
 * 推荐结果：[recommended] 为置顶的推荐组，[others] 为其余按游戏版本划分的分组。
 */
data class VersionRecommendation(
    val recommended: VersionGroup?,
    val others: List<VersionGroup>
)

/**
 * 版本分组与推荐判定。
 *
 * 判定规则与 ZL2 `isVersionAdapt` 一致：
 *  1. 没有可判定的本地版本 → 所有组都不算适配
 *  2. 游戏版本必须与本地版本的 MC 版本完全相同
 *  3. 资源没标加载器 → 适配（纯客户端模组/资源包）
 *  4. 资源标了加载器、本地版本没有加载器信息 → 不适配
 *  5. 否则任一所标加载器与本地版本加载器相同即适配（多加载器组合取任一）
 */
object VersionRecommender {

    /**
     * @param versions 资源版本列表（调用方已按筛选条件过滤）
     * @param adaptGameVersion 当前本地版本的 MC 版本号；null 表示无版本可判定
     * @param adaptLoaders 当前本地版本的加载器（大小写不敏感），空集表示该版本无加载器信息
     */
    fun group(
        versions: List<ResourceVersion>,
        adaptGameVersion: String?,
        adaptLoaders: Set<String>
    ): List<VersionGroup> {
        if (versions.isEmpty()) return emptyList()

        val loadersNormalized = adaptLoaders.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val grouped = LinkedHashMap<Pair<String, String?>, MutableList<ResourceVersion>>()

        versions.forEach { version ->
            val labels: List<String?> = version.loaders.ifEmpty { listOf(null) }
            val gameVersions = version.gameVersions.ifEmpty { listOf(McVersionGroups.UNKNOWN) }
            gameVersions.forEach { gameVersion ->
                labels.forEach { loader ->
                    grouped.getOrPut(gameVersion to loader) { mutableListOf() }.add(version)
                }
            }
        }

        return grouped
            .map { (key, list) ->
                val (gameVersion, loader) = key
                VersionGroup(
                    gameVersion = gameVersion,
                    loader = loader,
                    versions = list,
                    isAdapt = isAdapt(adaptGameVersion, loadersNormalized, gameVersion, loader)
                )
            }
            .sortedWith(groupComparator())
    }

    /**
     * 计算出「推荐版本」分组：把与当前所选游戏版本完全匹配的版本单独提出来，
     * 对齐 FCL `RemoteModInfoPage.sortVersions` 的做法：
     *  - 模组（本地版本带加载器）：只收加载器也匹配的版本
     *  - 资源包/光影（本地版本无加载器信息）：收该游戏版本下没有标注加载器的版本
     *  - 推荐组内按发布时间从新到旧排序（最新的是最推荐的）
     *
     * @return 推荐组（无匹配时为 null）+ 已剔除重复内容的其余分组
     */
    fun recommend(
        versions: List<ResourceVersion>,
        adaptGameVersion: String?,
        adaptLoaders: Set<String>
    ): VersionRecommendation {
        val allGroups = group(versions, adaptGameVersion, adaptLoaders)
        if (versions.isEmpty() || adaptGameVersion.isNullOrBlank()) {
            return VersionRecommendation(recommended = null, others = allGroups)
        }

        val loadersNormalized = adaptLoaders.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val candidates = versions.filter { version ->
            version.gameVersions.any { it.equals(adaptGameVersion, ignoreCase = true) } &&
                (if (loadersNormalized.isEmpty()) {
                    version.loaders.isEmpty()
                } else {
                    version.loaders.any { it.trim().lowercase() in loadersNormalized }
                })
        }
        if (candidates.isEmpty()) {
            return VersionRecommendation(recommended = null, others = allGroups)
        }

        // 标题里带上实际命中的加载器（对齐 FCL「推荐版本: 1.20.1 Fabric」）
        val matchedLoader = candidates.asSequence()
            .flatMap { it.loaders.asSequence() }
            .firstOrNull { it.trim().lowercase() in loadersNormalized }

        val sorted = candidates.sortedWith(
            compareByDescending<ResourceVersion> { it.datePublished.orEmpty() }
        )

        val recommended = VersionGroup(
            gameVersion = adaptGameVersion,
            loader = matchedLoader,
            versions = sorted,
            isAdapt = true
        )

        // 其余分组里去掉推荐组已展示的版本（同游戏版本 + 同加载器），避免同一个版本出现两次
        val recommendedIds = sorted.map { it.id }.toSet()
        val others = allGroups.mapNotNull { group ->
            val isSameBucket = group.gameVersion.equals(adaptGameVersion, ignoreCase = true) &&
                (group.loader?.trim()?.lowercase() ?: "") == (matchedLoader?.trim()?.lowercase() ?: "")
            val remaining = if (isSameBucket) group.versions.filterNot { it.id in recommendedIds } else group.versions
            if (remaining.isEmpty()) null else group.copy(versions = remaining)
        }
        return VersionRecommendation(recommended = recommended, others = others)
    }

    private fun isAdapt(
        adaptGameVersion: String?,
        adaptLoadersNormalized: Set<String>,
        gameVersion: String,
        loader: String?
    ): Boolean {
        if (adaptGameVersion.isNullOrBlank()) return false
        if (!gameVersion.equals(adaptGameVersion, ignoreCase = true)) return false
        if (loader.isNullOrBlank()) return true
        if (adaptLoadersNormalized.isEmpty()) return false
        return adaptLoadersNormalized.contains(loader.trim().lowercase())
    }

    /**
     * 排序：游戏版本从新到旧；同一游戏版本下没有加载器的排最后，其余按名称排。
     */
    private fun groupComparator(): Comparator<VersionGroup> {
        val versionComparator = McVersionGroups.versionComparator()
        return Comparator { a, b ->
            val byVersion = versionComparator.compare(a.gameVersion, b.gameVersion)
            if (byVersion != 0) {
                byVersion
            } else {
                when {
                    a.loader == null && b.loader == null -> 0
                    a.loader == null -> 1
                    b.loader == null -> -1
                    else -> a.loader.compareTo(b.loader, ignoreCase = true)
                }
            }
        }
    }
}
