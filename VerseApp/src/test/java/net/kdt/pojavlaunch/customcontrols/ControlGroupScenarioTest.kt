package net.kdt.pojavlaunch.customcontrols

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 控件组可见场景（对齐 ZL2 ControlLayer.visibilityType）：
 * - always：始终显示
 * - in_game：仅在游戏内（鼠标被捕获）显示
 * - in_menu：仅在菜单内（鼠标释放）显示
 * 老布局没有该字段，必须回退为「始终显示」，否则升级后控件会整片消失。
 */
class ControlGroupScenarioTest {

    @Test
    fun alwaysIsVisibleInBothScenarios() {
        assertTrue(CustomControls.ControlGroupData.isVisibleInScenario("always", true))
        assertTrue(CustomControls.ControlGroupData.isVisibleInScenario("always", false))
    }

    @Test
    fun inGameOnlyVisibleWhenGrabbing() {
        assertTrue(CustomControls.ControlGroupData.isVisibleInScenario("in_game", true))
        assertFalse(CustomControls.ControlGroupData.isVisibleInScenario("in_game", false))
    }

    @Test
    fun inMenuOnlyVisibleWhenNotGrabbing() {
        assertFalse(CustomControls.ControlGroupData.isVisibleInScenario("in_menu", true))
        assertTrue(CustomControls.ControlGroupData.isVisibleInScenario("in_menu", false))
    }

    @Test
    fun unknownScenarioFallsBackToAlways() {
        assertTrue(CustomControls.ControlGroupData.isVisibleInScenario(null, false))
        assertTrue(CustomControls.ControlGroupData.isVisibleInScenario("", true))
        assertTrue(CustomControls.ControlGroupData.isVisibleInScenario("something-new", false))
    }

    @Test
    fun legacyGroupWithoutScenarioDefaultsToAlways() {
        val layout = Gson().fromJson(
            """{"version":8,"mControlDataList":[],"mDrawerDataList":[],"mJoystickDataList":[],
               "mControlGroups":[{"id":"g1","name":"旧布局","visible":true}]}""".trimIndent(),
            CustomControls::class.java
        )
        val group = layout.mControlGroups[0]
        assertEquals(CustomControls.ControlGroupData.VISIBILITY_ALWAYS, group.getVisibilityTypeSafe())
        assertTrue(CustomControls.ControlGroupData.isVisibleInScenario(group.getVisibilityTypeSafe(), false))
    }

    @Test
    fun scenarioSurvivesSerialization() {
        val layout = CustomControls()
        layout.mControlGroups = arrayListOf(
            CustomControls.ControlGroupData().apply {
                id = "g1"
                name = "战斗"
                visibilityType = CustomControls.ControlGroupData.VISIBILITY_IN_GAME
            }
        )
        val back = Gson().fromJson(Gson().toJson(layout), CustomControls::class.java)
        assertEquals(
            CustomControls.ControlGroupData.VISIBILITY_IN_GAME,
            back.mControlGroups[0].getVisibilityTypeSafe()
        )
    }

    /* ==================== 鼠标 / 手柄操作时自动隐藏 ==================== */

    @Test
    fun legacyGroupWithoutHideFlagsStaysVisible() {
        // 老布局没有 hideWhenMouse / hideWhenGamepad：必须保持「操作时不隐藏」，
        // 否则升级后鼠标一动整片控件就消失。
        val layout = Gson().fromJson(
            """{"version":8,"mControlDataList":[],"mDrawerDataList":[],"mJoystickDataList":[],
               "mControlGroups":[{"id":"g1","name":"旧布局","visible":true}]}""".trimIndent(),
            CustomControls::class.java
        )
        val group = layout.mControlGroups[0]
        assertFalse(group.isHideWhenMouse())
        assertFalse(group.isHideWhenGamepad())
        assertFalse(
            CustomControls.ControlGroupData.shouldHideForInput(
                group, CustomControls.ControlGroupData.INPUT_MOUSE
            )
        )
    }

    @Test
    fun mouseOnlyHidesGroupsThatAskForIt() {
        val hideForMouse = CustomControls.ControlGroupData().apply { hideWhenMouse = true }
        val hideForGamepad = CustomControls.ControlGroupData().apply { hideWhenGamepad = true }
        val plain = CustomControls.ControlGroupData()

        assertTrue(
            CustomControls.ControlGroupData.shouldHideForInput(
                hideForMouse, CustomControls.ControlGroupData.INPUT_MOUSE
            )
        )
        assertFalse(
            CustomControls.ControlGroupData.shouldHideForInput(
                hideForMouse, CustomControls.ControlGroupData.INPUT_TOUCH
            )
        )
        assertFalse(
            CustomControls.ControlGroupData.shouldHideForInput(
                hideForGamepad, CustomControls.ControlGroupData.INPUT_MOUSE
            )
        )
        assertTrue(
            CustomControls.ControlGroupData.shouldHideForInput(
                hideForGamepad, CustomControls.ControlGroupData.INPUT_GAMEPAD
            )
        )
        assertFalse(
            CustomControls.ControlGroupData.shouldHideForInput(
                plain, CustomControls.ControlGroupData.INPUT_GAMEPAD
            )
        )
    }

    @Test
    fun hideFlagsSurviveSerialization() {
        val layout = CustomControls()
        layout.mControlGroups = arrayListOf(
            CustomControls.ControlGroupData().apply {
                id = "g1"
                name = "战斗"
                hideWhenMouse = true
                hideWhenGamepad = false
            }
        )
        val back = Gson().fromJson(Gson().toJson(layout), CustomControls::class.java)
        assertTrue(back.mControlGroups[0].isHideWhenMouse())
        assertFalse(back.mControlGroups[0].isHideWhenGamepad())
    }
}
