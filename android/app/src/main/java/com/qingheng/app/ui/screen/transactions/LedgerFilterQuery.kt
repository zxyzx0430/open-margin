package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.data.local.entity.TransactionType
import java.util.TimeZone

/**
 * The one predicate set behind the ledger list. Built from the filter state
 * and handed to [com.qingheng.app.data.local.dao.TransactionDao.observeFiltered];
 * the list never runs a second, separate query.
 */
internal data class LedgerQuerySpec(
    val query: String,
    val type: String?,
    /**
     * Accepted category keys. A parent selection expands to the parent plus
     * its children in the ViewModel, so this is a set rather than one enum.
     * Empty means the category dimension is not filtered.
     */
    val categories: List<String>,
    /** Already LIKE-escaped; see [escapeLikePattern]. */
    val merchantQuery: String,
    val startMs: Long?,
    val endMs: Long?,
) {
    /** True when no dimension constrains the list: the full ledger is shown. */
    val isUnfiltered: Boolean
        get() = query.isBlank() && type == null && categories.isEmpty() &&
            merchantQuery.isBlank() && startMs == null && endMs == null
}

/**
 * Builds the DAO predicates for the ledger list.
 *
 * The custom date range and the month/year period are intersected, so a
 * stats drill-down period and an explicit range can be active together.
 * Amount-looking search text stays out of SQL (the caller filters amounts in
 * memory), exactly like the existing search path. The merchant dimension is a
 * contains match, the same rule the search box already uses for merchant
 * names; a blank dimension adds no predicate. The merchant text is LIKE-escaped
 * so `%` and `_` are literal characters, matching the in-memory
 * [LedgerFilter.matchesMerchant] used when an amount search is active.
 */
internal fun ledgerQuerySpec(
    searchQuery: String,
    type: TransactionType?,
    categoryKeys: Set<String>?,
    merchantQuery: String?,
    periodRange: Pair<Long, Long>?,
    dateRange: LedgerDateRange?,
    zone: TimeZone = TimeZone.getDefault(),
): LedgerQuerySpec {
    val amountQuery = LedgerFilter.parseAmountCents(searchQuery)
    val range = LedgerDateRangePolicy.intersect(
        period = periodRange,
        custom = LedgerDateRangePolicy.rangeMs(dateRange, zone),
    )
    return LedgerQuerySpec(
        query = if (amountQuery != null) "" else searchQuery,
        type = type?.name,
        // Sorted so the SQL binding and any test assertion are deterministic.
        categories = categoryKeys?.sorted().orEmpty(),
        merchantQuery = escapeLikePattern(merchantQuery?.trim().orEmpty()),
        startMs = range.first,
        endMs = range.second,
    )
}

/**
 * Escapes SQL LIKE wildcards so the bound pattern is a literal substring,
 * consistent with the in-memory `String.contains` match. The DAO predicate
 * declares `ESCAPE '\'`; the backslash itself is escaped first so it stays
 * literal too.
 */
internal fun escapeLikePattern(value: String): String = value
    .replace("\\", "\\\\")
    .replace("%", "\\%")
    .replace("_", "\\_")
