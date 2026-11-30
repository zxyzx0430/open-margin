package com.bookkeeping.app.notification

import com.bookkeeping.app.data.local.entity.TransactionCategory
import com.bookkeeping.app.data.local.entity.TransactionEntity
import com.bookkeeping.app.data.local.entity.TransactionSource
import com.bookkeeping.app.data.local.entity.TransactionType
import com.bookkeeping.app.data.MoneyAmount

// 解析银行短信文本，提取金额、收支方向、银行、卡尾号。
//
// 典型样本：
//   【工商银行】您尾号1234的工银信用卡，于06月15日18:30消费人民币25.00元，余额1234.56元
//   【招商银行】您尾号1234招行一卡通06月15日15:20消费人民币25.00元
//   【建设银行】您尾号5678账户12月25日 工资到账人民币 8000.00元
//   【中国银行】您尾号9876账户 06月15日 转入人民币 500.00元
//
// 设计原则：不能确定收支方向的短信跳过（避免把验证码、广告短信误入库）。
object SmsParser {

    // 银行简称 → 标准全称（用于提取银行名 + 区分非银行短信）
    // 顺序：长的在前，避免 "工行" 命中前 "工商银行" 没匹配上
    private val BANK_NAMES = linkedMapOf(
        "中国银联" to "中国银联",
        "云闪付" to "中国银联",
        "工商银行" to "工商银行",
        "招商银行" to "招商银行",
        "建设银行" to "建设银行",
        "中国银行" to "中国银行",
        "农业银行" to "农业银行",
        "交通银行" to "交通银行",
        "邮政储蓄银行" to "邮政储蓄银行",
        "邮储银行" to "邮政储蓄银行",
        "中信银行" to "中信银行",
        "光大银行" to "光大银行",
        "民生银行" to "民生银行",
        "浦发银行" to "浦发银行",
        "平安银行" to "平安银行",
        "广发银行" to "广发银行",
        "兴业银行" to "兴业银行",
        "华夏银行" to "华夏银行",
        "工行" to "工商银行",
        "招行" to "招商银行",
        "建行" to "建设银行",
        "中行" to "中国银行",
        "农行" to "农业银行",
        "交行" to "交通银行",
    )

    // 金额：要求带 "元"，可选 "人民币" 前缀。避免误匹配日期数字
    private val AMOUNT_REGEX = Regex("""(?:[¥￥]\s*([0-9]{1,12}(?:\.[0-9]{1,2})?)(?![0-9.])|(?:人民币)?\s*([0-9]{1,12}(?:\.[0-9]{1,2})?)\s*元)""")

    // 卡尾号 / 账户尾号（"尾号1234" / "尾号为1234" 都常见）
    private val CARD_NO_REGEX = Regex("""尾号(?:为)?\s*(\d{4})""")

    // 收入关键词
    private val INCOME_KEYWORDS = listOf(
        "存入", "转入", "到账", "到帐",
        "退款", "退货款", "退货入账", "交易退回", "入账", "返款", "返现",
        "工资", "薪资", "薪水",
        "收入", "收款",
        "代发", "汇入", "汇款",
    )

    // 支出关键词
    private val EXPENSE_KEYWORDS = listOf(
        "消费", "支出", "支付",
        "扣款", "扣除", "扣费",
        "转出", "汇出",
        "取款", "ATM取款", "ATM 取款", "提现", "取现", "支取", "年费",
        "缴费", "还款",  // 还款是支出
    )

    fun parse(sender: String?, body: String, timestampMs: Long): TransactionEntity? {
        if (body.isBlank()) return null

        // Bank texts may contain thousands separators. Normalize before any
        // amount or direction matching so "1,234.56元" is not read as 234.56.
        val normalized = MoneyAmount.normalizeCurrencyGrouping(body) ?: return null

        // An explicit completed event in its own sentence is still real money
        // even if a separate sentence advertises an offer or reminds about a bill.
        // Failure and pending evidence remain a hard veto until independently
        // attributable; no relaxed global "success" override.
        if (FAILURE_HINTS.any { normalized.contains(it) }) return null
        if (PENDING_HINTS.any { normalized.contains(it) }) return null
        val eventText = if (PROMOTION_PATTERN.containsMatchIn(normalized) ||
            NON_MOVEMENT_PATTERN.containsMatchIn(normalized)) {
            normalized.split(Regex("[。；;！!\\n]")).filter { clause ->
                EXPLICIT_MOVEMENT.containsMatchIn(clause) &&
                    !CONDITIONAL_MOVEMENT.containsMatchIn(clause) &&
                    !PROMOTION_PATTERN.containsMatchIn(clause) &&
                    !NON_MOVEMENT_PATTERN.containsMatchIn(clause) &&
                    findTransactionAmount(clause) != null
            }.singleOrNull() ?: return null
        } else normalized
        if (INCOME_KEYWORDS.none(eventText::contains) && EXPENSE_KEYWORDS.none(eventText::contains)) return null

        // 1. 识别银行（不是银行短信直接返回 null）
        val bank = detectBank(normalized) ?: return null

        // 2. 提金额
        val amount = findTransactionAmount(eventText) ?: return null
        val amountCents = MoneyAmount.cents(amount.groupValues[1].ifBlank { amount.groupValues[2] }) ?: return null

        // 3. 银行短信常同时含“转入”和“转出”（以及余额、历史交易等）。
        // 先看交易金额之前最近的动词；只有单方向关键词时才保留原兜底。
        val refund = listOf("原路退款", "退款到账", "退款已到账", "退货款", "退货入账", "退货退款").any(eventText::contains) ||
            (eventText.contains("退回") && eventText.contains("已入账"))
        val selfTransfer = (eventText.contains("本人") && listOf("还款", "转出", "转入").any(eventText::contains)) ||
            listOf("取现成功", "现金已领取", "现金已取出").any(eventText::contains)
        val cardCharge = Regex("信用卡.{0,30}(?:消费|年费)").containsMatchIn(eventText)
        val type = when {
            refund -> TransactionType.INCOME
            selfTransfer || cardCharge || (eventText.contains("手续费") && eventText.contains("扣收")) ||
                Regex("(?:从本卡|从本账户|从您的账户|从您账户)扣(?:出|款|除)").containsMatchIn(eventText) -> TransactionType.EXPENSE
            else -> directionNearAmount(eventText, amount.range.first) ?: return null
        }
        if (!TransactionSemantics.validMovement(amountCents, TransactionSemantics.direction(type.name))) return null

        // 4. 提卡尾号，组装账户名
        val cardLast4 = CARD_NO_REGEX.find(normalized)?.groupValues?.get(1).orEmpty()
        val account = if (cardLast4.isNotEmpty()) "$bank ($cardLast4)" else bank

        // 5. 自动分类（基于短信正文：能识别"工资到账"→SALARY、"加油"→TRANSPORT 等）
        val category = CategoryClassifier.classify(
            ClassificationInput(
                merchantRaw = "",
                contextText = eventText,
                direction = TransactionSemantics.direction(type.name),
                source = ClassificationSource.BANK_SMS,
                kind = if (refund) ClassificationKind.REFUND else if (selfTransfer) ClassificationKind.TRANSFER else ClassificationKind.PAYMENT,
                status = ClassificationStatus.COMPLETED,
            ),
        ).category

        return TransactionEntity(
            amountCents = amountCents,
            type = type.name,
            category = category.name,
            merchant = "",
            note = "[银行短信] " + body.take(80),
            source = TransactionSource.BANK_SMS.name,
            account = account,
            timestamp = timestampMs,
            captureKind = if (refund) "REFUND" else if (selfTransfer) "TRANSFER" else null,
        )
    }

    private val CONDITIONAL_MOVEMENT = Regex(
        "如果|假如|若您|若已|如您|如已|是否|示例|例如|预计|请确认|成功后|完成后"
    )
    private val EXPLICIT_MOVEMENT = Regex(
        "已消费|消费成功|成功消费|已入账|退款到账|已扣款|扣款成功|支付成功|已支付|转入成功|转出成功|已转入|已转出|工资到账|取现成功|消费已入账"
    )
    private val PROMOTION_PATTERN = Regex(
        """(?:满\s*\d+(?:\.\d+)?\s*元?\s*(?:返|减|送|赠)|抽奖|积分兑换|活动详情|点击(?:查看|领取)|优惠券|代金券|立减|返现)"""
    )
    private val FAILURE_HINTS = listOf(
        "失败", "未成功", "已撤销", "交易撤销", "已取消", "交易取消", "未记账", "未完成",
    )
    private val PENDING_HINTS = listOf(
        "预授权", "冻结", "待扣款", "待支付", "处理中",
    )

    private val NON_MOVEMENT_PATTERN = Regex(
        """(?:支付限额|交易限额|消费限额|限额调整|额度已调整|最低还款|还款提醒|应还金额|待还金额|账单日|还款日|验证码|动态口令|试算额度|贷款试算|消费贷额度|预估额度|额度测算|消费贷款额度|最高.{0,24}贷款额度)"""
    )

    private fun detectBank(body: String): String? {
        for ((keyword, fullName) in BANK_NAMES) {
            if (body.contains(keyword)) return fullName
        }
        return null
    }

    // 余额有时排在交易金额前面：只过滤紧贴“余额 / 额度”的金额，
    // 不改变不带这些前缀的原有短信识别行为。
    private val NON_TRANSACTION_AMOUNT_PREFIX = Regex(
        """(?:账户余额|当前余额|可用余额|剩余余额|余额|信用额度|可用额度|剩余额度|试算额度)\s*[：:]?\s*(?:人民币)?\s*$"""
    )

    private fun findTransactionAmount(body: String): MatchResult? =
        AMOUNT_REGEX.findAll(body).firstOrNull { match ->
            val before = body.substring((match.range.first - 20).coerceAtLeast(0), match.range.first)
            !NON_TRANSACTION_AMOUNT_PREFIX.containsMatchIn(before)
        }

    private fun directionNearAmount(body: String, amountStart: Int): TransactionType? {
        fun nearest(words: List<String>): Int =
            words.maxOfOrNull { body.lastIndexOf(it, startIndex = amountStart) } ?: -1

        val income = nearest(INCOME_KEYWORDS)
        val expense = nearest(EXPENSE_KEYWORDS)
        if (income < 0 && expense < 0) {
            // 少数银行把交易动词放在金额后面：兼容现有抓取能力，
            // 但收支同时出现且无法靠近金额判别时，宁可跳过而非猜测。
            val hasIncome = INCOME_KEYWORDS.any { body.contains(it) }
            val hasExpense = EXPENSE_KEYWORDS.any { body.contains(it) }
            return when {
                hasIncome && !hasExpense -> TransactionType.INCOME
                hasExpense && !hasIncome -> TransactionType.EXPENSE
                else -> null
            }
        }
        // 兼容旧规则：短信仅包含单一方向时，仍按原方向自动入库。
        if (income < 0) return TransactionType.EXPENSE
        if (expense < 0) return TransactionType.INCOME
        // 两种方向同时出现，按当前金额附近最后一项有效动词判断；
        // 避免整条短信中任何一个“收入”字眼都覆盖实际消费。
        if (income == expense) return null
        return if (income > expense) TransactionType.INCOME else TransactionType.EXPENSE
    }
}
