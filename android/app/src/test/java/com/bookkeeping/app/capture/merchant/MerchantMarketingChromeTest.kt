package com.bookkeeping.app.capture.merchant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real merchant text seen on a Xiaomi 2210132C running 1.48.6 (FB-1203-8336).
 *
 * A ¥14 Alipay payment was filed once as "支付有礼" (the payment-success page's
 * coupon block title) and twice more as "已开启极速模式"; the user had to fix
 * the name by hand. Those blocks sit next to the real merchant row, so the rule
 * has to reject them without swallowing legitimate shop names.
 */
class MerchantMarketingChromeTest {

    private val marketingBlocks = listOf(
        "支付有礼",
        "已开启极速模式",
        "本店优惠",
        "优惠推荐",
        "为你推荐",
        "点击领取",
        "支付宝会员",
        "支付宝神券",
        "积分待领取",
        "订单优惠",
        "本店已拼19.5万+",
        "店铺保障",
        "商家赠送",
    )

    @Test
    fun `payment success page marketing blocks are not merchant names`() {
        marketingBlocks.forEach { block ->
            assertFalse("「$block」是营销区块，不能当商户名", MerchantTextRules.isMerchantCandidate(block))
        }
    }

    /** Names that legitimately contain the same words must survive. */
    @Test
    fun `real shop names still pass`() {
        listOf(
            "印象小店",
            "蜜雪冰城940988店",
            "星巴克咖啡",
            "五邑大学",
            "tuan12355",
            "确认科技",
        ).forEach { name ->
            assertTrue("「$name」是正常商户名，不能被排除", MerchantTextRules.isMerchantCandidate(name))
        }
    }

    /** The historical button-label case must stay rejected. */
    @Test
    fun `action labels remain rejected`() {
        listOf("交纳确认", "tuan.12355.net", "支付成功", "微信支付", "转入").forEach { label ->
            assertFalse("「$label」不是商户名", MerchantTextRules.isMerchantCandidate(label))
        }
    }

    /** A merchant list must not start with the marketing block. */
    @Test
    fun `candidates keep the merchant when marketing blocks lead the page`() {
        val pageOrder = listOf("支付成功", "支付有礼", "已开启极速模式", "五邑大学", "¥14.00")
        val merchants = pageOrder.filter { MerchantTextRules.isMerchantCandidate(it) }
        assertEquals(listOf("五邑大学"), merchants)
    }
}
