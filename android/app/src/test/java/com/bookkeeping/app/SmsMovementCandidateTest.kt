package com.bookkeeping.app

import com.bookkeeping.app.notification.SmsParser
import org.junit.Assert.*
import org.junit.Test

class SmsMovementCandidateTest {
    @Test fun informationalAmountsNeverBecomeBills() {
        for (s in listOf("【建设银行】您的交易限额已调整为800元",
            "【工商银行】消费28.90元请求未完成，未记账",
            "【中国银行】账单金额600元，最低还款50元")) {
            assertNull(s, SmsParser.parse(null, s, 1000L))
        }
    }

    @Test fun actualMovementSupportsCurrencyPrefixAndUnionpay() {
        val e = SmsParser.parse("95516", "【中国银联】云闪付扫码支付，交易金额￥38.05。", 1000L)
        assertEquals(3805L, e?.amountCents)
        assertEquals("EXPENSE", e?.type)
        val i = SmsParser.parse("95516", "【中国银联】已入账人民币12.20元。", 1000L)
        assertEquals(1220L, i?.amountCents)
        assertEquals("INCOME", i?.type)
    }
}
