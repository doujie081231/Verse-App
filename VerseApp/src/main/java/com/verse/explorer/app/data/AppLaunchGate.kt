package com.verse.explorer.app.data

import android.content.Context

/**
 * 冷启动（打开应用）次数记账，以及展示型弹窗（上月星图提醒、信封）的准入判断。
 *
 * 两条规则：
 *  - 首次打开不弹：全新安装后的第一次启动已经叠着协议确认与新手引导，再弹会挤满页面；
 *    从第二次打开起才按各自规则出现。
 *  - 星图提醒按结算月、信封按自然月各自每月只弹一次；协议未同意或引导未结束时延后。
 *
 * 打开次数在 MainActivity.onCreate 记录：每个进程只记一次，转屏、Activity 重建不会重复累加；
 * 后台任务拉起进程但用户没打开界面时不会记数。
 */
object AppLaunchGate {

    private const val PREFS = "launcher"
    private const val KEY_OPEN_COUNT = "app_open_count"

    /** 从第几次打开起允许弹展示型弹窗（1 为首次打开，2 为第二次打开） */
    const val MIN_OPEN_COUNT = 2

    @Volatile
    private var countedThisProcess = false

    /** 累计打开次数（从 1 开始）；还没记录过时按 0 处理 */
    fun openCount(context: Context): Int = prefs(context).getInt(KEY_OPEN_COUNT, 0)

    /**
     * 进程首次进入主界面时调用一次，累计打开次数并返回最新值。
     * 同一进程内重复调用不再累加，直接返回已记下的值。
     */
    fun recordOpen(context: Context): Int {
        val p = prefs(context)
        if (countedThisProcess) return p.getInt(KEY_OPEN_COUNT, 0).coerceAtLeast(1)
        countedThisProcess = true
        val next = p.getInt(KEY_OPEN_COUNT, 0) + 1
        p.edit().putInt(KEY_OPEN_COUNT, next).apply()
        return next
    }

    /** 是否已经过了首次打开：第二次打开起返回 true，展示型弹窗才允许出现 */
    fun popupsAllowed(context: Context): Boolean = openCount(context) >= MIN_OPEN_COUNT

    /**
     * 展示型弹窗的基础门控：第二次打开起、已同意最新协议、新手引导已结束。
     * 纯函数，供单测直接覆盖。
     */
    fun canShowPeriodicPopups(
        openCount: Int,
        agreementAccepted: Boolean,
        guideVisible: Boolean
    ): Boolean = openCount >= MIN_OPEN_COUNT && agreementAccepted && !guideVisible

    /**
     * 上月星图提醒本轮是否该弹：基础门控通过，结算月有名单且还没提醒过这个结算月。
     */
    fun shouldShowStarReport(
        openCount: Int,
        agreementAccepted: Boolean,
        guideVisible: Boolean,
        reportMonth: String,
        sponsorCount: Int,
        lastShownMonth: String
    ): Boolean {
        if (!canShowPeriodicPopups(openCount, agreementAccepted, guideVisible)) return false
        if (sponsorCount <= 0 || reportMonth.isBlank()) return false
        return reportMonth != lastShownMonth
    }

    /**
     * 信封本轮是否该出现：基础门控通过，本进程内还没出场过，且这个自然月还没弹过。
     */
    fun shouldShowEnvelope(
        openCount: Int,
        agreementAccepted: Boolean,
        guideVisible: Boolean,
        consumedInProcess: Boolean,
        lastShownMonth: String,
        currentMonth: String
    ): Boolean {
        if (!canShowPeriodicPopups(openCount, agreementAccepted, guideVisible)) return false
        if (consumedInProcess || currentMonth.isBlank()) return false
        return lastShownMonth != currentMonth
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
