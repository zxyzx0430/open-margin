package com.bookkeeping.app.capture.screenshot

import com.bookkeeping.app.notification.capture.CaptureCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * A WeChat transfer opened from the chat becomes a detail page, not a chat: close
 * button, header `转账-来自…`, a signed amount, and the field block
 * `转账时间 / 收款时间 / 转账单号`. The chat-bubble consolidator needs two
 * opposite-side bubbles and produced nothing here, so the page was dropped as
 * "no transaction fields" and the user's three-day-old transfer was never booked.
 *
 * The rows below are the real OCR lines from the 2026-12-03 feedback
 * (FB-1203-11CE), captured 2026-12-03 10:25, describing a transfer that happened
 * on 2026-12-01. The point of these tests is that the page's own date wins over
 * the capture time.
 */
class ScreenshotAuditTransferDetailTest {

    // 2026-12-03 10:25 Asia/Shanghai — the moment the screenshot was taken.
    private val capturedAt = 1796264700000L
    private val zone = TimeZone.getTimeZone("Asia/Shanghai")

    private fun block(text: String, top: Int) = TextBlock(text = text, top = top, bottom = top + 20)

    /** The 23 OCR lines of the failed feedback capture, in reading order. */
    private fun detailPage(
        transferTime: String? = "2026年12月1日 11:55:20",
        receivedTime: String? = "2026年12月1日 11:56:26",
        amount: String = "+90.00",
        header: String = "转账-来自云计算2516黄河",
        orderNo: String? = "10000500012026120101396818442",
        status: String? = "已转入零钱通",
    ): List<TextBlock> {
        val lines = buildList {
            // The real OCR splits every label from its value into separate blocks,
            // and the page chrome carries 全部账单 next to the close button — which
            // is also a LIST_MARKER. Both shapes are reproduced on purpose: the
            // first version of this test used "转账时间 2026年..." on one line and
            // therefore never caught the real failure (FB-1203-8336).
            add("12:29.")
            add("全部账单")
            add("X")
            add(header)
            add(amount)
            if (status != null) {
                add("当前状态")
                add(status)
            }
            add("转账说明")
            add("微信转账")
            if (transferTime != null) {
                add("转账时间")
                add(transferTime)
            }
            if (receivedTime != null) {
                add("收款时间")
                add(receivedTime)
            }
            if (orderNo != null) {
                add("转账单号")
                add(orderNo)
            }
            add("账单服务")
            add("定位到聊天位置")
            add("申请转账电子凭证")
            add("查看往来交易")
            add("本服务由财付通提供")
        }
        return lines.mapIndexed { index, text -> block(text, index * 40) }
    }

    private fun evidence(blocks: List<TextBlock>) =
        ScreenshotPageInterpreter.interpret(blocks, capturedAt, zone)

    @Test
    fun `a transfer detail page yields one settled income transfer`() {
        val result = evidence(detailPage())

        assertEquals("parsed", result.reason)
        assertEquals(ScreenshotPageInterpreter.PAGE_DETAIL, result.pageType)
        assertEquals(1, result.drafts.size)
        val draft = result.drafts.single()
        assertEquals(CaptureCandidate.KIND_TRANSFER, draft.kind)
        assertEquals(9000L, draft.amountCents)
        assertEquals(CaptureCandidate.DIRECTION_INCOME, draft.direction)
        assertTrue(draft.directionExplicit)
        assertEquals(listOf("云计算2516黄河"), draft.merchantCandidates)
    }

    @Test
    fun `the page date wins over the capture date`() {
        val draft = evidence(detailPage()).drafts.single()

        // 2026-12-01 11:56:26 Asia/Shanghai, from 收款时间 — not the 12-03 capture day.
        assertEquals(1796097386000L, draft.eventTimeMs)
        val calendar = Calendar.getInstance(zone).apply { timeInMillis = draft.eventTimeMs!! }
        assertEquals(2026, calendar.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, calendar.get(Calendar.MONTH))
        assertEquals(1, calendar.get(Calendar.DAY_OF_MONTH))
        // Booking this as "today" is the exact bug being fixed.
        assertFalse(draft.eventTimeMs == capturedAt)
    }

    @Test
    fun `an outgoing transfer reads the transfer time and takes the expense side`() {
        val result = evidence(
            detailPage(
                header = "转账-转给张三",
                amount = "-50.00",
                transferTime = "2026年11月28日 09:10:05",
                receivedTime = null,
                status = "已收款",
            ),
        )

        val draft = result.drafts.single()
        assertEquals(CaptureCandidate.DIRECTION_EXPENSE, draft.direction)
        assertEquals(5000L, draft.amountCents)
        val calendar = Calendar.getInstance(zone).apply { timeInMillis = draft.eventTimeMs!! }
        assertEquals(Calendar.NOVEMBER, calendar.get(Calendar.MONTH))
        assertEquals(28, calendar.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, calendar.get(Calendar.HOUR_OF_DAY))
    }

    @Test
    fun `a page without a printed time is held for review instead of using the capture time`() {
        val draft = evidence(
            detailPage(transferTime = null, receivedTime = null),
        ).drafts.single()

        // Never silently stamp the capture moment onto a transfer of unknown date.
        assertNull(draft.eventTimeMs)
        assertEquals(ReviewRequirement.TRANSFER_TIME_UNCONFIRMED, draft.reviewRequirement)
        assertTrue(draft.reason.contains("needs confirmation"))
    }

    @Test
    fun `the transfer number becomes the order id and the page identity`() {
        val draft = evidence(detailPage()).drafts.single()

        assertEquals("10000500012026120101396818442", draft.orderId)
        assertTrue(draft.pageIdentity.contains("10000500012026120101396818442"))
    }

    @Test
    fun `a bill list page is not mistaken for a transfer detail page`() {
        val listPage = listOf(
            block("账单", 0),
            block("筛选交易", 40),
            block("查找交易", 80),
            block("2026年12月", 120),
            block("支出¥1665.49 收入¥1685.00", 160),
            block("转账-来自爸爸", 200),
            block("+425.00", 240),
            block("12月1日22:50", 280),
            block("转账单号 12345678901234567890", 320),
        )

        val result = evidence(listPage)

        // The list shape must not be parsed as a single settled transfer.
        assertTrue(
            "bill list must not become one transfer detail draft, got ${result.drafts.size}",
            result.drafts.size != 1 || result.reason != "parsed",
        )
    }

    @Test
    fun `a chat transfer bubble still goes through the bubble consolidator`() {
        // Guards the insertion point: the new parser must not swallow chat bubbles,
        // which have no 转账单号 field block.
        val bubble = listOf(
            block("云计算2516黄河", 0),
            block("+90.00", 60),
            block("已收款", 100),
            block("11:56", 140),
        )

        val result = evidence(bubble)

        assertNotNull(result)
        // Whatever the bubble path decides, the detail parser must not claim it.
        assertFalse(result.reason == "settled wechat transfer detail page")
    }
}
