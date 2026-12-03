package com.bookkeeping.app.capture.merchant

import com.bookkeeping.app.notification.accessibility.AmountText

/**
 * One shared rule set for deciding whether a piece of on-screen text may be a
 * merchant name.
 *
 * Why this object exists: the accessibility-node path
 * (`com.bookkeeping.app.notification.accessibility.AccessibilityPaymentPageDetector`) and the
 * OCR card path (`...accessibility.PaymentCardDetector`) each used to carry their
 * own merchant filter. Only the OCR path had the UI-word blocklist, so on the
 * node path strings like `更多`, `转入`, `交纳确认` and `刚刚` were accepted as
 * merchant names and reached the ledger. Sharing one rule set is the fix: a rule
 * can no longer be present on one path and missing on the other.
 *
 * Android-free on purpose so it can be unit tested on the JVM.
 *
 * The amount check delegates to [AmountText.parseCents] — the same parser the
 * gate and the ledger use. It used to be this object's own "does this look like
 * money" regex, which required the whole line to be a bare amount. Real pages
 * print `金额  ¥64.72`, so that regex matched nothing and the amount line was
 * accepted as a merchant name; on `待对方收款` / `交易关闭` cards the card then
 * looked complete and an unfinished or closed transaction got booked. Asking the
 * real parser "is there a number with ¥ or 元 anywhere in this line" is the only
 * way the rule and the ledger can agree on what money looks like.
 */
object MerchantTextRules {

    private val CHROME = listOf(
        "微信支付", "支付宝", "我的账单", "账单详情", "交易详情", "支付服务", "账单",
        "查看退款详情", "查看商家订单", "管理扣费服务", "联系商家", "复制", "完成",
        "返回", "关闭", "查看更多", "详情", "本月统计", "查看明细", "日报设置",
        "微信支付分", "物流及商品详情", "使用零钱支付", "通过零钱扣款", "支付方式",
        "付款方式", "退款方式", "退款金额", "到账时间", "商品详情", "商户名称",
        "商户全称", "下单时间", "交易时间", "支付时间", "付款时间", "订单号",
        "交易单号", "商户单号", "订单编号", "交易号", "商户订单号", "退款到账通知",
        "退款成功", "退款已到账", "原路退回", "提现到银行卡", "零钱提现", "提现金额",
        "提现成功", "微信红包", "发出红包", "你发出的红包", "恭喜发财", "已存入零钱",
        "退回零钱", "零钱", "银行卡", "储蓄卡", "信用卡", "花呗", "余额宝", "余额",
        "支付成功", "付款成功", "交易成功", "支付完成", "已支付", "已付款",
        "消费成功", "扣款成功", "先用后付", "免密支付", "自动扣款", "规则", "说明",
        "帮助", "客服", "wechat pay", "alipay", "transaction details",
        "payment details", "更多信息", "查找交易", "收支统计", "全部账单",
        "搜索", "设置", "通讯录", "发现", "我", "微信", "登录",
        "记账日报", "Transactions", "Payment Services", "Coupon",
        "切换到发消息", "留言复购", "咨询",
        // Alipay/WeChat payment-success pages carry marketing blocks above and
        // below the real merchant row. Without these the first block that passes
        // the other rules becomes the merchant name: a real 1.48.6 capture filed
        // a ¥14 payment as "支付有礼" and the follow-up bursts as "已开启极速模式".
        "支付有礼", "本店优惠", "已开启极速模式", "极速模式", "优惠推荐", "为你推荐",
        "相关推荐", "领取优惠", "立即领取", "点击领取", "点击查看", "查看更多优惠",
        "支付宝会员", "支付宝神券", "支付宝卡包", "积分待领取", "奖励金",
        "本店已拼", "店铺保障", "商家赠送", "订单优惠", "食神卡", "神券",
    )

    private val UI_ACTIONS = setOf(
        "更多", "按钮", "查看", "展开", "收起", "分享", "刷新", "上一步", "下一步", "确定", "取消",
        // Direction toggles / transfer verbs on wallet pages: a verb, never a shop.
        "转入", "转出",
    )

    /**
     * Text ending with one of these is an action label, never a merchant name.
     *
     * `startsWith` is intentionally not used: `确认科技` is a plausible company
     * name and must survive, while `交纳确认` / `更多确认` are buttons.
     */
    private val ACTION_SUFFIXES = listOf("确认", "按钮", "查看", "更多", "详情", "取消", "确定")

    private val RELATIVE_TIME = Regex(
        """^(?:刚刚|[\d零〇一二三四五六七八九十百两]+\s*(?:秒|分钟|小时|天)前)$""",
    )

    private val KIND_MARKERS = listOf(
        "支付成功", "付款成功", "交易成功", "支付完成", "付款完成", "已支付", "已付款",
        "消费成功", "扣款成功", "使用零钱支付", "使用银行卡支付", "通过零钱扣款",
        "先用后付", "已自动支付", "自动支付", "退款", "转账", "红包", "提现",
        "支出", "消费", "收入", "入账", "收款", "付款", "领取",
    )

    private val STATUS_WORDS = listOf(
        "成功", "完成", "已取消", "已关闭", "已生成", "待支付", "待扣款", "待确认",
        "待领取", "已到账", "已领取", "未领取", "已存入", "已退回", "已过期",
        "已失效", "处理中", "查看", "管理", "详情", "记录", "说明", "规则", "帮助",
        "客服", "复制", "已收钱", "已收款", "对方已收钱", "已被收钱",
        "等待对方确认", "待对方确认", "待确认收款", "请收钱", "收款成功",
    )

    private val FIELD_LABELS = listOf(
        "商品详情", "商户名称", "商户全称", "收款方", "收款人", "付款方", "对方",
        "退款方式", "到账时间", "下单时间", "交易时间", "支付时间", "付款时间",
        "提现时间", "转账时间", "领取时间", "发送时间", "创建时间", "订单时间",
        "扣款时间", "支付方式", "付款方式", "订单号", "交易单号", "商户单号",
        "订单编号", "交易号", "商户订单号", "流水号", "凭证号", "退款金额",
        "提现金额", "交易金额", "订单金额", "支付金额", "付款金额", "扣款金额",
        "转账金额", "收款金额", "红包金额", "实付", "实付金额",
    )

    private val ONLY_PUNCT_OR_NUMBERS = Regex("""[\d\s:：./¥￥,，+\-]+""")

    private val ORDER_ID_LIKE = Regex("""[A-Za-z0-9_-]{10,}""")

    private val MONTH_HEADER = Regex("""\d{4}\s*年\s*\d{1,2}\s*月|\d{1,2}\s*月""")

    private val TIME = Regex(
        """(?:今天|昨天|前天|星期[一二三四五六日天]|周[一二三四五六日天]|\d{1,2}[:：]\d{2}|\d{4}[-/年]\d{1,2}[-/月]\d{1,2}|\d{1,2}月\d{1,2}日)""",
    )

    /** Pure host name such as `tuan.12355.net`: a platform, not a merchant. */
    private val HOST_LIKE = Regex("""^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\.[a-z]{2,}$""")

    /**
     * True only when [text] could plausibly be what the user thinks of as the
     * shop or counterparty of a transaction.
     */
    fun isMerchantCandidate(text: String): Boolean {
        if (text.length !in 2..40) return false
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed in UI_ACTIONS || trimmed.endsWith("按钮")) return false
        if (ACTION_SUFFIXES.any { trimmed.endsWith(it) }) return false
        if (RELATIVE_TIME.matches(trimmed)) return false
        // Delegated on purpose (see the KDoc): a line that parses as money
        // anywhere — `金额  ¥64.72`, `实付 ¥3.07` — is an amount row, not a name.
        if (AmountText.parseCents(trimmed) != null) return false
        if (ONLY_PUNCT_OR_NUMBERS.matches(text)) return false
        if (MONTH_HEADER.matches(text)) return false
        if (TIME.containsMatchIn(text)) return false
        if (HOST_LIKE.matches(trimmed)) return false
        if (CHROME.any { text.contains(it, ignoreCase = true) }) return false
        if (KIND_MARKERS.any { text.contains(it, ignoreCase = true) }) return false
        if (FIELD_LABELS.any { text.contains(it, ignoreCase = true) }) return false
        if (STATUS_WORDS.any { text.contains(it, ignoreCase = true) }) return false
        if (ORDER_ID_LIKE.matches(text) && text.any { it.isDigit() }) return false
        return true
    }
}
