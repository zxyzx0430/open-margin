package com.qingheng.app.capture.screenshot

import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.capture.ScreenshotCapturePolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * OCR boxes are optional, and a missing box is never a position.
 *
 * These tests pin the geometry contract that survived ZXY-21:
 *  - every amount line anchors its own card, with or without a box;
 *  - a missing or degenerate box is never read as a position, so it can never
 *    attract the status word of another card;
 *  - a page with no usable geometry at all keeps its old page-level shape.
 *
 * ZXY-21 changed what happens to an amount that cannot borrow a status: it
 * used to become an "unknown completion" review card (missing box must not
 * delete money), and now it yields no candidate at all. Money is not silently
 * booked either way; the difference is that a page with no completion evidence
 * no longer costs the user a confirmation tap.
 */
class ScreenshotAuditGeometryTest {

    private val capturedAt = 1795064400000L // 2026-11-19 13:00 Asia/Shanghai
    private val zone = TimeZone.getTimeZone("Asia/Shanghai")

    /** A line the OCR engine placed on the page. */
    private fun block(text: String, top: Int) =
        TextBlock(text = text, left = 20, top = top, right = 320, bottom = top + 20)

    /** A line the OCR engine returned without any box. */
    private fun unplaced(text: String) = TextBlock(text = text)

    private fun plan(blocks: List<TextBlock>) = ScreenshotImportPipeline.plan(
        request = ScreenshotIntakeRequest(
            source = IntakeSource.SHARE,
            uri = "content://media/external/images/media/8",
            mimeType = "image/png",
            capturedAtMs = capturedAt,
            byteSize = 300_000L,
            imageFingerprint = "c".repeat(64),
        ),
        blocks = blocks,
        existing = emptyList(),
        timeZone = zone,
    )

    private fun evidenceOf(blocks: List<TextBlock>) =
        ScreenshotPageInterpreter.interpret(blocks, capturedAt, zone)

    @Test
    fun `a detail page with two completed amounts keeps the first one`() {
        val blocks = listOf(
            block("微信支付", 10),
            block("星巴克咖啡", 40),
            block("-¥48.00", 70),
            block("支付成功", 100),
            block("瑞幸咖啡", 130),
            block("-¥17.90", 160),
            block("支付成功", 190),
        )

        val evidence = evidenceOf(blocks)
        // ZXY-21 per-image cap: this is not a settled bill list, so it is a
        // single detail page and may contribute only one candidate.
        assertEquals(1, evidence.drafts.size)
        assertEquals(4800L, evidence.drafts.single().amountCents)
        assertFalse(evidence.conflictingFields)

        val result = plan(blocks)
        assertEquals(1, result.decisions.size)
        assertEquals(4800L, result.decisions.single().draft.amountCents)
        assertEquals(1, result.bookings.size)
    }

    @Test
    fun `a page without any box still yields its payment`() {
        val blocks = listOf(
            unplaced("微信支付"),
            unplaced("收款方 便利店"),
            unplaced("-¥36.50"),
            unplaced("交易成功"),
        )

        val evidence = evidenceOf(blocks)
        assertEquals(1, evidence.drafts.size)
        val draft = evidence.drafts.single()
        assertEquals(3650L, draft.amountCents)
        assertEquals(CaptureCandidate.DIRECTION_EXPENSE, draft.direction)
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, draft.completionStatus)

        val result = plan(blocks)
        assertEquals(1, result.decisions.size)
        assertEquals(Action.AUTO_BOOK, result.decisions.single().action)
    }

    @Test
    fun `an unboxed amount without status cannot borrow the boxed amount status`() {
        val blocks = listOf(
            block("微信支付", 10),
            unplaced("-¥10.00"),
            block("-¥20.00", 100),
            block("支付成功", 130),
        )

        val evidence = evidenceOf(blocks)
        // The unboxed amount has no status of its own and is not a settled list
        // row, so it has no completion evidence and yields no candidate. The
        // boxed amount keeps its own 支付成功.
        assertEquals(listOf(2000L), evidence.drafts.mapNotNull { it.amountCents })
        assertEquals(
            CaptureCandidate.COMPLETION_COMPLETED,
            evidence.drafts.single().completionStatus,
        )

        val result = plan(blocks)
        assertEquals(listOf(2000L), result.decisions.mapNotNull { it.draft.amountCents })
        // The surviving amount has no merchant / order id, so the single-receipt
        // rule still asks instead of auto booking. The geometry rule is what the
        // test pins: the unboxed ¥10 must not borrow the ¥20 status.
        assertEquals(Action.ASK_USER, result.decisions.single().action)
    }

    @Test
    fun `a zero height box is not a geometry anchor`() {
        val zeroHeight = TextBlock(text = "-¥10.00", left = 20, top = 70, right = 320, bottom = 70)
        // A box was returned, it just has no vertical span: that is not a row.
        assertTrue(zeroHeight.hasBounds)
        val blocks = listOf(
            block("微信支付", 10),
            block("店铺A", 40),
            zeroHeight,
            block("支付成功", 100),
            block("店铺B", 200),
            block("-¥20.00", 230),
            block("支付成功", 260),
        )

        val evidence = evidenceOf(blocks)
        // 支付成功 sits right under the degenerate box; if that box counted as
        // geometry it would steal the word and auto book the ¥10. It does not,
        // and the ¥10 has no evidence of its own, so only the ¥20 survives.
        assertEquals(listOf(2000L), evidence.drafts.mapNotNull { it.amountCents })
        assertEquals(
            CaptureCandidate.COMPLETION_COMPLETED,
            evidence.drafts.single().completionStatus,
        )
        assertEquals(Action.AUTO_BOOK, plan(blocks).decisions.single().action)
    }

    @Test
    fun `an all zero box is not a geometry anchor`() {
        val zeroBox = TextBlock(text = "-¥10.00", left = 0, top = 0, right = 0, bottom = 0)
        assertFalse(zeroBox.hasBounds)
        val blocks = listOf(
            block("微信支付", 10),
            block("店铺A", 40),
            zeroBox,
            block("支付成功", 100),
            block("店铺B", 200),
            block("-¥20.00", 230),
            block("支付成功", 260),
        )

        val evidence = evidenceOf(blocks)
        assertEquals(listOf(2000L), evidence.drafts.mapNotNull { it.amountCents })
        assertEquals(
            CaptureCandidate.COMPLETION_COMPLETED,
            evidence.drafts.single().completionStatus,
        )
        assertEquals(Action.AUTO_BOOK, plan(blocks).decisions.single().action)
    }
}
