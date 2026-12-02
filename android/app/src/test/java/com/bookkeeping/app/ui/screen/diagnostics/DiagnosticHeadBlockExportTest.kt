package com.bookkeeping.app.ui.screen.diagnostics

import com.bookkeeping.app.data.diagnostics.TransactionDiagnostics
import com.bookkeeping.app.data.local.entity.TransactionDiagnosticEventEntity
import com.bookkeeping.app.notification.capture.CaptureCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The head block sits above the four pinned sections and must not disturb them;
 * the pending snapshot only gains two appended fields.
 */
class DiagnosticHeadBlockExportTest {

    private val now = 1_800_000_000_000L

    private fun meta(
        pending: List<CaptureCandidate> = emptyList(),
    ) = DiagnosticExportContext(
        appVersion = "1.48.4 (65)",
        packageName = "com.bookkeeping.app",
        deviceInfo = "Xiaomi 2210132C / Android 16 (SDK 36)",
        healthItems = emptyList(),
        pendingCandidates = pending,
        screenResolution = "1080x2400 px",
        screenDensity = "440 dpi (density=2.75)",
        ocrEngineSummary = "PaddleOCR V6 Tiny → ML Kit",
    )

    private fun event(
        attemptId: String,
        at: Long,
        stage: String,
        result: String,
        details: String,
        transactionId: Long? = null,
        inputSummary: String? = null,
        outputSummary: String? = null,
        rawText: String? = null,
    ) = TransactionDiagnosticEventEntity(
        eventId = "$attemptId-$at-$stage",
        attemptId = attemptId,
        transactionId = transactionId,
        occurredAtMs = at,
        stage = stage,
        result = result,
        details = details,
        inputSummary = inputSummary,
        outputSummary = outputSummary,
        rawText = rawText,
    )

    private fun zeroCardPage(attemptId: String, at: Long, lines: Int) = listOf(
        event(
            attemptId, at,
            stage = TransactionDiagnostics.STAGE_CAPTURE,
            result = TransactionDiagnostics.RESULT_STARTED,
            details = "OCR payment-page capture started",
        ),
        event(
            attemptId, at + 1_800,
            stage = TransactionDiagnostics.STAGE_PARSE,
            result = TransactionDiagnostics.RESULT_WARNING,
            details = "OCR did not identify transaction fields | reject=per_group lines=$lines cards=0",
            outputSummary = "lines=$lines, cards=0",
            rawText = "蜜雪冰城940988店\n¥4.00",
        ),
    )

    private fun booked(attemptId: String, at: Long, txId: Long) = listOf(
        event(
            attemptId, at,
            stage = TransactionDiagnostics.STAGE_CAPTURE,
            result = TransactionDiagnostics.RESULT_STARTED,
            details = "Payment-page candidate capture started",
        ),
        event(
            attemptId, at + 180,
            stage = TransactionDiagnostics.STAGE_SAVE,
            result = TransactionDiagnostics.RESULT_SUCCESS,
            details = "Transaction row inserted",
            transactionId = txId,
            inputSummary = "-¥4.00 · 未知商户",
            outputSummary = "已写入 #$txId",
        ),
    )

    @Test
    fun `the head block appears above section one and leaves it byte-identical`() {
        val events = zeroCardPage("a", now, 4) + booked("b", now + 60_000, 2289L)
        val report = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = events.asReversed(),
            includeRawText = true,
            exportedAtMs = now,
        )

        val headIndex = report.indexOf("---------- 结论速览 ----------")
        val timelineIndex = report.indexOf("---------- 事件时间线 ----------")
        val sectionOne = report.indexOf("---------- [1/4] 环境与配置快照 ----------")
        assertTrue("结论速览 must be printed", headIndex >= 0)
        assertTrue("事件时间线 must follow 结论速览", timelineIndex > headIndex)
        assertTrue("both must precede section 1", sectionOne > timelineIndex)
        // Still after the banner, so the file keeps its fixed opening.
        assertTrue(report.startsWith("========== 清衡诊断排障包 =========="))

        // The old section bodies keep their headers.
        assertTrue(report.contains("[2/4] 服务运行轨迹"))
        assertTrue(report.contains("[3/4] 待确认与重复现场快照"))
        assertTrue(report.contains("[4/4] 完整诊断链路"))
    }

    @Test
    fun `the counts in the head match the attempts in the body`() {
        val events = zeroCardPage("a", now, 4) +
            booked("b", now + 60_000, 2289L) +
            listOf(
                event(
                    "c", now + 120_000,
                    stage = TransactionDiagnostics.STAGE_DEDUP,
                    result = TransactionDiagnostics.RESULT_WARNING,
                    details = "Recent identical page capture suppressed",
                ),
                event(
                    "d", now + 180_000,
                    stage = TransactionDiagnostics.STAGE_SAVE,
                    result = TransactionDiagnostics.RESULT_FAILURE,
                    details = "Database operation failed",
                ),
            )
        val result = DiagnosticExportFormatter.formatWithReport(
            meta = meta(),
            eventsNewestFirst = events.asReversed(),
            includeRawText = true,
            exportedAtMs = now,
        )

        assertEquals(4, result.report.captures)
        assertEquals(1, result.report.autoBooked)
        assertEquals(1, result.report.failed)
        assertEquals(2, result.report.skipped)
        assertTrue(
            result.text.contains("捕获 4 次 → 自动入账 1 / 待确认 0 / 失败 1 / 正确跳过 2"),
        )
        // The body's own header must agree on the number of chains: two attempts
        // have two rows each, and the other two have one row each.
        assertTrue(result.text.contains("[4/4] 完整诊断链路 (4 条 / 6 步)"))
    }

    @Test
    fun `an empty export still prints the two headers and no fake numbers`() {
        val report = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = emptyList(),
            includeRawText = true,
            exportedAtMs = now,
        )

        assertTrue(report.contains("---------- 结论速览 ----------"))
        assertTrue(report.contains("捕获 0 次（当前筛选条件下没有诊断事件）"))
        assertTrue(report.contains("主要问题: 无"))
        assertFalse(report.contains("自动入账 1"))
    }

    @Test
    fun `the pending snapshot appends merchant and duplicate flag without dropping the old fields`() {
        val pending = listOf(
            CaptureCandidate(
                packageName = "com.eg.android.AlipayGphone",
                pageIdentity = "ALIPAY_BILL",
                amountCents = 400,
                merchantCandidates = listOf("蜜雪冰城940988店"),
                orderId = null,
                capturedAtMs = now,
                screenshotPath = null,
                confidence = 0.9f,
                reason = "OCR payment candidates held for individual review",
            ),
            CaptureCandidate(
                packageName = "com.eg.android.AlipayGphone",
                pageIdentity = "ALIPAY_BILL",
                amountCents = 400,
                // A placeholder is not a merchant.
                merchantCandidates = listOf("未知商户"),
                orderId = null,
                capturedAtMs = now + 1_000,
                screenshotPath = null,
                confidence = 0.9f,
                reason = "OCR payment candidates held for individual review",
            ),
        )
        val report = DiagnosticExportFormatter.format(
            meta = meta(pending = pending),
            eventsNewestFirst = emptyList(),
            includeRawText = true,
            exportedAtMs = now,
        )

        // Every field the old line had is still there.
        assertTrue(
            report.contains(
                "ACCESSIBILITY/com.eg.android.AlipayGphone | PAYMENT | EXPENSE | -¥4.00 | " +
                    "OCR payment candidates held for individual review | ALIPAY_BILL",
            ),
        )
        // …plus the two new ones.
        assertTrue(report.contains("商户=蜜雪冰城940988店"))
        assertTrue(report.contains("商户=未知"))
        assertFalse("a placeholder must never be printed as a merchant", report.contains("商户=未知商户"))
        assertTrue(report.contains("疑似重复组=是（同组重复堆积）"))
    }

    @Test
    fun `a lone pending row is not marked as a duplicate group`() {
        val pending = listOf(
            CaptureCandidate(
                packageName = "com.eg.android.AlipayGphone",
                pageIdentity = "ALIPAY_BILL",
                amountCents = 888,
                merchantCandidates = listOf("幸福里广场店"),
                orderId = null,
                capturedAtMs = now,
                screenshotPath = null,
                confidence = 0.9f,
                reason = "OCR payment candidates held for individual review",
            ),
        )
        val report = DiagnosticExportFormatter.format(
            meta = meta(pending = pending),
            eventsNewestFirst = emptyList(),
            includeRawText = true,
            exportedAtMs = now,
        )

        assertTrue(report.contains("疑似重复组=否"))
    }

    @Test
    fun `no screenshot manifest is printed when no screenshot shipped`() {
        val events = zeroCardPage("a", now, 4)
        val report = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = events.asReversed(),
            includeRawText = true,
            exportedAtMs = now,
            shotAttemptIds = emptySet(),
        )

        assertFalse(report.contains("失败页面截图"))
        assertFalse(report.contains("shot_"))
    }

    @Test
    fun `the screenshot manifest names one file per attempt`() {
        val events = zeroCardPage("a", now, 4) + zeroCardPage("b", now + 90_000, 6)
        val report = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = events.asReversed(),
            includeRawText = true,
            exportedAtMs = now,
            shotAttemptIds = setOf("a", "b"),
        )

        assertTrue(report.contains("---------- [6] 失败页面截图 (2 张) ----------"))
        assertTrue(report.contains("shot_a.jpg"))
        assertTrue(report.contains("shot_b.jpg"))
    }

    @Test
    fun `the head block honours the raw text switch`() {
        val events = zeroCardPage("a", now, 4)
        val redacted = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = events.asReversed(),
            includeRawText = false,
            exportedAtMs = now,
        )

        // The head block never prints page text, so the switch cannot leak it.
        assertFalse(redacted.contains("蜜雪冰城940988店"))
        assertTrue(redacted.contains("---------- 结论速览 ----------"))
    }
}
