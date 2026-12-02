package com.bookkeeping.app.notification.accessibility

/**
 * Why a page produced no payment card.
 *
 * This is a diagnostic record only: it is produced by the same code path that
 * decides the cards, so it can never disagree with the decision. Every field
 * copies a value the parser already computed; nothing here is re-derived with
 * a second copy of the rules.
 */
data class PaymentCardTrace(
    val packageSupported: Boolean,
    val visibleLines: Int,
    val billListPage: Boolean,
    val amountLines: Int,
    val usableGeometryLines: Int,
    val geometriesUsable: Boolean,
    val groupCount: Int,
    val groupOutcomes: List<GroupOutcome>,
    val cardsAfterConsolidation: Int,
) {
    /**
     * [text] is the group's visible text (kept to 60 chars so one noisy OCR
     * block cannot dominate the log), [amounts] is the number of usable amounts
     * the group offered, and [outcome] is one of the [PaymentCardReject] codes.
     */
    data class GroupOutcome(
        val text: String,
        val amounts: Int,
        val outcome: String,
    )

    /** One compact line for the diagnostic log; never longer than [MAX_SUMMARY_LENGTH]. */
    fun summarize(): String {
        val head = when {
            !packageSupported -> "reject=${PaymentCardReject.UNSUPPORTED_PACKAGE}"
            visibleLines == 0 -> "reject=${PaymentCardReject.NO_VISIBLE_TEXT}"
            billListPage ->
                "reject=${PaymentCardReject.BILL_LIST_PAGE} lines=$visibleLines " +
                    "amountLines=$amountLines usableGeom=$usableGeometryLines"
            else ->
                "reject=per_group lines=$visibleLines amountLines=$amountLines usableGeom=$usableGeometryLines " +
                    "geometriesUsable=$geometriesUsable groups=$groupCount cards=$cardsAfterConsolidation"
        }
        val builder = StringBuilder(head)
        var appended = 0
        for (outcome in groupOutcomes.take(MAX_LISTED_OUTCOMES)) {
            val part = " " + render(outcome)
            // Stop before the bound rather than cutting a token in half, and keep
            // room for the "+N more" suffix; the counters still say what was omitted.
            if (builder.length + part.length + MORE_SUFFIX_RESERVE > MAX_SUMMARY_LENGTH) break
            builder.append(part)
            appended++
        }
        val omitted = groupOutcomes.size - appended
        if (omitted > 0) builder.append(" +").append(omitted).append(" more")
        val summary = builder.toString()
        return if (summary.length <= MAX_SUMMARY_LENGTH) summary else summary.take(MAX_SUMMARY_LENGTH)
    }

    private fun render(outcome: GroupOutcome): String {
        val amounts = if (outcome.amounts > 0) "(${outcome.amounts})" else ""
        val text = outcome.text.take(MAX_OUTCOME_TEXT_LENGTH)
        return "${outcome.outcome}$amounts「$text」"
    }

    companion object {
        /** Hard bound for [summarize]; the diagnostic raw text budget is 4000 chars. */
        const val MAX_SUMMARY_LENGTH = 500
        const val MAX_LISTED_OUTCOMES = 6
        const val MAX_OUTCOME_TEXT_LENGTH = 24
        /** [GroupOutcome.text] bound, kept wider than the summary rendering. */
        const val MAX_GROUP_TEXT_LENGTH = 60
        /** Room kept for " +N more" so the omission counter is never cut off. */
        private const val MORE_SUFFIX_RESERVE = 16
    }
}

/**
 * The terminal outcome of one rejection check. Each value answers "which rule
 * stopped this page" without opening the source.
 *
 * `classify_null` carries a sub-reason after ':' because [PaymentCardDetector]
 * drops a group at four different points inside classification and "classify
 * returned null" alone would not tell them apart.
 */
object PaymentCardReject {
    const val OK = "ok"
    const val UNSUPPORTED_PACKAGE = "unsupported_package"
    const val NO_VISIBLE_TEXT = "no_visible_text"
    const val BILL_LIST_PAGE = "bill_list_page"
    const val AMBIGUOUS_MULTI_AMOUNT = "ambiguous_multi_amount"
    const val SENSITIVE_MARKER = "sensitive_marker"
    const val NEGATIVE_PAYMENT = "negative_payment"
    const val GROUP_COLLECTION = "group_collection"
    const val SUMMARY_GROUP = "summary_group"
    const val CLASSIFY_NULL = "classify_null"
    const val AMOUNT_NULL = "amount_null"
    const val AMOUNT_NOT_POSITIVE = "amount_not_positive"
    const val BILL_WITHOUT_MERCHANT = "bill_without_merchant"
    const val DROPPED_BY_CONSOLIDATION = "dropped_by_consolidation"
    /** Recovered via page-level payment context after geometry split the status line away. */
    const val PAGE_CONTEXT_PAYMENT = "page_context_payment"

    /** A failed payment marker on the row; [PaymentCardDetector.classify] returns null. */
    const val CLASSIFY_NULL_FAILURE_MARKER = "$CLASSIFY_NULL:failure_marker"
    /** Weak "已支付" without a merchant/order/payment-method field. */
    const val CLASSIFY_NULL_PAYMENT_WITHOUT_CONTEXT = "$CLASSIFY_NULL:payment_without_context"
    /** No "账单/交易记录/..." marker anywhere on the page. */
    const val CLASSIFY_NULL_BILL_PAGE_MARKER_MISSING = "$CLASSIFY_NULL:bill_page_marker_missing"
    /** Bill page marker present, but no order id, merchant, payment method or time. */
    const val CLASSIFY_NULL_NO_EVIDENCE = "$CLASSIFY_NULL:no_evidence"
}
