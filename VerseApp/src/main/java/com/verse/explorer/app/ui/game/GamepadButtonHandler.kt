package com.verse.explorer.app.ui.game

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent

/**
 * 手柄按键 → 键鼠映射（软件映射路径，等价 ZL2 的 `GamepadMap` 默认表）。
 *
 * 为什么需要它：`sGamepadDirectInput`（GLFW 直通）打开时手柄交给游戏自己处理；
 * 但那个开关默认关闭，此时只有摇杆被软件映射（[GamepadStickHandler]），按键一枚都没接，
 * 玩家看到的就是「摇杆能走、ABXY 全没反应」。这里补上按键与扳机，键位照 ZL2 的默认值，
 * 那套默认值就是按基岩版的习惯排的：
 *
 * | 手柄 | 游戏内 | 菜单内 |
 * |---|---|---|
 * | A | Space（跳） | 鼠标左键 |
 * | B | Left Shift（潜行） | Esc |
 * | X | F1 | — |
 * | Y | E（背包） | — |
 * | Start | Esc | Esc |
 * | Select | 鼠标中键（拾取方块） | Tab |
 * | LB / RB | 滚轮上 / 下 | — |
 * | LT / RT | 鼠标右键 / 左键 | — |
 * | 十字键 上/左/下/右 | F5 / F / Q / T | 交给系统做焦点移动 |
 * | 左摇杆按下 | Left Ctrl（疾跑） | — |
 *
 * 与 ZL2 的差异只有一处：ZL2 把「菜单内」当作独立一套可改键映射，
 * 这里只取它的默认值，不做可改键界面。
 */
class GamepadButtonHandler(private val input: GameInputHandler) {

    companion object {
        /** 扳机按下阈值：ZL2 `findTriggeredAxis` 用 >= 0.85 */
        private const val TRIGGER_ON = 0.85f
        /** 松开阈值略低，避免按在临界值上反复触发 */
        private const val TRIGGER_OFF = 0.6f

        /** 出自 ZL2 GamepadMap 的默认键位（游戏内） */
        private val IN_GAME = mapOf(
            KeyEvent.KEYCODE_BUTTON_A to KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_BUTTON_B to KeyEvent.KEYCODE_SHIFT_LEFT,
            KeyEvent.KEYCODE_BUTTON_X to KeyEvent.KEYCODE_F1,
            KeyEvent.KEYCODE_BUTTON_Y to KeyEvent.KEYCODE_E,
            KeyEvent.KEYCODE_BUTTON_START to KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_BUTTON_SELECT to GameInputHandler.MOUSE_MIDDLE,
            KeyEvent.KEYCODE_BUTTON_L1 to GameInputHandler.MOUSE_SCROLL_UP,
            KeyEvent.KEYCODE_BUTTON_R1 to GameInputHandler.MOUSE_SCROLL_DOWN,
            KeyEvent.KEYCODE_BUTTON_THUMBL to KeyEvent.KEYCODE_CTRL_LEFT,
            KeyEvent.KEYCODE_DPAD_UP to KeyEvent.KEYCODE_F5,
            KeyEvent.KEYCODE_DPAD_LEFT to KeyEvent.KEYCODE_F,
            KeyEvent.KEYCODE_DPAD_DOWN to KeyEvent.KEYCODE_Q,
            KeyEvent.KEYCODE_DPAD_RIGHT to KeyEvent.KEYCODE_T,
        )

        /**
         * 纯映射：手柄键码 → 目标键码（含 [GameInputHandler] 的 MOUSE_* 特殊码）。
         * 抽出来是为了能在单测里直接校验键位表，不必构造 InputEvent。
         */
        internal fun targetFor(keyCode: Int, inGame: Boolean): Int? =
            (if (inGame) IN_GAME else IN_MENU)[keyCode]

        /** 菜单内：ZL2 只给了 A/B/Select/Start 四个 */
        private val IN_MENU = mapOf(
            KeyEvent.KEYCODE_BUTTON_A to GameInputHandler.MOUSE_LEFT,
            KeyEvent.KEYCODE_BUTTON_B to KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_BUTTON_START to KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_BUTTON_SELECT to KeyEvent.KEYCODE_TAB,
        )
    }

    private val held = mutableSetOf<Int>()
    private var leftTriggerDown = false
    private var rightTriggerDown = false

    /** 是否来自手柄（含十字键）：手柄自己发的方向键与键盘方向键要分开处理 */
    fun isGamepadSource(event: KeyEvent): Boolean {
        val fromGamepad = event.isFromSource(InputDevice.SOURCE_GAMEPAD) ||
            event.isFromSource(InputDevice.SOURCE_JOYSTICK)
        if (fromGamepad) return true
        // 部分手柄的十字键只报 DPAD 源且键盘类型非字母，与 ZL2 isGamepadKeyEvent 判据一致
        return event.isFromSource(InputDevice.SOURCE_DPAD) &&
            event.device?.keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC
    }

    /** 返回 true 表示这次按键已映射并下发 */
    fun handleKey(event: KeyEvent, inGame: Boolean): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_UNKNOWN) return false
        val target = targetFor(event.keyCode, inGame) ?: return false
        val press = event.action == KeyEvent.ACTION_DOWN
        if (event.action == KeyEvent.ACTION_MULTIPLE) return true
        input.sendVirtualKey(target, press)
        if (press) held.add(event.keyCode) else held.remove(event.keyCode)
        return true
    }

    /** 扳机（LT/RT）→ 鼠标右键/左键。摇杆由 [GamepadStickHandler] 处理，这里只认扳机轴 */
    fun handleMotion(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_MOVE) return false
        val src = event.source
        val fromPad = (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
            (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        if (!fromPad) return false

        var consumed = false
        // 不同手柄把扳机放在 AXIS_LTRIGGER/RTRIGGER，也有放 AXIS_BRAKE/GAS 的
        val lt = maxOf(
            axis(event, MotionEvent.AXIS_LTRIGGER),
            axis(event, MotionEvent.AXIS_BRAKE),
        )
        val rt = maxOf(
            axis(event, MotionEvent.AXIS_RTRIGGER),
            axis(event, MotionEvent.AXIS_GAS),
        )

        val ltNext = if (leftTriggerDown) lt > TRIGGER_OFF else lt >= TRIGGER_ON
        if (ltNext != leftTriggerDown) {
            leftTriggerDown = ltNext
            input.sendVirtualKey(GameInputHandler.MOUSE_RIGHT, ltNext)
            consumed = true
        }
        val rtNext = if (rightTriggerDown) rt > TRIGGER_OFF else rt >= TRIGGER_ON
        if (rtNext != rightTriggerDown) {
            rightTriggerDown = rtNext
            input.sendVirtualKey(GameInputHandler.MOUSE_LEFT, rtNext)
            consumed = true
        }
        return consumed
    }

    private fun axis(event: MotionEvent, axis: Int): Float =
        runCatching { event.getAxisValue(axis) }.getOrDefault(0f)

    /** 手柄拔出/切后台/进菜单时，避免 Shift、Space、鼠标键卡在按下状态 */
    fun releaseAll() {
        if (held.isNotEmpty() || leftTriggerDown || rightTriggerDown) {
            held.forEach { key ->
                val target = IN_GAME[key] ?: IN_MENU[key] ?: return@forEach
                input.sendVirtualKey(target, false)
            }
            held.clear()
        }
        if (leftTriggerDown) {
            leftTriggerDown = false
            input.sendVirtualKey(GameInputHandler.MOUSE_RIGHT, false)
        }
        if (rightTriggerDown) {
            rightTriggerDown = false
            input.sendVirtualKey(GameInputHandler.MOUSE_LEFT, false)
        }
    }
}
