package com.qingheng.app.ui.screen.capture

import com.qingheng.app.notification.capture.CaptureCandidate
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 待确认卡片两行文字的纯函数测试：
 * 来源/时间怎么写、判定依据只写实际读到的证据项。
 */
class PendingCaptureFactsTest {

    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private val momentMs: Long = Calendar.getInstance(utc).apply {
        clear()
        set(2026, Calendar.DECEMBER, 8, 1, 53)
    }.timeInMillis

    private fun candidate(
        amountCents: Long? = 3650L,
        platform: String = CaptureCandidate.PLATFORM_WECHAT,
        intakeMethod: String = CaptureCandidate.INTAKE_MEDIASTORE,
        completionStatus: String = CaptureCandidate.COMPLETION_COMPLETED,
        completionExplicit: Boolean = true,
        eventTimeMs: Long? = momentMs,
        capturedAtMs: Long = momentMs + 3L * 24 * 60 * 60 * 1000,
    ): CaptureCandidate = CaptureCandidate(
        packageName = null,
        pageIdentity = "test-page",
        amountCents = amountCents,
        merchantCandidates = listOf("测试商户"),
        orderId = null,
        capturedAtMs = capturedAtMs,
        screenshotPath = null,
        confidence = 0.9f,
        reason = "ok",
        eventTimeMs = eventTimeMs,
        intakeMethod = intakeMethod,
        paymentPlatform = platform,
        completionStatus = completionStatus,
        completionExplicit = completionExplicit,
    )

    @Test
    fun galleryScreenshotSourceLineUsesImageTime() {
        val line = PendingCaptureFacts.sourceLine(
            candidate(intakeMethod = CaptureCandidate.INTAKE_MEDIASTORE),
            utc,
        )
        assertEquals("来自相册截图 · 12月8日 01:53", line)
    }

    @Test
    fun notificationAndManualImportMapToTheirOwnLabels() {
        val notification = PendingCaptureFacts.sourceLine(
            candidate(intakeMethod = CaptureCandidate.INTAKE_NOTIFICATION),
            utc,
        )
        assertTrue(notification, notification.startsWith("来自通知 · "))

        val share = PendingCaptureFacts.sourceLine(
            candidate(intakeMethod = CaptureCandidate.INTAKE_SHARE),
            utc,
        )
        assertTrue(share, share.startsWith("来自手动导入 · "))

        val picker = PendingCaptureFacts.sourceLine(
            candidate(intakeMethod = CaptureCandidate.INTAKE_PHOTO_PICKER),
            utc,
        )
        assertTrue(picker, picker.startsWith("来自手动导入 · "))
    }

    @Test
    fun unknownIntakeWritesNoSourceInsteadOfGuessing() {
        val line = PendingCaptureFacts.sourceLine(
            candidate(intakeMethod = CaptureCandidate.INTAKE_ACCESSIBILITY),
            utc,
        )
        assertEquals("12月8日 01:53", line)
        assertFalse(line, line.contains("来自"))
    }

    @Test
    fun eventTimeIsPreferredOverCaptureTime() {
        val capturedLater = momentMs + 5L * 24 * 60 * 60 * 1000
        val line = PendingCaptureFacts.sourceLine(
            candidate(eventTimeMs = momentMs, capturedAtMs = capturedLater),
            utc,
        )
        assertTrue(line, line.contains("12月8日 01:53"))
        assertFalse(line, line.contains("12月13日"))
    }

    @Test
    fun evidenceLineListsOnlyTheThreeReadFields() {
        assertEquals(
            "金额 ¥36.50 · 微信 · 支付成功",
            PendingCaptureFacts.evidenceLine(candidate()),
        )
    }

    @Test
    fun evidenceLineOmitsUnknownPlatformAndInferredStatus() {
        assertEquals(
            "金额 ¥36.50 · 支付宝",
            PendingCaptureFacts.evidenceLine(
                candidate(
                    platform = CaptureCandidate.PLATFORM_ALIPAY,
                    completionExplicit = false,
                ),
            ),
        )
        assertEquals(
            "金额 ¥36.50",
            PendingCaptureFacts.evidenceLine(
                candidate(
                    platform = CaptureCandidate.PLATFORM_UNKNOWN,
                    completionExplicit = false,
                ),
            ),
        )
    }

    @Test
    fun evidenceLineIsNullWhenNothingWasRead() {
        assertNull(
            PendingCaptureFacts.evidenceLine(
                candidate(
                    amountCents = null,
                    platform = CaptureCandidate.PLATFORM_UNKNOWN,
                    completionStatus = CaptureCandidate.COMPLETION_UNKNOWN,
                ),
            ),
        )
    }

    @Test
    fun evidenceLineKeepsReadItemsWhenAmountIsMissing() {
        assertEquals(
            "微信 · 支付成功",
            PendingCaptureFacts.evidenceLine(candidate(amountCents = null)),
        )
    }
}
