package com.qingheng.app.notification.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The trace is diagnostic only. These tests pin both halves of that promise:
 * no decision changes, and every rejection names the rule that caused it.
 */
class PaymentCardRejectTraceTest {

    private val capturedAt = 1_795_000_000_000L
    private val screenHeight = 2400
    private val wechat = PaymentCardDetector.WECHAT
    private val alipay = PaymentCardDetector.ALIPAY

    /** OCR rows: no bounds at all, which is what a text-only engine hands over. */
    private fun flat(vararg texts: String): List<BillTextLine> = texts.map { BillTextLine(text = it) }

    private fun stacked(vararg entries: Pair<String, Int>): List<BillTextLine> = entries.map { (text, top) ->
        BillTextLine(text = text, top = top, bottom = top + 60, left = 40, right = 1000)
    }

    private fun traced(
        packageName: String,
        lines: List<BillTextLine>,
        allowUnattributedAmounts: Boolean = false,
    ): Pair<List<PaymentCardDetection>, PaymentCardTrace> = PaymentCardDetector.fromLinesTraced(
        packageName = packageName,
        lines = lines,
        capturedAtMs = capturedAt,
        screenHeightPx = screenHeight,
        pageIdentity = "trace-test",
        allowUnattributedAmounts = allowUnattributedAmounts,
    )

    private fun PaymentCardTrace.outcomes(): List<String> = groupOutcomes.map { it.outcome }

    // --- the one invariant that matters ------------------------------------

    @Test
    fun traceNeverChangesTheDecisions() {
        val corpus = listOf(
            "wechat wallet payment" to (
                wechat to stacked(
                    "昨天 21:21" to 100,
                    "自来充" to 160,
                    "使用零钱支付" to 240,
                    "¥6.00" to 320,
                    "账单详情" to 400,
                )
                ),
            "wechat payment without geometry" to (
                wechat to flat("支付成功", "印象小店", "¥2.00", "完成")
                ),
            "wechat multiple amounts without geometry" to (
                wechat to flat("支付成功", "印象小店", "¥2.00", "¥3.00", "完成")
                ),
            "wechat multiple amounts with geometry" to (
                wechat to stacked(
                    "支付成功" to 300,
                    "印象小店" to 400,
                    "¥2.00" to 500,
                    "¥3.00" to 510,
                    "完成" to 600,
                )
                ),
            "wechat transfer receipt pair" to (
                wechat to stacked(
                    "转账" to 100,
                    "¥100.00" to 160,
                    "已收款" to 220,
                    "转账" to 600,
                    "¥100.00" to 660,
                    "已被接收" to 720,
                )
                ),
            "wechat bill list page" to (
                wechat to flat("全部账单", "¥3.00", "12:30", "¥5.00", "昨天 18:20")
                ),
            "wechat sensitive prompt" to (
                wechat to flat("支付成功", "请输入支付密码", "¥8.00")
                ),
            "wechat monthly summary" to (
                wechat to flat("本月支出", "¥120.00")
                ),
            "wechat group collection" to (
                wechat to flat("群收款", "张三 ¥5.00")
                ),
            "wechat negative payment" to (
                wechat to flat("对方已支付", "¥9.00")
                ),
            "wechat bill without merchant" to (
                wechat to flat("交易记录", "-¥12.00", "2026年12月1日")
                ),
            "alipay refund detail" to (
                alipay to stacked(
                    "退款成功" to 100,
                    "退款金额" to 160,
                    "¥12.50" to 220,
                    "商户名称" to 280,
                    "老王便利店" to 340,
                )
                ),
            "empty page" to (wechat to emptyList()),
            "blank rows only" to (wechat to flat("", "  ")),
            "unsupported package" to ("com.example.notes" to flat("支付成功", "¥2.00")),
        )

        corpus.forEach { (name, input) ->
            val (packageName, lines) = input
            listOf(true, false).forEach { allowUnattributedAmounts ->
                val plain = PaymentCardDetector.fromLines(
                    packageName = packageName,
                    lines = lines,
                    capturedAtMs = capturedAt,
                    screenHeightPx = screenHeight,
                    pageIdentity = "trace-test",
                    allowUnattributedAmounts = allowUnattributedAmounts,
                )
                val traced = traced(packageName, lines, allowUnattributedAmounts).first
                val label = "$name (allowUnattributedAmounts=$allowUnattributedAmounts)"
                assertEquals(label, plain.size, traced.size)
                plain.indices.forEach { index ->
                    assertEquals("$label element $index", plain[index], traced[index])
                }
                // Whole-list equals as well: element equality plus ordering.
                assertEquals(label, plain, traced)
            }
        }
    }

    @Test
    fun traceAgreesWithTheProducedCardCount() {
        val (cards, trace) = traced(
            wechat,
            stacked(
                "昨天 21:21" to 100,
                "自来充" to 160,
                "使用零钱支付" to 240,
                "¥6.00" to 320,
                "账单详情" to 400,
            ),
        )
        assertEquals(1, cards.size)
        assertEquals(cards.size, trace.cardsAfterConsolidation)
        assertEquals(listOf(PaymentCardReject.OK), trace.outcomes())
        assertEquals(listOf(1), trace.groupOutcomes.map { it.amounts })
        assertEquals(1, trace.groupCount)
        assertEquals(1, trace.amountLines)
        assertTrue(trace.geometriesUsable)
        assertFalse(trace.billListPage)
        assertTrue(trace.packageSupported)
    }

    // --- the real 2026-12-02 report ---------------------------------------

    /**
     * The user's page. It is reproduced from text alone: the four lines parse
     * into one review-only payment card, so the trace says `ok`. The device
     * reported `cards=0` for the same words, which means the difference lives
     * in the page's geometry or in an OCR line this screenshot did not show —
     * exactly what `reject=` now makes visible on the next occurrence.
     */
    @Test
    fun userReportedWaterPurchaseParsesLocallyAndTracesOk() {
        val lines = flat("支付成功", "印象小店", "¥2.00", "完成")
        val (cards, trace) = traced(wechat, lines)

        val card = cards.single()
        assertEquals(PaymentCardKind.PAYMENT, card.kind)
        assertEquals(PaymentCardStatus.COMPLETED, card.status)
        assertEquals(PaymentDirection.EXPENSE, card.direction)
        assertEquals(200L, card.amountCents)
        assertEquals(listOf("印象小店"), card.merchantCandidates)
        assertTrue(card.reviewRequired)

        // The group's page text is deliberately absent: `details` reaches the
        // export regardless of the raw-text switch, so the summary carries the
        // verdict and its count only.
        assertEquals(
            "reject=per_group lines=4 amountLines=1 usableGeom=0 geometriesUsable=false " +
                "groups=1 cards=1 ok(1)",
            trace.summarize(),
        )
        assertEquals(
            listOf(
                PaymentCardTrace.GroupOutcome(
                    amounts = 1,
                    outcome = PaymentCardReject.OK,
                ),
            ),
            trace.groupOutcomes,
        )
        assertEquals(1, trace.cardsAfterConsolidation)
    }

    // --- reject vocabulary -------------------------------------------------

    @Test
    fun billListPageIsNamedBeforeGrouping() {
        val lines = flat("全部账单", "¥3.00", "12:30", "¥5.00", "昨天 18:20")
        val (cards, trace) = traced(wechat, lines)

        assertTrue(cards.isEmpty())
        assertTrue(trace.billListPage)
        assertEquals(
            "reject=bill_list_page lines=5 amountLines=2 usableGeom=0",
            trace.summarize(),
        )
        assertEquals(emptyList<PaymentCardTrace.GroupOutcome>(), trace.groupOutcomes)
        assertEquals(0, trace.groupCount)
        assertEquals(0, trace.cardsAfterConsolidation)
    }

    @Test
    fun sensitiveMarkerIsNamed() {
        val (cards, trace) = traced(wechat, flat("支付成功", "请输入支付密码", "¥8.00"))

        assertTrue(cards.isEmpty())
        assertEquals(listOf(PaymentCardReject.SENSITIVE_MARKER), trace.outcomes())
        assertEquals(1, trace.groupOutcomes.single().amounts)
    }

    @Test
    fun negativePaymentIsNamed() {
        val (cards, trace) = traced(wechat, flat("对方已支付", "¥9.00"))

        assertTrue(cards.isEmpty())
        assertEquals(listOf(PaymentCardReject.NEGATIVE_PAYMENT), trace.outcomes())
    }

    @Test
    fun groupCollectionWithoutStrongCompletionIsNamed() {
        val (cards, trace) = traced(wechat, flat("群收款", "张三 ¥5.00"))

        assertTrue(cards.isEmpty())
        assertEquals(listOf(PaymentCardReject.GROUP_COLLECTION), trace.outcomes())
    }

    @Test
    fun summaryGroupIsNamed() {
        val (cards, trace) = traced(wechat, flat("本月支出", "¥120.00"))

        assertTrue(cards.isEmpty())
        assertEquals(listOf(PaymentCardReject.SUMMARY_GROUP), trace.outcomes())
    }

    @Test
    fun ambiguousMultiAmountWithoutStandaloneResolutionIsNamed() {
        val (cards, trace) = traced(wechat, flat("支付成功", "印象小店", "¥2.00", "¥3.00", "完成"))

        assertTrue(cards.isEmpty())
        assertEquals(listOf(PaymentCardReject.AMBIGUOUS_MULTI_AMOUNT), trace.outcomes())
        assertEquals(listOf(2), trace.groupOutcomes.map { it.amounts })
        assertFalse(trace.geometriesUsable)
    }

    @Test
    fun amountNullIsNamedWhenTheGroupHasTooManyAmounts() {
        val (cards, trace) = traced(
            wechat,
            stacked(
                "支付成功" to 300,
                "印象小店" to 400,
                "¥2.00" to 500,
                "¥3.00" to 510,
                "完成" to 600,
            ),
        )

        assertTrue(cards.isEmpty())
        assertTrue(trace.geometriesUsable)
        assertEquals(listOf(PaymentCardReject.AMOUNT_NULL), trace.outcomes())
    }

    @Test
    fun billWithoutMerchantIsNamed() {
        val (cards, trace) = traced(wechat, flat("交易记录", "-¥12.00", "2026年12月1日"))

        assertTrue(cards.isEmpty())
        assertEquals(listOf(PaymentCardReject.BILL_WITHOUT_MERCHANT), trace.outcomes())
    }

    @Test
    fun classifyNullNamesTheBillSubReason() {
        val missingMarker = traced(wechat, flat("麦当劳", "¥15.00"))
        assertTrue(missingMarker.first.isEmpty())
        assertEquals(listOf(PaymentCardReject.CLASSIFY_NULL_BILL_PAGE_MARKER_MISSING), missingMarker.second.outcomes())

        val missingEvidence = traced(wechat, flat("交易记录", "¥15.00"))
        assertTrue(missingEvidence.first.isEmpty())
        assertEquals(listOf(PaymentCardReject.CLASSIFY_NULL_NO_EVIDENCE), missingEvidence.second.outcomes())

        val paymentWithoutContext = traced(wechat, flat("已支付", "¥5.00"))
        assertTrue(paymentWithoutContext.first.isEmpty())
        assertEquals(
            listOf(PaymentCardReject.CLASSIFY_NULL_PAYMENT_WITHOUT_CONTEXT),
            paymentWithoutContext.second.outcomes(),
        )
    }

    @Test
    fun cardDroppedByTransferConsolidationIsNamed() {
        val (cards, trace) = traced(
            wechat,
            stacked(
                "转账" to 100,
                "¥100.00" to 160,
                "已收款" to 220,
                "转账" to 600,
                "¥100.00" to 660,
                "已被接收" to 720,
            ),
        )

        assertEquals(1, cards.size)
        assertEquals(PaymentCardKind.TRANSFER, cards.single().kind)
        assertEquals(
            listOf(PaymentCardReject.OK, PaymentCardReject.DROPPED_BY_CONSOLIDATION),
            trace.outcomes(),
        )
        assertEquals(1, trace.cardsAfterConsolidation)
        assertTrue(trace.summarize().contains("dropped_by_consolidation"))
    }

    // --- early returns and bounds -----------------------------------------

    @Test
    fun emptyInputAndUnsupportedPackageAreNamed() {
        val empty = traced(wechat, emptyList())
        assertTrue(empty.first.isEmpty())
        assertTrue(empty.second.packageSupported)
        assertEquals(0, empty.second.visibleLines)
        assertEquals("reject=no_visible_text", empty.second.summarize())

        val blank = traced(wechat, flat("", "   "))
        assertTrue(blank.first.isEmpty())
        assertEquals("reject=no_visible_text", blank.second.summarize())

        val unsupported = traced("com.example.notes", flat("支付成功", "¥2.00"))
        assertTrue(unsupported.first.isEmpty())
        assertFalse(unsupported.second.packageSupported)
        assertEquals(0, unsupported.second.visibleLines)
        assertEquals(emptyList<PaymentCardTrace.GroupOutcome>(), unsupported.second.groupOutcomes)
        assertEquals("reject=unsupported_package", unsupported.second.summarize())
    }

    @Test
    fun summarizeStaysWithinTheLogBudget() {
        assertEquals(500, PaymentCardTrace.MAX_SUMMARY_LENGTH)

        // Group text no longer reaches the summary, so the budget is spent on
        // the verdicts alone. Twenty groups of a long verdict word are enough to
        // cross 500 chars and force the "+N more" tail.
        val groups = (1..20).map { index ->
            PaymentCardTrace.GroupOutcome(
                amounts = index,
                outcome = PaymentCardReject.CLASSIFY_NULL_BILL_PAGE_MARKER_MISSING,
            )
        }
        val summary = PaymentCardTrace(
            packageSupported = true,
            visibleLines = 40,
            billListPage = false,
            amountLines = 20,
            usableGeometryLines = 3,
            geometriesUsable = false,
            groupCount = 20,
            groupOutcomes = groups,
            cardsAfterConsolidation = 0,
        ).summarize()

        assertTrue(summary.length <= PaymentCardTrace.MAX_SUMMARY_LENGTH)
        assertTrue(summary.startsWith("reject=per_group lines=40 amountLines=20 usableGeom=3"))
        // At most six groups are listed regardless of how many were rejected.
        assertTrue(summary.split("classify_null").size - 1 <= PaymentCardTrace.MAX_LISTED_OUTCOMES)
        assertTrue(summary.contains("+14 more"))
        assertTrue(summary.endsWith("more"))
        assertFalse("summary must never carry group page text", summary.contains("「"))

        val many = PaymentCardTrace(
            packageSupported = true,
            visibleLines = 400,
            billListPage = false,
            amountLines = 200,
            usableGeometryLines = 0,
            geometriesUsable = false,
            groupCount = 200,
            groupOutcomes = (1..200).map {
                PaymentCardTrace.GroupOutcome(amounts = 1, outcome = PaymentCardReject.SUMMARY_GROUP)
            },
            cardsAfterConsolidation = 0,
        ).summarize()
        assertTrue(many.length <= PaymentCardTrace.MAX_SUMMARY_LENGTH)
        assertTrue(many.contains("+194 more"))
    }

    /**
     * `GroupOutcome` used to carry a 60-char clip of the group's page text. It
     * has no reader, but a `data class` prints every field through `toString()`,
     * so the first `Log.d(tag, "$trace")` would have put the screen into Logcat
     * — which `TransactionDiagnosticEventEntity.rawText` promises never happens.
     * `lineDumps` is different: it is the geometry source and the export gates
     * it through the switch, so this test scopes to the outcome list.
     */
    @Test
    fun groupOutcomesCarryNoPageText() {
        // A distinctive row no other assertion looks for, plus a noisy one so the
        // old 60-char clip would have left a visible prefix behind.
        val marker = "PAGE_TEXT_MARKER_4C1E"
        val noisy = "支".repeat(400)
        val (_, trace) = traced(wechat, flat(marker, noisy, "¥2.00"))

        assertTrue(trace.groupOutcomes.isNotEmpty())
        val rendered = trace.groupOutcomes.toString()
        assertFalse("outcomes hold page text; logging them would leak into Logcat", rendered.contains(marker))
        assertFalse("a noisy row left a clipped prefix in the outcomes", rendered.contains("支"))
        assertFalse("summarize leaked page text", trace.summarize().contains(marker))
        assertTrue(trace.summarize().length <= PaymentCardTrace.MAX_SUMMARY_LENGTH)
    }
}
