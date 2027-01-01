package com.verse.explorer.core.resource

/**
 * 下载分类统一条目：同一分类在 CurseForge / Modrinth 的 id，null 表示该源没有该分类。
 * 映射与 参考实现 的 DownloadCategories（取自 参考实现 PageDownloadPack 等）保持一致。
 */
data class DownloadCategory(
    val cfId: Int?,
    val mrId: String?,
    val label: String
) {
    val isAll: Boolean get() = cfId == null && mrId == null

    companion object {
        val ALL = DownloadCategory(null, null, "全部")

        private fun entry(tag: String, label: String): DownloadCategory {
            val cf = tag.substringBefore('/')
            val mr = tag.substringAfter('/')
            return DownloadCategory(cf.toIntOrNull(), mr.ifEmpty { null }, label)
        }

        /** 整合包分类（与 参考实现 MODPACK / 参考实现 PageDownloadPack 一致） */
        val MODPACK: List<DownloadCategory> = listOf(
            ALL,
            entry("4484/", "多人游戏"),
            entry("/optimization", "优化"),
            entry("4479/challenging", "挑战"),
            entry("4483/combat", "战斗"),
            entry("4478/quests", "任务"),
            entry("4472/technology", "科技"),
            entry("4473/magic", "魔法"),
            entry("4475/adventure", "冒险与 RPG"),
            entry("/kitchen-sink", "大杂烩"),
            entry("4476/", "探索"),
            entry("4477/", "迷你游戏"),
            entry("4474/", "科幻"),
            entry("4736/", "空岛"),
            entry("5128/", "原版+"),
            entry("4487/", "FTB 官方包"),
            entry("4480/", "地图改编"),
            entry("4481/lightweight", "轻量"),
            entry("4482/", "超大型")
        )
    }
}
