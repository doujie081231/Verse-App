package com.verse.explorer.app.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 月度赞助数据。
 *
 * 结构分两块：当月名单与上月结算。两块互不覆盖——当月名单随时可能为空
 * （月初还没人赞助），但上月结算仍要能正常展示，所以不能合成一个列表。
 *
 * 字段名与远端 JSON 保持一致（`last_month` / `total_amount` / `show_amount`），
 * 避免解析层再做一层改名映射。
 */
data class MonthlySponsors(
    /** 数据所属月份，`YYYY-MM` */
    val month: String,
    /** 当月赞助条目，按时间从新到旧 */
    val sponsors: List<Sponsor>,
    /** 上月结算块 */
    val lastMonth: LastMonthSponsors
) {
    val totalAmount: Double get() = sponsors.sumOf { it.plan.totalAmount }
}

/** 上月结算数据 */
data class LastMonthSponsors(
    /** 结算月份，`YYYY-MM` */
    val month: String,
    /** 上月赞助条目，上月无赞助时为空列表 */
    val list: List<Sponsor>
) {
    val totalAmount: Double get() = list.sumOf { it.plan.totalAmount }
}

/** 单笔赞助 */
data class Sponsor(
    val user: SponsorUser,
    /** 赞助时间，`YYYY/MM/DD` */
    val time: String,
    val plan: SponsorPlan,
    /** 爱发电留言，未填写为空串 */
    val message: String = "",
    /** 作者回复，未回复为空串 */
    val reply: String = ""
) {
    val hasMessage: Boolean get() = message.isNotBlank()
    val hasReply: Boolean get() = reply.isNotBlank()

    /** 列表里只显示月/日，年份在标题里已经交代过 */
    val shortDate: String
        get() = time.split('/').takeIf { it.size >= 3 }?.let { "${it[1]}/${it[2]}" } ?: time

    /** 头像占位用的首字，空名回退成「匿」 */
    val initial: String
        get() = user.name.trim().firstOrNull()?.toString() ?: "匿"
}

/** 赞助者 */
data class SponsorUser(
    /** 查询不到时为「匿名赞助者」 */
    val name: String,
    /** 头像地址，查询不到时为空串 */
    val avatar: String
)

/** 赞助方案 */
data class SponsorPlan(
    /** 方案 ID，自选金额为空串 */
    val id: String,
    /** 方案名，查询失败时为空串；自选金额为「自选金额」 */
    val name: String,
    /** 方案标价，缺失为 null */
    val price: Double?,
    /** 实付金额 */
    val totalAmount: Double,
    /** 折前金额 */
    val showAmount: Double,
    /** 数量，订阅类为月数 */
    val count: Int
) {
    val displayName: String get() = name.ifBlank { if (id.isBlank()) "自选金额" else "赞助支持" }
}

/**
 * 赞助档位。按方案 ID 前缀判定，与远端方案一一对应；
 * 认不出的方案统一落在最低档，不会因为新增方案而崩。
 */
enum class SponsorTier {
    /** 高额方案 */
    GOLD,
    /** 常规方案 */
    JADE,
    /** 自选金额 */
    SILVER;

    companion object {
        private const val GOLD_PREFIX = "cb68ffca"
        private const val JADE_PREFIX = "2220060689"

        fun of(planId: String): SponsorTier = when {
            planId.startsWith(GOLD_PREFIX, ignoreCase = true) -> GOLD
            planId.startsWith(JADE_PREFIX, ignoreCase = true) -> JADE
            else -> SILVER
        }
    }
}

/** 远端 JSON 解析。任何一笔条目坏掉都只丢这一笔，不拖垮整份名单。 */
object SponsorJson {

    fun parse(body: String): MonthlySponsors? = runCatching {
        val root = JSONObject(body)
        val lastObj = root.optJSONObject("last_month")
        MonthlySponsors(
            month = root.optString("month"),
            sponsors = parseList(root.optJSONArray("sponsors")),
            lastMonth = LastMonthSponsors(
                month = lastObj?.optString("month").orEmpty(),
                list = parseList(lastObj?.optJSONArray("list"))
            )
        )
    }.getOrNull()

    private fun parseList(array: JSONArray?): List<Sponsor> {
        if (array == null) return emptyList()
        val out = ArrayList<Sponsor>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val planObj = obj.optJSONObject("plan") ?: continue
            val userObj = obj.optJSONObject("user")
            val name = userObj?.optString("name").orEmpty().ifBlank { "匿名赞助者" }
            out += Sponsor(
                user = SponsorUser(
                    name = name,
                    avatar = userObj?.optString("avatar").orEmpty()
                ),
                time = obj.optString("time"),
                plan = SponsorPlan(
                    id = planObj.optString("id"),
                    name = planObj.optString("name"),
                    price = if (planObj.has("price") && !planObj.isNull("price")) {
                        planObj.optDouble("price")
                    } else {
                        null
                    },
                    totalAmount = planObj.optDouble("total_amount", 0.0),
                    showAmount = planObj.optDouble("show_amount", 0.0),
                    count = planObj.optInt("count", 1).coerceAtLeast(1)
                ),
                // 留言与回复是后加的字段：老数据没有，显式 null 也要当成空串，
                // 不然 optString 会把 JSON null 读成字符串 "null" 显示到星图里
                message = obj.optText("message"),
                reply = obj.optText("reply")
            )
        }
        return out
    }
}

/** 取可选文本字段，缺失或显式 null 都回退空串 */
private fun JSONObject.optText(key: String): String =
    if (!has(key) || isNull(key)) "" else optString(key).orEmpty().trim()
