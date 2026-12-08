package com.qingheng.app.capture.screenshot

import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.capture.ScreenshotCapturePolicy.Action
import com.qingheng.app.ui.screen.capture.CaptureReviewMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Page shapes found while walking the seven real screenshots with local
 * Tesseract text only. Nothing here stores image bytes or a raw OCR dump: each
 * page is rebuilt from the handful of lines the interpreter actually reads, so
 * the parsing rules are pinned without putting a screenshot in git or a log.
 */
class ScreenshotPageInterpreterSampleShapeTest {

    private val capturedAt = 1795064400000L // 2026-11-19 13:00 Asia/Shanghai
    private val zone = TimeZone.getTimeZone("Asia/Shanghai")

    private companion object {
        const val FINGERPRINT =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    }

    private fun block(text: String, top: Int) = TextBlock(text = text, top = top, bottom = top + 20)

    private fun blockAt(text: String, left: Int, top: Int, right: Int) =
        TextBlock(text = text, left = left, top = top, right = right, bottom = top + 20)

    private fun plan(blocks: List<TextBlock>, captureAtMs: Long = capturedAt) = ScreenshotImportPipeline.plan(
        request = ScreenshotIntakeRequest(
            source = IntakeSource.SHARE,
            uri = "content://media/external/images/media/7",
            mimeType = "image/png",
            capturedAtMs = captureAtMs,
            byteSize = 300_000L,
            imageFingerprint = FINGERPRINT,
        ),
        blocks = blocks,
        existing = emptyList(),
        timeZone = zone,
    )

    private fun localTime(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(zone).apply {
            isLenient = false
            clear()
            set(year, month - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun timedCompletedPayment(timeLabel: String) = listOf(
        block("微信支付", 10),
        block(timeLabel, 40),
        block("收款方 Fixture shop", 70),
        block("-¥18.00", 100),
        block("交易成功", 130),
    )

    /**
     * Refund result page: the detail row is narrative ("充电订单-预付4元"), the
     * amount appears twice, and the app footer carries two unrelated numbers.
     */
    private fun refundPage() = listOf(
        block("微信支付", 10),
        block("退款成功", 40),
        block("¥1.85", 70),
        block("退款金额 ¥1.85", 100),
        block("商品详情 充电订单-预付4元", 130),
        block("记账日报", 160),
        block("昨日支出 4.50", 180),
        block("本月统计 509.61", 200),
    )

    /**
     * 微信支付分 先用后付 page: nothing is charged until the order is confirmed.
     * Built from the rows that were actually quoted, deliberately without the
     * app name, because the header may sit outside the cropped screenshot.
     */
    private fun futureDebitPage() = listOf(
        block("订单已生成", 40),
        block("预计扣费金额 9.65元", 80),
        block("11月29日自动确认收货后扣款", 110),
        block("先用后付", 140),
        block("订单金额 ¥10.00", 170),
    )

    /** One screenshot with two independent merchant payments. */
    private fun twoMerchantPage() = listOf(
        block("支付宝", 10),
        block("星巴克咖啡", 40),
        block("¥48.00", 70),
        block("支付成功", 100),
        block("瑞幸咖啡", 130),
        block("¥17.90", 160),
        block("支付成功", 190),
    )

    /** Chat style transfer list: one cancelled transfer, one received transfer. */
    private fun transferChatPage() = listOf(
        block("微信支付", 10),
        block("转账给 张三", 40),
        block("¥200.00", 70),
        block("对方已取消", 100),
        block("转账给 李四", 130),
        block("¥200.00", 160),
        block("已收款", 190),
    )

    private fun googleOnePage() = listOf(
        block("Google One", 10),
        block("学生优惠", 40),
        block("每月仅需", 70),
        block("¥23.00", 100),
        block("100 GB 存储空间", 130),
        block("随时可以取消", 160),
    )

    private fun wechatLoginNotice() = listOf(
        block("微信团队", 10),
        block("登录通知", 40),
        block("你的微信于 2026-11-19 20:15 在新设备登录", 70),
        block("登录设备：Windows", 100),
        block("登录地点：中国 深圳", 130),
        block("验证码 123456", 160),
    )

    @Test
    fun `only currency lines and labelled amounts are money`() {
        assertEquals(4800L, ScreenshotPageInterpreter.amountOf("¥48.00"))
        assertEquals(4800L, ScreenshotPageInterpreter.amountOf("¥48.00 支付成功"))
        assertEquals(3650L, ScreenshotPageInterpreter.amountOf("-¥36.50"))
        assertEquals(185L, ScreenshotPageInterpreter.amountOf("¥ 1.85"))
        assertEquals(4800L, ScreenshotPageInterpreter.amountOf("48.00元"))
        assertEquals(185L, ScreenshotPageInterpreter.amountOf("退款金额 ¥1.85"))
        assertEquals(965L, ScreenshotPageInterpreter.amountOf("预计扣费金额 9.65元"))
        // Narration, footer statistics and timestamps are not transactions.
        assertNull(ScreenshotPageInterpreter.amountOf("商品详情 充电订单-预付4元"))
        assertNull(ScreenshotPageInterpreter.amountOf("昨日支出 4.50"))
        assertNull(ScreenshotPageInterpreter.amountOf("本月统计 509.61"))
        assertNull(ScreenshotPageInterpreter.amountOf("11月29日自动确认收货后扣款"))
        assertNull(ScreenshotPageInterpreter.amountOf("验证码 123456"))
    }

    @Test
    fun `weekday labels resolve the transaction date across the week boundary`() {
        val mondayCapture = localTime(2026, 11, 23, 0, 10)
        val sundayEvent = localTime(2026, 11, 22, 23, 55)
        val fromPreviousSunday = ScreenshotPageInterpreter.interpret(
            timedCompletedPayment("周日 23:55"),
            mondayCapture,
            zone,
        ).drafts.single()

        assertEquals(sundayEvent, fromPreviousSunday.eventTimeMs)

        val sundayCapture = localTime(2026, 11, 22, 23, 55)
        val weekdays = "一二三四五六日"
        weekdays.forEachIndexed { index, day ->
            val expected = localTime(2026, 11, 16 + index, 22, 50)
            val resolved = ScreenshotPageInterpreter.interpret(
                timedCompletedPayment("周$day 22:50"),
                sundayCapture,
                zone,
            ).drafts.single().eventTimeMs
            assertEquals("weekday label 周$day", expected, resolved)
        }

        // The screenshot was taken on Sunday, while the page's "星期一" label
        // belongs to the preceding Monday, not to the capture day or Saturday.
        val priorMonday = localTime(2026, 11, 16, 23, 50)
        val fromPriorMonday = ScreenshotPageInterpreter.interpret(
            timedCompletedPayment("星期一 23:50"),
            sundayCapture,
            zone,
        ).drafts.single()

        assertEquals(priorMonday, fromPriorMonday.eventTimeMs)
    }

    @Test
    fun `weekday conflicting with explicit date preserves screenshot time provenance`() {
        val captureTime = localTime(2026, 11, 23, 9, 0)
        val blocks = timedCompletedPayment("周二 2026-11-23 08:45")
        val evidence = ScreenshotPageInterpreter.interpret(blocks, captureTime, zone)
        assertNull(evidence.drafts.single().eventTimeMs)

        val plan = plan(blocks, captureTime)
        val decision = plan.decisions.single()
        assertEquals(Action.AUTO_BOOK, decision.action)
        val candidate = ScreenshotCandidateFactory.create(
            decision = decision,
            source = IntakeSource.SHARE,
            capturedAtMs = captureTime,
            imageFingerprint = FINGERPRINT,
        )
        assertEquals(captureTime, candidate.eventTimeMs)
        assertEquals(CaptureCandidate.TIME_SOURCE_CAPTURE, candidate.eventTimeSource)
        assertTrue(candidate.eventTimeNeedsConfirmation)

        val entity = CaptureReviewMapping.toTransactionEntity(
            candidate = candidate,
            merchant = candidate.merchantCandidates.single(),
            categoryKey = CaptureReviewMapping.defaultCategoryKey(candidate),
        )
        assertEquals(captureTime, entity.timestamp)
        assertTrue(entity.eventTimeNeedsConfirmation)
    }

    @Test
    fun `refund page produces one refund draft and ignores narration and statistics`() {
        val blocks = refundPage()
        val evidence = ScreenshotPageInterpreter.interpret(blocks, capturedAt, zone)
        assertEquals(1, evidence.drafts.size)
        val draft = evidence.drafts.single()
        assertEquals(185L, draft.amountCents)
        assertEquals(CaptureCandidate.KIND_REFUND, draft.kind)
        assertEquals(CaptureCandidate.DIRECTION_INCOME, draft.direction)
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, draft.completionStatus)
        assertTrue(draft.supportedPaymentPage)
        assertFalse(evidence.conflictingFields)

        val result = plan(blocks)
        assertEquals(1, result.decisions.size)
        assertTrue(result.decisions.none { it.draft.amountCents == 400L })
        assertEquals(Action.ASK_USER, result.decisions.single().action)
        assertTrue(result.bookings.isEmpty())
        assertEquals(1, result.needsConfirmation.size)
    }

    @Test
    fun `future debit page keeps one expected amount and waits for evidence`() {
        val blocks = futureDebitPage()
        val evidence = ScreenshotPageInterpreter.interpret(blocks, capturedAt, zone)
        assertEquals(1, evidence.drafts.size)
        val draft = evidence.drafts.single()
        assertEquals(965L, draft.amountCents)
        assertEquals(CaptureCandidate.COMPLETION_CREATED, draft.completionStatus)
        assertTrue(draft.completionExplicit)
        assertFalse(evidence.conflictingFields)

        val result = plan(blocks)
        assertEquals(1, result.decisions.size)
        assertEquals(Action.WAIT_FOR_EVIDENCE, result.decisions.single().action)
        assertEquals(965L, result.decisions.single().draft.amountCents)
        assertTrue(result.bookings.isEmpty())
        assertTrue(result.needsConfirmation.isEmpty())
    }

    @Test
    fun `two merchant payments are capped to the first completed one`() {
        val blocks = twoMerchantPage()
        val result = plan(blocks)
        // ZXY-21: this is a single detail page, not a structurally settled bill
        // list, so only the first completed region may become a candidate.
        assertEquals(1, result.decisions.size)
        val starbucks = result.decisions.single().draft
        assertEquals(4800L, starbucks.amountCents)
        assertEquals(listOf("星巴克咖啡"), starbucks.merchantCandidates)
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, starbucks.completionStatus)
        assertEquals(Action.AUTO_BOOK, result.decisions.single().action)
        assertEquals(1, result.bookings.size)
    }

    @Test
    fun `a completed transfer wins the page cap over a cancelled one`() {
        val blocks = transferChatPage()
        val result = plan(blocks)
        // ZXY-21 keeps one candidate for this page. The cap prefers a settled
        // transaction over an unfinished/cancelled one, so the received transfer
        // survives and the cancelled sibling does not.
        assertEquals(1, result.decisions.size)
        val received = result.decisions.single()
        assertEquals(listOf("李四"), received.draft.merchantCandidates)
        assertEquals(20_000L, received.draft.amountCents)
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, received.draft.completionStatus)
        // 已收款 is a settled incoming transfer in a known direction: it is
        // settled, but still requires confirmation.
        assertEquals(CaptureCandidate.KIND_TRANSFER, received.draft.kind)
        assertEquals(Action.ASK_USER, received.action)
        assertTrue(result.bookings.isEmpty())
        assertEquals(1, result.needsConfirmation.size)
    }

    @Test
    fun `page level future debit marker does not suppress separate completed payment`() {
        val mixed = listOf(
            block("支付宝", 10),
            block("订单已生成", 40),
            block("预计扣费金额 9.65元", 80),
            block("11月29日自动确认收货后扣款", 110),
            block("先用后付", 140),
            block("订单金额 ¥10.00", 170),
            block("星巴克咖啡", 250),
            block("¥18.00", 280),
            block("支付成功", 310),
        )
        val result = plan(mixed)

        // ZXY-21 keeps one candidate and prefers the settled payment over the
        // future-debit placeholder, so the completed payment is not lost.
        assertEquals(1, result.decisions.size)
        val paid = result.decisions.single()
        assertEquals(1800L, paid.draft.amountCents)
        assertEquals(Action.AUTO_BOOK, paid.action)
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, paid.draft.completionStatus)
        assertEquals(listOf(1800L), result.bookings.map { it.draft.amountCents })
    }

    @Test
    fun `refund card beside an ordinary payment is capped to the first card`() {
        // One page, two independent transactions: an incoming refund and a normal
        // merchant payment. Both are parsed and typed independently, but the
        // ZXY-21 per-page cap keeps only the first completed region.
        val blocks = listOf(
            block("微信支付", 10),
            block("退款成功", 40),
            block("¥1.85", 70),
            block("退款金额 ¥1.85", 100),
            block("星巴克咖啡", 240),
            block("¥18.00", 280),
            block("支付成功", 310),
        )
        val result = plan(blocks)

        assertEquals(1, result.decisions.size)
        val refund = result.decisions.single()
        assertEquals(185L, refund.draft.amountCents)
        assertEquals(CaptureCandidate.KIND_REFUND, refund.draft.kind)
        assertEquals(CaptureCandidate.DIRECTION_INCOME, refund.draft.direction)
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, refund.draft.completionStatus)
        assertEquals(Action.ASK_USER, refund.action)
        assertTrue(result.bookings.isEmpty())
    }

    @Test
    fun `refund marker beside the labelled row still leaves one refund draft`() {
        // 退款成功 sits midway between the header amount and the 退款金额 row, so
        // the tie-break puts it in the labelled card. The header card must not
        // survive as a second income prompt for the same refund.
        val blocks = listOf(
            block("微信支付", 10),
            block("+¥1.85", 40),
            block("退款成功", 70),
            block("退款金额 ¥1.85", 100),
        )
        val result = plan(blocks)

        assertEquals(1, result.decisions.size)
        val refund = result.decisions.single()
        assertEquals(185L, refund.draft.amountCents)
        assertEquals(CaptureCandidate.KIND_REFUND, refund.draft.kind)
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, refund.draft.completionStatus)
        assertEquals(Action.ASK_USER, refund.action)
        assertTrue(result.bookings.isEmpty())
    }

    @Test
    fun `future debit card does not drop another card order total`() {
        // The future-debit card repeats its expected debit as 订单金额. The second
        // card also uses 订单金额, but it is a different, completed transaction.
        val blocks = listOf(
            block("支付宝", 10),
            block("订单已生成", 40),
            block("预计扣费金额 9.65元", 80),
            block("先用后付", 110),
            block("订单金额 ¥10.00", 140),
            block("星巴克咖啡", 240),
            block("订单金额 ¥18.00", 280),
            block("支付成功", 310),
        )
        val result = plan(blocks)

        // The separate completed payment survives the one-candidate cap; the
        // future-debit placeholder is the one dropped.
        assertEquals(1, result.decisions.size)
        val paid = result.decisions.single()
        assertEquals(1800L, paid.draft.amountCents)
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, paid.draft.completionStatus)
        assertEquals(Action.AUTO_BOOK, paid.action)
        assertEquals(listOf(1800L), result.bookings.map { it.draft.amountCents })
    }

    @Test
    fun `null bounds page keeps completed status over a stray cancellation`() {
        // PaddleOCR can return lines without boxes. Zeroed coordinates are not
        // geometry, and a bare 已取消 must not override 交易成功 for the same card.
        val blocks = listOf(
            TextBlock(text = "微信支付"),
            TextBlock(text = "收款方 便利店"),
            TextBlock(text = "-¥36.50"),
            TextBlock(text = "交易成功"),
            TextBlock(text = "已取消"),
        )
        assertTrue(blocks.none { it.hasBounds })

        val decision = plan(blocks).decisions.single()

        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, decision.draft.completionStatus)
        assertEquals(Action.AUTO_BOOK, decision.action)
    }

    /**
     * Two shops on one page. Without OCR boxes there is no way to tell which
     * status word belongs to which amount, so the page must not be split by a
     * distance tie (that used to hand 已取消 to the second shop's payment and
     * auto book a cancelled payment).
     */
    private fun twoShopPage(withBoxes: Boolean): List<TextBlock> = listOf(
        "微信支付" to 10,
        "店铺A" to 40,
        "-¥10.00" to 70,
        "支付成功" to 100,
        "店铺B" to 130,
        "-¥20.00" to 160,
        "已取消" to 190,
    ).map { (text, top) ->
        if (withBoxes) blockAt(text, 20, top, 300) else TextBlock(text = text)
    }

    @Test
    fun `a two shop page without card geometry never auto books the cancelled shop`() {
        val result = plan(twoShopPage(withBoxes = false))

        assertTrue(result.bookings.isEmpty())
        assertTrue(result.decisions.none { it.action == Action.AUTO_BOOK })
        // One page level candidate at most: two amounts keep it ambiguous.
        assertEquals(1, result.decisions.size)
        assertFalse(result.decisions.single().draft.amountUnambiguous)
    }

    @Test
    fun `the same two shop page with real boxes keeps the completed shop`() {
        val result = plan(twoShopPage(withBoxes = true))

        // Both shops are still split by their own boxes; the ZXY-21 cap keeps
        // the completed payment and drops the cancelled sibling.
        assertEquals(1, result.decisions.size)
        val paid = result.decisions.single()
        assertEquals(1000L, paid.draft.amountCents)
        assertEquals(listOf("店铺A"), paid.draft.merchantCandidates)
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, paid.draft.completionStatus)
        assertEquals(Action.AUTO_BOOK, paid.action)
        assertEquals(listOf(1000L), result.bookings.map { it.draft.amountCents })
    }

    @Test
    fun `a bare cancellation with unknown bounds is not a candidate`() {
        val blocks = listOf(
            TextBlock(text = "微信支付"),
            TextBlock(text = "转账给 张三"),
            TextBlock(text = "-¥200.00"),
            TextBlock(text = "已取消"),
        )

        // No box means no proof the word belongs to this amount. With no bound
        // completion evidence ZXY-21 creates no candidate at all, instead of
        // asking the user to interpret an unattributable status.
        assertTrue(ScreenshotPageInterpreter.interpret(blocks, capturedAt, zone).drafts.isEmpty())
        assertTrue(plan(blocks).decisions.isEmpty())
    }

    @Test
    fun `cancelled voice call bubble beside payment does not cancel transfer`() {
        // Two separate columns model a payment card and an unrelated cancelled-call bubble.
        val blocks = listOf(
            blockAt("微信支付", 20, 10, 140),
            blockAt("转账给 张三", 20, 40, 140),
            blockAt("¥200.00", 20, 70, 140),
            blockAt("语音通话已取消", 230, 70, 430),
            blockAt("交易成功", 20, 100, 140),
        )
        val result = plan(blocks)

        assertEquals(1, result.decisions.size)
        val transfer = result.decisions.single()
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, transfer.draft.completionStatus)
        // The unrelated cancelled call bubble must not downgrade a settled
        // transfer: it keeps its completed status and requires confirmation.
        assertEquals(Action.ASK_USER, transfer.action)
        assertEquals("张三", transfer.draft.merchantCandidates.single())
    }

    @Test
    fun `generic cancelled notification bubble beside a completed payment is isolated geometrically`() {
        val blocks = listOf(
            blockAt("微信支付", 20, 10, 140),
            blockAt("转账给 张三", 20, 40, 140),
            blockAt("¥200.00", 20, 70, 140),
            blockAt("已取消", 230, 70, 430),
            blockAt("交易成功", 20, 100, 140),
        )
        val decision = plan(blocks).decisions.single()

        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, decision.draft.completionStatus)
        // Same rule as above: an isolated cancellation elsewhere on the page
        // must not change settlement status; policy still asks.
        assertEquals(Action.ASK_USER, decision.action)
    }

    @Test
    fun `far generic cancelled bubble without nearby payment status yields no candidate`() {
        val blocks = listOf(
            blockAt("微信支付", 20, 10, 140),
            blockAt("转账给 张三", 20, 40, 140),
            blockAt("¥200.00", 20, 70, 140),
            blockAt("已取消", 280, 70, 430),
        )
        // The cancellation is too far from the amount to bind, and there is no
        // other completion evidence: ZXY-21 drops the whole region rather than
        // asking the user about a status nobody can attribute.
        val evidence = ScreenshotPageInterpreter.interpret(blocks, capturedAt, zone)
        assertTrue(evidence.drafts.isEmpty())
        assertTrue(plan(blocks).decisions.isEmpty())
    }

    @Test
    fun `non payment pages produce no drafts at all`() {
        val google = plan(googleOnePage())
        assertTrue(google.decisions.isEmpty())
        assertTrue(google.bookings.isEmpty())
        assertEquals(FailureReason.NOT_TRANSACTION, google.failure)
        assertTrue(ScreenshotPageInterpreter.interpret(googleOnePage(), capturedAt, zone).drafts.isEmpty())

        val notice = plan(wechatLoginNotice())
        assertTrue(notice.decisions.isEmpty())
        assertTrue(notice.bookings.isEmpty())
        assertEquals(FailureReason.UNKNOWN_PAGE, notice.failure)
        assertTrue(ScreenshotPageInterpreter.interpret(wechatLoginNotice(), capturedAt, zone).drafts.isEmpty())

        // Even a stray currency line picked up by OCR must not turn a login
        // notice into a transaction.
        val noticeWithStrayAmount = wechatLoginNotice() + block("¥1.00", 190)
        val stray = plan(noticeWithStrayAmount)
        assertTrue(stray.decisions.isEmpty())
        assertTrue(stray.bookings.isEmpty())
        assertTrue(ScreenshotPageInterpreter.interpret(noticeWithStrayAmount, capturedAt, zone).drafts.isEmpty())
    }
}
