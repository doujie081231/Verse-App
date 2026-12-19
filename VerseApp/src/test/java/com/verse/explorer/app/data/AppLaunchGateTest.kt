package com.verse.explorer.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 展示型弹窗（上月星图提醒、信封）的准入规则：
 *  - 首次打开不弹，第二次打开起才允许（避开首次协议确认与新手引导）；
 *  - 协议未同意或引导还在显示时延后；
 *  - 星图提醒按结算月、信封按自然月各自每月只弹一次。
 */
class AppLaunchGateTest {

    @Test
    fun `first launch never shows periodic popups`() {
        assertFalse(AppLaunchGate.canShowPeriodicPopups(1, true, false))
        assertFalse(AppLaunchGate.shouldShowStarReport(1, true, false, "2026-11", 5, ""))
        assertFalse(AppLaunchGate.shouldShowEnvelope(1, true, false, false, "", "2026-12"))
    }

    @Test
    fun `second launch allows periodic popups only when agreed and guide finished`() {
        assertTrue(AppLaunchGate.canShowPeriodicPopups(2, true, false))
        assertFalse(AppLaunchGate.canShowPeriodicPopups(2, false, false))
        assertFalse(AppLaunchGate.canShowPeriodicPopups(2, true, true))
    }

    @Test
    fun `star report pops once per settlement month`() {
        assertTrue(AppLaunchGate.shouldShowStarReport(2, true, false, "2026-11", 5, ""))
        assertTrue(AppLaunchGate.shouldShowStarReport(2, true, false, "2026-12", 5, "2026-11"))
        assertFalse(AppLaunchGate.shouldShowStarReport(2, true, false, "2026-11", 5, "2026-11"))
        // 上月无赞助名单不弹
        assertFalse(AppLaunchGate.shouldShowStarReport(2, true, false, "2026-11", 0, ""))
    }

    @Test
    fun `envelope pops once per calendar month`() {
        assertTrue(AppLaunchGate.shouldShowEnvelope(2, true, false, false, "", "2026-12"))
        assertTrue(AppLaunchGate.shouldShowEnvelope(2, true, false, false, "2026-11", "2026-12"))
        // 本月已经出现过
        assertFalse(AppLaunchGate.shouldShowEnvelope(2, true, false, false, "2026-12", "2026-12"))
        // 本进程已出场过
        assertFalse(AppLaunchGate.shouldShowEnvelope(2, true, false, true, "", "2026-12"))
        // 协议 / 引导 / 首开门槛
        assertFalse(AppLaunchGate.shouldShowEnvelope(1, true, false, false, "", "2026-12"))
        assertFalse(AppLaunchGate.shouldShowEnvelope(2, false, false, false, "", "2026-12"))
        assertFalse(AppLaunchGate.shouldShowEnvelope(2, true, true, false, "", "2026-12"))
    }
}
