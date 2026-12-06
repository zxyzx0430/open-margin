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
import com.qingheng.app.data.local.dao.TransactionDao
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.repository.CaptureMergePolicy
import com.qingheng.app.data.repository.TransactionRepository
import com.qingheng.app.data.settings.SettingsPreferences
import com.qingheng.app.ui.screen.stats.AccountNormalization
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
import java.math.BigDecimal
import java.util.Calendar
import javax.inject.Inject

enum class LedgerTimeFilter { MONTH, YEAR, ALL }

enum class LedgerLoadState { INITIAL, LOADING, READY }

internal fun TransactionEntity.isLedgerTotalsCandidate(): Boolean =
    currency == "CNY" &&
        !syncDeleted &&
        duplicateOfId == null &&
        remoteReviewStatus !in setOf("excluded", "refund", "possible_duplicate")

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
    ): Boolean {
        if (type != null && transaction.type != type.name) return false
        if (categoryKeys != null && transaction.category !in categoryKeys) return false
        if (!AccountNormalization.matchesFilter(transaction, account)) return false
        if (!matchesMerchant(transaction, merchantQuery)) return false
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
    ): Boolean {
        if (type != null && transaction.type != type.name) return false
        if (categoryKeys != null && transaction.category !in categoryKeys) return false
        if (!AccountNormalization.matchesFilter(transaction, account)) return false
        if (!matchesMerchant(transaction, merchantQuery)) return false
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
    @ApplicationContext appContext: Context,
) : ViewModel() {

    /** Catalog hierarchy: a parent filter has to reach the same children the stats donut shows. */
    private val catalogCategories = CategoryCatalog.get(appContext).categories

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
        combine(periodState, _dateRangeFilter) { period, dateRange -> period to dateRange },
    ) { type, category, account, merchant, periodAndDateRange ->
        FilterState(
            type,
            category.first,
            category.second,
            account,
            periodAndDateRange.first,
            merchant,
            periodAndDateRange.second,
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
        ) { query, filters -> query to filters }
            .flatMapLatest { (query, filters) ->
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
                            AccountNormalization.matchesFilter(it, filters.account)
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
        .map { list ->
            list.filter {
                it.type == TransactionType.EXPENSE.name &&
                    it.category != TransactionCategory.TRANSFER.name &&
                    it.isLedgerTotalsCandidate()
            }.sumOf { it.amountCents }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), 0L)

    val periodIncomeCents: StateFlow<Long> = periodTransactions
        .map { list ->
            list.filter {
                it.type == TransactionType.INCOME.name &&
                    it.isLedgerTotalsCandidate()
            }.sumOf { it.amountCents }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), 0L)

    internal val ledgerReviewRows: StateFlow<List<DuplicateCandidate>> = allTransactions.map { all ->
        val byId = all.associateBy { it.id }
        all.filter { CaptureMergePolicy.needsManualReview(it) }
            .map { DuplicateCandidate(candidate = it, original = it.duplicateOfId?.let(byId::get)) }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), emptyList())

    internal val groupedLedgerRows: StateFlow<LedgerRows> =
        displayedTransactions.map { rows ->
            val format = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            LedgerRows(
                rows,
                rows.groupBy { format.format(java.util.Date(it.timestamp)) }.entries.toList(),
                rows.associate { it.id to LedgerRowUiModel.from(it, time.format(java.util.Date(it.timestamp))) },
            )
        }.flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), LedgerRows())

    // Coherent data snapshot: totals derive from the exact same period list.
    // Keep raw flows for other callers, but the ledger doesn't observe them individually.
    internal val ledgerUiState: StateFlow<LedgerUiState> = combine(
        groupedLedgerRows, periodTransactions, allTransactions, ledgerLoadState, ledgerReviewRows,
    ) { rows, period, all, load, reviews ->
        val valid = period.filter { it.isLedgerTotalsCandidate() }
        LedgerUiState(
            rows, period, all, load, reviews,
            valid.filter { it.type == TransactionType.EXPENSE.name && it.category != TransactionCategory.TRANSFER.name }.sumOf { it.amountCents },
            valid.filter { it.type == TransactionType.INCOME.name }.sumOf { it.amountCents },
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(30_000), LedgerUiState())

    internal val ledgerFilterUiState: StateFlow<LedgerFilterUiState> = combine(
        searchQuery, typeFilter, categoryFilter, accountFilter,
        combine(merchantFilter, dateRangeFilter, timeFilter, selectedMonth) { merchant, dateRange, time, month ->
            LedgerSecondaryFilterUiState(merchant, dateRange, time, month)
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
        _timeFilter.value = LedgerTimeFilter.ALL
    }

    fun isVisibleWithCurrentFilters(transaction: TransactionEntity): Boolean {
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
        val id = repository.insert(entity, diagnosticInput = diagnosticInput)
        if (merchant.isNotBlank()) {
            val builtIn = TransactionCategory.entries.firstOrNull { it.name == categoryKey }
            if (builtIn != null) {
                settings.recordCategoryLearning(merchant, builtIn)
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
            settings.recordCategoryLearning(merchant, category)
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
        viewModelScope.launch {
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
                settings.recordCategoryLearning(merchant, category)
            }
        }
    }

    /**
     * 详情页「编辑账单」的全字段保存：金额、收支类型、分类、商户、备注、账户、
     * 来源、发生时间、审核状态一次写完。
     *
     * 这里只做二次校验和字段复制；syncDirty / syncModifiedMs / syncMutationId
     * 仍由 TransactionRepository.update 统一写入，同步协议不变。
     */
    fun saveTransaction(original: TransactionEntity, fields: TransactionEditFields) {
        val now = System.currentTimeMillis()
        // 与编辑页同一套校验；非法或没有改动就不写库，也不触发同步。
        if (!TransactionEditRules.errorsOf(fields, now).isValid) return
        if (!TransactionEditRules.hasChanges(original, fields)) return
        viewModelScope.launch {
            val input = TransactionDiagnosticInput()
            repository.update(TransactionEditRules.applyTo(original, fields), input)
            val category = runCatching { TransactionCategory.valueOf(fields.category) }.getOrNull()
            if (category != null && original.category != fields.category && fields.merchant.isNotBlank()) {
                settings.recordCategoryLearning(fields.merchant, category)
            }
        }
    }

    fun saveMerchantRule(merchant: String, category: TransactionCategory, updateHistory: Boolean = true) {
        if (com.qingheng.app.data.merchant.isCleanupSingletonMerchant(merchant)) return
        viewModelScope.launch {
            settings.rememberMerchantCategory(merchant, category)
            if (updateHistory) {
                repository.applyMerchantRuleToHistory(merchant, category)
            }
        }
    }

    fun updateCategory(entity: TransactionEntity, category: TransactionCategory) {
        if (entity.category == category.name) return
        viewModelScope.launch {
            repository.update(entity.copy(category = category.name))
            if (entity.merchant.isNotBlank()) {
                settings.recordCategoryLearning(entity.merchant, category)
            }
        }
    }

    fun setReviewStatus(entity: TransactionEntity, status: String) {
        if (status !in setOf("unverified", "confirmed", "excluded", "transfer")) return
        if (entity.remoteReviewStatus == "refund") return
        viewModelScope.launch {
            repository.update(
                entity.copy(
                    remoteReviewStatus = status,
                    duplicateOfId = if (status == "excluded") null else entity.duplicateOfId,
                )
            )
        }
    }

    fun delete(entity: TransactionEntity) {
        viewModelScope.launch { repository.delete(entity) }
    }

    fun confirmEventTime(entity: TransactionEntity) {
        if (!entity.eventTimeNeedsConfirmation) return
        viewModelScope.launch {
            repository.update(entity.copy(eventTimeNeedsConfirmation = false))
        }
    }

    fun updateEventTime(entity: TransactionEntity, timestampMs: Long) {
        if (TransactionEditRules.timestampError(timestampMs, System.currentTimeMillis()) != null) return
        if (entity.timestamp == timestampMs && !entity.eventTimeNeedsConfirmation) return
        viewModelScope.launch {
            repository.update(
                entity.copy(
                    timestamp = timestampMs,
                    eventTimeNeedsConfirmation = false,
                ),
            )
        }
    }

    fun keepBoth(entity: TransactionEntity) {
        viewModelScope.launch { repository.keepBoth(entity) }
    }

    fun mergeDuplicate(original: TransactionEntity, duplicate: TransactionEntity) {
        viewModelScope.launch { repository.mergeDuplicate(original, duplicate) }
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
            val count = repository.applyMerchantIcon(
                transactionId = transactionId,
                merchant = merchant,
                iconKey = iconKey,
                iconPath = iconPath,
                applyToAllHistory = applyToAllHistory,
            )
            onComplete(count)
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
)

internal data class LedgerSecondaryFilterUiState(
    val merchant: String? = null,
    val dateRange: LedgerDateRange? = null,
    val time: LedgerTimeFilter = LedgerTimeFilter.ALL,
    val month: String = BudgetMonth.currentKey(),
)
