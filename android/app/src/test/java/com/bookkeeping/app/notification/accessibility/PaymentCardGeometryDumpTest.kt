package com.bookkeeping.app.notification.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The geometry dump is the long-form companion to [PaymentCardTrace.summarize].
 *
 * The reported failure looked like `lines=4, cards=0`: four OCR rows were read
 * correctly, but `groupCards` split them by vertical gap and the amount group no
 * longer carried the approval marker. These tests pin that the dump names every
 * row, the rectangle the grouping saw, the group each row landed in, the gap
 * that split the groups and the rule each group died on — while `summarize`
 * itself stays the same 500-char one-liner.
 */
class PaymentCardGeometryDumpTest {

    private val capturedAt = 1_795_000_000_000L
    private val screenHeight = 2400
    private val alipay = PaymentCardDetector.ALIPAY

    private fun line(text: String, top: Int, bottom: Int) =
        BillTextLine(text = text, top = top, bottom = bottom, left = 100, right = 900)

    private fun traced(lines: List<BillTextLine>) = PaymentCardDetector.fromLinesTraced(
        packageName = alipay,
        lines = lines,
        capturedAtMs = capturedAt,
        screenHeightPx = screenHeight,
        pageIdentity = "geometry-dump-test",
        allowUnattributedAmounts = false,
    )

    /**
     * The reported page shape: amount and payment method close together, the
     * status row far below. 1200 - 920 = 280 > 2400/12, so the status row lands
     * in its own group and the amount group has neither a merchant nor a bill
     * marker — a zero-card page that used to log `lines=4, cards=0` only.
     */
    private fun splitStatusPage() = listOf(
        line("¥4.00", top = 700, bottom = 860),
        line("花呗", top = 880, bottom = 920),
        line("付款成功", top = 1200, bottom = 1240),
        line("完成", top = 1260, bottom = 1300),
    )

    @Test
    fun `dump names every row its group and the gap that split them`() {
        val (cards, trace) = traced(splitStatusPage())

        assertTrue("expected a zero-card page, got ${cards.size}", cards.isEmpty())
        // 2400 / 12 = 200, the exact threshold the grouping used.
        assertEquals(200, trace.gapThresholdPx)
        assertEquals(screenHeight, trace.screenHeightPx)
        assertEquals(2, trace.groupCount)
        // Indexes follow the caller's list, not the sorted grouping order.
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), trace.groupLineIndexes)
        assertEquals(trace.lineDumps.indices.toList(), trace.groupLineIndexes.flatten().sorted())
        assertEquals("¥4.00", trace.lineDumps[0].text)
        assertEquals("付款成功", trace.lineDumps[2].text)

        val dump = trace.geometryDump()
        assertTrue(dump.contains("支付宝(com.eg.android.AlipayGphone)"))
        assertTrue(dump.contains("屏幕高 2400px"))
        assertTrue(dump.contains("gapThreshold=200px"))
        assertTrue(dump.contains("lines=4 groups=2 cards=0"))
        assertTrue(dump.contains("#0 \"¥4.00\" (100,700)-(900,860)"))
        assertTrue(dump.contains("#2 \"付款成功\" (100,1200)-(900,1240)"))
        assertTrue(dump.contains("G0 = [#0 #1]"))
        assertTrue(dump.contains("G1 = [#2 #3]"))
        assertTrue(dump.contains("内部最大间隔 20px"))
        assertTrue(dump.contains("与上一组间隔 280px"))
        // The verdict half must be the outcome the decision actually recorded.
        assertEquals(trace.groupCount, trace.groupOutcomes.size)
        trace.groupOutcomes.forEachIndexed { index, outcome ->
            assertTrue(
                "G$index verdict missing from $dump",
                dump.contains("G$index: amounts=${outcome.amounts} → ${outcome.outcome}"),
            )
        }
        assertTrue(dump.contains(PaymentCardReject.CLASSIFY_NULL_BILL_PAGE_MARKER_MISSING))
    }

    @Test
    fun `summarize stays the bounded one-liner and never carries the dump`() {
        val (_, trace) = traced(splitStatusPage())

        val summary = trace.summarize()
        assertTrue(summary.startsWith("reject=per_group"))
        assertTrue(summary.length <= PaymentCardTrace.MAX_SUMMARY_LENGTH)
        // The long payload must not leak into the details column.
        assertFalse(summary.contains("G0 = ["))
        assertFalse(summary.contains("(100,700)-(900,860)"))
        assertFalse(summary.contains("屏幕高"))
    }

    @Test
    fun `a zero card page yields a dump while a successful page yields none`() {
        val (zeroCards, zeroTrace) = traced(splitStatusPage())

        assertTrue(zeroCards.isEmpty())
        val dump = zeroTrace.geometryDumpOrNull()
        assertNotNull("a zero-card page must hand the dump to the log", dump)
        assertTrue(dump!!.contains("G1 = [#2 #3]"))
        assertTrue(dump.contains("amounts=0"))

        // A normal page that books a card stores nothing extra.
        val successLines = listOf(
            line("支付成功", top = 600, bottom = 640),
            line("印象小店", top = 660, bottom = 700),
            line("¥2.00", top = 720, bottom = 820),
        )
        val (cards, successTrace) = traced(successLines)
        assertEquals(1, cards.size)
        assertEquals(1, successTrace.cardsAfterConsolidation)
        assertNull(successTrace.geometryDumpOrNull())
    }

    @Test
    fun `a bill list page is not a geometry failure and stores no dump`() {
        val rows = listOf(
            line("全部账单", top = 100, bottom = 140),
            line("-¥3.00", top = 400, bottom = 440),
            line("12:30", top = 460, bottom = 490),
            line("-¥5.00", top = 700, bottom = 740),
            line("昨天 18:20", top = 760, bottom = 790),
        )
        val (cards, trace) = traced(rows)

        assertTrue(cards.isEmpty())
        assertTrue(trace.billListPage)
        assertNull(trace.geometryDumpOrNull())
    }

    @Test
    fun `an empty page has nothing to dump`() {
        val (cards, trace) = traced(emptyList())

        assertTrue(cards.isEmpty())
        assertEquals("", trace.geometryDump())
        assertNull(trace.geometryDumpOrNull())
    }

    @Test
    fun `the dump stays within the stored payload budget`() {
        val flood = (0 until 60).map { index ->
            BillTextLine(
                text = "支".repeat(400) + index,
                top = index * 10,
                bottom = index * 10 + 5,
                left = 0,
                right = 10,
            )
        }
        val (_, trace) = traced(flood)

        val dump = trace.geometryDump()
        assertTrue(dump.length <= PaymentCardTrace.MAX_GEOMETRY_DUMP_LENGTH)
        assertTrue(dump.endsWith("…（已截断）"))
        // The one-line summary keeps its own, much smaller bound.
        assertTrue(trace.summarize().length <= PaymentCardTrace.MAX_SUMMARY_LENGTH)
        // Each row is rendered clipped, so one noisy block cannot flood the dump.
        val renderedRow = dump.lineSequence().first { it.trimStart().startsWith("#0") }
        assertTrue(renderedRow.length < PaymentCardTrace.MAX_DUMP_TEXT_LENGTH + 40)
    }
}
