package com.qingheng.app.capture.screenshot

import com.qingheng.app.notification.SmsParser
import com.qingheng.app.notification.ReceiptAmountField
import com.qingheng.app.notification.ReceiptAmountRole
import com.qingheng.app.notification.capture.ScreenshotCapturePolicy.Action
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random
import java.util.TimeZone

/** Metamorphic tests, not held-out fixtures: the oracle follows the business invariant. */
class TransactionEvidenceMetamorphicTest {
    private val zone = TimeZone.getTimeZone("Asia/Shanghai")
    private fun money(cents: Int) = (cents / 100).toString() + "." + (cents % 100).toString().padStart(2, '0')
    private fun plan(lines: List<String>, preview: Boolean = false, seed: Int = 0): ImportPlan {
        val blocks = lines.mapIndexed { i, text ->
            TextBlock(text, 30 + seed, 40 + i * 52 + seed, 460 + seed, 64 + i * 52 + seed)
        }
        val ordered = if (seed == 0) blocks else blocks.shuffled(Random(seed))
        return ScreenshotImportPipeline.plan(
            ScreenshotIntakeRequest(IntakeSource.SHARE, "content://media/external/images/media/72",
                "image/png", 1795064400000L, byteSize = 20000),
            ordered, emptyList(), previewOnly = preview, timeZone = zone,
        )
    }

    @Test fun novelMerchantsAmountsAndTranslationPreserveAutoBook() {
        val r = Random(4371)
        for (i in 1..32) {
            val cents = r.nextInt(100, 150000)
            val merchant = listOf("青岫", "柏舟", "斑竹", "云汀")[i % 4] + listOf("茶室", "书局", "小馆", "工坊")[(i / 4) % 4]
            val platform = if (i % 2 == 0) "支付宝" else "微信支付"
            val sign = if (i % 3 == 0) "￥" else "¥"
            val lines = listOf(platform, merchant, "-" + sign + money(cents), "支付成功")
            val p = plan(lines, seed = i)
            assertEquals("case " + i, 1, p.bookings.size)
            assertEquals(cents.toLong(), p.decisions.single().draft.amountCents)
            assertEquals(Action.AUTO_BOOK, p.decisions.single().action)
            assertTrue(plan(lines, preview = true, seed = i).bookings.isEmpty())
        }
    }

    @Test fun independentCardsKeepTheirOwnAmountUnderThePageCap() {
        for (i in 1..12) {
            val first = i * 113 + 403
            val second = i * 179 + 928
            val lines = listOf("微信支付", "云松饭店", "-¥" + money(first), "支付成功",
                "白石茶馆", "-¥" + money(second), "支付成功")
            val p = plan(lines, seed = i)
            // ZXY-21 caps a non-list page at one candidate. The kept candidate
            // still carries exactly its own amount: different amounts are never
            // summed or swapped into the other card's money.
            assertEquals(1, p.decisions.size)
            assertEquals(first.toLong(), p.decisions.single().draft.amountCents)
            assertEquals(1, p.bookings.size)
        }
    }

    @Test fun priceRolesReconcileNetWithoutBookingDiscount() {
        val p = plan(listOf("支付宝", "青岫书局", "原价 ￥100.00", "优惠金额 ￥12.50", "实付 ￥87.50", "支付成功"))
        assertEquals(1, p.bookings.size)
        assertEquals(8750L, p.decisions.single().draft.amountCents)
        assertEquals(ReceiptAmountRole.GROSS, ReceiptAmountField.parse("原价 ￥100.00")?.role)
        assertEquals(ReceiptAmountRole.PAID, ReceiptAmountField.parse("实付金额 87.50元")?.role)
        assertNull(ReceiptAmountField.parse("优惠券领取 ￥12.50"))
    }

    @Test fun receiptAccountAndExplicitTimeCanProveMerchantlessPayment() {
        val p = plan(listOf("支付宝", "支付成功", "-￥27.40", "支付方式：余额", "交易时间：2026-11-19 09:00"))
        assertEquals(1, p.bookings.size)
        val d = p.decisions.single().draft
        assertTrue(d.receiptEvidence.independentlySettled)
        assertEquals(2740L, d.amountCents)
        assertTrue(plan(listOf("支付宝", "支付成功", "-￥27.40")).bookings.isEmpty())
    }

    @Test fun opposingAmountsNeverBorrowOneSuccessMarker() {
        for (i in 1..20) {
            val p = plan(listOf("支付宝", "支付成功", "收入 ¥" + money(i * 109),
                "支出 ¥" + money(i * 313), "订单信息"), seed = i)
            assertTrue(p.bookings.isEmpty())
        }
    }

    @Test fun distinctBankPromotionDoesNotSuppressActualDebit() {
        for (i in 1..16) {
            val cents = i * 113 + 100
            val message = "【工商银行】您的尾号1234账户已消费人民币" + money(cents) + "元。点击领取优惠券。"
            val result = SmsParser.parse(null, message, 1000L)
            assertEquals(cents.toLong(), result?.amountCents)
            assertEquals("EXPENSE", result?.type)
        }
        assertNull(SmsParser.parse(null, "【工商银行】消费满100元返20元，点击领取优惠券。", 1000L))
        assertNull(SmsParser.parse(null, "【工商银行】支付失败，未记账。点击领取优惠券。", 1000L))
        assertNull(SmsParser.parse(null, "【工商银行】如您已消费100元。点击领取优惠券。", 1000L))
    }
}
