package com.qingheng.app.ui.screen.budget

import com.qingheng.app.data.budget.BudgetSettings

import com.qingheng.app.ui.motion.JourneyResponse
import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.animateQingFloat
import com.qingheng.app.ui.motion.rememberJourneyAmount
import com.qingheng.app.ui.theme.rememberReduceMotion

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qingheng.app.ui.components.rememberQingTitleCollapseState
import com.qingheng.app.ui.components.QingLargeTitle
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.lazy.rememberLazyListState
import com.qingheng.app.ui.components.LocalQingChromeOverlap
import com.qingheng.app.ui.components.QingConfirmationSheet
import com.qingheng.app.ui.components.WalletCardSurface
import com.qingheng.app.ui.theme.QingRadiusTokens
import com.qingheng.app.ui.theme.QingTypeTokens
import com.qingheng.app.ui.theme.qingColors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.qingheng.app.data.budget.BudgetCalculations
import com.qingheng.app.data.budget.BudgetMonth
import com.qingheng.app.data.budget.BudgetStatus
import com.qingheng.app.data.budget.BudgetSummary
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.category.CategoryHierarchy
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.ui.screen.stats.StatsLedgerDrilldown
import com.qingheng.app.ui.screen.stats.StatsPeriod
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.AutoSizeAmountText
import com.qingheng.app.ui.components.CategoryIcon
import com.qingheng.app.ui.components.MonthPickerDialog
import com.qingheng.app.ui.components.SectionHeader
import com.qingheng.app.ui.components.SoftBadge
import com.qingheng.app.ui.components.StatusTone
import com.qingheng.app.ui.components.categoryDisplayName
import com.qingheng.app.ui.components.formatCny
import com.qingheng.app.ui.components.monthLabel
import com.qingheng.app.ui.theme.QingErrorContainer
import com.qingheng.app.ui.theme.QingMintSoft
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryContainer
import com.qingheng.app.ui.theme.QingPrimaryDeep
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.ui.theme.QingWarning
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BudgetScreen(
    onOpenLedger: (StatsLedgerDrilldown) -> Unit = {},
    onOpenSubscriptions: (Boolean) -> Unit = {},
    viewModel: BudgetViewModel = hiltViewModel(),
) {
    val selectedMonth by viewModel.selectedMonth.collectAsStateWithLifecycle()
    val snapshot by viewModel.monthSnapshot.collectAsStateWithLifecycle()
    val currentSnapshot = snapshot?.takeIf { it.month == selectedMonth }
    val monthReady = currentSnapshot != null
    val budget = currentSnapshot?.settings ?: BudgetSettings()
    val expenseByCategory = currentSnapshot?.expenseByCategory.orEmpty()
    val summary = currentSnapshot?.summary ?: remember(selectedMonth) {
        BudgetCalculations.summary(selectedMonth, 0L, 0L)
    }
    val previousMonthReference by viewModel.previousMonthExpenseReference.collectAsStateWithLifecycle()
    val monthlyLockedSubscriptionCents by viewModel.monthlyLockedSubscriptionCents.collectAsStateWithLifecycle()
    val previousMonthExpenseCents = previousMonthReference
        .takeIf { it.targetMonth == selectedMonth }?.amountCents ?: 0L

    var showEditTotal by remember { mutableStateOf(false) }
    var suggestedTotalYuan by remember { mutableStateOf<Double?>(null) }
    var showAddCategory by remember { mutableStateOf(false) }
    var showMonthPicker by remember { mutableStateOf(false) }
    var editingCategory by remember { mutableStateOf<String?>(null) }
    var pendingRemoveCategory by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val categoryCatalog = remember(context) { CategoryCatalog.get(context) }
    val allCatalogCategories by categoryCatalog.categories.collectAsStateWithLifecycle()
    val activeCatalogCategories = remember(allCatalogCategories) {
        allCatalogCategories.filter { !it.isDeleted }
    }
    // Budgets only hang on parents. Income-like built-ins keep the old
    // behaviour of not being offered in the picker.
    val budgetCategoryOptions = remember(activeCatalogCategories) {
        CategoryHierarchy.topLevel(activeCatalogCategories)
            .filter { it.id !in BUDGET_EXCLUDED_BUILT_INS }
    }

    LaunchedEffect(selectedMonth) {
        suggestedTotalYuan = null
        showEditTotal = false
        showAddCategory = false
        showMonthPicker = false
        editingCategory = null
        pendingRemoveCategory = null
    }

    val currentMonth = BudgetMonth.currentKey()
    val isCurrentMonth = selectedMonth == currentMonth
    val isFutureMonth = selectedMonth > currentMonth
    val hasBudget = summary.budgetCents > 0L

    val budgetListState = rememberLazyListState()
    val titleCollapse = rememberQingTitleCollapseState(budgetListState)
    Scaffold(
        modifier = Modifier.nestedScroll(titleCollapse.connection),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { QingLargeTitle(tr("预算"), titleCollapse) },
    ) { innerPadding ->
        LazyColumn(
            state = budgetListState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 24.dp + LocalQingChromeOverlap.current),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "month_selector") {
                MonthSelector(
                    month = selectedMonth,
                    onPrevious = { viewModel.setMonth(BudgetMonth.previousKey(selectedMonth)) },
                    onNext = { viewModel.setMonth(nextMonth(selectedMonth)) },
                    onPickMonth = { showMonthPicker = true },
                    onAdjust = { suggestedTotalYuan = null; showEditTotal = true },
                )
            }

            item(key = "budget_summary") {
                BudgetSummaryCard(
                    summary = summary,
                    monthReady = monthReady,
                    isCurrentMonth = isCurrentMonth,
                    isFutureMonth = isFutureMonth,
                    monthlyLockedSubscriptionCents = monthlyLockedSubscriptionCents,
                    onOpenSubscriptions = { onOpenSubscriptions(false) },
                    onSetBudget = { suggestedTotalYuan = null; showEditTotal = true },
                )
            }

            if (!hasBudget && previousMonthExpenseCents > 0L) {
                item(key = "previous_month_budget_reference") {
                    TextButton(
                        onClick = {
                            suggestedTotalYuan = previousMonthExpenseCents / 100.0
                            showEditTotal = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = tr("参考上月支出 %s 填入预算")
                                .format(formatCny(previousMonthExpenseCents)),
                        )
                    }
                }
            }

            item(key = "category_header") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SectionHeader(
                        text = tr("分类预算"),
                        action = {
                            TextButton(onClick = { showAddCategory = true }) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    tr("添加分类"),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                    )
                    Text(
                        text = tr("分类预算只挂父分类；子分类的花费会汇总到父分类。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = QingTextSecondary,
                    )
                }
            }

            item(key = "category_list") {
                val rows = budgetCategoryOptions.filter { it.id in budget.perCategory }
                if (!monthReady) {
                    Text(tr("正在加载预算…"), color = QingTextSecondary)
                } else if (rows.isEmpty()) {
                    Text(
                        text = tr("还没有分类预算，点击上方“添加分类”开始。"),
                        style = MaterialTheme.typography.bodySmall,
                        color = QingTextSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp, horizontal = 16.dp),
                    )
                } else {
                    WalletCardSurface(modifier = Modifier.fillMaxWidth()) {
                        Column {
                            rows.forEachIndexed { index, category ->
                                CategoryBudgetRow(
                                    categoryKey = category.id,
                                    budgetCents = budget.perCategory.getValue(category.id),
                                    spentCents = expenseByCategory[category.id] ?: 0L,
                                    onEdit = { editingCategory = category.id },
                                    onViewLedger = {
                                        BudgetMonth.parse(selectedMonth)?.let { month ->
                                            onOpenLedger(
                                                StatsLedgerDrilldown(
                                                    budgetOnly = true,
                                                    period = StatsPeriod.MONTH,
                                                    year = month.year,
                                                    month = month.month,
                                                    category = category.id,
                                                    type = TransactionType.EXPENSE,
                                                ),
                                            )
                                        }
                                    },
                                    onRemove = { pendingRemoveCategory = category.id },
                                )
                                if (index != rows.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 56.dp),
                                        thickness = 0.5.dp,
                                        color = qingColors.strokeHairline,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showMonthPicker) {
        MonthPickerDialog(
            selectedMonth = selectedMonth,
            onDismiss = { showMonthPicker = false },
            onSelect = {
                viewModel.setMonth(it)
                showMonthPicker = false
            },
        )
    }

    pendingRemoveCategory?.let { categoryKey ->
        QingConfirmationSheet(
            onDismissRequest = { pendingRemoveCategory = null },
            title = { Text(tr("删除分类预算？")) },
            text = { Text("${tr(categoryDisplayName(categoryKey))}${tr("的预算将被清除，已产生的支出记录不会删除。")}") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.removeCategoryBudget(categoryKey)
                    pendingRemoveCategory = null
                }) {
                    Text(tr("删除"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveCategory = null }) { Text(tr("取消")) }
            },
        )
    }

    if (showEditTotal) {
        EditBudgetDialog(
            title = tr("设置月预算"),
            initialYuan = suggestedTotalYuan ?: budget.monthlyTotalCents / 100.0,
            pickCategory = false,
            onDismiss = { showEditTotal = false },
            onConfirm = { _, yuan ->
                viewModel.setMonthlyTotal(yuan)
                suggestedTotalYuan = null
                showEditTotal = false
            },
        )
    }

    if (showAddCategory) {
        EditBudgetDialog(
            title = tr("添加分类预算"),
            pickCategory = true,
            categoryOptions = budgetCategoryOptions,
            excludeCategoryKeys = budget.perCategory.keys,
            onDismiss = { showAddCategory = false },
            onConfirm = { categoryKey, yuan ->
                if (categoryKey != null) viewModel.setCategoryBudget(categoryKey, yuan)
                showAddCategory = false
            },
        )
    }

    editingCategory?.let { categoryKey ->
        EditBudgetDialog(
            title = "${tr(categoryDisplayName(categoryKey))} ${tr("预算")}",
            initialYuan = (budget.perCategory[categoryKey] ?: 0L) / 100.0,
            pickCategory = false,
            initialCategoryKey = categoryKey,
            onDismiss = { editingCategory = null },
            onConfirm = { _, yuan ->
                viewModel.setCategoryBudget(categoryKey, yuan)
                editingCategory = null
            },
        )
    }
}

@Composable
private fun MonthSelector(
    month: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPickMonth: () -> Unit,
    onAdjust: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious) {
            Icon(Icons.Default.KeyboardArrowLeft, contentDescription = tr("上一月"))
        }
        Text(
            text = monthLabel(month),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(RoundedCornerShape(QingRadiusTokens.radiusControl))
                .clickable(role = Role.Button, onClick = onPickMonth)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
        IconButton(onClick = onNext) {
            Icon(Icons.Default.KeyboardArrowRight, contentDescription = tr("下一月"))
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onAdjust) {
            Text(
                tr("调整预算"),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BudgetSummaryCard(
    summary: BudgetSummary,
    monthReady: Boolean,
    isCurrentMonth: Boolean,
    isFutureMonth: Boolean,
    monthlyLockedSubscriptionCents: Long,
    onOpenSubscriptions: () -> Unit,
    onSetBudget: () -> Unit,
) {
    val hasBudget = summary.budgetCents > 0L
    val ratio = summary.usedRatio.coerceIn(0f, 1f)
    val over = summary.spentCents > summary.budgetCents && hasBudget
    val colors = qingColors
    val reduced = rememberReduceMotion()
    var previousReadySummary by remember { mutableStateOf<BudgetSummary?>(null) }
    androidx.compose.runtime.SideEffect { if (monthReady) previousReadySummary = summary }
    val motionSummary = if (monthReady) summary else previousReadySummary
    val motionRatio = motionSummary?.usedRatio?.coerceIn(0f, 1f) ?: 0f
    val progress by animateQingFloat(
        targetValue = motionRatio,
        animationSpec = QingMotionTokens.tweenSpec(reduced, JourneyResponse),
        label = "budgetTotalProgress",
    )
    val exactAmount = motionSummary?.let { kotlin.math.abs(it.remainingCents) } ?: 0L
    val amountPhase = motionSummary?.remainingCents?.let { it < 0L }
    val displayedAmount = rememberJourneyAmount(exactAmount, context = amountPhase)

    WalletCardSurface(hero = true, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(20.dp)) {
            if (!monthReady) {
                Text(tr("正在加载预算…"), style = MaterialTheme.typography.titleMedium, color = colors.textSecondary)
                return@Column
            }
            if (!hasBudget) {
                Text(
                    text = if (isCurrentMonth) tr("本月还没有预算") else tr("该月还没有预算"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Text(
                    text = tr("设置预算后可查看使用进度和预测，分类预算仍然可选。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
                )
                Button(
                    onClick = onSetBudget,
                    shape = RoundedCornerShape(QingRadiusTokens.radiusControl),
                ) {
                    Text(tr("设置本月预算"))
                }
                return@Column
            }
            Text(
                text = if (over) tr("本月已超支") else tr("本月剩余"),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
            Spacer(Modifier.height(4.dp))
            AutoSizeAmountText(
                text = formatCny(if (reduced) exactAmount else displayedAmount),
                style = QingTypeTokens.heroAmount,
                fontWeight = FontWeight.Bold,
                color = if (over) colors.semanticExpense else colors.textPrimary,
            )
            Spacer(Modifier.height(14.dp))
            LinearProgressIndicator(
                progress = { if (reduced) ratio else progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(QingRadiusTokens.radiusPill)),
                color = progressColor(ratio),
                trackColor = colors.accentPrimary.copy(alpha = 0.12f),
                drawStopIndicator = {},
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val tail = when {
                    !isCurrentMonth && isFutureMonth -> tr("尚未开始")
                    !isCurrentMonth -> tr("该月已结束")
                    else -> "${tr("剩")} ${summary.daysRemaining} ${tr("天")}"
                }
                Text(
                    text = "${tr("已用")} ${formatCny(summary.spentCents)} / ${formatCny(summary.budgetCents)} · $tail",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${"%.1f".format(Locale.ROOT, summary.usedRatio * 100)}%",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = progressColor(ratio),
                )
            }
            if (monthlyLockedSubscriptionCents > 0L || isCurrentMonth) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    thickness = 0.5.dp,
                    color = colors.strokeHairline,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (monthlyLockedSubscriptionCents > 0L) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(QingRadiusTokens.radiusBadge))
                                .clickable(role = Role.Button, onClick = onOpenSubscriptions)
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = tr("含周期续费"),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${formatCny(monthlyLockedSubscriptionCents)} ›",
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Medium,
                                color = colors.accentPrimary,
                            )
                        }
                    }
                    if (isCurrentMonth) {
                        val paceOver = summary.projectedRemainingCents < 0L
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (paceOver) tr("按当前节奏预计超支") else tr("按当前节奏预计结余"),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatCny(if (paceOver) -summary.projectedRemainingCents else summary.projectedRemainingCents),
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Medium,
                                color = if (paceOver) colors.semanticExpense else colors.textPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryBudgetRow(
    categoryKey: String,
    budgetCents: Long,
    spentCents: Long,
    onEdit: () -> Unit,
    onViewLedger: () -> Unit,
    onRemove: () -> Unit,
) {
    val ratio = if (budgetCents > 0L) spentCents.toFloat() / budgetCents.toFloat() else 0f
    val status = BudgetCalculations.status(budgetCents, spentCents)
    val (statusText, statusTone) = statusPresentation(status)
    val over = spentCents > budgetCents
    val percent = "%.1f".format(Locale.ROOT, ratio * 100)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onViewLedger)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CategoryIcon(categoryKey = categoryKey, size = 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = tr(categoryDisplayName(categoryKey)),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        softWrap = true,
                        modifier = Modifier.weight(1f),
                    )
                    if (status != BudgetStatus.NORMAL && status != BudgetStatus.UNSET) {
                        SoftBadge(text = statusText, tone = statusTone)
                    }
                }
                Text(
                    text = "${tr("已使用")} ${formatCny(spentCents)} / ${formatCny(budgetCents)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                    softWrap = true,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            IconButton(onClick = onEdit) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = tr("编辑分类预算"),
                    tint = QingTextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            IconButton(onClick = onRemove) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = tr("删除"),
                    tint = QingTextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        val reduced = rememberReduceMotion()
        val displayedProgress by animateQingFloat(
            targetValue = ratio.coerceIn(0f, 1f),
            animationSpec = QingMotionTokens.tweenSpec(reduced, JourneyResponse),
            label = "budgetCategoryProgress",
        )
        LinearProgressIndicator(
            progress = { if (reduced) ratio.coerceIn(0f, 1f) else displayedProgress },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .height(6.dp)
                .clip(RoundedCornerShape(50)),
            color = progressColor(ratio),
            trackColor = QingSurfaceVariant,
            drawStopIndicator = {},
        )
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
        ) {
            Text(
                text = if (over) {
                    "${tr("已超支")} ${formatCny(spentCents - budgetCents)}"
                } else {
                    "${tr("剩余")} ${formatCny(budgetCents - spentCents)}"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (over) MaterialTheme.colorScheme.error else QingTextSecondary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "$percent%",
                style = MaterialTheme.typography.labelSmall,
                color = progressColor(ratio),
            )
        }
    }
}

@Composable
private fun statusPresentation(status: BudgetStatus): Pair<String, StatusTone> = when (status) {
    BudgetStatus.UNSET -> tr("未设置") to StatusTone.NEUTRAL
    BudgetStatus.NORMAL -> tr("正常") to StatusTone.POSITIVE
    BudgetStatus.NEAR_LIMIT -> tr("接近超支") to StatusTone.WARNING
    BudgetStatus.OVER -> tr("已超预算") to StatusTone.ERROR
}

@Composable
private fun progressColor(ratio: Float): Color = when {
    ratio < BudgetCalculations.NEAR_LIMIT_RATIO -> QingPrimary
    ratio < 1f -> QingWarning
    else -> MaterialTheme.colorScheme.error
}

private fun nextMonth(key: String): String {
    val parts = BudgetMonth.parse(key) ?: return key
    val year = if (parts.month == 12) parts.year + 1 else parts.year
    val month = if (parts.month == 12) 1 else parts.month + 1
    return BudgetMonth.keyOf(year, month)
}

/** Built-in categories that are income/transfers and therefore never offered as an expense budget. */
private val BUDGET_EXCLUDED_BUILT_INS = setOf(
    TransactionCategory.SALARY.name,
    TransactionCategory.BONUS.name,
    TransactionCategory.GIFT.name,
    TransactionCategory.TRANSFER.name,
)
