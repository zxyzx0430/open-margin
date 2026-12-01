package com.bookkeeping.app.capture.merchant

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locks the one shared merchant rule set both capture paths now call.
 *
 * Every string asserted `false` here is a real field report: 7 captured rows
 * produced 3 merchant names that were actually screen furniture (更多 / 转入 /
 * 交纳确认 / 刚刚). Every string asserted `true` is a merchant that must not be
 * lost — `确认科技` in particular proves the structural suffix rule is a suffix
 * rule and does not kill company names that merely contain 确认.
 */
class MerchantTextRulesTest {

    @Test
    fun interfaceTextIsNeverAMerchant() {
        // 更多 / 转入 / 交纳确认 / 刚刚 are the four that reached the ledger.
        assertFalse("更多", MerchantTextRules.isMerchantCandidate("更多"))
        assertFalse("转入", MerchantTextRules.isMerchantCandidate("转入"))
        assertFalse("交纳确认", MerchantTextRules.isMerchantCandidate("交纳确认"))
        assertFalse("刚刚", MerchantTextRules.isMerchantCandidate("刚刚"))
        // Relative time, bare host name, and a button whose label ends in 确认.
        assertFalse("3分钟前", MerchantTextRules.isMerchantCandidate("3分钟前"))
        assertFalse("tuan.12355.net", MerchantTextRules.isMerchantCandidate("tuan.12355.net"))
        assertFalse("更多确认", MerchantTextRules.isMerchantCandidate("更多确认"))
    }

    @Test
    fun realMerchantsAreKept() {
        assertTrue("云亿科技", MerchantTextRules.isMerchantCandidate("云亿科技"))
        assertTrue("luckin coffee", MerchantTextRules.isMerchantCandidate("luckin coffee"))
        assertTrue("美团", MerchantTextRules.isMerchantCandidate("美团"))
        assertTrue(
            "杭州游卡网络技术有限公司",
            MerchantTextRules.isMerchantCandidate("杭州游卡网络技术有限公司"),
        )
        // The load-bearing case: 确认 as a suffix is a button, but a company
        // name that merely contains it must survive the structural rule.
        assertTrue("确认科技", MerchantTextRules.isMerchantCandidate("确认科技"))
    }
}
