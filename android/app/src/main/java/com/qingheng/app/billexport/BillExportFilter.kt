package com.qingheng.app.billexport

import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.category.CategoryHierarchy
import com.qingheng.app.data.ledger.LedgerTotals
import com.qingheng.app.data.ledger.ledgerTotals
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.tag.TagFilterPolicy
import com.qingheng.app.ui.screen.stats.AccountNormalization
import java.util.Locale

internal enum class BillExportFormat(val mimeType: String) {
    CSV("text/csv"),
    XLSX("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
}

/** Snapshot read once when the export sheet opens; the actual export re-reads it. */
internal data class BillExportSnapshot(
    val transactions: List<TransactionEntity>,
    val tagsByTransaction: Map<Long, List<String>>,
    val categories: List<CategoryDefinition>,
) {
    val merchantOptions: List<String>
        get() = transactions.asSequence()
            .map { it.merchant.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .toList()

    val accountOptions: List<String>
        get() = transactions.asSequence()
            .map { AccountNormalization.effectiveAccount(it) }
            .distinct()
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .toList()

    val tagOptions: List<String>
        get() = tagsByTransaction.values.asSequence()
            .flatten()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .toList()
}

/**
 * Scope selected before an export. Every dimension is optional; an empty set
 * means "no constraint" except [reviewStatuses], where an empty set means the
 * caller deselected every status and therefore matches nothing. The export
 * sheet no longer exposes review status: by default every status is exported.
 *
 * Matching reuses the ledger's own predicates:
 * - categories: [CategoryHierarchy.filterKeysForAll] (a parent covers its
 *   whole branch, including children added after the selection);
 * - tags: [TagFilterPolicy.matches] (union of the selected tags);
 * - accounts: [AccountNormalization.matchesFilter] (same normalization the
 *   stats screen and ledger account filter use).
 */
internal data class BillExportFilter(
    val startMs: Long? = null,
    val endMs: Long? = null,
    val merchants: Set<String> = emptySet(),
    val categoryKeys: Set<String> = emptySet(),
    val tagNames: Set<String> = emptySet(),
    val accounts: Set<String> = emptySet(),
    val reviewStatuses: Set<String> = ALL_REVIEW_STATUSES,
    val minAmountCents: Long? = null,
    val maxAmountCents: Long? = null,
) {
    companion object {
        /**
         * 导出默认包含全部审核状态：面板已不提供状态筛选，导出不再替用户
         * 丢掉 excluded / duplicate 等行。合计仍由 ledgerTotals() 的状态口径
         * 决定，两者互不替代。
         */
        val ALL_REVIEW_STATUSES: Set<String> = ReviewStatus.STORED
    }
}

internal data class BillExportSummary(
    val count: Int,
    val totals: LedgerTotals,
)

internal data class BillExportSelection(
    val transactions: List<TransactionEntity>,
    val records: List<BillExport.Record>,
    val totals: LedgerTotals,
) {
    val count: Int get() = records.size
}

internal data class BillExportRequest(
    val filter: BillExportFilter,
    val format: BillExportFormat,
    val fields: Set<BillExportField>,
)

internal fun BillExportFilter.matches(
    transaction: TransactionEntity,
    transactionTags: Collection<String>,
    categories: List<CategoryDefinition>,
): Boolean = matchesExpanded(
    transaction,
    transactionTags,
    CategoryHierarchy.filterKeysForAll(categories, categoryKeys),
)

/** Same predicate with the category branch already expanded once per query. */
private fun BillExportFilter.matchesExpanded(
    transaction: TransactionEntity,
    transactionTags: Collection<String>,
    expandedCategoryKeys: Set<String>?,
): Boolean {
    if (transaction.syncDeleted) return false
    if (startMs != null && transaction.timestamp < startMs) return false
    if (endMs != null && transaction.timestamp >= endMs) return false
    if (merchants.isNotEmpty()) {
        val merchant = transaction.merchant.trim()
        if (merchants.none { it.trim().equals(merchant, ignoreCase = true) }) return false
    }
    if (expandedCategoryKeys != null && transaction.category !in expandedCategoryKeys) return false
    if (!TagFilterPolicy.matches(transactionTags, tagNames)) return false
    if (accounts.isNotEmpty() &&
        accounts.none { AccountNormalization.matchesFilter(transaction, it) }
    ) {
        return false
    }
    if (transaction.remoteReviewStatus !in reviewStatuses) return false
    if (minAmountCents != null && transaction.amountCents < minAmountCents) return false
    if (maxAmountCents != null && transaction.amountCents > maxAmountCents) return false
    return true
}

internal fun BillExportFilter.filtered(snapshot: BillExportSnapshot): List<TransactionEntity> {
    val expandedCategoryKeys = CategoryHierarchy.filterKeysForAll(snapshot.categories, categoryKeys)
    return snapshot.transactions.filter { transaction ->
        matchesExpanded(
            transaction,
            snapshot.tagsByTransaction[transaction.id].orEmpty(),
            expandedCategoryKeys,
        )
    }
}

internal fun BillExportFilter.summarize(snapshot: BillExportSnapshot): BillExportSummary {
    val rows = filtered(snapshot)
    return BillExportSummary(count = rows.size, totals = rows.ledgerTotals())
}

internal fun BillExportFilter.select(snapshot: BillExportSnapshot): BillExportSelection {
    val rows = filtered(snapshot)
    val categoryById = snapshot.categories.associateBy { it.id }
    val records = rows.map { transaction ->
        val definition = categoryById[transaction.category]
        BillExport.Record(
            timestampMs = transaction.timestamp,
            type = transaction.type,
            amountCents = transaction.amountCents,
            category = transaction.category,
            merchant = transaction.merchant,
            account = transaction.account,
            source = transaction.source,
            note = transaction.note,
            tags = snapshot.tagsByTransaction[transaction.id].orEmpty(),
            parentCategory = definition?.parentId?.let(categoryById::get)?.name,
            reviewStatus = transaction.remoteReviewStatus,
            currency = transaction.currency,
            id = transaction.id,
        )
    }
    return BillExportSelection(rows, records, rows.ledgerTotals())
}
