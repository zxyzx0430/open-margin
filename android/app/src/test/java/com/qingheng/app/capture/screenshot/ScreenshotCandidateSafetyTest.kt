package com.qingheng.app.capture.screenshot

import com.qingheng.app.notification.capture.CaptureCandidate
import com.qingheng.app.notification.capture.ScreenshotCapturePolicy.Action
import org.junit.Assert.*
import org.junit.Test

class ScreenshotCandidateSafetyTest {
    private fun plan(vararg lines: String) = ScreenshotImportPipeline.plan(
        ScreenshotIntakeRequest(IntakeSource.SHARE, "content://media/external/images/media/9",
            "image/png", System.currentTimeMillis(), byteSize = 20000),
        lines.mapIndexed { i, text -> TextBlock(text, 30, 40 + i * 52, 460, 64 + i * 52) },
        emptyList(),
    )

    @Test fun unrelatedOppositeAmountsCannotBorrowOneStatus() {
        val p = plan("支付宝", "支付成功", "收入 ¥12.25", "支出 ¥9.20", "订单信息")
        assertTrue(p.bookings.isEmpty())
        assertTrue(p.decisions.all { it.action == Action.IGNORE })
    }

    @Test fun competingRefundAndPaymentWithoutIndependentIdentityCannotBook() {
        val p = plan("微信支付", "已退款", "支付完成", "¥5.55", "¥16.72")
        assertTrue(p.bookings.isEmpty())
        assertTrue(p.decisions.all { it.action == Action.IGNORE })
    }

    @Test fun independentPaymentsAreCappedToOnePerPage() {
        val p = plan("微信支付", "长河饭店", "-¥17.20", "支付成功", "春山茶馆", "-¥32.50", "支付成功")
        // ZXY-21: a page that is not a settled bill list contributes one
        // candidate, and the kept region keeps its own amount instead of being
        // merged with the other shop's money.
        assertEquals(1, p.bookings.size)
        assertEquals(1720L, p.decisions.single().draft.amountCents)
    }

    @Test fun transferReceiptUsesPayerAndNeverAutoBooks() {
        val p = plan("支付宝", "转账给：王先生", "-￥66.90", "已收款", "交易时间", "2026/11/19 10:59")
        val d = p.decisions.single()
        assertEquals(CaptureCandidate.DIRECTION_EXPENSE, d.draft.direction)
        assertEquals(Action.ASK_USER, d.action)
        assertTrue(p.bookings.isEmpty())
    }

    @Test fun futureDebitWithExplicitSuccessIsSettledAndReviewable() {
        val p = plan("微信支付", "先用后付 共享骑行", "-¥3.20", "当前状态", "扣款成功")
        val d = p.decisions.single()
        assertEquals(CaptureCandidate.COMPLETION_COMPLETED, d.draft.completionStatus)
        assertEquals(Action.ASK_USER, d.action)
    }
    @Test fun competingUnparsedRoleAmountsCannotBorrowSettlement() {
        val p = plan("支付宝", "应付 ￥7.00", "实收 ￥32.00", "实付 ￥24.00", "交易关闭")
        assertTrue(p.bookings.isEmpty())
        assertTrue(p.decisions.all { it.action == Action.IGNORE })
    }

    @Test fun nonPaymentApplicationChromeCannotBecomeReceipt() {
        val p = plan("横屏模式", "微信支付 ￥29.00", "支付成功", "开始游戏", "跳过广告")
        assertTrue(p.bookings.isEmpty())
        assertTrue(p.decisions.all { it.action == Action.IGNORE })
    }

    @Test fun statusAndAmountWithoutIndependentReceiptIdentityAsk() {
        val p = plan("支付宝", "支付成功", "-￥23.00")
        assertTrue(p.bookings.isEmpty())
        assertEquals(Action.ASK_USER, p.decisions.single().action)
    }
}
