package com.verse.explorer.core.domain.model.version

/**
 * 加载器版本号排序：数字段按数值比较、非数字段按字典序（忽略大小写），
 * 例如 `47.4.29 > 47.0.1`、`1.20.1-47.4.29 > 1.20.1-47.0.1`。
 *
 * 对齐 ZL2 `ForgeVersions.fetchForgeList` 的 `sortedWith { o2.build.compareTo(o1.build) }`：
 * 版本列表必须**从新到旧**排列。BMCLAPI 的 `/forge/minecraft/<mc>` 返回顺序是旧的在前，
 * 直接取首个当默认值就会把 1.20.1 装成 2023 年的 Forge 47.0.1，而现在的模组都要求 47.1.3+ / 47.4.x。
 */
object LoaderVersionOrder : Comparator<String> {

    private val TOKEN = Regex("""\d+|\D+""")

    override fun compare(a: String?, b: String?): Int {
        val ta = TOKEN.findAll(a.orEmpty()).map { it.value }.toList()
        val tb = TOKEN.findAll(b.orEmpty()).map { it.value }.toList()
        val n = minOf(ta.size, tb.size)
        for (i in 0 until n) {
            val x = ta[i]
            val y = tb[i]
            val xNum = x[0].isDigit()
            val yNum = y[0].isDigit()
            val c = when {
                xNum && yNum -> compareDigits(x, y)
                else -> x.compareTo(y, ignoreCase = true).let { if (it != 0) it else x.compareTo(y) }
            }
            if (c != 0) return c
        }
        return ta.size.compareTo(tb.size)
    }

    /** 长的数字串更大（避免 toInt 溢出） */
    private fun compareDigits(x: String, y: String): Int {
        val sx = x.trimStart('0').ifEmpty { "0" }
        val sy = y.trimStart('0').ifEmpty { "0" }
        if (sx.length != sy.length) return sx.length.compareTo(sy.length)
        return sx.compareTo(sy)
    }

    /** 新的在前 */
    fun sortDescending(versions: List<LoaderVersion>): List<LoaderVersion> =
        versions.sortedWith { a, b -> compare(b.version, a.version) }

    /** 新的在前（仅版本号字符串） */
    fun sortDescendingStrings(versions: Iterable<String>): List<String> =
        versions.sortedWith { a, b -> compare(b, a) }
}
