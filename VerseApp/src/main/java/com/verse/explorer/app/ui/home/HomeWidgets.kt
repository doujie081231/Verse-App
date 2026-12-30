package com.verse.explorer.app.ui.home

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDate

/**
 * 个性化「主页组件」里可开关的全部互动玩法组件。
 * [cardTypeId] 为 null 的组件不是独立卡片（如氛围粒子、启动按钮连点充能）。
 */
enum class HomeWidget(
    val key: String,
    val cardId: String,
    val cardTypeId: String?,
    val group: String,
    val title: String,
    val desc: String
) {
    // 启动器互动
    REROLL_WHEEL(
        "reroll_wheel", "system_widget_wheel", HomeCards.WHEEL_CARD_TYPE_ID, "启动器互动",
        "今日玩什么转盘", "转盘从本地版本里随机挑一个，点结果直接启动"
    ),
    PET(
        "pet", "system_widget_pet", HomeCards.PET_CARD_TYPE_ID, "启动器互动",
        "桌面小宠物", "会跳会眨眼的小方块，戳一下有反应"
    ),
    LAUNCH_CHARGE(
        "launch_charge", "", null, "启动器互动",
        "启动按钮连点充能", "快速连点主页启动按钮 5 次充能后启动"
    ),

    // 养成
    SIGN_GROWTH(
        "sign_growth", "system_widget_growth", HomeCards.GROWTH_CARD_TYPE_ID, "养成",
        "签到养树", "按连续签到天数从小种子长成大树，断签会重新发芽"
    ),
    CHECKIN(
        "checkin_card", "system_widget_checkin", HomeCards.CHECKIN_CARD_TYPE_ID, "养成",
        "签到日历", "月历与每日签到，已签日期和连续天数保存在本机"
    ),

    // 迷你游戏
    GAME_2048(
        "game_2048", "system_widget_2048", HomeCards.GAME_2048_CARD_TYPE_ID, "迷你游戏",
        "迷你 2048", "滑动合成数字，最高分保存在本机，点卡片放大玩"
    ),
    MINESWEEPER(
        "minesweeper", "system_widget_minesweeper", HomeCards.MINESWEEPER_CARD_TYPE_ID, "迷你游戏",
        "扫雷", "8x8 雷区，支持标旗，点卡片放大玩"
    ),
    MEMORY_MATCH(
        "memory_match", "system_widget_memory", HomeCards.MEMORY_MATCH_CARD_TYPE_ID, "迷你游戏",
        "记忆翻牌", "翻牌配对，记住位置用最少步数通关"
    ),
    SLIDE_PUZZLE(
        "slide_puzzle", "system_widget_slide_puzzle", HomeCards.SLIDE_PUZZLE_CARD_TYPE_ID, "迷你游戏",
        "数字华容道", "3x3 滑块拼回 1-8 顺序"
    ),
    SNAKE(
        "snake", "system_widget_snake", HomeCards.SNAKE_CARD_TYPE_ID, "迷你游戏",
        "贪吃蛇", "方向键控制，吃食物变长，撞墙或撞到自己结束"
    ),
    TETRIS(
        "tetris", "system_widget_tetris", HomeCards.TETRIS_CARD_TYPE_ID, "迷你游戏",
        "俄罗斯方块", "左右移动、旋转、加速下落，消除整行得分"
    ),
    PHYSICS_BALL(
        "physics_ball", "system_widget_physics", HomeCards.PHYSICS_BALL_CARD_TYPE_ID, "迷你游戏",
        "桌面弹球", "点按给小球一个冲量，在盒子里弹跳"
    ),

    // 日常与解压
    CLOCK(
        "clock_card", "system_widget_clock", HomeCards.CLOCK_CARD_TYPE_ID, "日常与解压",
        "时钟卡片", "实时时分秒、日期与秒进度细条"
    ),
    DAILY_FORTUNE(
        "daily_fortune", "system_widget_fortune", HomeCards.FORTUNE_CARD_TYPE_ID, "日常与解压",
        "每日抽签", "每天翻一张签卡，宜忌与运势保存在本机"
    ),
    POMODORO(
        "pomodoro", "system_widget_pomodoro", HomeCards.POMODORO_CARD_TYPE_ID, "日常与解压",
        "番茄钟", "圆环倒计时，完成一局自动放彩带并累计次数"
    ),
    RHYTHM_TAP(
        "rhythm_tap", "system_widget_rhythm", HomeCards.RHYTHM_CARD_TYPE_ID, "日常与解压",
        "节奏打拍", "点按跟拍，实时显示 BPM 与连击"
    ),
    DICE(
        "dice", "system_widget_dice", HomeCards.DICE_CARD_TYPE_ID, "日常与解压",
        "随机骰子", "摇骰子决定今天挖矿、建家还是探险"
    ),
    BUBBLE_WRAP(
        "bubble_wrap", "system_widget_bubble", HomeCards.BUBBLE_WRAP_CARD_TYPE_ID, "日常与解压",
        "解压泡泡纸", "点一个爆一个，全部戳完自动换新版"
    ),

    // 氛围
    PARTICLES(
        "particles", "", null, "氛围",
        "氛围粒子", "主页背景缓慢上浮的轻微光点，纯 Canvas 绘制"
    );

    companion object {
        val groups: List<String> = entries.map { it.group }.distinct()
        fun inGroup(group: String): List<HomeWidget> = entries.filter { it.group == group }
    }
}

/**
 * 个性化里的「主页组件」开关：全部卡片/效果统一用 [HomeWidget] 的 key 落盘，
 * 状态用 mutableStateOf 承载，设置页切换后主页即时生效。
 */
object HomeWidgets {
    private const val PREFS = "home_widgets"

    internal var flags by mutableStateOf<Map<String, Boolean>>(emptyMap())
        private set

    fun isEnabled(widget: HomeWidget): Boolean = flags[widget.key] == true

    fun setEnabled(context: Context, widget: HomeWidget, enabled: Boolean) {
        flags = flags + (widget.key to enabled)
        prefs(context).edit().putBoolean(widget.key, enabled).apply()
    }

    val clockEnabled: Boolean get() = isEnabled(HomeWidget.CLOCK)
    val checkinEnabled: Boolean get() = isEnabled(HomeWidget.CHECKIN)
    val particlesEnabled: Boolean get() = isEnabled(HomeWidget.PARTICLES)

    fun load(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        flags = HomeWidget.entries.associate { it.key to prefs.getBoolean(it.key, false) }
        HomeCheckinStore.load(context)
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

/** 小游戏与每日玩法的小型本地存储：最高分、每日签文、番茄钟完成次数 */
object HomeGameStore {
    private const val PREFS = "home_games"
    private const val KEY_BEST_PREFIX = "best_"
    private const val KEY_FORTUNE_DATE = "fortune_date"
    private const val KEY_FORTUNE_INDEX = "fortune_index"
    private const val KEY_POMODORO_COUNT = "pomodoro_count"

    fun bestScore(context: Context, game: String): Int =
        prefs(context).getInt(KEY_BEST_PREFIX + game, 0)

    /** 刷新最高分并返回最新值 */
    fun recordScore(context: Context, game: String, score: Int): Int {
        val best = maxOf(bestScore(context, game), score)
        prefs(context).edit().putInt(KEY_BEST_PREFIX + game, best).apply()
        return best
    }

    /** 刷新「越少越好」的记录（步数/秒数），0 表示尚未有记录 */
    fun recordMin(context: Context, game: String, value: Int): Int {
        val current = bestScore(context, game)
        val best = if (current == 0 || value < current) value else current
        prefs(context).edit().putInt(KEY_BEST_PREFIX + game, best).apply()
        return best
    }

    fun fortuneFor(context: Context, date: LocalDate): Int? {
        val p = prefs(context)
        if (p.getString(KEY_FORTUNE_DATE, "") != date.toString()) return null
        return p.getInt(KEY_FORTUNE_INDEX, 0)
    }

    fun saveFortune(context: Context, date: LocalDate, index: Int) {
        prefs(context).edit()
            .putString(KEY_FORTUNE_DATE, date.toString())
            .putInt(KEY_FORTUNE_INDEX, index)
            .apply()
    }

    fun pomodoroCount(context: Context): Int =
        prefs(context).getInt(KEY_POMODORO_COUNT, 0)

    fun incrementPomodoro(context: Context): Int {
        val next = pomodoroCount(context) + 1
        prefs(context).edit().putInt(KEY_POMODORO_COUNT, next).apply()
        return next
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
