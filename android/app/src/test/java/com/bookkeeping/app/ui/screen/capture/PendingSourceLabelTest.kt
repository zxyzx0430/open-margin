package com.bookkeeping.app.ui.screen.capture

import com.bookkeeping.app.notification.capture.CaptureCandidate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 来源说明行只由三个已知字段决定：平台、采集方式、商户是否为空。
 * 断言用 contains 而不是整句相等，避免以后调分隔符或措辞时把测试改成硬编码文案。
 */
class PendingSourceLabelTest {

    @Test
    fun wechatPageCaptureWithoutMerchantSaysPlatformChannelAndMissingMerchant() {
        val label = PendingSourceLabel.label(
            platform = CaptureCandidate.PLATFORM_WECHAT,
            intakeMethod = CaptureCandidate.INTAKE_ACCESSIBILITY,
            merchantBlank = true,
        )
        assertTrue(label, label.contains("微信"))
        assertTrue(label, label.contains("页面识别"))
        assertTrue(label, label.contains("商户未识别"))
        assertTrue(label, label.startsWith("来源："))
    }

    @Test
    fun alipayNotificationWithMerchantOmitsMissingMerchantNotice() {
        val label = PendingSourceLabel.label(
            platform = CaptureCandidate.PLATFORM_ALIPAY,
            intakeMethod = CaptureCandidate.INTAKE_NOTIFICATION,
            merchantBlank = false,
        )
        assertTrue(label, label.contains("支付宝"))
        assertTrue(label, label.contains("通知"))
        assertFalse(label, label.contains("商户未识别"))
    }

    @Test
    fun unknownPlatformAndIntakeStillProduceReadableNonEmptyLabel() {
        val label = PendingSourceLabel.label(
            platform = CaptureCandidate.PLATFORM_UNKNOWN,
            intakeMethod = "SOMETHING_NEW",
            merchantBlank = false,
        )
        assertTrue(label.isNotBlank())
        assertFalse(label, label.contains("null"))
        assertFalse(label, label.contains("UNKNOWN"))
        assertFalse(label, label.contains("SOMETHING_NEW"))
        assertFalse(label, label.contains("商户未识别"))
    }

    @Test
    fun nullInputsDoNotLeakIntoTheLabel() {
        val label = PendingSourceLabel.label(platform = null, intakeMethod = null, merchantBlank = true)
        assertTrue(label.isNotBlank())
        assertFalse(label, label.contains("null"))
        assertTrue(label, label.contains("商户未识别"))
    }

    @Test
    fun smsAndScreenshotIntakesAreDistinguished() {
        val sms = PendingSourceLabel.label(
            platform = CaptureCandidate.PLATFORM_UNKNOWN,
            intakeMethod = CaptureCandidate.INTAKE_SMS,
            merchantBlank = false,
        )
        assertTrue(sms, sms.contains("短信"))

        val screenshot = PendingSourceLabel.label(
            platform = CaptureCandidate.PLATFORM_UNKNOWN,
            intakeMethod = CaptureCandidate.INTAKE_PHOTO_PICKER,
            merchantBlank = false,
        )
        assertTrue(screenshot, screenshot.contains("截图"))
        assertFalse(screenshot, screenshot.contains("短信"))
    }
}
