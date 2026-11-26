package com.verse.explorer.app.game

import android.view.KeyEvent
import com.verse.explorer.app.ui.game.GameInputHandler
import com.verse.explorer.app.ui.game.GamepadButtonHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 手柄按键映射表必须与 ZL2 的 `GamepadMap` 默认值一致。
 *
 * 这张表是「和基岩版一样」的全部依据：基岩版 A 跳、B 潜行、LT 放、RT 打、LB/RB 切快捷栏。
 * 一旦有人改动这里，这个用例会立刻失败，避免悄悄改坏手感。
 */
class GamepadButtonMappingTest {

    @Test
    fun `游戏内 与 ZL2 默认键位一致`() {
        assertEquals(KeyEvent.KEYCODE_SPACE, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_A, true))
        assertEquals(KeyEvent.KEYCODE_SHIFT_LEFT, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_B, true))
        assertEquals(KeyEvent.KEYCODE_F1, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_X, true))
        assertEquals(KeyEvent.KEYCODE_E, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_Y, true))
        assertEquals(KeyEvent.KEYCODE_ESCAPE, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_START, true))
        assertEquals(GameInputHandler.MOUSE_MIDDLE, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_SELECT, true))
        assertEquals(GameInputHandler.MOUSE_SCROLL_UP, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_L1, true))
        assertEquals(GameInputHandler.MOUSE_SCROLL_DOWN, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_R1, true))
        assertEquals(KeyEvent.KEYCODE_CTRL_LEFT, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_THUMBL, true))
    }

    @Test
    fun `十字键 与 ZL2 默认键位一致`() {
        assertEquals(KeyEvent.KEYCODE_F5, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_DPAD_UP, true))
        assertEquals(KeyEvent.KEYCODE_F, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_DPAD_LEFT, true))
        assertEquals(KeyEvent.KEYCODE_Q, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_DPAD_DOWN, true))
        assertEquals(KeyEvent.KEYCODE_T, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_DPAD_RIGHT, true))
    }

    @Test
    fun `菜单内 A 变左键 B 变 Esc 十字键不拦截`() {
        assertEquals(GameInputHandler.MOUSE_LEFT, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_A, false))
        assertEquals(KeyEvent.KEYCODE_ESCAPE, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_B, false))
        assertEquals(KeyEvent.KEYCODE_TAB, GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_BUTTON_SELECT, false))
        // 十字键在菜单里交给系统做焦点移动，不能被映射掉
        assertNull(GamepadButtonHandler.targetFor(KeyEvent.KEYCODE_DPAD_DOWN, false))
    }
}
