package com.qingheng.app.capture.screenshot

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotPageOwnAppTest {
    private val capturedAt = 1_795_064_400_000L // 2026-11-19 13:00 Asia/Shanghai
    private val zone = TimeZone.getTimeZone("Asia/Shanghai")

    private fun block(text: String, top: Int) = TextBlock(text = text, top = top, bottom = top + 20)

    private fun interpret(vararg lines: String) =
        ScreenshotPageInterpreter.interpret(
            lines.mapIndexed { index, line -> block(line, 20 + index * 40) },
            capturedAt,
            zone,
        )

    @Test fun ownAppChromeIsRejectedWithoutFilenamePackage() {
        assertTrue(ScreenshotPageInterpreter.isOwnAppPageText(
            listOf("清衡", "记一笔", "账单诊断日志", "支付宝"),
        ))
        assertTrue(ScreenshotPageInterpreter.isOwnAppPageText(
            listOf("记账与采集", "数据与同步", "商户分类记忆"),
        ))
        assertTrue(ScreenshotPageInterpreter.isOwnAppPageText(
            listOf("清衡(2)", "截图识别待确认", "自动记账服务正常运行中"),
        ))
        assertTrue(ScreenshotPageInterpreter.isOwnAppPageText(
            listOf("本月支出", "本月收入", "星巴克", "¥35.00", "账单", "统计", "预算", "订阅", "设置"),
        ))
        assertTrue(ScreenshotPageInterpreter.isOwnAppPageText(
            listOf("账单详情", "原图留证", "编辑账单", "删除账单"),
        ))
    }

    @Test fun ownLedgerListWithoutTheRemovedTimeBadgeIsStillRejected() {
        // New UI: the per-row time badge is gone; the sync status pill and
        // day-header excluded count are the own-UI signature.
        val ledgerChrome = interpret("同步未开启", "未计入", "微信转账", "-¥35.00")
        assertFalse(ledgerChrome.transactionLike)
        assertTrue(ledgerChrome.drafts.isEmpty())
        assertEquals("own app screenshot", ledgerChrome.reason)

        val filterChrome = interpret("收支不限", "微信转账", "-¥35.00")
        assertFalse(filterChrome.transactionLike)
        assertTrue(filterChrome.drafts.isEmpty())

        val statusChrome = interpret("采集与同步状态", "微信转账", "-¥35.00")
        assertFalse(statusChrome.transactionLike)
        assertTrue(statusChrome.drafts.isEmpty())
    }

    @Test fun detailScreenshotTimeHintIsRejectedAsOwnUi() {
        val evidence = interpret(
            "时间为截图时间，建议核对",
            "微信转账",
            "-¥35.00",
        )
        assertFalse(evidence.transactionLike)
        assertTrue(evidence.drafts.isEmpty())
        assertEquals("own app screenshot", evidence.reason)
    }

    @Test fun legacyOwnUiScreenshotWithOldTimeBadgeIsStillRejected() {
        val evidence = interpret("时间待确认", "同步未开启", "微信转账", "-¥35.00")
        assertFalse(evidence.transactionLike)
        assertTrue(evidence.drafts.isEmpty())
    }

    @Test fun realWechatOrAlipayBillsAreNotRejected() {
        assertFalse(ScreenshotPageInterpreter.isOwnAppPageText(
            listOf("支付宝", "交易成功", "付款方式", "¥ 26.00"),
        ))
        assertFalse(ScreenshotPageInterpreter.isOwnAppPageText(
            listOf("微信支付", "清衡", "收款成功", "¥ 26.00"),
        ))
        val evidence = interpret(
            "微信支付",
            "收款方 便利店",
            "-¥36.50",
            "当前状态",
            "交易成功",
            "2026-11-19 12:30",
            "订单号 1000123456789012",
        )
        assertTrue(evidence.transactionLike)
        assertEquals(1, evidence.drafts.size)
        assertEquals(3650L, evidence.drafts.single().amountCents)
    }
}
