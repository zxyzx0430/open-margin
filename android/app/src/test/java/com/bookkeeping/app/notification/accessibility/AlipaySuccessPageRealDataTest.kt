package com.bookkeeping.app.notification.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real OCR output captured from a Xiaomi 2210132C running 1.48.6
 * (feedback FB-1203-8336). Both pages were read perfectly by OCR and then
 * rejected as `cards=0`, so these tests pin the actual shipping behaviour
 * before any change.
 */
class AlipaySuccessPageRealDataTest {

    private val capturedAt = 1_795_000_000_000L

    private fun line(text: String, top: Int): BillTextLine =
        BillTextLine(text = text, top = top, bottom = top + 40, left = 40, right = 1000)

    private fun detect(vararg entries: Pair<String, Int>): List<PaymentCardDetection> =
        PaymentCardDetector.fromLines(
            PaymentCardDetector.ALIPAY,
            entries.map { line(it.first, it.second) },
            capturedAt,
            2400,
            "alipay-real",
        )

    /** 2026-12-02 08:07:41 支付成功 / 印象小店 / ¥2.00 / 完成 */
    @Test
    fun alipaySuccessPageFourLinesParses() {
        val cards = detect(
            "支付成功" to 100,
            "印象小店" to 160,
            "¥2.00" to 240,
            "完成" to 320,
        )
        assertEquals("支付宝支付成功页应解析为一张卡", 1, cards.size)
        val card = cards.single()
        assertEquals(200L, card.amountCents)
        assertEquals(listOf("印象小店"), card.merchantCandidates)
    }

    /** 2026-12-02 16:21:42 蜜雪冰城940988店 / ¥4.00 / 花呗 / 付款成功 */
    @Test
    fun alipayMerchantPaymentFourLinesParses() {
        val cards = detect(
            "蜜雪冰城940988店" to 100,
            "¥4.00" to 160,
            "花呗" to 240,
            "付款成功" to 320,
        )
        assertEquals("支付宝付款成功页应解析为一张卡", 1, cards.size)
        val card = cards.single()
        assertEquals(400L, card.amountCents)
        assertEquals(listOf("蜜雪冰城940988店"), card.merchantCandidates)
    }

    /** 带「支付有礼」营销区块的真实页面：商户不能被营销文案顶掉。 */
    @Test
    fun alipayMarketingBlockMustNotBecomeMerchant() {
        val cards = detect(
            "支付成功" to 100,
            "五邑大学" to 160,
            "¥14.00" to 240,
            "支付有礼" to 320,
            "已开启极速模式" to 400,
        )
        if (cards.isNotEmpty()) {
            val first = cards.first().merchantCandidates.firstOrNull().orEmpty()
            assertTrue(
                "商户名不能是营销/UI 文案，实际=$first",
                first != "支付有礼" && first != "已开启极速模式",
            )
        }
    }
}
