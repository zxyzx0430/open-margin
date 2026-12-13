package com.qingheng.app.ui.screen.budget

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.qingheng.app.data.budget.BudgetCalculations
import com.qingheng.app.data.budget.BudgetMonth
import com.qingheng.app.data.budget.BudgetPreferences
import com.qingheng.app.data.budget.BudgetSettings
import com.qingheng.app.data.budget.BudgetSummary
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.category.CategoryHierarchy
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.repository.TransactionRepository
import com.qingheng.app.data.subscription.SubscriptionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.round
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class BudgetViewModel @Inject constructor(
    private val budgetPrefs: BudgetPreferences,
    private val transactionRepository: TransactionRepository,
    private val subscriptionRepository: SubscriptionRepository,
    @ApplicationContext appContext: Context,
) : ViewModel() {

    /** Needed to roll child spending up to the parent that owns the budget row. */
    private val catalogCategories = CategoryCatalog.get(appContext).categories

    val monthlyLockedSubscriptionCents: StateFlow<Long> = subscriptionRepository.observeActive()
        .map { subscriptionRepository.monthlyEquivalentTotalCnyCents() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    private val _selectedMonth = MutableStateFlow(BudgetMonth.currentKey())
    val selectedMonth: StateFlow<String> = _selectedMonth

    data class MonthSnapshot(
        val month: String,
        val settings: BudgetSettings,
        /**
         * Spending keyed by top-level category, so a child's rows are part of
         * the parent's row and the parent budget covers the whole branch.
         */
        val expenseByCategory: Map<String, Long>,
        val summary: BudgetSummary,
    )

    // Both inputs are scoped by the same flatMapLatest before combining. This
    // prevents rendering an old month's amounts under a new month title.
    val monthSnapshot: StateFlow<MonthSnapshot?> = _selectedMonth.flatMapLatest { month ->
        val (start, end) = BudgetMonth.range(month)
        combine(
            budgetPrefs.observe(month),
            transactionRepository.observeBetween(start, end),
            catalogCategories,
        ) { settings, txs, catalog ->
            val spendByCategory = txs.filter { it.countsAsBudgetExpense() }
                .groupBy { CategoryHierarchy.topLevelKeyOf(catalog, it.category) }
                .mapValues { (_, rows) -> rows.sumOf { it.amountCents } }
            MonthSnapshot(
                month = month,
                // Any budget stored on a child (legacy/foreign data) is shown as
                // part of its parent instead of as an independent child item.
                settings = settings.copy(
                    perCategory = CategoryHierarchy.foldBudgets(settings.perCategory, catalog),
                ),
                expenseByCategory = spendByCategory,
                summary = BudgetCalculations.summary(month, settings.monthlyTotalCents, spendByCategory.values.sum()),
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 上一月有效的 CNY 支出，只作为建议值；月份切换时不展示旧月缓存。 */
    val previousMonthExpenseReference: StateFlow<PreviousMonthExpenseReference> = _selectedMonth
        .flatMapLatest { month ->
            val (start, end) = BudgetMonth.range(BudgetMonth.previousKey(month))
            transactionRepository.observeBetween(start, end).map { txs ->
                PreviousMonthExpenseReference(
                    targetMonth = month,
                    amountCents = txs.filter { it.countsAsBudgetExpense() }.sumOf { it.amountCents },
                )
            }
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            PreviousMonthExpenseReference("", 0L),
        )

    fun setMonth(month: String) {
        if (BudgetMonth.isValid(month)) _selectedMonth.value = month
    }

    fun setMonthlyTotal(yuan: Double) {
        val cents = validatedBudgetCents(yuan) ?: return
        viewModelScope.launch {
            budgetPrefs.setMonthlyTotal(_selectedMonth.value, cents)
        }
    }

    fun setCategoryBudget(categoryKey: String, yuan: Double) {
        val cents = validatedBudgetCents(yuan, MAX_CATEGORY_BUDGET_YUAN) ?: return
        viewModelScope.launch {
            val month = _selectedMonth.value
            clearChildBudgets(month, categoryKey)
            budgetPrefs.setCategoryBudget(month, categoryKey, cents)
        }
    }

    fun removeCategoryBudget(categoryKey: String) {
        viewModelScope.launch {
            val month = _selectedMonth.value
            clearChildBudgets(month, categoryKey)
            budgetPrefs.setCategoryBudget(month, categoryKey, 0L)
        }
    }

    /**
     * A budget hangs on a parent only. If an older/foreign dataset stored a
     * child budget, editing the parent replaces the folded total; leaving the
     * child key around would fold it in again on the next read.
     */
    private suspend fun clearChildBudgets(month: String, parentKey: String) {
        CategoryHierarchy.childrenOf(catalogCategories.value, parentKey).forEach { child ->
            budgetPrefs.setCategoryBudget(month, child.id, 0L)
        }
    }

    // 选中月份还剩几天（当前月含今天；过去月为 0；未来月为整月）
    fun daysRemaining(): Int = BudgetMonth.daysRemaining(_selectedMonth.value)

    private fun validatedBudgetCents(yuan: Double, maxYuan: Double? = null): Long? {
        if (!yuan.isFinite() || yuan <= 0.0 || (maxYuan != null && yuan > maxYuan)) return null
        val cents = yuan * 100.0
        if (!cents.isFinite() || cents >= Long.MAX_VALUE.toDouble()) return null

        // The UI limits precision to two decimals, but round defensively if another layer sends more.
        return round(cents).toLong().takeIf { it > 0L }
    }

    private companion object {
        const val MAX_CATEGORY_BUDGET_YUAN = 1_000_000.0
    }
}

data class PreviousMonthExpenseReference(val targetMonth: String, val amountCents: Long)

/** 与本月预算支出合计使用同一套排除规则，避免参考预算偏大。 */
internal fun TransactionEntity.countsAsBudgetExpense(): Boolean =
    !syncDeleted &&
        type == TransactionType.EXPENSE.name &&
        currency == "CNY" &&
        duplicateOfId == null &&
        remoteReviewStatus !in ReviewStatus.NOT_COUNTED_IN_BUDGET &&
        category != "TRANSFER"
