package com.qingheng.app.ui.screen.transactions

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qingheng.app.data.budget.BudgetMonth
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.category.CategoryHierarchy
import com.qingheng.app.data.diagnostics.TransactionDiagnosticInput
import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.data.local.dao.TransactionDao
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.ledger.ledgerTotals
import com.qingheng.app.data.repository.CaptureMergePolicy
import com.qingheng.app.data.repository.TransactionRepository
import com.qingheng.app.data.settings.SettingsPreferences
import com.qingheng.app.data.tag.TagFilterPolicy
import com.qingheng.app.data.tag.TagNames
import com.qingheng.app.data.tag.TagRepository
import com.qingheng.app.ui.screen.stats.AccountNormalization
import com.qingheng.app.ui.screen.stats.StatsLedgerDrilldown
import com.qingheng.app.ui.screen.transactions.DuplicateCandidate as SaveCandidate
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.util.Calendar
import javax.inject.Inject

enum class LedgerTimeFilter { MONTH, YEAR, ALL }

enum class LedgerLoadState { INITIAL, LOADING, READY }

internal object LedgerFilter {
    fun parseAmountCents(query: String): Long? {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || !trimmed.matches(Regex("""\d{1,9}(\.\d{0,2})?"""))) return null
        return runCatching {
            BigDecimal(trimmed).movePointRight(2).longValueExact()
        }.getOrNull()
    }

    fun matches(
        transaction: TransactionEntity,
        query: String,
        type: TransactionType?,
        categoryKeys: Set<String>?,
        startMs: Long?,
        endMs: Long?,
        account: String? = null,
        merchantQuery: String? = null,
        transactionTags: Collection<String> = emptyList(),
        selectedTags: Set<String> = emptySet(),
    ): Boolean {
        if (type != null && transaction.type != type.name) return false
        if (categoryKeys != null && transaction.category !in categoryKeys) return false
        if (!AccountNormalization.matchesFilter(transaction, account)) return false
        if (!matchesMerchant(transaction, merchantQuery)) return false
        if (!TagFilterPolicy.matches(transactionTags, selectedTags)) return false
        if (startMs != null && transaction.timestamp < startMs) return false
        if (endMs != null && transaction.timestamp >= endMs) return false
        val q = query.trim()
        if (q.isEmpty()) return true
        val amount = parseAmountCents(q)
        if (amount != null) {
            val decimals = q.substringAfter('.', "").length
            val amountEnd = when (decimals) {
                0 -> amount + 99L
                1 -> amount + 9L
                else -> amount
            }
            if (transaction.amountCents in amount..amountEnd) return true
        }
        fun contains(value: String) = value.contains(q, ignoreCase = true)
        return contains(transaction.merchant) ||
            contains(transaction.note) ||
            contains(transaction.category) ||
            contains(transaction.source)
    }

    fun matchesDisplayed(
        transaction: TransactionEntity,
        query: String,
        type: TransactionType?,
        categoryKeys: Set<String>?,
        startMs: Long?,
        endMs: Long?,
        account: String? = null,
        merchantQuery: String? = null,
        transactionTags: Collection<String> = emptyList(),
        selectedTags: Set<String> = emptySet(),
    ): Boolean {
        if (type != null && transaction.type != type.name) return false
        if (categoryKeys != null && transaction.category !in categoryKeys) return false
        if (!AccountNormalization.matchesFilter(transaction, account)) return false
        if (!matchesMerchant(transaction, merchantQuery)) return false
        if (!TagFilterPolicy.matches(transactionTags, selectedTags)) return false
        if (startMs != null && transaction.timestamp < startMs) return false
        if (endMs != null && transaction.timestamp >= endMs) return false
        val q = query.trim()
        if (q.isEmpty()) return true
        val amount = parseAmountCents(q)
        if (amount != null) {
            val decimals = q.substringAfter('.', "").length
            val amountEnd = when (decimals) {
                0 -> amount + 99L
                1 -> amount + 9L
                else -> amount
            }
            if (transaction.amountCents in amount..amountEnd) return true
        }
        fun contains(value: String) = value.contains(q, ignoreCase = true)
        return contains(transaction.merchant) ||
            contains(transaction.note) ||
            contains(transaction.category)
    }

    /** Contains match, the same rule the search box already uses for merchant names. */
    private fun matchesMerchant(transaction: TransactionEntity, merchantQuery: String?): Boolean {
        val needle = merchantQuery?.trim().orEmpty()
        return needle.isEmpty() || transaction.merchant.contains(needle, ignoreCase = true)
    }
}

@HiltViewModel
class TransactionViewModel @Inject constructor(
    private val repository: TransactionRepository,
    private val dao: TransactionDao,
    private val settings: SettingsPreferences,
    private val tagRepository: TagRepository,
    @ApplicationContext appContext: Context,
) : ViewModel() {

    /** Catalog hierarchy: a parent filter has to reach the same children the stats donut shows. */
    private val catalogCategories = CategoryCatalog.get(appContext).categories

    /**
     * Last transaction write that failed. The UI shows it as a modal prompt:
     * a write must never look like it succeeded just because a sheet already
     * closed or the in-memory list already stopped showing the row.
     */
    private val _writeFailure = MutableStateFlow<String?>(null)
    val writeFailure: StateFlow<String?> = _writeFailure

    fun clearWriteFailure() {
        _writeFailure.value = null
    }

    private fun launchWrite(failureMessage: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _writeFailure.value = failureMessage
            }
        }
    }

    data class DuplicateCandidate(
        val candidate: TransactionEntity,
        val original: TransactionEntity?,
    )

    private data class PeriodState(
        val time: LedgerTimeFilter,
        val month: String,
        val year: Int,
    )

    private data class FilterState(
        val type: TransactionType?,
        /** Selected catalog key (parent or child), kept for the filter chip label. */
        val category: String?,
        /** Exact keys matched by [category]; a parent expands to its children. */
        val categoryKeys: Set<String>?,
        val account: String?,
        val period: PeriodState,
        val merchant: String?,
        val dateRange: LedgerDateRange?,
        /** Selected tag names; multiple tags match any one of them (union). */
        val tags: Set<String>,
    )

    /** Half-open local-time bounds that the ledger list, totals and category sheet share. */
    private data class RangeState(val startMs: Long?, val endMs: Long?) {
        fun contains(timestampMs: Long): Boolean =
            (startMs == null || timestampMs >= startMs) &&
                (endMs == null || timestampMs < endMs)
    }

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _typeFilter = MutableStateFlow<TransactionType?>(null)
    val typeFilter: StateFlow<TransactionType?> = _typeFilter

    private val _categoryFilter = MutableStateFlow<String?>(null)
    val categoryFilter: StateFlow<String?> = _categoryFilter

    private val _accountFilter = MutableStateFlow<String?>(null)
    val accountFilter: StateFlow<String?> = _accountFilter

    /** Contains match, same rule the search box uses for merchant names. */
    private val _merchantFilter = MutableStateFlow<String?>(null)
    val merchantFilter: StateFlow<String?> = _merchantFilter

    /** Custom local-day range; independent of the month/year period and intersected with it. */
    private val _dateRangeFilter = MutableStateFlow<LedgerDateRange?>(null)
    internal val dateRangeFilter: StateFlow<LedgerDateRange?> = _dateRangeFilter

    private val _tagFilters = MutableStateFlow<Set<String>>(emptySet())
    val tagFilters: StateFlow<Set<String>> = _tagFilters

    val activeTagNames: StateFlow<List<String>> = tagRepository.observeActiveTags()
        .map { tags -> tags.map { it.name } }
        .onEach { names -> pruneTagFilters(names) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), emptyList())

    /** Tag rows with usage/icon: the add/edit icon grids need order and delete counts. */
    val activeTags: StateFlow<List<TagUsageRow>> = tagRepository.observeActiveWithUsage()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), emptyList())

    /**
     * One live link snapshot for the whole ledger. Keyed by transaction id so the
     * list and the detail sheet can answer "which tags does this row carry?"
     * without issuing a query per row.
     */
    val tagNamesByTransaction: StateFlow<Map<Long, Set<String>>> = tagRepository.observeLinks()
        .map { links ->
            links.groupBy({ it.transactionId }, { it.name })
                .mapValues { (_, names) -> names.toSet() }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), emptyMap())

    private val _timeFilter = MutableStateFlow(LedgerTimeFilter.ALL)
    val timeFilter: StateFlow<LedgerTimeFilter> = _timeFilter

    private val _selectedMonth = MutableStateFlow(BudgetMonth.currentKey())
    val selectedMonth: StateFlow<String> = _selectedMonth

    private val _selectedYear = MutableStateFlow(Calendar.getInstance().get(Calendar.YEAR))
    val selectedYear: StateFlow<Int> = _selectedYear

    private val periodState: StateFlow<PeriodState> =
        combine(_timeFilter, _selectedMonth, _selectedYear) { time, month, year ->
            PeriodState(time, month, year)
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            PeriodState(LedgerTimeFilter.ALL, BudgetMonth.currentKey(), Calendar.getInstance().get(Calendar.YEAR)),
        )

    /**
     * Selected catalog key plus the exact keys to match. Combining with the
     * catalog here (not only at selection time) keeps an active parent filter
     * correct when the user adds/moves a child in the category manager.
     */
    private val categorySelection: Flow<Pair<String?, Set<String>?>> =
        combine(_categoryFilter, catalogCategories) { selected, categories ->
            selected to CategoryHierarchy.filterKeysFor(categories, selected)
        }.distinctUntilChanged()

    private val filterState: StateFlow<FilterState> = combine(
        _typeFilter, categorySelection, _accountFilter, _merchantFilter,
        combine(periodState, _dateRangeFilter, _tagFilters) { period, dateRange, tags ->
            Triple(period, dateRange, tags)
        },
    ) { type, category, account, merchant, rest ->
        FilterState(
            type,
            category.first,
            category.second,
            account,
            rest.first,
            merchant,
            rest.second,
            rest.third,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        FilterState(
            type = null,
            category = null,
            categoryKeys = null,
            account = null,
            period = PeriodState(LedgerTimeFilter.ALL, BudgetMonth.currentKey(), Calendar.getInstance().get(Calendar.YEAR)),
            merchant = null,
            dateRange = null,
            tags = emptySet(),
        ),
    )

    private val rangeState: StateFlow<RangeState> =
        combine(periodState, _dateRangeFilter) { period, dateRange ->
            val range = LedgerDateRangePolicy.intersect(
                period = periodRange(period),
                custom = LedgerDateRangePolicy.rangeMs(dateRange),
            )
            RangeState(range.first, range.second)
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            RangeState(null, null),
        )

    private val _ledgerLoadState = MutableStateFlow(LedgerLoadState.INITIAL)
    val ledgerLoadState: StateFlow<LedgerLoadState> = _ledgerLoadState

    // Kept for callers that only need the raw list (duplicate originals, calendar).
    val allTransactions: StateFlow<List<TransactionEntity>> = repository.observeUiTransactions()
        .onStart { if (_ledgerLoadState.value != LedgerLoadState.READY) _ledgerLoadState.value = LedgerLoadState.LOADING }
        .onEach { _ledgerLoadState.value = LedgerLoadState.READY }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), emptyList())

    val hasAnyTransactions: StateFlow<Boolean> = allTransactions
        .map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), false)

    val periodTransactions: StateFlow<List<TransactionEntity>> =
        combine(allTransactions, rangeState) { all, range ->
            all.filter { transaction ->
                !transaction.syncDeleted && range.contains(transaction.timestamp)
            }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), emptyList())

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val displayedTransactions: StateFlow<List<TransactionEntity>> =
        combine(
            _searchQuery.debounce(220),
            filterState,
            tagNamesByTransaction,
        ) { query, filters, tagNames -> Triple(query, filters, tagNames) }
            .flatMapLatest { (query, filters, tagNames) ->
                val spec = ledgerQuerySpec(
                    searchQuery = query,
                    type = filters.type,
                    categoryKeys = filters.categoryKeys,
                    merchantQuery = filters.merchant,
                    periodRange = periodRange(filters.period),
                    dateRange = filters.dateRange,
                )
                dao.observeFiltered(
                    query = spec.query,
                    type = spec.type,
                    // Room needs a non-empty list even when the dimension is off.
                    categories = spec.categories.ifEmpty { listOf("") },
                    filterByCategory = if (spec.categories.isEmpty()) 0 else 1,
                    merchantQuery = spec.merchantQuery,
                    startMs = spec.startMs,
                    endMs = spec.endMs,
                ).map { list ->
                    val visible = list.filter {
                        !CaptureMergePolicy.isAutoMergedDuplicate(it) &&
                            AccountNormalization.matchesFilter(it, filters.account) &&
                            TagFilterPolicy.matches(
                                tagNames[it.id].orEmpty(),
                                filters.tags,
                            )
                    }
                    if (LedgerFilter.parseAmountCents(query) != null) {
                        visible.filter {
                            LedgerFilter.matches(
                                it,
                                query,
                                filters.type,
                                filters.categoryKeys,
                                spec.startMs,
                                spec.endMs,
                                filters.account,
                                filters.merchant,
                                transactionTags = tagNames[it.id].orEmpty(),
                                selectedTags = filters.tags,
                            )
                        }
                    } else {
                        visible
                    }
                }
            }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), emptyList())

    val duplicateCandidates: StateFlow<List<DuplicateCandidate>> =
        combine(
            repository.observeDuplicateCandidates(),
            allTransactions,
        ) { candidates, all ->
            val byId = all.associateBy { it.id }
            candidates
                .filter { CaptureMergePolicy.needsManualReview(it) }
                .map { candidate ->
                    DuplicateCandidate(
                        candidate = candidate,
                        original = candidate.duplicateOfId?.let(byId::get),
                    )
                }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), emptyList())

    val periodExpenseCents: StateFlow<Long> = periodTransactions
        .map { list -> list.ledgerTotals().expenseCents }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), 0L)

    val periodIncomeCents: StateFlow<Long> = periodTransactions
        .map { list -> list.ledgerTotals().incomeCents }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), 0L)

    internal val ledgerReviewRows: StateFlow<List<DuplicateCandidate>> = allTransactions.map { all ->
        val byId = all.associateBy { it.id }
        all.filter { CaptureMergePolicy.needsManualReview(it) }
            .map { DuplicateCandidate(candidate = it, original = it.duplicateOfId?.let(byId::get)) }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), emptyList())

    private fun presentRows(rows: List<TransactionEntity>, tags: Map<Long, Set<String>>): LedgerRows {
        val format = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        return LedgerRows(
            rows,
            rows.groupBy { format.format(java.util.Date(it.timestamp)) }.entries.toList(),
            rows.associate { transaction ->
                transaction.id to LedgerRowUiModel.from(
                    transaction,
                    time.format(java.util.Date(transaction.timestamp)),
                    tags[transaction.id].orEmpty().toList(),
                )
            },
        )
    }

    internal val groupedLedgerRows: StateFlow<LedgerRows> =
        combine(displayedTransactions, tagNamesByTransaction) { rows, tags -> presentRows(rows, tags) }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), LedgerRows())

    // Read the same Room stream, but never consume or modify the main tab's search/chips.
    internal fun drilldownRows(request: StatsLedgerDrilldown, query: String): Flow<LedgerRows> =
        combine(repository.observeUiTransactions(), catalogCategories, tagNamesByTransaction) { all, catalog, tags ->
            val rows = request.rowsFrom(all, catalog)
            val visible = if (query.isBlank()) rows else rows.filter {
                LedgerFilter.matches(it, query, null, null, null, null)
            }
            presentRows(visible, tags)
        }.flowOn(Dispatchers.Default)

    // Coherent data snapshot: totals derive from the exact same period list.
    // Keep raw flows for other callers, but the ledger doesn't observe them individually.
    internal val ledgerUiState: StateFlow<LedgerUiState> = combine(
        groupedLedgerRows, periodTransactions, allTransactions, ledgerLoadState, ledgerReviewRows,
    ) { rows, period, all, load, reviews ->
        val totals = period.ledgerTotals()
        LedgerUiState(
            rows, period, all, load, reviews,
            totals.expenseCents,
            totals.incomeCents,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), LedgerUiState())

    internal val ledgerFilterUiState: StateFlow<LedgerFilterUiState> = combine(
        searchQuery, typeFilter, categoryFilter, accountFilter,
        combine(
            combine(merchantFilter, dateRangeFilter) { merchant, dateRange ->
                merchant to dateRange
            },
            combine(timeFilter, selectedMonth, tagFilters) { time, month, tags ->
                Triple(time, month, tags)
            },
        ) { merchantAndDateRange, timeMonthAndTags ->
            LedgerSecondaryFilterUiState(
                merchant = merchantAndDateRange.first,
                dateRange = merchantAndDateRange.second,
                time = timeMonthAndTags.first,
                month = timeMonthAndTags.second,
                tags = timeMonthAndTags.third,
            )
        },
    ) { query, type, category, account, secondary ->
        LedgerFilterUiState(
            query = query,
            type = type,
            category = category,
            account = account,
            merchant = secondary.merchant,
            dateRange = secondary.dateRange,
            time = secondary.time,
            month = secondary.month,
            tags = secondary.tags,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), LedgerFilterUiState())

    suspend fun freshRuleHistory(): List<TransactionEntity> = repository.observeAll().first()

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setTypeFilter(type: TransactionType?) {
        _typeFilter.value = type
    }

    fun setCategoryFilter(categoryKey: String?) {
        _categoryFilter.value = categoryKey
    }

    fun setAccountFilter(account: String?) {
        _accountFilter.value = account?.trim()?.let { AccountNormalization.normalize(it) }
    }

    fun setMerchantFilter(merchant: String?) {
        _merchantFilter.value = merchant?.trim()?.takeUnless { it.isEmpty() }
    }

    /** Stores the range in chronological order; an empty range clears the dimension. */
    internal fun setDateRangeFilter(range: LedgerDateRange?) {
        _dateRangeFilter.value = range?.takeUnless { it.isEmpty }?.normalized()
    }

    /** Toggles one tag inside the multi-select tag dimension. */
    fun toggleTagFilter(tagName: String) {
        val name = tagName.trim()
        if (name.isEmpty()) return
        val current = _tagFilters.value
        _tagFilters.value = if (current.any { it.equals(name, ignoreCase = true) }) {
            current.filterNot { it.equals(name, ignoreCase = true) }.toSet()
        } else {
            current + name
        }
    }

    /**
     * Drops selections whose tag no longer exists (deleted or renamed on another
     * screen), otherwise the ledger would keep filtering on an invisible name.
     */
    private fun pruneTagFilters(activeNames: List<String>) {
        val current = _tagFilters.value
        if (current.isEmpty()) return
        val kept = current.filterTo(mutableSetOf()) { selected ->
            activeNames.any { it.equals(selected, ignoreCase = true) }
        }
        if (kept.size != current.size) _tagFilters.value = kept
    }

    fun clearTagFilters() {
        _tagFilters.value = emptySet()
    }

    /** Merchants for the filter sheet, most recently used first. */
    suspend fun recentMerchants(limit: Int = 40): List<String> = repository.recentMerchants(limit)

    fun setTimeFilter(time: LedgerTimeFilter) {
        _timeFilter.value = time
    }

    /** Single-select chips: selecting one dimension clears the other two. */
    fun selectTimeFilterOnly(time: LedgerTimeFilter) {
        _typeFilter.value = null
        _categoryFilter.value = null
        _accountFilter.value = null
        _timeFilter.value = time
    }

    fun selectTypeFilterOnly(type: TransactionType) {
        _categoryFilter.value = null
        _accountFilter.value = null
        _timeFilter.value = LedgerTimeFilter.ALL
        _typeFilter.value = type
    }

    fun selectCategoryFilterOnly(categoryKey: String) {
        _typeFilter.value = null
        _accountFilter.value = null
        _timeFilter.value = LedgerTimeFilter.ALL
        _categoryFilter.value = categoryKey
    }

    fun setMonth(year: Int, month: Int) {
        _selectedYear.value = year
        _selectedMonth.value = BudgetMonth.keyOf(year, month)
        _timeFilter.value = LedgerTimeFilter.MONTH
    }

    fun setYear(year: Int) {
        _selectedYear.value = year
        _timeFilter.value = LedgerTimeFilter.YEAR
    }

    fun clearFilters() {
        _searchQuery.value = ""
        _typeFilter.value = null
        _categoryFilter.value = null
        _accountFilter.value = null
        _merchantFilter.value = null
        _dateRangeFilter.value = null
        _tagFilters.value = emptySet()
        _selectedMonth.value = BudgetMonth.currentKey()
        _selectedYear.value = Calendar.getInstance().get(Calendar.YEAR)
        _timeFilter.value = LedgerTimeFilter.ALL
    }

    /** Show every transaction, used by the explicit “全部” filter chip. */
    fun showAll() {
        _searchQuery.value = ""
        _typeFilter.value = null
        _categoryFilter.value = null
        _accountFilter.value = null
        _merchantFilter.value = null
        _dateRangeFilter.value = null
        _tagFilters.value = emptySet()
        _timeFilter.value = LedgerTimeFilter.ALL
    }

    suspend fun isVisibleWithCurrentFilters(transaction: TransactionEntity): Boolean {
        if (transaction.syncDeleted || CaptureMergePolicy.isAutoMergedDuplicate(transaction)) {
            return false
        }
        val range = LedgerDateRangePolicy.intersect(
            period = periodRange(
                PeriodState(
                    time = _timeFilter.value,
                    month = _selectedMonth.value,
                    year = _selectedYear.value,
                )
            ),
            custom = LedgerDateRangePolicy.rangeMs(_dateRangeFilter.value),
        )
        val tags = runCatching { tagRepository.tagsFor(transaction.id) }.getOrDefault(emptyList())
        return LedgerFilter.matchesDisplayed(
            transaction = transaction,
            query = _searchQuery.value,
            type = _typeFilter.value,
            categoryKeys = CategoryHierarchy.filterKeysFor(
                catalogCategories.value,
                _categoryFilter.value,
            ),
            startMs = range.first,
            endMs = range.second,
            account = _accountFilter.value,
            merchantQuery = _merchantFilter.value,
            transactionTags = tags,
            selectedTags = _tagFilters.value,
        )
    }

    suspend fun addTransactionWithKey(
        amountCents: Long,
        type: TransactionType,
        categoryKey: String,
        merchant: String,
        note: String,
        timestampMs: Long = System.currentTimeMillis(),
        account: String? = null,
        diagnosticInput: TransactionDiagnosticInput = TransactionDiagnosticInput(),
        tags: List<String> = emptyList(),
    ): Long = viewModelScope.async {
        val entity = TransactionEntity(
            amountCents = amountCents,
            type = type.name,
            category = categoryKey,
            merchant = merchant,
            note = note,
            account = account?.trim()?.ifBlank { null },
            source = TransactionSource.MANUAL.name,
            timestamp = timestampMs,
        )
        val id = repository.insertWithTags(entity, tags, diagnosticInput)
        // Never teach a fallback category or report an already committed bill as failed.
        if (merchant.isNotBlank() && categoryKey.isNotBlank() && categoryKey != TransactionCategory.OTHER.name) {
            try {
                settings.recordCategoryLearning(merchant, categoryKey)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Learning is optional; the transaction and tags have already committed.
            }
        }
        id
    }.await()

    suspend fun countByCategory(categoryKey: String): Int =
        repository.countByCategory(categoryKey)

    suspend fun reassignCategory(sourceKey: String, targetKey: String): Int =
        repository.reassignCategory(sourceKey, targetKey)

    suspend fun addTransaction(
        amountCents: Long,
        type: TransactionType,
        category: TransactionCategory,
        merchant: String,
        note: String,
        timestampMs: Long = System.currentTimeMillis(),
        account: String? = null,
        diagnosticInput: TransactionDiagnosticInput = TransactionDiagnosticInput(),
    ): Long = viewModelScope.async {
        val entity = TransactionEntity(
            amountCents = amountCents,
            type = type.name,
            category = category.name,
            merchant = merchant,
            note = note,
            // 账户是本地字段：空就存 null，不写空串，避免把「没填」当成一个值同步出去。
            account = account?.trim()?.ifBlank { null },
            source = TransactionSource.MANUAL.name,
            timestamp = timestampMs,
        )
        val id = repository.insert(entity, diagnosticInput = diagnosticInput)
        if (merchant.isNotBlank()) {
            settings.recordCategoryLearning(merchant, category.name)
        }
        id
    }.await()

    /**
     * 保存前的疑似重复检查：先按金额 + 方向 + 币种 + 12 小时粗筛，再交给纯逻辑
     * [DuplicateRule] 按 [TimePrecision] 分档判定。
     *
     * 只读、不改任何记录；命中只用于在表单上多问一句，是否入账由用户决定。
     * 查询失败时返回 null（当作没命中）——数据库读不出来不应该拦住用户记账。
     */
    suspend fun findPossibleDuplicate(
        transaction: TransactionEntity,
        diagnosticInput: TransactionDiagnosticInput,
        precision: TimePrecision,
    ): SaveCandidate? {
        val window = DuplicateRule.candidateWindowMs(precision)
        repository.recordDiagnostic(
            attemptId = diagnosticInput.attemptId,
            stage = TransactionDiagnostics.STAGE_DEDUP,
            result = TransactionDiagnostics.RESULT_STARTED,
            details = "Duplicate precheck started",
        )
        // 读失败按「没命中」处理；协程取消原样抛出去，避免弹窗已关还继续保存。
        val rows = try {
            dao.findAmountCandidatesAround(
                amountCents = transaction.amountCents,
                type = transaction.type,
                currency = DuplicateRule.normalizeCurrency(transaction.currency),
                windowStartMs = transaction.timestamp - window,
                windowEndMs = transaction.timestamp + window,
                excludedStatuses = listOf(ReviewStatus.EXCLUDED),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            repository.recordDiagnostic(
                attemptId = diagnosticInput.attemptId,
                stage = TransactionDiagnostics.STAGE_DEDUP,
                result = TransactionDiagnostics.RESULT_FAILURE,
                details = "Duplicate precheck failed",
            )
            return null
        }
        val candidate = DuplicateRule.find(
            list = rows.map { it.toDuplicateCandidate() },
            amountCents = transaction.amountCents,
            type = transaction.type,
            currency = transaction.currency,
            merchant = transaction.merchant,
            timestampMs = transaction.timestamp,
            precision = precision,
        )
        repository.recordDiagnostic(
            attemptId = diagnosticInput.attemptId,
            stage = TransactionDiagnostics.STAGE_DEDUP,
            result = if (candidate == null) TransactionDiagnostics.RESULT_SUCCESS
            else TransactionDiagnostics.RESULT_WARNING,
            details = if (candidate == null) "No similar bill found" else "Possible duplicate requires confirmation",
        )
        return candidate
    }

    suspend fun recordDiagnostic(
        input: TransactionDiagnosticInput,
        stage: String,
        result: String,
        details: String,
    ) {
        repository.recordDiagnostic(
            attemptId = input.attemptId,
            stage = stage,
            result = result,
            details = details,
        )
    }

    fun updateTransaction(
        original: TransactionEntity,
        amountCents: Long,
        type: TransactionType,
        category: TransactionCategory,
        merchant: String,
        note: String,
        timestampMs: Long = original.timestamp,
    ) {
        launchWrite("保存失败，账单未改动，请重试") {
            repository.update(
                original.copy(
                    amountCents = amountCents,
                    type = type.name,
                    category = category.name,
                    merchant = merchant,
                    note = note,
                    timestamp = timestampMs,
                )
            )
            if (original.category != category.name && merchant.isNotBlank()) {
                // 学习是附带效果：它失败不代表账单没写进去。
                runCatching { settings.recordCategoryLearning(merchant, category.name) }
            }
        }
    }

    /**
     * 详情页「编辑账单」的全字段保存：金额、收支类型、分类、商户、备注、账户、
     * 来源、发生时间、审核状态一次写完。
     *
     * 账单行与标签走 `TransactionRepository.updateWithTags`，在同一个 Room
     * 事务里提交；syncDirty / syncModifiedMs / syncMutationId 仍由仓库统一写入，
     * 同步协议不变。分类学习只在事务成功后执行，失败不影响「已保存」。
     *
     * [tags] 为 null 表示调用方不管标签；非 null 时即使其他字段没变，也会按标签
     * 改动决定是否入队同步。
     */
    fun saveTransaction(
        original: TransactionEntity,
        fields: TransactionEditFields,
        tags: List<String>? = null,
        onResult: ((Boolean) -> Unit)? = null,
    ) {
        val now = System.currentTimeMillis()
        // 与编辑页同一套校验；非法或没有改动就不写库，也不触发同步。
        if (!TransactionEditRules.errorsOf(fields, now).isValid) {
            if (onResult != null) onResult(false) else _writeFailure.value = "保存失败，账单未保存，请重试"
            return
        }
        val fieldsChanged = TransactionEditRules.hasChanges(original, fields)
        if (!fieldsChanged && tags == null) {
            onResult?.invoke(true)
            return
        }
        viewModelScope.launch {
            val input = TransactionDiagnosticInput()
            try {
                // 标签是否真的变了只能问库：调用方传的是编辑页当前勾选集合。
                val normalizedTags = tags?.let { TagNames.normalize(it) }
                val tagsChanged = if (normalizedTags == null) {
                    false
                } else {
                    !TagNames.sameTags(tagRepository.tagsFor(original.id), normalizedTags)
                }
                if (!fieldsChanged && !tagsChanged) {
                    onResult?.invoke(true)
                    return@launch
                }
                // 账单行与标签同一次事务：任何一步失败整笔回滚，界面才报失败。
                // tags 为 null 表示这次编辑不碰标签；只有标签变了时不覆盖账单行。
                repository.updateWithTags(
                    transaction = TransactionEditRules.applyTo(original, fields),
                    tags = normalizedTags,
                    writeFields = fieldsChanged,
                    diagnosticInput = input,
                )
                runCatching {
                    // Learning accepts any category key, including custom categories.
                    if (original.category != fields.category &&
                        fields.merchant.isNotBlank() &&
                        fields.category.isNotBlank()
                    ) {
                        settings.recordCategoryLearning(fields.merchant, fields.category)
                    }
                }
                onResult?.invoke(true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 编辑页只在收到 true 后才关闭；没有回调的调用方走统一失败提示。
                if (onResult != null) onResult(false)
                else _writeFailure.value = "保存失败，账单未保存，请重试"
            }
        }
    }

    /** Replaces tags from the detail sheet; marks the row dirty through the repository. */
    fun updateTags(entity: TransactionEntity, tags: List<String>) {
        launchWrite("标签保存失败，请重试") {
            tagRepository.setTags(entity.id, tags)
        }
    }

    /**
     * Creates a tag from the picker through the same repository path as
     * Settings → Manage tags; returns the canonical stored name.
     */
    suspend fun createTag(rawName: String): String = withContext(Dispatchers.IO) {
        tagRepository.createTag(rawName).name
    }

    /** Renames through the tag manager path so every linked ledger row follows. */
    suspend fun renameTag(tagId: Long, name: String) = withContext(Dispatchers.IO) {
        tagRepository.renameTag(tagId, name)
    }

    /** Usage count shown in the delete confirmation of the entry form's tag manager. */
    suspend fun tagUsageCount(tagId: Long): Int = withContext(Dispatchers.IO) {
        tagRepository.usageCount(tagId)
    }

    /**
     * Tombstones a tag through the same repository path as the tag manager:
     * unlink every ledger row, keep the rows, and let the existing catalog
     * sync carry the tombstone to other devices.
     *
     * Exceptions are intentionally not swallowed here (unlike [launchWrite]):
     * the entry form keeps its confirmation dialog open and shows the failure
     * next to the delete button.
     */
    suspend fun deleteTag(tagId: Long) = withContext(Dispatchers.IO) {
        tagRepository.deleteTag(tagId)
    }

    fun saveMerchantRule(merchant: String, categoryKey: String, updateHistory: Boolean = true) {
        if (com.qingheng.app.data.merchant.isCleanupSingletonMerchant(merchant)) return
        launchWrite("规则保存失败，请重试") {
            settings.rememberMerchantCategory(merchant, categoryKey)
            if (updateHistory) {
                repository.applyMerchantRuleToHistory(merchant, categoryKey)
            }
        }
    }

    fun updateCategory(entity: TransactionEntity, category: TransactionCategory) {
        if (entity.category == category.name) return
        launchWrite("分类保存失败，账单未改动，请重试") {
            repository.update(entity.copy(category = category.name))
            if (entity.merchant.isNotBlank()) {
                runCatching { settings.recordCategoryLearning(entity.merchant, category.name) }
            }
        }
    }

    fun setReviewStatus(entity: TransactionEntity, status: String) {
        if (status !in setOf(
                ReviewStatus.UNVERIFIED,
                ReviewStatus.CONFIRMED,
                ReviewStatus.EXCLUDED,
                ReviewStatus.TRANSFER,
            )
        ) {
            return
        }
        if (entity.remoteReviewStatus == ReviewStatus.REFUND) return
        launchWrite("状态保存失败，请重试") {
            repository.update(
                entity.copy(
                    remoteReviewStatus = status,
                    duplicateOfId = if (status == ReviewStatus.EXCLUDED) null else entity.duplicateOfId,
                )
            )
        }
    }

    /**
     * 删除走 repository 的墓碑写入。写库失败时行和列表都不会变，必须让用户
     * 看到失败：调用方可以接 [onFailure] 自己提示，否则走统一的失败弹窗。
     */
    fun delete(entity: TransactionEntity, onFailure: ((String) -> Unit)? = null) {
        viewModelScope.launch {
            try {
                repository.delete(entity)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val message = "删除失败，账单仍在，请重试"
                if (onFailure != null) onFailure(message) else _writeFailure.value = message
            }
        }
    }

    fun confirmEventTime(entity: TransactionEntity) {
        if (!entity.eventTimeNeedsConfirmation) return
        launchWrite("时间保存失败，请重试") {
            repository.update(entity.copy(eventTimeNeedsConfirmation = false))
        }
    }

    fun updateEventTime(entity: TransactionEntity, timestampMs: Long) {
        if (TransactionEditRules.timestampError(timestampMs, System.currentTimeMillis()) != null) return
        if (entity.timestamp == timestampMs && !entity.eventTimeNeedsConfirmation) return
        launchWrite("时间保存失败，请重试") {
            repository.update(
                entity.copy(
                    timestamp = timestampMs,
                    eventTimeNeedsConfirmation = false,
                ),
            )
        }
    }

    fun keepBoth(entity: TransactionEntity) {
        launchWrite("操作失败，请重试") { repository.keepBoth(entity) }
    }

    fun mergeDuplicate(original: TransactionEntity, duplicate: TransactionEntity) {
        launchWrite("操作失败，请重试") { repository.mergeDuplicate(original, duplicate) }
    }

    fun applyMerchantIcon(
        transactionId: Long?,
        merchant: String,
        iconKey: String?,
        iconPath: String?,
        applyToAllHistory: Boolean,
        onComplete: (Int) -> Unit = {},
    ) {
        viewModelScope.launch {
            try {
                val count = repository.applyMerchantIcon(
                    transactionId = transactionId,
                    merchant = merchant,
                    iconKey = iconKey,
                    iconPath = iconPath,
                    applyToAllHistory = applyToAllHistory,
                )
                onComplete(count)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _writeFailure.value = "图标保存失败，请重试"
            }
        }
    }

    private fun periodRange(period: PeriodState): Pair<Long, Long>? = when (period.time) {
        LedgerTimeFilter.MONTH -> BudgetMonth.range(period.month)
        LedgerTimeFilter.YEAR -> {
            val start = Calendar.getInstance().apply {
                clear()
                set(period.year, Calendar.JANUARY, 1, 0, 0, 0)
            }.timeInMillis
            val end = Calendar.getInstance().apply {
                clear()
                set(period.year + 1, Calendar.JANUARY, 1, 0, 0, 0)
            }.timeInMillis
            start to end
        }
        LedgerTimeFilter.ALL -> null
    }
}

internal data class LedgerRows(
    val transactions: List<TransactionEntity> = emptyList(),
    val groups: List<Map.Entry<String, List<TransactionEntity>>> = emptyList(),
    val presentations: Map<Long, LedgerRowUiModel> = emptyMap(),
)

internal data class LedgerUiState(
    val rows: LedgerRows = LedgerRows(),
    val periodTransactions: List<TransactionEntity> = emptyList(),
    val allTransactions: List<TransactionEntity> = emptyList(),
    val load: LedgerLoadState = LedgerLoadState.INITIAL,
    val reviews: List<TransactionViewModel.DuplicateCandidate> = emptyList(),
    val expense: Long = 0L,
    val income: Long = 0L,
)

internal data class LedgerFilterUiState(
    val query: String = "",
    val type: TransactionType? = null,
    /** Selected catalog key; a parent key means the whole branch is matched. */
    val category: String? = null,
    val account: String? = null,
    val merchant: String? = null,
    val dateRange: LedgerDateRange? = null,
    val time: LedgerTimeFilter = LedgerTimeFilter.ALL,
    val month: String = BudgetMonth.currentKey(),
    /** Selected tag names; several tags match any one of them. */
    val tags: Set<String> = emptySet(),
)

internal data class LedgerSecondaryFilterUiState(
    val merchant: String? = null,
    val dateRange: LedgerDateRange? = null,
    val time: LedgerTimeFilter = LedgerTimeFilter.ALL,
    val month: String = BudgetMonth.currentKey(),
    val tags: Set<String> = emptySet(),
)
