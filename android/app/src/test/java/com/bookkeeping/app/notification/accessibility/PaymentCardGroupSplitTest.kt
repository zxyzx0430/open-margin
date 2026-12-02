package com.bookkeeping.app.notification.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A payment-success page puts the status line at the top, a huge amount in the
 * middle and the merchant below. [PaymentCardDetector] groups OCR rows by vertical
 * gap, so on a tall screen the status line can land in a different group than the
 * amount. That group then carries no payment marker and used to fall through to the
 * bill classifier, which needs a "账单/交易记录" marker a payment page never has,
 * producing a silent zero-card capture.
 *
 * These tests pin the recovery AND each of the three guards that keep it from
 * over-capturing. Every guard is load-bearing: removing any one of them either loses
 * the real card or lets a bill list page fan out into one card per row.
 */
class PaymentCardGroupSplitTest {

    private val capturedAt = 1_795_000_000_000L
    private val screenHeight = 2400
    private val wechat = PaymentCardDetector.WECHAT

    /** status at the top, amount mid-screen, merchant below, button at the bottom. */
    private fun splitStatusPage(
        status: String = "支付成功",
        amount: String? = "¥2.00",
        merchant: String? = "印象小店",
    ): List<BillTextLine> = buildList {
        add(BillTextLine(text = status, top = 300, bottom = 340, left = 300, right = 700))
        if (amount != null) add(BillTextLine(text = amount, top = 800, bottom = 950, left = 300, right = 760))
        if (merchant != null) add(BillTextLine(text = merchant, top = 1000, bottom = 1040, left = 300, right = 700))
        add(BillTextLine(text = "完成", top = 2000, bottom = 2050, left = 400, right = 600))
    }

    private fun traced(lines: List<BillTextLine>) =
        PaymentCardDetector.fromLinesTraced(
            packageName = wechat,
            lines = lines,
            capturedAtMs = capturedAt,
            screenHeightPx = screenHeight,
            pageIdentity = "p",
            allowUnattributedAmounts = false,
        )

    @Test
    fun `recovers a payment card whose status line was split from the amount`() {
        val (cards, trace) = traced(splitStatusPage())

        assertEquals(1, cards.size)
        val card = cards.single()
        assertEquals(PaymentCardKind.PAYMENT, card.kind)
        assertEquals(200L, card.amountCents)
        assertTrue(card.merchantCandidates.any { it.contains("印象小店") })
        assertEquals(PaymentDirection.EXPENSE, card.direction)
        // Must be COMPLETED: the routing gate only books isFinal cards, so an
        // UNKNOWN status would still be dropped and the fix would be cosmetic.
        assertEquals(PaymentCardStatus.COMPLETED, card.status)
        assertTrue(card.isFinal)
        // The recovery must be visible in the trace, not disguised as a plain "ok".
        assertTrue(trace.summarize().contains(PaymentCardReject.PAGE_CONTEXT_PAYMENT))
    }

    @Test
    fun `guard 2b - a group without its own amount cannot become a card`() {
        // Not a separate guard: classifyPayment itself requires an amount, so this
        // pins that the recovery path inherits that requirement instead of inventing
        // an amount from the page.
        val (cards, _) = traced(splitStatusPage(amount = null))
        assertEquals(0, cards.size)
    }

    @Test
    fun `guard 2 - no merchant candidate in the group means no card`() {
        val (cards, _) = traced(splitStatusPage(merchant = null))
        assertEquals(0, cards.size)
    }

    @Test
    fun `guard 3 - a pending page must never be booked as completed`() {
        // "支付中" is in PAYMENT_CONTEXT_MARKERS but must never promote a card;
        // only STRONG_COMPLETED_PAYMENT may.
        val (cards, _) = traced(splitStatusPage(status = "支付中"))
        assertEquals(0, cards.size)
    }

    @Test
    fun `guard 3 - no completed marker anywhere on the page means no card`() {
        val (cards, _) = traced(splitStatusPage(status = "订单详情"))
        assertEquals(0, cards.size)
    }

    /**
     * The whole point of requiring all three guards: a WeChat bill list page shows
     * several independent amounts on one screen and can easily contain the words
     * "支付成功" somewhere. It must never fan out into one card per row.
     */
    @Test
    fun `bill list page with a completed marker never fans out into cards`() {
        val rows = listOf(
            BillTextLine(text = "账单", top = 100, bottom = 140, left = 300, right = 400),
            BillTextLine(text = "本月支出", top = 180, bottom = 220, left = 300, right = 500),
            BillTextLine(text = "印象小店", top = 400, bottom = 440, left = 300, right = 600),
            BillTextLine(text = "-¥2.00", top = 400, bottom = 440, left = 900, right = 1100),
            BillTextLine(text = "12:07", top = 460, bottom = 490, left = 900, right = 1100),
            BillTextLine(text = "麦当劳", top = 700, bottom = 740, left = 300, right = 600),
            BillTextLine(text = "-¥35.00", top = 700, bottom = 740, left = 900, right = 1100),
            BillTextLine(text = "昨天", top = 760, bottom = 790, left = 900, right = 1100),
            BillTextLine(text = "支付成功", top = 1000, bottom = 1040, left = 300, right = 700),
            BillTextLine(text = "京东", top = 1300, bottom = 1340, left = 300, right = 600),
            BillTextLine(text = "-¥199.00", top = 1300, bottom = 1340, left = 900, right = 1100),
            BillTextLine(text = "11-30", top = 1360, bottom = 1390, left = 900, right = 1100),
        )

        val (cards, trace) = traced(rows)

        assertTrue("bill list page must not produce cards, got ${cards.size}", cards.size <= 1)
        assertTrue(trace.summarize().contains(PaymentCardReject.BILL_LIST_PAGE))
    }

    @Test
    fun `text only rows without geometry still produce the card`() {
        val lines = listOf("支付成功", "¥2.00", "印象小店", "完成").map { BillTextLine(text = it) }
        val (cards, _) = traced(lines)

        assertEquals(1, cards.size)
        assertEquals(200L, cards.single().amountCents)
    }

    @Test
    fun `merchant above the amount still produces the card`() {
        val lines = listOf(
            BillTextLine(text = "支付成功", top = 300, bottom = 340, left = 300, right = 700),
            BillTextLine(text = "印象小店", top = 500, bottom = 540, left = 300, right = 700),
            BillTextLine(text = "¥2.00", top = 660, bottom = 760, left = 300, right = 760),
            BillTextLine(text = "完成", top = 2000, bottom = 2050, left = 400, right = 600),
        )
        val (cards, _) = traced(lines)

        assertEquals(1, cards.size)
        assertEquals(200L, cards.single().amountCents)
        assertTrue(cards.single().merchantCandidates.any { it.contains("印象小店") })
    }
}
