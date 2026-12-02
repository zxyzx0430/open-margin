package com.bookkeeping.app.ui.screen.diagnostics

import com.bookkeeping.app.data.diagnostics.TransactionDiagnostics
import com.bookkeeping.app.data.local.entity.TransactionDiagnosticEventEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「结论速览」 and 「事件时间线」 are pure functions over the rows an export
 * already holds, so the numbers a developer reads can be pinned here.
 *
 * The counting rule the export prints (see the file header of
 * DiagnosticIncidentTimeline) is asserted directly: FAILED includes PARTIAL,
 * 正确跳过 covers both SKIPPED and DEDUP_IGNORED, and the four buckets plus
 * 进行中/未判定 always add up to the capture total.
 */
class DiagnosticIncidentTimelineTest {

    private var seq = 0

    private fun event(
        attemptId: String,
        at: Long,
        stage: String = TransactionDiagnostics.STAGE_CAPTURE,
        result: String = TransactionDiagnostics.RESULT_SUCCESS,
        details: String = "",
        transactionId: Long? = null,
        callSite: String? = null,
        inputSummary: String? = null,
        outputSummary: String? = null,
        rawText: String? = null,
        geometryDump: String? = null,
    ) = TransactionDiagnosticEventEntity(
        eventId = "evt-${seq++}",
        attemptId = attemptId,
        transactionId = transactionId,
        occurredAtMs = at,
        stage = stage,
        result = result,
        details = details,
        callSite = callSite,
        inputSummary = inputSummary,
        outputSummary = outputSummary,
        rawText = rawText,
        geometryDump = geometryDump,
    )

    /** One OCR page capture that produced no card. */
    private fun zeroCardPage(
        attemptId: String,
        at: Long,
        lines: Int,
        raw: String,
        dump: String? = null,
    ) = listOf(
        event(
            attemptId = attemptId,
            at = at,
            stage = TransactionDiagnostics.STAGE_CAPTURE,
            result = TransactionDiagnostics.RESULT_STARTED,
            details = "OCR payment-page capture started",
            callSite = "PageRecognitionService.captureScreenshotForOcr",
        ),
        event(
            attemptId = attemptId,
            at = at + 1_800,
            stage = TransactionDiagnostics.STAGE_PARSE,
            result = TransactionDiagnostics.RESULT_WARNING,
            details = "OCR did not identify transaction fields | reject=per_group lines=$lines cards=0",
            callSite = "PageRecognitionService.captureScreenshotForOcr",
            outputSummary = "lines=$lines, cards=0",
            rawText = raw,
            geometryDump = dump,
        ),
    )

    /** One accessibility node capture that wrote a bill. */
    private fun bookedNodeCapture(
        attemptId: String,
        at: Long,
        amountSummary: String,
        txId: Long,
        merchantPlaceholder: Boolean = false,
    ) = listOf(
        event(
            attemptId = attemptId,
            at = at,
            stage = TransactionDiagnostics.STAGE_CAPTURE,
            result = TransactionDiagnostics.RESULT_STARTED,
            details = "Payment-page candidate capture started",
            callSite = "PageRecognitionService.captureScreenshotForCandidates",
        ),
        event(
            attemptId = attemptId,
            at = at + 150,
            stage = TransactionDiagnostics.STAGE_PARSE,
            result = TransactionDiagnostics.RESULT_SUCCESS,
            details = "Payment page parsed",
            callSite = "PageRecognitionService.captureScreenshotForCandidates",
        ),
        event(
            attemptId = attemptId,
            at = at + 180,
            stage = TransactionDiagnostics.STAGE_SAVE,
            result = TransactionDiagnostics.RESULT_SUCCESS,
            details = "Transaction row inserted",
            transactionId = txId,
            callSite = "TransactionRepository.insert",
            inputSummary = amountSummary,
            outputSummary = "已写入 #$txId",
        ),
    )

    /**
     * [events] are oldest-first, exactly like a caller reading the DAO output
     * backwards — the same order the export hands to [DiagnosticTimeline.build].
     */
    private fun build(
        events: List<TransactionDiagnosticEventEntity>,
        shots: Set<String> = emptySet(),
    ): DiagnosticIncidentTimeline.Report = DiagnosticIncidentTimeline.build(
        attempts = DiagnosticTimeline.build(events),
        shotAttemptIds = shots,
    )

    @Test
    fun `the four buckets add up to the capture total`() {
        val events = buildList {
            addAll(zeroCardPage("a", 1_000, lines = 4, raw = "蜜雪冰城940988店\n¥4.00"))
            addAll(bookedNodeCapture("b", 5_000, "-¥4.00 · 未知商户", 11L, merchantPlaceholder = true))
            add(
                event(
                    "c", 9_000,
                    stage = TransactionDiagnostics.STAGE_DEDUP,
                    result = TransactionDiagnostics.RESULT_WARNING,
                    details = "Recent identical page capture suppressed",
                ),
            )
            add(
                event(
                    "d", 12_000,
                    stage = TransactionDiagnostics.STAGE_SAVE,
                    result = TransactionDiagnostics.RESULT_FAILURE,
                    details = "Database operation failed",
                ),
            )
        }
        val report = build(events)

        assertEquals(4, report.captures)
        assertEquals(1, report.autoBooked)
        assertEquals(0, report.heldForReview)
        assertEquals(1, report.failed)
        // SKIPPED (the zero-card page) plus DEDUP_IGNORED (the suppressed repeat).
        assertEquals(2, report.skipped)
        assertEquals(0, report.running)
        assertEquals(
            report.captures,
            report.autoBooked + report.heldForReview + report.failed + report.skipped +
                report.running + report.other,
        )
    }

    @Test
    fun `a recovered chain still counts as a failure and never as a success`() {
        // PARTIAL: an earlier row failed, the chain finished anyway.
        val events = listOf(
            event(
                "chain", 1_000,
                stage = TransactionDiagnostics.STAGE_CAPTURE,
                result = TransactionDiagnostics.RESULT_STARTED,
                details = "OCR payment-page capture started",
            ),
            event(
                "chain", 1_800,
                stage = TransactionDiagnostics.STAGE_PARSE,
                result = TransactionDiagnostics.RESULT_FAILURE,
                details = "Payment page processing failed",
            ),
        )
        val report = build(events)

        assertEquals(1, report.failed)
        assertEquals(0, report.autoBooked)
        assertEquals(0, report.skipped)
    }

    @Test
    fun `pending attempts are counted as held for review`() {
        val events = listOf(
            event(
                "p", 1_000,
                stage = TransactionDiagnostics.STAGE_CAPTURE,
                result = TransactionDiagnostics.RESULT_STARTED,
                details = "OCR payment-page capture started",
            ),
            event(
                "p", 2_800,
                stage = TransactionDiagnostics.STAGE_SAVE,
                result = TransactionDiagnostics.RESULT_SUCCESS,
                details = "OCR payment candidates held for individual review",
                outputSummary = "待确认 1 笔",
            ),
        )
        val report = build(events)

        assertEquals(1, report.heldForReview)
        assertEquals(0, report.autoBooked)
    }

    @Test
    fun `a running chain is neither a failure nor a success`() {
        val events = listOf(
            event(
                "r", 1_000,
                stage = TransactionDiagnostics.STAGE_CAPTURE,
                result = TransactionDiagnostics.RESULT_STARTED,
                details = "OCR payment-page capture started",
            ),
        )
        val report = build(events)

        assertEquals(1, report.running)
        assertEquals(0, report.failed)
        assertEquals(0, report.autoBooked)
    }

    @Test
    fun `the same payment across four attempts becomes one incident`() {
        // Mirrors the reported case: 16:21:42 paying page, 16:21:46 four-line
        // page, 16:21:48 pending, 16:24:09 node capture booked with no merchant.
        val base = 1_764_000_000_000L
        val events = buildList {
            addAll(
                zeroCardPage(
                    "ocr-paying", base, lines = 25,
                    raw = "订单结算\n蜜雪冰城940988店\n支付中\n实付￥4",
                ),
            )
            addAll(
                zeroCardPage(
                    "ocr-4lines", base + 4_000, lines = 4,
                    raw = "蜜雪冰城940988店\n¥4.00\n花呗\n付款成功",
                    dump = "支付宝(com.eg.android.AlipayGphone) | 屏幕高 2400px | gapThreshold=200px " +
                        "| lines=4 groups=2 cards=0",
                ),
            )
            add(
                event(
                    "pending", base + 6_000,
                    stage = TransactionDiagnostics.STAGE_CAPTURE,
                    result = TransactionDiagnostics.RESULT_STARTED,
                    details = "OCR payment-page capture started",
                ),
            )
            add(
                event(
                    "pending", base + 7_800,
                    stage = TransactionDiagnostics.STAGE_SAVE,
                    result = TransactionDiagnostics.RESULT_SUCCESS,
                    details = "OCR payment candidates held for individual review",
                    outputSummary = "待确认 1 笔",
                ),
            )
            addAll(bookedNodeCapture("booked", base + 147_000, "-¥4.00 · 未知商户", 2289L))
        }
        val report = build(events, shots = setOf("ocr-4lines"))

        assertEquals(4, report.captures)
        // 16:21:42 and 16:21:46 carried the amount; 16:21:48 and 16:24:09 were
        // attached because exactly one payment was in range.
        assertEquals(1, report.incidents.size)
        val incident = report.incidents.single()
        assertEquals(4, incident.attempts.size)
        assertEquals("支付宝", incident.platform)
        assertEquals("¥4.00", incident.amountText)
        assertEquals("已入账", incident.finalLabel)
        assertTrue("merchant flag must survive", incident.merchantMissing)
        assertTrue(incident.finalFlags.contains("商户丢失"))
        assertTrue(incident.finalFlags.contains("含几何切分失败页"))
        assertEquals(listOf("ocr-4lines"), incident.shotAttemptIds)
        assertTrue(report.unclassified.isEmpty())
    }

    @Test
    fun `attempts outside the window stay separate incidents`() {
        val base = 1_764_000_000_000L
        val events = buildList {
            addAll(bookedNodeCapture("first", base, "-¥4.00 · 蜜雪冰城", 1L))
            // 10 minutes later: same amount, different payment.
            addAll(bookedNodeCapture("second", base + 600_000, "-¥4.00 · 蜜雪冰城", 2L))
        }
        val report = build(events)

        assertEquals(2, report.incidents.size)
        // Indexes follow the printed order: E1 is the newest incident, because
        // 「重点看: 事件 E1」 must name the line the reader sees first.
        assertEquals(1, report.incidents.first().index)
        assertEquals(2, report.incidents.last().index)
        assertEquals("second", report.incidents.first().attempts.single().attemptId)
    }

    @Test
    fun `different amounts never merge even inside the window`() {
        val base = 1_764_000_000_000L
        val events = buildList {
            addAll(bookedNodeCapture("a", base, "-¥4.00 · 蜜雪冰城", 1L))
            addAll(bookedNodeCapture("b", base + 30_000, "-¥6.00 · 蜜雪冰城", 2L))
        }
        val report = build(events)

        assertEquals(2, report.incidents.size)
    }

    @Test
    fun `a pending attempt with no amount and no payment in range is unclassified not dropped`() {
        val events = listOf(
            event(
                "orphan", 1_000,
                stage = TransactionDiagnostics.STAGE_CAPTURE,
                result = TransactionDiagnostics.RESULT_STARTED,
                details = "OCR payment-page capture started",
            ),
            event(
                "orphan", 2_800,
                stage = TransactionDiagnostics.STAGE_SAVE,
                result = TransactionDiagnostics.RESULT_SUCCESS,
                details = "OCR payment candidates held for individual review",
                outputSummary = "待确认 1 笔",
            ),
        )
        val report = build(events)

        assertTrue(report.incidents.isEmpty())
        assertEquals(1, report.unclassified.size)
        assertEquals("orphan", report.unclassified.single().attemptId)
        assertEquals(1, report.captures)
    }

    @Test
    fun `an attempt that could belong to two payments is left unclassified`() {
        val base = 1_764_000_000_000L
        val events = buildList {
            addAll(zeroCardPage("pay-a", base, lines = 4, raw = "店A\n¥4.00"))
            addAll(bookedNodeCapture("book-a", base + 1_000, "-¥4.00 · 店A", 1L))
            addAll(zeroCardPage("pay-b", base + 2_000, lines = 4, raw = "店B\n¥6.00"))
            addAll(bookedNodeCapture("book-b", base + 3_000, "-¥6.00 · 店B", 2L))
            // A pending chain 5s later with no amount of its own and no platform
            // of its own: it could be either payment.
            add(
                event(
                    "ambiguous", base + 4_000,
                    stage = TransactionDiagnostics.STAGE_CAPTURE,
                    result = TransactionDiagnostics.RESULT_STARTED,
                    details = "OCR payment-page capture started",
                ),
            )
            add(
                event(
                    "ambiguous", base + 5_000,
                    stage = TransactionDiagnostics.STAGE_SAVE,
                    result = TransactionDiagnostics.RESULT_SUCCESS,
                    details = "OCR payment candidates held for individual review",
                    outputSummary = "待确认 1 笔",
                ),
            )
        }
        val report = build(events)

        assertEquals(1, report.unclassified.size)
        assertEquals("ambiguous", report.unclassified.single().attemptId)
        // It is still counted in the totals.
        assertEquals(5, report.captures)
    }

    @Test
    fun `the head block prints the derived counts and the incident lines`() {
        val base = 1_764_000_000_000L
        val events = buildList {
            addAll(
                zeroCardPage(
                    "ocr-4lines", base, lines = 4,
                    raw = "蜜雪冰城940988店\n¥4.00",
                    dump = "支付宝(com.eg.android.AlipayGphone) | 屏幕高 2400px | lines=4 groups=2 cards=0",
                ),
            )
            addAll(bookedNodeCapture("booked", base + 147_000, "-¥4.00 · 未知商户", 2289L))
        }
        val report = build(events, shots = setOf("ocr-4lines"))
        val lines = DiagnosticIncidentTimeline.renderHead(report, "统计口径: 测试")

        assertTrue(lines.contains("---------- 结论速览 ----------"))
        assertTrue(lines.contains("---------- 事件时间线 ----------"))
        assertTrue(lines.any { it.startsWith("捕获 2 次 → ") })
        assertTrue(lines.any { it.startsWith("主要问题: ") && it.contains("几何分组切分 ×1") })
        assertTrue(lines.any { it.contains("商户未识别 ×1") })
        assertTrue(lines.contains("重点看: 事件 E1 的几何证据链"))
        assertTrue(lines.any { it.startsWith("E1 | ") && it.contains("支付宝") && it.contains("¥4.00") })
        assertTrue(lines.any { it.contains("OCR 4行→0卡") && it.contains("几何切分(失败)") })
        assertTrue(lines.any { it.contains("OCR 25行→0卡") || it.contains("4行→0卡") })
        assertTrue(lines.any { it.contains("自动记账 #2289") })
        assertTrue(lines.any { it.startsWith("   最终: ") && it.contains("已入账") && it.contains("商户丢失") })
        assertTrue(lines.any { it.contains("截图 shot_ocr-4lines.jpg") })
    }

    @Test
    fun `an empty log prints zero captures and no invented numbers`() {
        val report = DiagnosticIncidentTimeline.build(emptyList())
        val lines = DiagnosticIncidentTimeline.renderHead(report, "统计口径: 测试")

        assertEquals(0, report.captures)
        assertTrue(lines.contains("捕获 0 次（当前筛选条件下没有诊断事件）"))
        assertTrue(lines.contains("主要问题: 无"))
        assertTrue(lines.none { it.contains("×") })
    }

    @Test
    fun `a clean log reports no problems at all`() {
        val base = 1_764_000_000_000L
        val events = bookedNodeCapture("ok", base, "-¥4.00 · 蜜雪冰城", 1L)
        val report = build(events)

        assertTrue(report.problems.isEmpty())
        assertEquals("已入账", report.incidents.single().finalLabel)
        assertFalse(report.incidents.single().merchantMissing)
    }

    @Test
    fun `shot file names follow the attempt id`() {
        assertEquals("shot_abc-123.jpg", DiagnosticIncidentTimeline.shotFileName("abc-123"))
    }

    @Test
    fun `a page still showing the pay button is labelled as a correct skip`() {
        val base = 1_764_000_000_000L
        val events = zeroCardPage(
            "paying", base, lines = 25,
            raw = "订单结算\n蜜雪冰城940988店\n支付中\n实付￥4",
        )
        val report = build(events)
        val lines = DiagnosticIncidentTimeline.renderHead(report, "统计口径: 测试")

        assertEquals(1, report.skipped)
        assertTrue(lines.any { it.contains("支付中页面，正确跳过") })
    }

    @Test
    fun `a multi-amount page is never merged by guessing one of its amounts`() {
        val base = 1_764_000_000_000L
        val events = listOf(
            event(
                "multi", base,
                stage = TransactionDiagnostics.STAGE_CAPTURE,
                result = TransactionDiagnostics.RESULT_STARTED,
                details = "OCR payment-page capture started",
            ),
            event(
                "multi", base + 1_000,
                stage = TransactionDiagnostics.STAGE_SAVE,
                result = TransactionDiagnostics.RESULT_SUCCESS,
                details = "OCR page contained multiple bill candidates",
                outputSummary = "待确认 2 笔",
                rawText = "¥4.00\n¥6.00\n¥8.00",
            ),
        )
        val report = build(events)

        // Three distinct amounts -> no anchor, so the attempt is unclassified
        // rather than being merged into one of them.
        assertEquals(1, report.unclassified.size)
        assertTrue(report.incidents.isEmpty())
    }
}
