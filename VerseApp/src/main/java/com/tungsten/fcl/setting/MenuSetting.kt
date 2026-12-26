package com.tungsten.fcl.setting

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.verse.explorer.app.ui.VerseLogger
import java.io.File
import java.io.IOException

/**
 * 游戏内控制栏设置。
 *
 * 差异说明：旧实现用 Simple*Property 做双向绑定，本项目无 fakefx 依赖，
 * 改用 Kotlin 普通可变属性 + 变更监听器，序列化键名、默认值与旧版序列化格式完全一致，
 * 持久化到 <filesDir>/menu_setting.json（与旧版路径保持一致，保证配置兼容）。
 */
object MenuSetting {

    const val FILE_NAME = "menu_setting.json"

    /**
     * 按屏幕尺寸的百分比计算渲染宽高（px）。
     * 光标偏移补偿保留，用于可见光标场景的窗口宽度对齐。
     */
    fun resolveRenderSize(screenWidth: Int, screenHeight: Int): Pair<Int, Int> {
        val factor = windowScale
        val width = ((screenWidth + cursorOffset) * factor).toInt().coerceAtLeast(1)
        val height = (screenHeight * factor).toInt().coerceAtLeast(1)
        return width to height
    }

    @Volatile
    private var initialized = false
    private var saveFile: File? = null

    private val listeners = mutableListOf<(MenuSettingChange) -> Unit>()

    /** 与旧版序列化格式完全一致的 Json 键 */
    object Key {
        const val AUTO_FIT = "autoFit"
        const val AUTO_FIT_DIST = "autoFitDist"
        const val LOCK_MENU_VIEW = "lockMenuView"
        const val HIDE_MENU_VIEW = "hideMenuView"
        const val SHOW_FPS = "showFps"
        const val SHOW_MEMORY = "showMemory"
        const val DISABLE_SOFT_KEY_ADJUST = "disableSoftKeyAdjust"
        const val SHOW_LOG = "showLog"
        const val AUTO_SHOW_LOG = "autoShowLog"
        const val PERFORMANCE_MODE = "performanceMode"
        // 系统级游戏模式（GameManager.setGameState）：让系统把本次运行认作游戏会话，
        // 驱动 Power HAL 的 GAME 模式与厂商性能调度。默认开，可在游戏内控制面板关掉。
        const val GAME_MODE = "gameMode"
        const val MENU_POSITION_X = "menuPositionX"
        const val MENU_POSITION_Y = "menuPositionY"
        const val DISABLE_GESTURE = "disableGesture"
        const val DISABLE_BE_GESTURE = "disableBEGesture"
        const val GESTURE_MODE = "gestureMode"
        const val DISABLE_LEFT_TOUCH = "disableLeftTouch"
        // 完全屏蔽触摸屏输入（只保留鼠标/键盘/手柄）。对齐 FCL「角色扮演外接鼠标」场景：
        // 蓝牙 HID 鼠标在部分 ROM 上会同时产生触摸事件，导致一次点击被当成两次。
        const val DISABLE_TOUCH_INPUT = "disableTouchInput"
        const val ENABLE_GYROSCOPE = "enableGyroscope"
        const val INVERT_GYROSCOPE = "invertGyroscope"
        const val GYROSCOPE_SENSITIVITY = "gyroscopeSensitivity"
        const val GYROSCOPE_SAMPLE_RATE = "gyroscopeSampleRate"
        const val GYROSCOPE_SMOOTHING = "gyroscopeSmoothing"
        const val GYROSCOPE_SMOOTHING_WINDOW = "gyroscopeSmoothingWindow"
        const val GESTURE_CONTROL = "gestureControl"
        const val GESTURE_TAP_MOUSE_ACTION = "gestureTapMouseAction"
        const val GESTURE_LONG_PRESS_MOUSE_ACTION = "gestureLongPressMouseAction"
        const val GESTURE_LONG_PRESS_DELAY = "gestureLongPressDelay"
        const val MOUSE_LONG_PRESS_DELAY = "mouseLongPressDelay"
        const val MOUSE_MOVE_MODE = "mouseMoveMode"
        const val MOUSE_SENSITIVITY = "mouseSensitivity"
        const val MOUSE_SENSITIVITY_CURSOR = "mouseSensitivityCursor"
        const val MOUSE_SIZE = "mouseSize"
        const val MOUSE_OFFSET_X = "mouseOffsetX"
        const val MOUSE_OFFSET_Y = "mouseOffsetY"
        const val PHYSICAL_MOUSE_MODE = "physicalMouseMode"
        const val ITEM_BAR_WIDTH = "itemBarWidth"
        const val ITEM_BAR_HEIGHT = "itemBarHeight"
        const val ITEM_BAR_RULE = "itemBarRule"
        const val ITEM_BAR_DOUBLE_TAP = "itemBarDoubleTap"
        const val ITEM_BAR_LONG_PRESS = "itemBarLongPress"
        const val ITEM_BAR_LONG_PRESS_DELAY = "itemBarLongPressDelay"
        const val WINDOW_SCALE = "windowScale"
        const val CURSOR_OFFSET = "cursorOffset"
        const val GAMEPAD_DEADZONE = "gamepadDeadzone"
        // 参考 ZL2 AllSettings.showMenuBall / menuBallPos / menuBallOpacity
        const val SHOW_MENU_BALL = "showMenuBall"
        const val MENU_BALL_POS_X = "menuBallPosX"
        const val MENU_BALL_POS_Y = "menuBallPosY"
        const val MENU_BALL_OPACITY = "menuBallOpacity"
    }

    /**
     * 陀螺仪灵敏度倍率：滑条 0..100 → 0..5（100 约等于 Pojav 原版默认手感）。
     *
     * 旧实现是线性 `滑条 × 0.5`，滑条调到 1（倍率 0.5）用户仍觉得过快（反馈 44d3cef311d6）。
     * 改成 1.5 次幂曲线：低档下降得比线性快得多，高档保留原来的上限，
     * 这样「想很慢」和「想像以前一样快」都调得出来。
     */
    fun gyroFactor(): Float {
        val ratio = gyroscopeSensitivity.coerceIn(0, 100) / 100f
        return 5.0f * ratio * kotlin.math.sqrt(ratio)
    }

    /** 快捷栏判定：自动（按 MC 的 GUI 缩放算 9 格尺寸，对齐 ZL2 HotbarRule.Auto） */
    const val ITEM_BAR_RULE_AUTO = 0

    /** 快捷栏判定：自定义尺寸（用 itemBarWidth / itemBarHeight 百分比） */
    const val ITEM_BAR_RULE_CUSTOM = 1

    // ===== 属性（默认值与旧版一致） =====
    var isAutoFit: Boolean = true
    var autoFitDist: Int = 0
    var isLockMenuView: Boolean = false
    var isHideMenuView: Boolean = false
    var isShowFps: Boolean = false
    var isShowMemory: Boolean = false
    var isDisableSoftKeyAdjust: Boolean = false
    var isShowLog: Boolean = false
    var isAutoShowLog: Boolean = false
    var isPerformanceMode: Boolean = false
    /** 是否向系统上报游戏会话（Android 12+ GameManager）。 */
    var isGameMode: Boolean = true
    var menuPositionX: Double = 0.5
    var menuPositionY: Double = 0.5
    var isDisableGesture: Boolean = false
    var isDisableBEGesture: Boolean = false
    var gestureMode: Int = 0          // GestureMode.BUILD
    var isDisableLeftTouch: Boolean = false
    /** 完全屏蔽触摸屏输入：外接鼠标/键盘时避免触摸事件与鼠标事件重复触发 */
    var isDisableTouchInput: Boolean = false
    var isEnableGyroscope: Boolean = false
    var isInvertGyroscope: Boolean = false
    var gyroscopeSensitivity: Int = 25
    var gyroscopeSampleRate: Int = 16        // 采样间隔（ms）
    var isGyroscopeSmoothing: Boolean = true
    var gyroscopeSmoothingWindow: Int = 4
    var isGestureControl: Boolean = false
    var gestureTapMouseAction: Int = 0        // GestureActionType.MOUSE_RIGHT
    var gestureLongPressMouseAction: Int = 1 // GestureActionType.MOUSE_LEFT
    var gestureLongPressDelay: Int = 300
    var mouseLongPressDelay: Int = 300
    var mouseMoveMode: Int = 0        // MouseMoveMode.CLICK
    var mouseSensitivity: Double = 1.0
    var mouseSensitivityCursor: Double = 2.0
    var mouseSize: Int = 15
    var mouseOffsetX: Int = 0
    var mouseOffsetY: Int = 0
    var isPhysicalMouseMode: Boolean = false
    var itemBarWidth: Int = 0
    var itemBarHeight: Int = 0

    /**
     * 快捷栏判定方式（对齐 ZL2 的 HotbarRule）：
     * [ITEM_BAR_RULE_AUTO] 按 MC 的 GUI 缩放自动计算 9 格尺寸（默认，开箱即用）；
     * [ITEM_BAR_RULE_CUSTOM] 使用下面的宽度/高度百分比。
     */
    var itemBarRule: Int = ITEM_BAR_RULE_AUTO

    /** 同一格双击：交换主副手（ZL2 hotbarDoubleClick，默认开） */
    var itemBarDoubleTap: Boolean = true

    /** 长按一格：丢弃（ZL2 hotbarLongClick，默认开） */
    var itemBarLongPress: Boolean = true

    /** 长按判定时长（毫秒，ZL2 hotbarLongClickDelay 默认 300） */
    var itemBarLongPressDelay: Int = 300

    /**
     * 游戏内 GUI 缩放（来自 options.txt 的 guiScale；0 = 自动，-1 = 尚未读取）。
     * 只用于快捷栏自动尺寸，不落盘。
     */
    var mcGuiScale: Int = -1
    var windowScale: Double = 1.0
    var cursorOffset: Double = 0.0
    var gamepadDeadzone: Double = 0.2

    /**
     * 是否显示游戏内菜单悬浮球（ZL2 的 showMenuBall）。
     * 本项目默认关：保持既有的「双指下滑唤出控制面板」；
     * 开启后由悬浮球点击唤出菜单，双指下滑停用，二者互斥。
     */
    var showMenuBall: Boolean = false

    /** 悬浮球位置（px，相对游戏窗口）。x < 0 表示首次使用，按 ZL2 默认放到顶部居中。 */
    var menuBallPosX: Float = -1f
    var menuBallPosY: Float = 0f

    /** 悬浮球不透明度 20~100（ZL2 menuBallOpacity 同款滑条范围） */
    var menuBallOpacity: Int = 85

    /** 变更回调（参数为触发的键名，可能为 null=批量刷新） */
    fun addPropertyChangedListener(listener: (MenuSettingChange) -> Unit) {
        listeners.add(listener)
    }

    fun removePropertyChangedListener(listener: (MenuSettingChange) -> Unit) {
        listeners.remove(listener)
    }

    fun notifyChange(key: String? = null) {
        val change = MenuSettingChange(key)
        listeners.forEach { it(change) }
        save()
    }

    /** 加载逻辑：存在则读取，损坏则删除重建默认 */
    fun init(filesDir: File) {
        if (initialized) return
        initialized = true
        saveFile = File(filesDir, FILE_NAME)
        val file = saveFile ?: return
        if (!file.exists()) {
            save()
            return
        }
        try {
            val json = file.readText()
            val obj = com.google.gson.JsonParser.parseString(json).asJsonObject
            applyJson(obj)
            VerseLogger.info("MenuSetting 已从 ${file.absolutePath} 加载", "MenuSetting")
        } catch (e: Throwable) {
            VerseLogger.warn("menu_setting.json 损坏，使用默认设置: ${e.message}", "MenuSetting")
            file.delete()
        }
    }

    /**
     * 强制从磁盘重新加载（与游戏 :game 进程共享同一份 menu_setting.json）。
     *
     * 游戏内控制面板修改设置后由 :game 进程写盘；主进程的 MenuSetting 单例如果只在
     * 首次进入设置页时 init 一次，内存里仍是旧值：重新打开控制设置页看到旧数值，
     * 继续拖动任一滑条又会把整份旧配置写回磁盘，表现为「游戏内改了保存不住」。
     * 每次进入设置页先 reload 一次（文件不足 1KB，主线程读取开销可忽略）。
     */
    fun reload(filesDir: File) {
        saveFile = File(filesDir, FILE_NAME)
        initialized = true
        val file = saveFile ?: return
        if (!file.exists()) {
            save()
            return
        }
        try {
            val json = file.readText()
            val obj = com.google.gson.JsonParser.parseString(json).asJsonObject
            applyJson(obj)
        } catch (e: Throwable) {
            VerseLogger.warn("menu_setting.json 重新加载失败，保留当前值: ${e.message}", "MenuSetting")
        }
    }

    private fun applyJson(obj: JsonObject) {
        isAutoFit = obj[Key.AUTO_FIT]?.asBoolean ?: true
        autoFitDist = obj[Key.AUTO_FIT_DIST]?.asInt ?: 0
        isLockMenuView = obj[Key.LOCK_MENU_VIEW]?.asBoolean ?: false
        isHideMenuView = obj[Key.HIDE_MENU_VIEW]?.asBoolean ?: false
        isShowFps = obj[Key.SHOW_FPS]?.asBoolean ?: false
        isShowMemory = obj[Key.SHOW_MEMORY]?.asBoolean ?: false
        isDisableSoftKeyAdjust = obj[Key.DISABLE_SOFT_KEY_ADJUST]?.asBoolean ?: false
        isShowLog = obj[Key.SHOW_LOG]?.asBoolean ?: false
        isAutoShowLog = obj[Key.AUTO_SHOW_LOG]?.asBoolean ?: false
        isPerformanceMode = obj[Key.PERFORMANCE_MODE]?.asBoolean ?: false
        isGameMode = obj[Key.GAME_MODE]?.asBoolean ?: true
        menuPositionX = obj[Key.MENU_POSITION_X]?.asDouble ?: 0.5
        menuPositionY = obj[Key.MENU_POSITION_Y]?.asDouble ?: 0.5
        isDisableGesture = obj[Key.DISABLE_GESTURE]?.asBoolean ?: false
        isDisableBEGesture = obj[Key.DISABLE_BE_GESTURE]?.asBoolean ?: false
        gestureMode = obj[Key.GESTURE_MODE]?.asInt ?: 0
        isDisableLeftTouch = obj[Key.DISABLE_LEFT_TOUCH]?.asBoolean ?: false
        isDisableTouchInput = obj[Key.DISABLE_TOUCH_INPUT]?.asBoolean ?: false
        isEnableGyroscope = obj[Key.ENABLE_GYROSCOPE]?.asBoolean ?: false
        isInvertGyroscope = obj[Key.INVERT_GYROSCOPE]?.asBoolean ?: false
        // 灵敏度上限收敛到 100：旧配置里存过 1000 等越界值，换算后转速高到不可用
        gyroscopeSensitivity = (obj[Key.GYROSCOPE_SENSITIVITY]?.asInt ?: 25).coerceIn(0, 100)
        gyroscopeSampleRate = obj[Key.GYROSCOPE_SAMPLE_RATE]?.asInt ?: 16
        isGyroscopeSmoothing = obj[Key.GYROSCOPE_SMOOTHING]?.asBoolean ?: true
        gyroscopeSmoothingWindow = obj[Key.GYROSCOPE_SMOOTHING_WINDOW]?.asInt ?: 4
        isGestureControl = obj[Key.GESTURE_CONTROL]?.asBoolean ?: false
        gestureTapMouseAction = obj[Key.GESTURE_TAP_MOUSE_ACTION]?.asInt ?: 0
        gestureLongPressMouseAction = obj[Key.GESTURE_LONG_PRESS_MOUSE_ACTION]?.asInt ?: 1
        gestureLongPressDelay = obj[Key.GESTURE_LONG_PRESS_DELAY]?.asInt ?: 300
        mouseLongPressDelay = obj[Key.MOUSE_LONG_PRESS_DELAY]?.asInt ?: 300
        mouseMoveMode = obj[Key.MOUSE_MOVE_MODE]?.asInt ?: 0
        mouseSensitivity = obj[Key.MOUSE_SENSITIVITY]?.asDouble ?: 1.0
        mouseSensitivityCursor = obj[Key.MOUSE_SENSITIVITY_CURSOR]?.asDouble ?: 2.0
        mouseSize = obj[Key.MOUSE_SIZE]?.asInt ?: 15
        mouseOffsetX = obj[Key.MOUSE_OFFSET_X]?.asInt ?: 0
        mouseOffsetY = obj[Key.MOUSE_OFFSET_Y]?.asInt ?: 0
        isPhysicalMouseMode = obj[Key.PHYSICAL_MOUSE_MODE]?.asBoolean ?: false
        itemBarWidth = obj[Key.ITEM_BAR_WIDTH]?.asInt ?: 0
        itemBarHeight = obj[Key.ITEM_BAR_HEIGHT]?.asInt ?: 0
        itemBarRule = obj[Key.ITEM_BAR_RULE]?.asInt ?: ITEM_BAR_RULE_AUTO
        itemBarDoubleTap = obj[Key.ITEM_BAR_DOUBLE_TAP]?.asBoolean ?: true
        itemBarLongPress = obj[Key.ITEM_BAR_LONG_PRESS]?.asBoolean ?: true
        itemBarLongPressDelay = obj[Key.ITEM_BAR_LONG_PRESS_DELAY]?.asInt ?: 300
        windowScale = obj[Key.WINDOW_SCALE]?.asDouble ?: 1.0
        cursorOffset = obj[Key.CURSOR_OFFSET]?.asDouble ?: 0.0
        gamepadDeadzone = obj[Key.GAMEPAD_DEADZONE]?.asDouble ?: 0.2
        showMenuBall = obj[Key.SHOW_MENU_BALL]?.asBoolean ?: false
        menuBallPosX = obj[Key.MENU_BALL_POS_X]?.asFloat ?: -1f
        menuBallPosY = obj[Key.MENU_BALL_POS_Y]?.asFloat ?: 0f
        menuBallOpacity = (obj[Key.MENU_BALL_OPACITY]?.asInt ?: 85).coerceIn(20, 100)
    }

    fun save() {
        val file = saveFile ?: return
        try {
            val content = GsonBuilder().setPrettyPrinting().create().toJson(serialize())
            file.writeText(content)
        } catch (e: IOException) {
            VerseLogger.warn("保存 menu_setting.json 失败: ${e.message}", "MenuSetting")
        }
    }

    private fun serialize(): JsonObject {
        return JsonObject().apply {
            addProperty(Key.AUTO_FIT, isAutoFit)
            addProperty(Key.AUTO_FIT_DIST, autoFitDist)
            addProperty(Key.LOCK_MENU_VIEW, isLockMenuView)
            addProperty(Key.HIDE_MENU_VIEW, isHideMenuView)
            addProperty(Key.SHOW_FPS, isShowFps)
            addProperty(Key.SHOW_MEMORY, isShowMemory)
            addProperty(Key.DISABLE_SOFT_KEY_ADJUST, isDisableSoftKeyAdjust)
            addProperty(Key.SHOW_LOG, isShowLog)
            addProperty(Key.AUTO_SHOW_LOG, isAutoShowLog)
            addProperty(Key.PERFORMANCE_MODE, isPerformanceMode)
            addProperty(Key.GAME_MODE, isGameMode)
            addProperty(Key.MENU_POSITION_X, menuPositionX)
            addProperty(Key.MENU_POSITION_Y, menuPositionY)
            addProperty(Key.DISABLE_GESTURE, isDisableGesture)
            addProperty(Key.DISABLE_BE_GESTURE, isDisableBEGesture)
            addProperty(Key.GESTURE_MODE, gestureMode)
            addProperty(Key.DISABLE_LEFT_TOUCH, isDisableLeftTouch)
            addProperty(Key.DISABLE_TOUCH_INPUT, isDisableTouchInput)
            addProperty(Key.ENABLE_GYROSCOPE, isEnableGyroscope)
            addProperty(Key.INVERT_GYROSCOPE, isInvertGyroscope)
            addProperty(Key.GYROSCOPE_SENSITIVITY, gyroscopeSensitivity)
            addProperty(Key.GYROSCOPE_SAMPLE_RATE, gyroscopeSampleRate)
            addProperty(Key.GYROSCOPE_SMOOTHING, isGyroscopeSmoothing)
            addProperty(Key.GYROSCOPE_SMOOTHING_WINDOW, gyroscopeSmoothingWindow)
            addProperty(Key.GESTURE_CONTROL, isGestureControl)
            addProperty(Key.GESTURE_TAP_MOUSE_ACTION, gestureTapMouseAction)
            addProperty(Key.GESTURE_LONG_PRESS_MOUSE_ACTION, gestureLongPressMouseAction)
            addProperty(Key.GESTURE_LONG_PRESS_DELAY, gestureLongPressDelay)
            addProperty(Key.MOUSE_LONG_PRESS_DELAY, mouseLongPressDelay)
            addProperty(Key.MOUSE_MOVE_MODE, mouseMoveMode)
            addProperty(Key.MOUSE_SENSITIVITY, mouseSensitivity)
            addProperty(Key.MOUSE_SENSITIVITY_CURSOR, mouseSensitivityCursor)
            addProperty(Key.MOUSE_SIZE, mouseSize)
            addProperty(Key.MOUSE_OFFSET_X, mouseOffsetX)
            addProperty(Key.MOUSE_OFFSET_Y, mouseOffsetY)
            addProperty(Key.PHYSICAL_MOUSE_MODE, isPhysicalMouseMode)
            addProperty(Key.ITEM_BAR_WIDTH, itemBarWidth)
            addProperty(Key.ITEM_BAR_HEIGHT, itemBarHeight)
            addProperty(Key.ITEM_BAR_RULE, itemBarRule)
            addProperty(Key.ITEM_BAR_DOUBLE_TAP, itemBarDoubleTap)
            addProperty(Key.ITEM_BAR_LONG_PRESS, itemBarLongPress)
            addProperty(Key.ITEM_BAR_LONG_PRESS_DELAY, itemBarLongPressDelay)
            addProperty(Key.WINDOW_SCALE, windowScale)
            addProperty(Key.CURSOR_OFFSET, cursorOffset)
            addProperty(Key.GAMEPAD_DEADZONE, gamepadDeadzone)
            addProperty(Key.SHOW_MENU_BALL, showMenuBall)
            addProperty(Key.MENU_BALL_POS_X, menuBallPosX)
            addProperty(Key.MENU_BALL_POS_Y, menuBallPosY)
            addProperty(Key.MENU_BALL_OPACITY, menuBallOpacity)
        }
    }
}

/** 设置变更事件（key 为发生变更的键名，null 表示整体刷新） */
data class MenuSettingChange(val key: String?)
