package com.bookkeeping.app.notification.accessibility

import org.junit.Test

/** 探针：真实的支付宝支付成功页会不会被 isBillListPage 误判。 */
class AlipayBillListProbeTest {
    @Test
    fun probe() {
        val pages = mapOf(
            "支付成功页(5行)" to listOf("支付成功","印象小店","¥2.00","完成"),
            "蜜雪冰城(4行)" to listOf("蜜雪冰城940988店","¥4.00","花呗","付款成功"),
            "支付有礼页(6行)" to listOf("支付成功","五邑大学","¥14.00","支付有礼","已开启极速模式","完成"),
            "订单结算(25行片段)" to listOf("订单结算","幸福里广场店-No.940988","¥4","x2","订单优惠","支付中","共2 件，合计¥4","实付￥4","确认支付"),
        )
        for ((name, texts) in pages) {
            println("$name -> isBillListPage=${PaymentCardDetector.isBillListPage(texts)}")
        }
    }
}
