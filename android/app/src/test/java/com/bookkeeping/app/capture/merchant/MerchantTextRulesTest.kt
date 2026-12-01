package com.bookkeeping.app.capture.merchant

import com.bookkeeping.app.notification.accessibility.AmountText
import org.junit.Assert.assertEquals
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
        // Transfer counterparty: a bare two-character person name is a valid
        // merchant (`转账给：小龚` cards must still name 小龚).
        assertTrue("小龚", MerchantTextRules.isMerchantCandidate("小龚"))
    }

    /**
     * The regression this test file exists for.
     *
     * Alipay pay-result cards print the amount on its own row as `金额  ¥64.72`.
     * The old rule was a whole-line `AMOUNT_LIKE` regex, so that row did not
     * match, was accepted as a merchant name, and on `待对方收款` / `交易关闭`
     * cards it made an incomplete or closed transaction look like a finished
     * one — s01_026 and s01_039 flipped from IGNORE to CAPTURE. Any line that
     * carries a parseable amount is money, never a name.
     */
    @Test
    fun amountRowsAreNotMerchants() {
        // The exact four shapes the evaluation set reports as merchant names.
        assertFalse("金额  ¥64.72", MerchantTextRules.isMerchantCandidate("金额  ¥64.72"))
        assertFalse("金额 ¥46.47", MerchantTextRules.isMerchantCandidate("金额 ¥46.47"))
        assertFalse("实付 ¥3.07", MerchantTextRules.isMerchantCandidate("实付 ¥3.07"))
        assertFalse("金额  ¥3.07", MerchantTextRules.isMerchantCandidate("金额  ¥3.07"))
        // The bare forms the old regex already caught must not regress.
        assertFalse("¥13.00", MerchantTextRules.isMerchantCandidate("¥13.00"))
        assertFalse("13.00", MerchantTextRules.isMerchantCandidate("13.00"))
        assertFalse("13 元", MerchantTextRules.isMerchantCandidate("13 元"))
        assertFalse("实付款 ¥118.45", MerchantTextRules.isMerchantCandidate("实付款 ¥118.45"))
    }

    /**
     * `金额` with no digits is NOT an amount row, and this rule still accepts it.
     * That is unchanged behaviour, not a new hole: the old whole-line
     * `AMOUNT_LIKE` regex required a leading digit, so it also returned true
     * here. Rejecting it would mean adding a new rule beyond restoring the
     * amount check, so the boundary is pinned as-is and documented rather than
     * quietly changed. No evaluation card carries a standalone `金额` line.
     */
    @Test
    fun amountLabelWithoutDigitsIsNotAnAmountRow() {
        assertTrue("金额", MerchantTextRules.isMerchantCandidate("金额"))
        assertEquals(null, AmountText.parseCents("金额"))
    }

    /**
     * The merchant rule's amount judgement is delegated to [AmountText], so
     * this pins the contract it depends on. If anyone narrows the amount
     * parser so a prefixed row like `金额  ¥64.72` stops resolving, this test
     * fails immediately here instead of silently costing evaluation points and
     * re-booking closed transactions.
     */
    @Test
    fun amountParserStillReadsPrefixedAmountRows() {
        assertEquals(6472L, AmountText.parseCents("金额  ¥64.72"))
        assertEquals(4647L, AmountText.parseCents("金额 ¥46.47"))
        assertEquals(307L, AmountText.parseCents("实付 ¥3.07"))
    }
}
