package com.verse.explorer.app.ui.home

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDate

/**
 * 个性化里的「主页组件」开关：时钟卡片、签到日历卡片、氛围粒子。
 * 三个开关相互独立，默认关闭；状态用 mutableStateOf 承载，设置页切换后主页即时生效。
 */
object HomeWidgets {
    private const val PREFS = "home_widgets"
    private const val KEY_CLOCK = "clock_card"
    private const val KEY_CHECKIN = "checkin_card"
    private const val KEY_PARTICLES = "particles"

    var clockEnabled by mutableStateOf(false)
        private set

    var checkinEnabled by mutableStateOf(false)
        private set

    var particlesEnabled by mutableStateOf(false)
        private set

    fun load(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        clockEnabled = prefs.getBoolean(KEY_CLOCK, false)
        checkinEnabled = prefs.getBoolean(KEY_CHECKIN, false)
        particlesEnabled = prefs.getBoolean(KEY_PARTICLES, false)
        HomeCheckinStore.load(context)
    }

    fun setClockEnabled(context: Context, enabled: Boolean) {
        clockEnabled = enabled
        prefs(context).edit().putBoolean(KEY_CLOCK, enabled).apply()
    }

    fun setCheckinEnabled(context: Context, enabled: Boolean) {
        checkinEnabled = enabled
        prefs(context).edit().putBoolean(KEY_CHECKIN, enabled).apply()
    }

    fun setParticlesEnabled(context: Context, enabled: Boolean) {
        particlesEnabled = enabled
        prefs(context).edit().putBoolean(KEY_PARTICLES, enabled).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/**
 * 签到记录：按本机日期（yyyy-MM-dd）存 StringSet。
 * 仅用于主页签到卡片的展示与连续天数计算，不联网、不上传。
 */
object HomeCheckinStore {
    private const val PREFS = "home_checkin"
    private const val KEY_DAYS = "checked_days"

    /** 已签到日期集合（响应式，签到后卡片自动刷新） */
    var checkedDays by mutableStateOf<Set<String>>(emptySet())
        private set

    fun load(context: Context) {
        checkedDays = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_DAYS, emptySet())
            .orEmpty()
            .toSet()
    }

    fun isChecked(date: LocalDate): Boolean = date.toString() in checkedDays

    fun checkInToday(context: Context) {
        val today = LocalDate.now()
        if (isChecked(today)) return
        val updated = checkedDays + today.toString()
        checkedDays = updated
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_DAYS, updated)
            .apply()
    }

    /** 连续签到天数：今天已签从今天倒推，今天未签从昨天倒推（保留昨天以前的连续记录） */
    fun streak(today: LocalDate = LocalDate.now()): Int {
        var cursor = if (isChecked(today)) today else today.minusDays(1)
        var count = 0
        while (isChecked(cursor)) {
            count++
            cursor = cursor.minusDays(1)
        }
        return count
    }
}
