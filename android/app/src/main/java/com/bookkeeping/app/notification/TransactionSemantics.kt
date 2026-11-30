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
            "原价" to ReceiptAmountRole.GROSS, "商品金额" to ReceiptAmountRole.GROSS,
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
            "退款金额" to ReceiptAmountRole.REFUNDED, "实际退款" to ReceiptAmountRole.REFUNDED,
        )
        private val field = Regex("^(" + labels.keys.sortedByDescending { it.length }.joinToString("|") +
            """)\s*[:：]?\s*([¥￥]?)\s*([0-9,]+(?:\.[0-9]{1,2})?)\s*(元?)$""")
        fun labelRole(line: String): ReceiptAmountRole? = labels[line.trim().trimEnd('：', ':')]
        fun parse(line: String): ReceiptAmountField? {
            val match = field.matchEntire(line.trim()) ?: return null
            if (match.groupValues[2].isEmpty() && match.groupValues[4].isEmpty()) return null
            val amount = MoneyAmount.cents(match.groupValues[3].replace(",", "")) ?: return null
            return ReceiptAmountField(labels.getValue(match.groupValues[1]), amount)
        }
    }
}
