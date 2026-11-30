package com.bookkeeping.app.notification

import com.bookkeeping.app.data.MoneyAmount

/** Source adapters establish meaning; the shared domain does not infer a status from missing evidence. */
object TransactionSemantics {
    const val MAX_CENTS = 100_000_000_000L
    fun validCents(amount: Long?): Boolean = amount != null && amount in 1..MAX_CENTS
    fun direction(value: String): ClassificationDirection =
        ClassificationDirection.entries.firstOrNull { it.name == value } ?: ClassificationDirection.NEUTRAL
    fun status(value: String): ClassificationStatus =
        ClassificationStatus.entries.firstOrNull { it.name == value } ?: ClassificationStatus.UNKNOWN
    val nonFinal = setOf(ClassificationStatus.PENDING, ClassificationStatus.CREATED,
        ClassificationStatus.CANCELLED, ClassificationStatus.FAILED)
    fun isNonFinal(value: String) = status(value) in nonFinal
    fun isSettled(value: String) = status(value) == ClassificationStatus.COMPLETED
    fun validMovement(amount: Long?, direction: ClassificationDirection): Boolean =
        validCents(amount) && direction != ClassificationDirection.NEUTRAL
}

enum class ReceiptAmountRole { GROSS, DISCOUNT, PAID, RECEIVED, BALANCE, ORIGINAL_PAYMENT, REFUNDED }

/** A labelled monetary role, not a new transaction by itself. */
data class ReceiptAmountField(val role: ReceiptAmountRole, val cents: Long) {
    companion object {
        private val labels = mapOf(
            "商品原价" to ReceiptAmountRole.GROSS, "订单原价" to ReceiptAmountRole.GROSS,
            "原价" to ReceiptAmountRole.GROSS, "原票价" to ReceiptAmountRole.GROSS, "商品金额" to ReceiptAmountRole.GROSS,
            "优惠金额" to ReceiptAmountRole.DISCOUNT, "优惠" to ReceiptAmountRole.DISCOUNT,
            "折扣金额" to ReceiptAmountRole.DISCOUNT, "优惠券抵扣" to ReceiptAmountRole.DISCOUNT,
            "优惠抵扣" to ReceiptAmountRole.DISCOUNT, "立减金额" to ReceiptAmountRole.DISCOUNT,
            "抵扣金额" to ReceiptAmountRole.DISCOUNT, "店铺立减" to ReceiptAmountRole.DISCOUNT, "商家立减" to ReceiptAmountRole.DISCOUNT,
            "实付金额" to ReceiptAmountRole.PAID, "实付款" to ReceiptAmountRole.PAID, "实付" to ReceiptAmountRole.PAID,
            "实际支付" to ReceiptAmountRole.PAID, "实际扣款" to ReceiptAmountRole.PAID,
            "实扣金额" to ReceiptAmountRole.PAID, "实际付款" to ReceiptAmountRole.PAID,
            "实际支付金额" to ReceiptAmountRole.PAID, "实付合计" to ReceiptAmountRole.PAID,
            "实收金额" to ReceiptAmountRole.RECEIVED, "实收" to ReceiptAmountRole.RECEIVED,
            "实际到账" to ReceiptAmountRole.RECEIVED, "实际到账金额" to ReceiptAmountRole.RECEIVED,
            "账户余额" to ReceiptAmountRole.BALANCE, "可用余额" to ReceiptAmountRole.BALANCE,
            "支付后余额" to ReceiptAmountRole.BALANCE, "余额" to ReceiptAmountRole.BALANCE,
            "应付金额" to ReceiptAmountRole.GROSS, "应付" to ReceiptAmountRole.GROSS,
            "订单金额" to ReceiptAmountRole.GROSS, "订单应付" to ReceiptAmountRole.GROSS,
            "原订单实付" to ReceiptAmountRole.ORIGINAL_PAYMENT, "原支付金额" to ReceiptAmountRole.ORIGINAL_PAYMENT,
            "原订单实付金额" to ReceiptAmountRole.ORIGINAL_PAYMENT, "原实付金额" to ReceiptAmountRole.ORIGINAL_PAYMENT,
            "原实际付款" to ReceiptAmountRole.ORIGINAL_PAYMENT,
            "退款金额" to ReceiptAmountRole.REFUNDED, "实际退款" to ReceiptAmountRole.REFUNDED,
        )
        // Bounded compositional labels, not merchant-specific dictionaries.
        // The field must terminate in a currency value; ordinary prose is not a receipt row.
        private val roleShapes = listOf(
            Regex("(?:商品|订单|店铺|商家|票|服务|费用)(?:原价|原票价|合计|总额|总价|应付|金额)(?:金额)?") to ReceiptAmountRole.GROSS,
            Regex("(?:商品|订单|店铺|商家|平台|会员|乘车|活动|支付|满减|优惠券)?(?:优惠|折扣|立减|抵扣|减免)(?:金额|合计|总额)?") to ReceiptAmountRole.DISCOUNT,
            Regex("(?:实际|实)(?:扣款|支付|付款|付|扣)(?:金额|合计|总额)?") to ReceiptAmountRole.PAID,
            Regex("(?:实际|实)(?:到账|收款|收)(?:金额|合计|总额)?") to ReceiptAmountRole.RECEIVED,
        )
        private val field = Regex("""^([^¥￥\d:：]{1,24})\s*[:：]?\s*([¥￥]?)\s*([0-9,]+(?:\.[0-9]{1,2})?)\s*(元?)$""")
        fun labelRole(line: String): ReceiptAmountRole? {
            val label = line.trim().trimEnd('：', ':').trim()
            val direct = labels[label] ?: roleShapes.firstOrNull { it.first.matches(label) }?.second
            if (direct != null) return direct
            val historical = Regex("^(?:原订单|原交易|原消费|上次|此前|历史|原)(?:的)?(.+)$").matchEntire(label)
            if (historical != null) {
                val tail = historical.groupValues[1]
                val base = labels[tail] ?: roleShapes.firstOrNull { it.first.matches(tail) }?.second
                if (base in setOf(ReceiptAmountRole.PAID, ReceiptAmountRole.RECEIVED, ReceiptAmountRole.REFUNDED))
                    return ReceiptAmountRole.ORIGINAL_PAYMENT
            }
            return null
        }
        // Interpret a terminal label immediately before a monetary token in text channels.
        fun roleBefore(prefix: String): ReceiptAmountRole? {
            val clean = prefix.trimEnd().trimEnd('：', ':').trimEnd()
            return (1..minOf(24, clean.length)).reversed().firstNotNullOfOrNull { labelRole(clean.takeLast(it)) }
        }
        fun isAncillary(role: ReceiptAmountRole?) = role in setOf(
            ReceiptAmountRole.GROSS, ReceiptAmountRole.DISCOUNT, ReceiptAmountRole.BALANCE, ReceiptAmountRole.ORIGINAL_PAYMENT)
        fun isSettled(role: ReceiptAmountRole?) = role in setOf(
            ReceiptAmountRole.PAID, ReceiptAmountRole.RECEIVED, ReceiptAmountRole.REFUNDED)
        fun parse(line: String): ReceiptAmountField? {
            val match = field.matchEntire(line.trim()) ?: return null
            if (match.groupValues[2].isEmpty() && match.groupValues[4].isEmpty()) return null
            val amount = MoneyAmount.groupedCents(match.groupValues[3]) ?: return null
            return ReceiptAmountField(labelRole(match.groupValues[1]) ?: return null, amount)
        }
    }
}
