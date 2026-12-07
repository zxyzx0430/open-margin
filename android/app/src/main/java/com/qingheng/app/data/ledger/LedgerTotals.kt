package com.qingheng.app.data.ledger

import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType

/**
 * The one "does this row count toward the ledger totals?" rule.
 *
 * The bill list, its day headers, the category sheet and the export preview all
 * call this predicate instead of re-implementing the status/currency checks.
 * `duplicateOfId` is local-only, so rows linked to a duplicate never enter a
 * total even when the stored review status has not caught up yet.
 */
internal fun TransactionEntity.isLedgerTotalsCandidate(): Boolean =
    currency == "CNY" &&
        !syncDeleted &&
        duplicateOfId == null &&
        remoteReviewStatus !in ReviewStatus.NOT_COUNTED_IN_LEDGER_TOTALS

/**
 * The two figures the bill page shows. Expenses in the TRANSFER category are
 * excluded from [expenseCents] because they are movements, not spending; income
 * keeps every counted row, matching the existing header card.
 */
internal data class LedgerTotals(
    val expenseCents: Long = 0L,
    val incomeCents: Long = 0L,
) {
    /** Expense plus income, used by the export preview's single "合计" figure. */
    val grossCents: Long get() = expenseCents + incomeCents

    /** Income minus expense, matching the bill page's "结余" metric. */
    val balanceCents: Long get() = incomeCents - expenseCents
}

/**
 * Sums [this] with the same rule the bill page uses. Callers that need both
 * figures must use this function; a second implementation is how the ledger
 * header and the export preview drift apart.
 */
internal fun Iterable<TransactionEntity>.ledgerTotals(): LedgerTotals {
    var expense = 0L
    var income = 0L
    for (transaction in this) {
        if (!transaction.isLedgerTotalsCandidate()) continue
        when (transaction.type) {
            TransactionType.EXPENSE.name ->
                if (transaction.category != TransactionCategory.TRANSFER.name) {
                    expense += transaction.amountCents
                }
            TransactionType.INCOME.name -> income += transaction.amountCents
        }
    }
    return LedgerTotals(expenseCents = expense, incomeCents = income)
}
