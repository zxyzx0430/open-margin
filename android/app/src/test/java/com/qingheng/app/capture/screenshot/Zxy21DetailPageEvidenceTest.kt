package com.qingheng.app.capture.screenshot

import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.capture.ScreenshotCapturePolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * QA acceptance for FB-1208-3C55 / ZXY-21.
 *
 * The page interpreter used to treat "an amount plus the WeChat / Alipay word"
 * as a DETAIL_PAGE, so a product page, a tier price list or a checkout total
 * became several "please confirm" cards. A detail / success candidate now needs
 * completion evidence in the same amount region, and one screenshot is capped
 * (single/detail 1, settled bill list 10). Every test here is a pure JVM test
 * so CI can run it with `testDebugUnitTest`.
 */
class Zxy21DetailPageEvidenceTest {

    private val capturedAt = 1795064400000L // 2026-11-19 13:00 Asia/Shanghai
    private val zone = TimeZone.getTimeZone("Asia/Shanghai")

    private companion object {
        const val FINGERPRINT =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    }

    private fun block(text: String, top: Int) =
        TextBlock(text = text, left = 20, top = top, right = 320, bottom = top + 20)

    private fun blockAt(text: String, left: Int, top: Int, right: Int) =
        TextBlock(text = text, left = left, top = top, right = right, bottom = top + 20)

    private fun evidenceOf(blocks: List<TextBlock>) =
        ScreenshotPageInterpreter.interpret(blocks, capturedAt, zone)

    private fun planOf(blocks: List<TextBlock>) = ScreenshotImportPipeline.plan(
        request = ScreenshotIntakeRequest(
            source = IntakeSource.SHARE,
            uri = "content://media/external/images/media/21",
            mimeType = "image/png",
            capturedAtMs = capturedAt,
            byteSize = 300_000L,
            imageFingerprint = FINGERPRINT,
        ),
        blocks = blocks,
        existing = emptyList(),
        timeZone = zone,
    )

    // ---- R1: tier price list -> zero candidates ----

    private fun priceTierPage() = listOf(
        block("微信支付", 10),
        block("会员权益", 40),
        block("月卡", 70),
        block("¥18.00", 100),
        block("季卡", 130),
        block("¥48.00", 160),
        block("年卡", 190),
        block("¥168.00", 220),
    )

    @Test
    fun `R1 tier price list yields zero candidates`() {
        val evidence = evidenceOf(priceTierPage())
        assertTrue(
            "价格分档每行一个金额，但没有完成证据，不能生成候选",
            evidence.drafts.isEmpty(),
        )
        assertFalse(evidence.transactionLike)

        val plan = planOf(priceTierPage())
        assertTrue(plan.decisions.isEmpty())
        assertTrue(plan.needsConfirmation.isEmpty())
        assertTrue(plan.bookings.isEmpty())
    }

    // ---- R2: checkout page -> zero candidates ----

    private fun checkoutPage() = listOf(
        block("微信支付", 10),
        block("订单确认", 40),
        block("商品金额 ¥48.00", 70),
        block("运费 ¥0.00", 100),
        block("合计 ¥48.00", 130),
        block("立即支付", 160),
    )

    @Test
    fun `R2 checkout page yields zero candidates`() {
        val evidence = evidenceOf(checkoutPage())
        assertEquals(ScreenshotPageInterpreter.PAGE_CHECKOUT, evidence.pageType)
        assertTrue(evidence.drafts.isEmpty())

        val plan = planOf(checkoutPage())
        assertTrue(plan.decisions.isEmpty())
        assertTrue(plan.needsConfirmation.isEmpty())
        assertTrue(plan.bookings.isEmpty())
    }

    // ---- R3: a real success page still yields exactly one candidate ----

    private fun successPage() = listOf(
        block("微信支付", 10),
        block("收款方 便利店", 40),
        block("-¥36.50", 70),
        block("当前状态", 100),
        block("交易成功", 130),
        block("订单号 1000123456789012", 160),
    )

    @Test
    fun `R3 real success page yields exactly one candidate`() {
        val evidence = evidenceOf(successPage())
        assertEquals(1, evidence.drafts.size)
        val draft = evidence.drafts.single()
        assertEquals(3650L, draft.amountCents)
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, draft.completionStatus)
        assertTrue(draft.completionExplicit)
        assertFalse(evidence.conflictingFields)

        val plan = planOf(successPage())
        assertEquals(1, plan.decisions.size)
        assertEquals(Action.AUTO_BOOK, plan.decisions.single().action)
        assertEquals(1, plan.bookings.size)
    }

    @Test
    fun `R3 an order number alone still identifies a detail page transaction`() {
        // 收紧不能把只有订单号、没有「支付成功」字样的真实账单详情漏掉。
        val detail = listOf(
            block("支付宝", 10),
            block("账单详情", 40),
            block("¥28.00", 70),
            block("收款方 星巴克", 100),
            block("订单号 2026111922001456789012", 130),
        )
        val evidence = evidenceOf(detail)
        assertEquals(1, evidence.drafts.size)
        val draft = evidence.drafts.single()
        assertEquals(2800L, draft.amountCents)
        // No status word: this is evidence of a transaction, not proof of
        // completion, so it is kept for review rather than auto booked.
        assertEquals(CaptureCandidate.COMPLETION_UNKNOWN, draft.completionStatus)

        val plan = planOf(detail)
        assertEquals(1, plan.decisions.size)
        assertEquals(Action.ASK_USER, plan.decisions.single().action)
    }

    @Test
    fun `R3 a status word without an amount in its region is not a receipt`() {
        // 「支付成功」贴在页面另一处，金额行自己没有任何完成证据。
        val split = listOf(
            block("微信支付", 10),
            block("会员价 ¥48.00", 40),
            block("支付成功", 700),
        )
        assertTrue(evidenceOf(split).drafts.isEmpty())
    }

    // ---- R4: per-image caps ----

    @Test
    fun `R4 a single detail page keeps at most one candidate`() {
        val twoPayments = listOf(
            block("支付宝", 10),
            block("星巴克咖啡", 40),
            block("¥48.00", 70),
            block("支付成功", 100),
            block("瑞幸咖啡", 130),
            block("¥17.90", 160),
            block("支付成功", 190),
        )
        val evidence = evidenceOf(twoPayments)
        assertEquals(1, evidence.drafts.size)
        assertEquals(4800L, evidence.drafts.single().amountCents)
    }

    private fun billRow(label: String, amount: String, top: Int) = listOf(
        blockAt(label, 190, top, 640),
        blockAt("使用零钱支付", 210, top + 50, 670),
        blockAt(amount, 350, top + 110, 530),
        blockAt("账单详情 >", 370, top + 175, 500),
    )

    @Test
    fun `R4 a settled bill list keeps at most ten candidates`() {
        val bills = listOf(blockAt("微信支付", 20, 10, 160)) +
            (1..12).flatMap { index ->
                billRow("店铺$index", "¥ $index.00", 100 + (index - 1) * 260)
            }
        val evidence = evidenceOf(bills)
        assertEquals(ScreenshotPageInterpreter.MAX_BILL_LIST_ROWS, evidence.drafts.size)
        assertTrue(evidence.drafts.all { it.settledBillRow })
        assertTrue(evidence.drafts.all { it.completionInferredFromList })
    }

    // ---- regression: a real bill list keeps its old answer ----

    @Test
    fun `a two row bill list still books both settled rows`() {
        val bills = listOf(blockAt("微信支付", 20, 10, 160)) +
            billRow("祐迎迎生鲜超市(岭南店)", "¥ 8.00", 100) +
            billRow("麦当劳(科技园店)", "¥ 23.50", 360)

        val evidence = evidenceOf(bills)
        assertEquals(2, evidence.drafts.size)
        assertTrue(evidence.drafts.all { it.settledBillRow })

        val plan = planOf(bills)
        assertEquals(2, plan.decisions.size)
        assertTrue(plan.decisions.all { it.action == Action.AUTO_BOOK })
        assertEquals(2, plan.bookings.size)
    }

    /**
     * How the two page shapes are told apart: a bill list row carries its own
     * `账单详情 >` footer or payment-method sentence (`isSettledBillRow`), which
     * is what makes its completion inferable from the list. A tier price row
     * carries neither, so with no status word it has no evidence at all. This
     * is structural, not a keyword guess; a price list that happens to print a
     * payment sentence would be read as a bill row, which is the honest limit
     * of the current signal.
     */
    @Test
    fun `bill list rows and price rows differ by per row settlement evidence`() {
        val mixed = listOf(blockAt("微信支付", 20, 10, 160)) +
            billRow("祐迎迎生鲜超市(岭南店)", "¥ 8.00", 100) +
            listOf(
                blockAt("会员年卡", 190, 360, 640),
                blockAt("¥ 168.00", 350, 470, 530),
            )

        val evidence = evidenceOf(mixed)
        assertEquals(1, evidence.drafts.size)
        assertTrue(evidence.drafts.single().settledBillRow)
        assertEquals(800L, evidence.drafts.single().amountCents)
    }
}
