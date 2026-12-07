package com.qingheng.app.data.tag

import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType

/**
 * Tag selection inside one dimension is a union: a row is kept when it carries
 * at least one selected tag. Other ledger dimensions are still ANDed around
 * this predicate by the caller.
 */
object TagFilterPolicy {
    fun matches(transactionTags: Collection<String>, selectedTags: Set<String>): Boolean {
        if (selectedTags.isEmpty()) return true
        return transactionTags.any { tag ->
            selectedTags.any { selected -> selected.equals(tag, ignoreCase = true) }
        }
    }
}

data class TagSummaryRow(
    val name: String,
    val totalCents: Long,
    val count: Int,
)

/**
 * Monthly per-tag totals. The caller passes the stats page's own row predicate
 * ([com.qingheng.app.ui.screen.stats.StatsTransactionPolicy.matches]) so the
 * tag totals and the category totals can never drift apart; tags are
 * orthogonal to categories, so this aggregation never feeds back into
 * [com.qingheng.app.ui.screen.stats.StatsAggregation].
 *
 * A transaction with several tags contributes its full amount to each tag; the
 * card must say so or the rows would look like they should add up to the total.
 */
object TagSummaryPolicy {
    /** Tag identity inside one summary: trimmed, case-insensitive. */
    fun tagKey(name: String): String = name.trim().lowercase()

    fun summarize(
        transactions: List<TransactionEntity>,
        type: TransactionType,
        tagNamesByTransaction: Map<Long, Collection<String>>,
        isCounted: (TransactionEntity, TransactionType) -> Boolean,
    ): List<TagSummaryRow> {
        data class Accumulator(var displayName: String, var totalCents: Long, var count: Int)

        val byTag = linkedMapOf<String, Accumulator>()
        for (transaction in transactions) {
            if (!isCounted(transaction, type)) continue
            val names = tagNamesByTransaction[transaction.id].orEmpty()
            val seen = mutableSetOf<String>()
            for (rawName in names) {
                val name = rawName.trim()
                if (name.isEmpty()) continue
                val key = tagKey(name)
                if (!seen.add(key)) continue
                val accumulator = byTag.getOrPut(key) { Accumulator(name, 0L, 0) }
                accumulator.totalCents += transaction.amountCents
                accumulator.count += 1
            }
        }
        return byTag.values
            .map { TagSummaryRow(it.displayName, it.totalCents, it.count) }
            .sortedWith(compareByDescending<TagSummaryRow> { it.totalCents }.thenBy { it.name.lowercase() })
    }

    /**
     * The rows behind one summary row. Uses the same [tagKey] and [isCounted]
     * predicate as [summarize], so the dialog's "N 笔 / ¥X" can never disagree
     * with the number printed on the legend row it was opened from.
     */
    fun transactionsForTag(
        transactions: List<TransactionEntity>,
        type: TransactionType,
        tagNamesByTransaction: Map<Long, Collection<String>>,
        tagName: String,
        isCounted: (TransactionEntity, TransactionType) -> Boolean,
    ): List<TransactionEntity> {
        val key = tagKey(tagName)
        return transactions.filter { transaction ->
            isCounted(transaction, type) &&
                tagNamesByTransaction[transaction.id].orEmpty().any { tagKey(it) == key }
        }
    }
}
