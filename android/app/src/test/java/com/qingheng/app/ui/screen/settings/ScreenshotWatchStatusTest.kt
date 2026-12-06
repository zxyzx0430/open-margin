package com.qingheng.app.ui.screen.settings

import com.qingheng.app.capture.screenshot.ScreenshotWatchController
import com.qingheng.app.ui.components.StatusTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The optional entry is default-off and optional, so it never carries the error
 * tone, and the settings page and the guide must name the same action.
 */
class ScreenshotWatchStatusTest {
    private val states = ScreenshotWatchController.State.entries

    @Test
    fun `folded entry never uses the error tone`() {
        states.forEach { state ->
            assertNotEquals("$state must not read as an error", StatusTone.ERROR, screenshotWatchStatus(state).second)
        }
    }

    @Test
    fun `folded entry labels the available states`() {
        assertEquals("已开启", screenshotWatchStatus(ScreenshotWatchController.State.ACTIVE).first)
        assertEquals(StatusTone.POSITIVE, screenshotWatchStatus(ScreenshotWatchController.State.ACTIVE).second)
        assertEquals("未开启", screenshotWatchStatus(ScreenshotWatchController.State.OFF).first)
        assertEquals("部分授权", screenshotWatchStatus(ScreenshotWatchController.State.PERMISSION_PARTIAL).first)
        assertEquals(StatusTone.WARNING, screenshotWatchStatus(ScreenshotWatchController.State.PERMISSION_PARTIAL).second)
        assertEquals("未授权", screenshotWatchStatus(ScreenshotWatchController.State.PERMISSION_MISSING).first)
        assertEquals(StatusTone.NEUTRAL, screenshotWatchStatus(ScreenshotWatchController.State.PERMISSION_MISSING).second)
        // 注册失败绝不能读成「已开启」：这正是 C5 修掉的假 ACTIVE。
        assertEquals("注册失败", screenshotWatchStatus(ScreenshotWatchController.State.REGISTRATION_FAILED).first)
        assertEquals(StatusTone.WARNING, screenshotWatchStatus(ScreenshotWatchController.State.REGISTRATION_FAILED).second)
    }

    @Test
    fun `guide row offers the same action wording as the settings page`() {
        assertEquals("打开系统设置", screenshotWatchActionLabel(ScreenshotWatchController.State.PERMISSION_MISSING))
        assertEquals("授权全部照片", screenshotWatchActionLabel(ScreenshotWatchController.State.PERMISSION_PARTIAL))
        assertEquals("重试", screenshotWatchActionLabel(ScreenshotWatchController.State.REGISTRATION_FAILED))
        // Switch states show the state itself; the guide falls back to it too.
        assertNull(screenshotWatchActionLabel(ScreenshotWatchController.State.OFF))
        assertNull(screenshotWatchActionLabel(ScreenshotWatchController.State.ACTIVE))
    }

    @Test
    fun `guide row always names the action, never the state`() {
        // 「已开启」在这行会读成状态确认，点下去却是关掉——这是本轮修掉的问题。
        assertEquals("开启识别", screenshotWatchGuideActionLabel(ScreenshotWatchController.State.OFF))
        assertEquals("关闭识别", screenshotWatchGuideActionLabel(ScreenshotWatchController.State.ACTIVE))
        assertEquals("打开系统设置", screenshotWatchGuideActionLabel(ScreenshotWatchController.State.PERMISSION_MISSING))
        assertEquals("授权全部照片", screenshotWatchGuideActionLabel(ScreenshotWatchController.State.PERMISSION_PARTIAL))
        assertEquals("重试识别", screenshotWatchGuideActionLabel(ScreenshotWatchController.State.REGISTRATION_FAILED))
        assertNull(screenshotWatchGuideActionLabel(ScreenshotWatchController.State.UNSUPPORTED))
    }

    @Test
    fun `every state has a subtitle`() {
        states.forEach { state -> assertTrue("$state needs a subtitle", screenshotWatchSubtitle(state).isNotBlank()) }
    }
}
