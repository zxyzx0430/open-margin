package com.qingheng.app.ui.screen.stats

import com.qingheng.app.ui.components.rememberQingTitleCollapseState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.qingheng.app.ui.components.QingSegmentedControl

import androidx.compose.foundation.lazy.rememberLazyListState

import com.qingheng.app.ui.components.QingLargeTitle

import com.qingheng.app.ui.components.LocalQingChromeOverlap

import com.qingheng.app.ui.components.WalletCardSurface
import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.QingAmountIncome
import com.qingheng.app.ui.theme.QingAmountExpense
import com.qingheng.app.ui.theme.QingTypeTokens
import com.qingheng.app.ui.theme.qingColors
import android.graphics.Paint
import com.qingheng.app.ui.theme.QingAnimatedContent
import com.qingheng.app.ui.theme.animateQingFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import com.qingheng.app.data.budget.BudgetMonth
import com.qingheng.app.data.budget.MonthComparison
import com.qingheng.app.data.category.CategoryCatalog
import com.qingheng.app.data.category.CategoryHierarchy
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.subscription.MonthlyForecastPoint
import com.qingheng.app.data.tag.TagSummaryRow
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.AnimatedAmountText
import com.qingheng.app.ui.components.AnimatedPercentText
import com.qingheng.app.ui.components.AnimatedTrendBadge
import com.qingheng.app.ui.components.AutoSizeAmountText
import com.qingheng.app.ui.components.CategoryIcon
import com.qingheng.app.ui.components.categoryDisplayName
import com.qingheng.app.ui.components.MonthPickerDialog
import com.qingheng.app.ui.components.SectionHeader
import com.qingheng.app.ui.components.formatCny
import com.qingheng.app.ui.theme.QingBackground
import com.qingheng.app.ui.theme.QingIncome
import com.qingheng.app.ui.theme.QingMint
import com.qingheng.app.ui.theme.QingMintSoft
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryContainer
import com.qingheng.app.ui.theme.QingPrimaryDeep
import com.qingheng.app.ui.theme.QingSurface
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.rememberReduceMotion
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary
import com.qingheng.app.ui.theme.QingWarning
import com.qingheng.app.ui.theme.QingWarningContainer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    onOpenLedger: (StatsLedgerDrilldown) -> Unit = {},
    onOpenTransaction: (Long) -> Unit = {},
    onOpenOtherCleanup: () -> Unit = {},
    onOpenSubscriptions: (filterPendingCancel: Boolean) -> Unit = {},
    viewModel: StatsViewModel = hiltViewModel(),
) {
    val selectedTab by viewModel.selectedTab.collectAsState()
    // 每次进入统计页强制重查当前区间：写操作可能发生在离开本页的时候，
    // 不能把上一轮的已加载快照当成当前数据继续展示（AC-28）。
    LaunchedEffect(Unit) { viewModel.refreshCurrentRange() }
    val reduceMotion = rememberReduceMotion()
    val period by viewModel.period.collectAsState()
    val isFinancial = selectedTab != StatsTab.SUBSCRIPTION
    val core = if (isFinancial) viewModel.coreUiState.collectAsState().value else viewModel.coreUiState.value
    val stats = core.categories
    // 「还没算出来」与「确实没有数据」必须分开：前者显示加载态，后者才允许显示
    // 「本月还没有支出」。core.isLoaded 与数字来自同一次发射，不会短暂错位。
    val bodyState = statsBodyState(isLoaded = core.isLoaded, hasCategories = stats.isNotEmpty())
    // 环比拆解要上一期的分类明细；取不到就整张卡不渲染，不编数据。
    val previousCategoryStats = if (isFinancial) {
        viewModel.previousCategoryStats.collectAsState().value
    } else {
        emptyList()
    }
    val accountStats = core.accounts
    val isAccountMostlyUncategorized = core.mostlyUncategorized
    val subscriptionStats = if (!isFinancial) viewModel.subscriptionStats.collectAsState().value else viewModel.subscriptionStats.value
    val totalCents = core.totalCents
    val balanceCents = core.balanceCents
    val viewingType by viewModel.viewingType.collectAsState()
    val dailyTotals = if (isFinancial && period == StatsPeriod.MONTH) viewModel.dailyTotals.collectAsState().value else emptyList()
    val tagStats = if (isFinancial && period == StatsPeriod.MONTH) {
        viewModel.tagStats.collectAsState().value
    } else {
        emptyList()
    }
    val selectedMonth by viewModel.selectedMonth.collectAsState()
    val dailyAverage = if (isFinancial) viewModel.dailyAverageCents.collectAsState().value else viewModel.dailyAverageCents.value
    val comparison = if (isFinancial) viewModel.previousComparison.collectAsState().value else viewModel.previousComparison.value
    val selectedYear by viewModel.selectedYear.collectAsState()
    val selectedDate by viewModel.selectedDate.collectAsState()
    val selectedDaySummary = if (isFinancial && period == StatsPeriod.DAY) viewModel.selectedDaySummary.collectAsState().value else viewModel.selectedDaySummary.value
    // monthlyTotals 在 ViewModel 里始终是「selectedMonth 所在年份的 12 个月」，
    // 原本只在年视图收集是为了省一次订阅；但同比卡片（月视图）也要用它找去年同月，
    // 所以月视图下同样收集。
    val monthlyTotals = if (isFinancial && (period == StatsPeriod.YEAR || period == StatsPeriod.MONTH)) {
        viewModel.monthlyTotals.collectAsState().value
    } else {
        viewModel.monthlyTotals.value
    }
    val periodTransactions = core.rows

    // ── 统计页洞察卡片的数据源 ──────────────────────────────────────────
    // 四个新维度都从已有数据现算，不新增数据库查询：计算函数是纯函数，
    // 放在 remember 里按输入变化重算，避免每次重组都跑一遍分组。
    val monthlyBudgetCents = if (isFinancial) {
        viewModel.monthlyBudgetCents.collectAsState().value
    } else {
        viewModel.monthlyBudgetCents.value
    }

    // 进度双轨条只在「看某个月」时才有意义：看一年没有「本月已过几天」这回事。
    val monthPace = remember(selectedMonth, core.totalCents, monthlyBudgetCents, period) {
        if (period == StatsPeriod.MONTH) {
            computeMonthPace(
                monthKey = selectedMonth,
                spentCents = core.totalCents,
                budgetCents = monthlyBudgetCents,
            )
        } else {
            null
        }
    }

    // 消费频次：直接用原始交易实体，内部按 EXPENSE 过滤并统计活跃天数与峰值日。
    // 放在 remember 里是因为它要对整月交易做 groupBy，不该每次重组都重跑。
    val spendRhythm = remember(periodTransactions, period) {
        computeSpendRhythm(transactions = periodTransactions)
    }

    // 同比：月视图比去年同月。必须传 lastYearMonthlyTotals——单靠当年 monthlyTotals
    // 找不到去年数字，同比会永远显示「去年无数据」。
    val lastYearMonthlyTotals = if (isFinancial && period == StatsPeriod.MONTH) {
        viewModel.lastYearMonthlyTotals.collectAsState().value
    } else {
        viewModel.lastYearMonthlyTotals.value
    }

    // 同比的柱子标签要用「年月」而不是「今年/去年」：用户选的是月视图，
    // 写「今年」会让人以为柱子是全年总额。这里直接用月份键，中英文都不会歧义。
    val yoyCurrentLabel = selectedMonth
    // 0/1/2 = 往前 1/2/3 个月，3 = 上年同期。默认保持原来的「去年同月」。
    var yoyBaseline by rememberSaveable { mutableIntStateOf(3) }
    val yoyMonthsBack: Int? = when (yoyBaseline) {
        0 -> 1
        1 -> 2
        2 -> 3
        else -> null
    }
    val yoyPreviousLabel = remember(selectedMonth, yoyBaseline) {
        val parsed = BudgetMonth.parse(selectedMonth)
        when {
            parsed == null -> selectedMonth
            yoyMonthsBack == null -> BudgetMonth.keyOf(parsed.year - 1, parsed.month)
            parsed.month - yoyMonthsBack < 1 -> tr("上一年无数据")
            else -> BudgetMonth.keyOf(parsed.year, parsed.month - yoyMonthsBack!!)
        }
    }
    val yoyCaption = when (yoyBaseline) {
        0 -> tr("较上月")
        1 -> tr("较前 2 个月")
        2 -> tr("较前 3 个月")
        else -> tr("较去年同月")
    }

    val yoy = remember(monthlyTotals, lastYearMonthlyTotals, selectedMonth, period, yoyBaseline) {
        if (period == StatsPeriod.MONTH) {
            computeBaselineComparison(
                monthlyTotals = monthlyTotals,
                currentMonthKey = selectedMonth,
                monthsBack = yoyMonthsBack,
                lastYearMonthlyTotals = lastYearMonthlyTotals,
            )
        } else {
            null
        }
    }

    // 日视图只有一天，拆「环比」没有意义；月/年才有上一期可比。
    val waterfall = remember(stats, previousCategoryStats, period, selectedMonth, selectedYear) {
        if (period == StatsPeriod.DAY) null else buildWaterfall(stats, previousCategoryStats)
    }
    val waterfallCurrentLabel = if (period == StatsPeriod.YEAR) selectedYear.toString() else selectedMonth
    val waterfallPreviousLabel = if (period == StatsPeriod.YEAR) {
        (selectedYear - 1).toString()
    } else {
        BudgetMonth.previousKey(selectedMonth)
    }

    var showMonthPicker by remember { mutableStateOf(false) }
    var showDayPicker by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf<String?>(null) }
    var selectedTrendDay by remember(selectedMonth, viewingType, period) { mutableStateOf<Int?>(null) }
    var accountsExpanded by remember(selectedMonth, selectedYear, selectedDate, viewingType, period) {
        mutableStateOf(false)
    }

    fun ledgerDrilldown(
        category: String? = null,
        day: Int? = null,
        account: String? = null,
    ): StatsLedgerDrilldown {
        val selectedMonthNumber = BudgetMonth.parse(selectedMonth)?.month ?: 1
        val drillDate = when {
            period == StatsPeriod.DAY -> selectedDate
            day != null -> StatsDate(selectedYear, selectedMonthNumber, day)
            else -> null
        }
        return StatsLedgerDrilldown(
            period = period,
            year = drillDate?.year ?: selectedYear,
            month = drillDate?.month ?: selectedMonthNumber,
            day = drillDate?.day,
            category = category,
            type = viewingType,
            account = account,
        )
    }

    val statsListState = rememberLazyListState()
    val titleCollapse = rememberQingTitleCollapseState(statsListState)
    Scaffold(
        modifier = Modifier.nestedScroll(titleCollapse.connection),
        containerColor = QingBackground,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { QingLargeTitle(tr("统计"), titleCollapse) },
    ) { innerPadding ->
        // 把滚动状态传给卡片：滚动过程中不播入场动画，等惯性停下再依次长出来。
        CompositionLocalProvider(LocalStatsListState provides statsListState) {
            LazyColumn(
                state = statsListState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp + LocalQingChromeOverlap.current),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "stats_tab_bar") {
                    StatsTabBar(
                        selected = selectedTab,
                        onSelect = viewModel::setSelectedTab,
                    )
                }
    
                item(key = "stats_tab_body") {
                    QingAnimatedContent(
                        targetState = selectedTab,
                        reduceMotion = reduceMotion,
                        label = "stats_tab_transition",
                        transition = { initial, target ->
                            val dir = if (target.ordinal >= initial.ordinal) 1 else -1
                            QingMotionTokens.tabSwitchTransform(dir, reduceMotion = false)
                        },
                    ) { tab ->
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (tab != StatsTab.SUBSCRIPTION) {
                                CompactPeriodFilterBar(
                                    period = period,
                                    selectedMonth = selectedMonth,
                                    selectedYear = selectedYear,
                                    selectedDate = selectedDate,
                                    onSelectPeriod = viewModel::setPeriod,
                                    onOpenMonthPicker = { showMonthPicker = true },
                                    onPreviousYear = { viewModel.shiftYear(-1) },
                                    onNextYear = { viewModel.shiftYear(1) },
                                    onPreviousDay = { viewModel.shiftDay(-1) },
                                    onNextDay = { viewModel.shiftDay(1) },
                                    onOpenDayPicker = { showDayPicker = true },
                                )
                                if (period == StatsPeriod.DAY) {
                                    DayStatsSummaryCard(
                                        summary = selectedDaySummary,
                                    )
                                } else {
                                    StatsSummaryCard(
                                        totalCents = totalCents,
                                        dailyAverageCents = dailyAverage,
                                        balanceCents = balanceCents,
                                        comparison = comparison,
                                        type = viewingType,
                                        period = period,
                                        isLoaded = core.isLoaded,
                                    )
                                }
                                // 进度双轨条紧跟汇总卡：先看「花了多少」，再看「相对预算和时间到哪了」，
                                // 是同一组认知里的先后关系，不该被环图隔开。
                                if (isFinancial && monthPace != null && !stats.isEmpty()) {
                                    MonthPaceCard(
                                        pace = monthPace,
                                        budgetCents = monthlyBudgetCents,
                                    )
                                }
                                if (bodyState == StatsBodyState.LOADING) {
                                    StatsLoadingIndicator()
                                } else if (bodyState == StatsBodyState.EMPTY) {
                                    EmptyStatsCard(
                                        type = viewingType,
                                        period = period,
                                        onOpenLedger = { onOpenLedger(ledgerDrilldown()) },
                                    )
                                } else {
                                    CategoryDonutCard(
                                        stats = stats,
                                        totalCents = totalCents,
                                        type = viewingType,
                                        transactions = periodTransactions,
                                        onCategoryClick = { selectedCategory = it },
                                    )
                                    if (period == StatsPeriod.MONTH && tagStats.isNotEmpty()) {
                                        TagSummaryCard(stats = tagStats, type = viewingType)
                                    }
                                    if (isAccountMostlyUncategorized) {
                                        CollapsedAccountDistributionHint()
                                    } else if (accountStats.isNotEmpty()) {
                                        AccountDistributionCard(
                                            accountStats = accountStats,
                                            type = viewingType,
                                            expanded = accountsExpanded,
                                            onToggleExpanded = { accountsExpanded = !accountsExpanded },
                                            onAccountClick = { accountKey ->
                                                onOpenLedger(ledgerDrilldown(account = accountKey))
                                            },
                                        )
                                    }
                                    when (period) {
                                        StatsPeriod.MONTH -> DailyTrendCard(
                                            dailyTotals = dailyTotals,
                                            dailyAverageCents = dailyAverage,
                                            monthKey = selectedMonth,
                                            onOpenLedger = { day ->
                                                selectedTrendDay = day
                                            },
                                        )
                                        StatsPeriod.YEAR -> MonthlyTrendCard(
                                            monthlyTotals = monthlyTotals,
                                            year = selectedYear,
                                            type = viewingType,
                                        )
                                        StatsPeriod.DAY -> Unit
                                    }
                                    // 环比拆解紧跟在趋势后面：先看本期长什么样，再解释它为什么变了。
                                    // 上期没有数据时不出这张卡——从 0 涨上来的百分比没有意义。
                                    val wf = waterfall
                                    if (wf != null && wf.previousTotalCents > 0L &&
                                        wf.deltaCents != 0L && wf.rows.isNotEmpty()
                                    ) {
                                        WaterfallCard(
                                            breakdown = wf,
                                            previousLabel = waterfallPreviousLabel,
                                            currentLabel = waterfallCurrentLabel,
                                            isExpense = viewingType == TransactionType.EXPENSE,
                                        )
                                    }
                                    // 频次回答「花了几次」，是趋势（花了多少）之外的另一个维度。
                                    if (spendRhythm.txCount > 0) {
                                        SpendRhythmCard(rhythm = spendRhythm)
                                    }
                                    // 同比放最后：它是最「远」的参照系，放在已经看完本期数据之后才不打断节奏。
                                    if (yoy != null) {
                                        YoYCard(
                                            yoy = yoy,
                                            currentLabel = yoyCurrentLabel,
                                            previousLabel = yoyPreviousLabel,
                                            deltaCaption = yoyCaption,
                                            baselineOptions = listOf(
                                                tr("上月"),
                                                tr("前2"),
                                                tr("前3"),
                                                tr("去年"),
                                            ),
                                            selectedBaseline = yoyBaseline,
                                            onSelectBaseline = { yoyBaseline = it },
                                        )
                                    }
                                }
                            } else {
                                if (!subscriptionStats.isLoaded) {
                                    // 订阅页同一条首帧规则：没算出来之前不能显示「还没有订阅」。
                                    StatsLoadingIndicator()
                                } else if (subscriptionStats.activeCount == 0) {
                                    SubscriptionEmptyGuideCard(
                                        recurringCandidateCount = subscriptionStats.recurringCandidateCount,
                                        onDiscoverClick = { onOpenSubscriptions(false) },
                                        onAddClick = { onOpenSubscriptions(false) },
                                    )
                                } else {
                                    SubscriptionSummaryCard(
                                        state = subscriptionStats,
                                        onOpenAllSubscriptions = { onOpenSubscriptions(false) },
                                    )
                                    if (subscriptionStats.pendingCancelCount > 0) {
                                        SubscriptionPendingCancelBanner(
                                            pendingCancelCount = subscriptionStats.pendingCancelCount,
                                            monthlySavingsCents = subscriptionStats.pendingCancelMonthlySavingsCents,
                                            onClick = { onOpenSubscriptions(true) },
                                        )
                                    }
                                    SubscriptionForecastCard(
                                        forecast = subscriptionStats.forecast12Months,
                                        peakMonth = subscriptionStats.peakMonth,
                                    )
                                    if (subscriptionStats.topSubscriptions.isNotEmpty()) {
                                        SubscriptionRankingCard(
                                            items = subscriptionStats.topSubscriptions,
                                            onOpenAll = { onOpenSubscriptions(false) },
                                        )
                                    }
                                    if (subscriptionStats.channelBreakdown.isNotEmpty()) {
                                        SubscriptionBreakdownCard(
                                            title = bilingual("按扣款渠道分布", "By Payment Channel"),
                                            items = subscriptionStats.channelBreakdown,
                                        )
                                    }
                                    if (subscriptionStats.cadenceBreakdown.isNotEmpty()) {
                                        SubscriptionBreakdownCard(
                                            title = bilingual("按周期分布", "By Billing Cycle"),
                                            items = subscriptionStats.cadenceBreakdown,
                                        )
                                    }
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

    if (showDayPicker) {
        val initialLocalMs = remember(selectedDate) {
            Calendar.getInstance().apply {
                clear()
                set(selectedDate.year, selectedDate.month - 1, selectedDate.day, 12, 0, 0)
            }.timeInMillis
        }
        com.qingheng.app.ui.components.LedgerDateTimePickerDialog(
            initialTimestampMs = initialLocalMs,
            dateOnly = true,
            onDismiss = { showDayPicker = false },
            onConfirm = { pickedMs ->
                val calendar = Calendar.getInstance().apply { timeInMillis = pickedMs }
                viewModel.setDate(
                    StatsDate(
                        year = calendar.get(Calendar.YEAR),
                        month = calendar.get(Calendar.MONTH) + 1,
                        day = calendar.get(Calendar.DAY_OF_MONTH),
                    ),
                )
                showDayPicker = false
            },
        )
    }

    selectedCategory?.let { category ->
        CategoryDetailDialog(
            categoryKey = category,
            month = selectedMonth,
            period = period,
            year = selectedYear,
            selectedDate = selectedDate,
            type = viewingType,
            transactions = periodTransactions,
            onDismiss = { selectedCategory = null },
            onOpenLedger = { onOpenLedger(ledgerDrilldown(category = category)) },
            onOpenOtherCleanup = if (category == TransactionCategory.OTHER.name) {
                {
                    onOpenOtherCleanup()
                    selectedCategory = null
                }
            } else {
                null
            },
            onOpenTransaction = { id ->
                // 先导航、再关面板：导航是同一帧完成的（详情路由无转场动画），
                // 面板跟着统计页一起离开组合，中间不会露出「面板已关、详情还没来」
                // 的统计页帧。返回时统计页重新组合，面板状态已丢，不会自己弹回来。
                onOpenTransaction(id)
                selectedCategory = null
            },
        )
    }

    selectedTrendDay?.let { day ->
        DayDetailDialog(
            month = selectedMonth,
            day = day,
            type = viewingType,
            transactions = periodTransactions,
            onDismiss = { selectedTrendDay = null },
            onOpenTransaction = { id ->
                onOpenTransaction(id)
                selectedTrendDay = null
            },
        )
    }
}

@Composable
private fun StatsTabBar(selected: StatsTab, onSelect: (StatsTab) -> Unit) {
    val options = listOf(StatsTab.EXPENSE, StatsTab.INCOME, StatsTab.SUBSCRIPTION)
    QingSegmentedControl(listOf(tr("支出"), tr("收入"), tr("订阅")), options.indexOf(selected),
        { onSelect(options[it]) }, Modifier.fillMaxWidth())
}

@Composable
private fun CompactPeriodFilterBar(
    period: StatsPeriod,
    selectedMonth: String,
    selectedYear: Int,
    selectedDate: StatsDate,
    onSelectPeriod: (StatsPeriod) -> Unit,
    onOpenMonthPicker: () -> Unit,
    onPreviousYear: () -> Unit,
    onNextYear: () -> Unit,
    onPreviousDay: () -> Unit,
    onNextDay: () -> Unit,
    onOpenDayPicker: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactPeriodPillGroup(
            selected = period,
            onSelect = onSelectPeriod,
        )
        Spacer(Modifier.width(8.dp))
        when (period) {
            StatsPeriod.MONTH -> CompactMonthPickerButton(
                month = selectedMonth,
                onClick = onOpenMonthPicker,
            )
            StatsPeriod.YEAR -> CompactYearStepper(
                year = selectedYear,
                onPrevious = onPreviousYear,
                onNext = onNextYear,
            )
            StatsPeriod.DAY -> CompactDateStepper(
                date = selectedDate,
                onPrevious = onPreviousDay,
                onNext = onNextDay,
                onClick = onOpenDayPicker,
            )
        }
    }
}

@Composable
private fun CompactPeriodPillGroup(selected: StatsPeriod, onSelect: (StatsPeriod) -> Unit) {
    val options = listOf(StatsPeriod.DAY, StatsPeriod.MONTH, StatsPeriod.YEAR)
    QingSegmentedControl(listOf(tr("日"), tr("月"), tr("年")), options.indexOf(selected),
        { onSelect(options[it]) }, Modifier.width(132.dp))
}

@Composable
private fun CollapsedAccountDistributionHint() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = QingSurface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.AccountBalanceWallet,
                contentDescription = null,
                tint = QingTextSecondary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = bilingual(
                    "按账户分布 · 当期超 90% 账单未填写账户，已收起",
                    "By account · Over 90% of bills lack an account",
                ),
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Monthly per-tag totals. This card is intentionally separate from the
 * category donut: tags are an extra dimension, so they must never change how
 * the category totals are bucketed.
 */
@Composable
private fun TagSummaryCard(
    stats: List<TagSummaryRow>,
    type: TransactionType,
) {
    WalletCardSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (type == TransactionType.EXPENSE) {
                        tr("本月标签支出")
                    } else {
                        tr("本月标签收入")
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = tr("%d 个标签").format(stats.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = QingTextSecondary,
                )
            }
            Text(
                text = if (type == TransactionType.EXPENSE) {
                    tr("人民币支出，排除已排除、疑似重复、重复和外币账目；一笔账有多个标签时分别计入。")
                } else {
                    tr("人民币收入，排除已排除、疑似重复、重复和外币账目；一笔账有多个标签时分别计入。")
                },
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
            )
            stats.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "#${row.name}",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = tr("%d 笔").format(row.count),
                        style = MaterialTheme.typography.labelSmall,
                        color = QingTextSecondary,
                    )
                    Text(
                        text = formatCny(row.totalCents),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun AccountDistributionCard(
    accountStats: List<AccountStat>,
    type: TransactionType,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onAccountClick: (String) -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    val hasMore = accountStats.size > AccountAggregation.DEFAULT_VISIBLE_LIMIT
    val visibleStats = if (expanded || !hasMore) {
        accountStats
    } else {
        accountStats.take(AccountAggregation.DEFAULT_VISIBLE_LIMIT)
    }
    val remainingCount = (accountStats.size - AccountAggregation.DEFAULT_VISIBLE_LIMIT).coerceAtLeast(0)
    val maxTotalCents = accountStats.maxOfOrNull { it.totalCents }?.coerceAtLeast(1L) ?: 1L
    val activeBarColor = if (type == TransactionType.INCOME) QingIncome else QingPrimary

    WalletCardSurface(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionHeader(bilingual("按账户分布", "Account Distribution"))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                visibleStats.forEach { stat ->
                    val barColor = if (stat.isUncategorized) {
                        QingTextSecondary.copy(alpha = 0.42f)
                    } else {
                        activeBarColor
                    }
                    val fillFraction = if (maxTotalCents > 0L && stat.totalCents > 0L) {
                        (stat.totalCents.toFloat() / maxTotalCents.toFloat()).coerceIn(0.03f, 1f)
                    } else {
                        0f
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { onAccountClick(stat.accountKey) }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = accountDisplayLabel(stat),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (stat.isUncategorized) FontWeight.Normal else FontWeight.Medium,
                                color = if (stat.isUncategorized) QingTextSecondary else QingText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${stat.count}${bilingual("笔", "")} · ${categoryPercentText(stat.percentage)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = QingTextSecondary,
                                maxLines = 1,
                            )
                            // 列表里的金额也滚动：这一列与上方 KPI、环心是同一屏的读数，
                            // 若只有它们是死的，滚动时会明显看出「一半在动一半不动」。
                            // 金额列用定宽 Box 收口，右边缘才和上面的图例列在同一条线上。
                            // 这里不能用 widthIn 区间：框宽随内容浮动，行与行之间就会差几个 dp。
                            // 右侧的箭头图标宽度固定，所以金额框本身钉死宽度即可。
                            Box(
                                modifier = Modifier.width(AccountAmountColumnWidth),
                                contentAlignment = Alignment.CenterEnd,
                            ) {
                                AnimatedAmountText(
                                    targetCents = stat.totalCents,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (stat.isUncategorized) QingTextSecondary else QingText,
                                    fontWeight = FontWeight.SemiBold,
                                    startDelayMillis = StatsAmountStartDelayMs,
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowRight,
                                contentDescription = null,
                                tint = QingTextSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(50))
                                .background(QingSurfaceVariant),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (fillFraction > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(fillFraction)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(50))
                                        .background(barColor),
                                )
                            }
                        }
                    }
                }
            }
            if (hasMore) {
                HorizontalDivider(color = QingOutline)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onToggleExpanded)
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = if (expanded) {
                            bilingual("收起", "Collapse")
                        } else {
                            bilingual("展开其余 $remainingCount 个账户", "Show $remainingCount more")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = QingPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        imageVector = if (expanded) {
                            Icons.Default.KeyboardArrowUp
                        } else {
                            Icons.Default.KeyboardArrowDown
                        },
                        contentDescription = null,
                        tint = QingPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SubscriptionEmptyGuideCard(
    recurringCandidateCount: Int,
    onDiscoverClick: () -> Unit,
    onAddClick: () -> Unit,
) {
    WalletCardSurface(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(50))
                    .background(QingMintSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.EventRepeat,
                    contentDescription = null,
                    tint = QingPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }
            Text(
                text = bilingual("还没有在用周期订阅", "No active subscriptions yet"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = QingText,
                textAlign = TextAlign.Center,
            )
            Text(
                text = if (recurringCandidateCount > 0) {
                    bilingual(
                        "已从历史账单探测到 $recurringCandidateCount 项疑似周期扣费，管理后即可折算月均固定成本并预测 12 个月续费峰值。",
                        "Detected $recurringCandidateCount likely recurring bills. Track them to view monthly fixed costs and 12-month renewal peaks.",
                    )
                } else {
                    bilingual(
                        "记录房租、会员、云服务等周期扣费后，这里会自动折算月均固定成本并预测未来 12 个月续费峰值。",
                        "Add memberships, rent, or cloud plans to see your monthly fixed costs and 12-month renewal forecast.",
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = QingTextSecondary,
                textAlign = TextAlign.Center,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onAddClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(
                        text = bilingual("添加第一条订阅", "Add first subscription"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = onDiscoverClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = qingColors.surfaceElevated,
                        contentColor = qingColors.textPrimary,
                    ),
                ) {
                    Text(
                        text = if (recurringCandidateCount > 0) {
                            bilingual(
                                "从历史账单自动发现（$recurringCandidateCount）",
                                "Discover from bills ($recurringCandidateCount)",
                            )
                        } else {
                            bilingual("从历史账单自动发现", "Discover from bills")
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SubscriptionSummaryCard(
    state: SubscriptionStatsState,
    onOpenAllSubscriptions: () -> Unit,
) {
    val mutedOnContainer = QingPrimaryDeep.copy(alpha = 0.72f)
    // 订阅页和支出页共用一套入场语言：滚进视口才播，金额从 0 滚起来。
    val (revealModifier, revealed) = rememberViewportReveal()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(QingPrimaryContainer)
            .then(revealModifier)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = bilingual("月均固定成本", "Monthly Fixed Cost"),
                style = MaterialTheme.typography.labelMedium,
                color = mutedOnContainer,
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClick = onOpenAllSubscriptions)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = bilingual("全部订阅", "All subscriptions"),
                    style = MaterialTheme.typography.labelMedium,
                    color = QingPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
                Icon(
                    imageVector = Icons.Default.KeyboardArrowRight,
                    contentDescription = null,
                    tint = QingPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        AnimatedAmountText(
            targetCents = if (revealed) state.monthlyTotalCnyCents else 0L,
            style = MaterialTheme.typography.headlineMedium,
            color = QingPrimaryDeep,
            fontWeight = FontWeight.Bold,
            startDelayMillis = StatsAmountStartDelayMs,
        )
        HorizontalDivider(
            color = QingPrimaryDeep.copy(alpha = 0.12f),
            thickness = 0.5.dp,
            modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            SummaryMetric(
                label = bilingual("在用订阅", "Active"),
                modifier = Modifier.weight(1f),
            ) {
                AutoSizeAmountText(
                    text = bilingual("${state.activeCount} 项", "${state.activeCount}"),
                    style = MaterialTheme.typography.titleMedium,
                    color = QingPrimaryDeep,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Start,
                )
            }
            SummaryMetric(
                label = bilingual("折合年费", "Annualized"),
                modifier = Modifier.weight(1f),
            ) {
                // 晚 200ms：先让人读到月均，再看折合年费，这个顺序本身就是
                // 「一个月 × 12」的解释，同时起步反而两个数字互相抢注意力。
                AnimatedAmountText(
                    targetCents = if (revealed) state.monthlyTotalCnyCents * 12L else 0L,
                    style = MaterialTheme.typography.titleMedium,
                    color = QingPrimaryDeep,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Start,
                    startDelayMillis = StatsAmountStartDelayMs + 200L,
                )
            }
            SummaryMetric(
                label = bilingual("最高月费", "Highest/mo"),
                modifier = Modifier.weight(1f),
            ) {
                // 没有订阅时显示破折号而不是 ¥0.00：0 元和「没有数据」是两件事。
                if (state.mostExpensiveMonthlyCnyCents > 0L) {
                    AnimatedAmountText(
                        targetCents = if (revealed) state.mostExpensiveMonthlyCnyCents else 0L,
                        style = MaterialTheme.typography.titleMedium,
                        color = QingPrimaryDeep,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Start,
                        startDelayMillis = StatsAmountStartDelayMs,
                    )
                } else {
                    Text(
                        text = "—",
                        style = MaterialTheme.typography.titleMedium,
                        color = QingPrimaryDeep,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun SubscriptionStructureGrid(
    state: SubscriptionStatsState,
) {
    val (revealModifier, revealed) = rememberViewportReveal()
    WalletCardSurface(
        modifier = Modifier.fillMaxWidth().then(revealModifier),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = bilingual("订阅结构", "Subscription Breakdown"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = QingText,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SubscriptionStructureCell(
                    label = bilingual("在用周期订阅", "Active Subscriptions"),
                    value = "${state.activeCount} ${bilingual("项", "")}".trim(),
                    modifier = Modifier.weight(1f),
                )
                SubscriptionStructureCell(
                    label = bilingual("平均每项月费", "Avg Monthly Cost"),
                    value = formatCny(state.averageMonthlyCnyCents),
                    cents = state.averageMonthlyCnyCents,
                    revealed = revealed,
                    startDelayMillis = StatsAmountStartDelayMs,
                    modifier = Modifier.weight(1f),
                )
            }
            HorizontalDivider(color = QingOutline.copy(alpha = 0.5f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SubscriptionStructureCell(
                    label = bilingual("最高月费订阅", "Highest Monthly"),
                    value = formatCny(state.mostExpensiveMonthlyCnyCents),
                    cents = state.mostExpensiveMonthlyCnyCents,
                    revealed = revealed,
                    // 第二排晚 120ms：四格从上到下依次亮起，不是四盏灯同时开
                    startDelayMillis = StatsAmountStartDelayMs + 120L,
                    subValue = state.mostExpensiveName,
                    modifier = Modifier.weight(1f),
                )
                SubscriptionStructureCell(
                    label = bilingual("需手动续费", "Manual Renewal"),
                    value = "${state.manualRenewalCount} ${bilingual("项", "")}".trim(),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun SubscriptionStructureCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    subValue: String? = null,
    /** 金额型数值传分，走滚动；计数型（「3 项」）留 null，直接显示文本。 */
    cents: Long? = null,
    revealed: Boolean = false,
    startDelayMillis: Long = StatsAmountStartDelayMs,
) {
    Column(
        modifier = modifier.padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = QingTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (cents != null) {
            AnimatedAmountText(
                targetCents = if (revealed) cents else 0L,
                style = MaterialTheme.typography.titleMedium,
                color = QingText,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Start,
                startDelayMillis = startDelayMillis,
            )
        } else {
            AutoSizeAmountText(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = QingText,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Start,
            )
        }
        if (!subValue.isNullOrBlank()) {
            Text(
                text = subValue,
                style = MaterialTheme.typography.labelSmall,
                color = QingPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SubscriptionPendingCancelBanner(
    pendingCancelCount: Int,
    monthlySavingsCents: Long,
    onClick: () -> Unit,
) {
    val (revealModifier, revealed) = rememberViewportReveal()
    val reduceMotion = rememberReduceMotion()
    // 从左侧推入 24dp 并淡入，只播一次。
    // 刻意不做循环呼吸：这是「待取消」的提示，一直闪会制造焦虑，
    // 而且常驻动画在低端机上是实打实的耗电。
    val appear by animateQingFloat(
        targetValue = if (revealed) 1f else 0f,
        animationSpec = QingMotionTokens.tweenSpec(
            reduceMotion = reduceMotion,
            durationMillis = QingMotionTokens.durationPush,
            easing = QingMotionTokens.easeProgress,
        ),
        label = "pending-banner",
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = appear
                translationX = (1f - appear) * 24.dp.toPx()
            }
            .then(revealModifier)
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = QingWarningContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Savings,
                contentDescription = null,
                tint = QingWarning,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = bilingual(
                    "已标记 $pendingCancelCount 项准备取消，退订后每月可省 ${formatCny(monthlySavingsCents)}",
                    "$pendingCancelCount marked to cancel · save ${formatCny(monthlySavingsCents)}/mo",
                ),
                style = MaterialTheme.typography.bodySmall,
                color = QingWarning,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Default.KeyboardArrowRight,
                contentDescription = null,
                tint = QingWarning,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SubscriptionRankingCard(
    items: List<SubscriptionRankItem>,
    onOpenAll: () -> Unit,
) {
    val (revealModifier, revealed) = rememberViewportReveal()
    WalletCardSurface(
        modifier = Modifier.fillMaxWidth().then(revealModifier),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = bilingual("订阅月费排行", "Top Subscriptions (Monthly)"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = QingText,
                )
                Text(
                    text = bilingual("管理全部 ›", "Manage ›"),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = QingPrimary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onOpenAll)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            items.forEachIndexed { index, item ->
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = QingText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${item.cadenceLabel} · ${item.channel}" +
                                    if (item.pendingCancel) " · 待取消" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (item.pendingCancel) QingWarning else QingTextSecondary,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Column(horizontalAlignment = Alignment.End) {
                            AnimatedAmountText(
                                targetCents = if (revealed) item.monthlyCnyCents else 0L,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = QingText,
                                textAlign = TextAlign.End,
                                startDelayMillis = StatsAmountStartDelayMs,
                                formatter = { formatCny(it) + "/月" },
                            )
                            AnimatedPercentText(
                                fraction = item.percentage,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = QingTextSecondary,
                                revealed = revealed,
                                startDelayMillis = StatsAmountStartDelayMs +
                                    QingMotionTokens.staggerDelayMillis(index).toLong(),
                            )
                        }
                    }
                    AnimatedRatioBar(
                        ratio = item.percentage,
                        revealed = revealed,
                        delayMillis = QingMotionTokens.staggerDelayMillis(index),
                        color = if (item.pendingCancel) QingWarning else QingPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SubscriptionBreakdownCard(
    title: String,
    items: List<SubscriptionBreakdownItem>,
) {
    val (revealModifier, revealed) = rememberViewportReveal()
    WalletCardSurface(
        modifier = Modifier.fillMaxWidth().then(revealModifier),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = QingText,
            )
            items.forEachIndexed { index, item ->
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${item.label}（${item.count} 项）",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = QingText,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "${formatCny(item.monthlyCnyCents)}/月 · ",
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = QingPrimaryDeep,
                                maxLines = 1,
                            )
                            // 条在长的同时百分比从 0 数上去：一个动作两处表达
                            AnimatedPercentText(
                                fraction = item.percentage,
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = QingPrimaryDeep,
                                revealed = revealed,
                                startDelayMillis = StatsAmountStartDelayMs +
                                    QingMotionTokens.staggerDelayMillis(index).toLong(),
                            )
                        }
                    }
                    AnimatedRatioBar(
                        ratio = item.percentage,
                        revealed = revealed,
                        delayMillis = QingMotionTokens.staggerDelayMillis(index),
                        color = QingPrimary.copy(alpha = 0.78f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SubscriptionForecastCard(
    forecast: List<MonthlyForecastPoint>,
    peakMonth: MonthlyForecastPoint?,
) {
    if (forecast.isEmpty()) return
    val defaultSelectedIndex = remember(forecast, peakMonth) {
        if (peakMonth != null) {
            forecast.indexOfFirst { it.year == peakMonth.year && it.month == peakMonth.month }
                .coerceAtLeast(0)
        } else {
            0
        }
    }
    var selectedIndex by remember(forecast) { mutableIntStateOf(defaultSelectedIndex) }
    val selectedPoint = forecast.getOrNull(selectedIndex)
    val (revealModifier, revealed) = rememberViewportReveal()
    val reduceMotion = rememberReduceMotion()

    WalletCardSurface(
        modifier = Modifier.fillMaxWidth().then(revealModifier),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 标题与峰值放同一行：峰值是对这张图的结论，不是副标题，
            // 单起一行会把标题下面的空间吃掉，还得再占一次视线。
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = bilingual("未来 12 个月续费预测", "12-Month Renewal Forecast"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = QingText,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (peakMonth != null) {
                    // 850ms ≈ 柱子生长结束；峰值结论比柱子晚一步出现，
                    // 先给证据再给判断，不然胶囊会像提前剧透。
                    // 同 AnimatedRatioBar：State 在绘制期读，避免每帧重组标题行
                    val peakAppear = animateQingFloat(
                        targetValue = if (revealed) 1f else 0f,
                        animationSpec = QingMotionTokens.tweenSpec(
                            reduceMotion = reduceMotion,
                            durationMillis = QingMotionTokens.durationBar,
                            delayMillis = QingMotionTokens.delayPeakPill,
                            easing = QingMotionTokens.easeProgress,
                        ),
                        label = "peak-pill",
                    )
                    Text(
                        text = bilingual(
                            "峰值 ${peakMonth.year}年${peakMonth.month}月",
                            "Peak ${yearMonthShortLabel(peakMonth.year, peakMonth.month)}",
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = QingWarning,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .graphicsLayer {
                                alpha = peakAppear.value
                                // 0.94 → 1 的轻微放大：像被「放」上去，不是淡出来
                                scaleX = 0.94f + 0.06f * peakAppear.value
                                scaleY = 0.94f + 0.06f * peakAppear.value
                            }
                            .clip(RoundedCornerShape(50))
                            .background(QingWarningContainer)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
            SubscriptionForecastBarChart(
                forecast = forecast,
                peakMonth = peakMonth,
                selectedIndex = selectedIndex,
                onSelectIndex = { selectedIndex = it },
                revealed = revealed,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(172.dp),
            )
            if (selectedPoint != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(QingMintSoft.copy(alpha = 0.65f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = bilingual(
                            "${selectedPoint.year}年${selectedPoint.month}月 · ${selectedPoint.occurrenceCount} 笔续费",
                            "${yearMonthShortLabel(selectedPoint.year, selectedPoint.month)} · ${selectedPoint.occurrenceCount} renewals",
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = QingPrimaryDeep,
                    )
                    AnimatedAmountText(
                        targetCents = selectedPoint.totalCnyCents,
                        style = MaterialTheme.typography.labelLarge,
                        color = QingPrimaryDeep,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.End,
                        // 换选中的月份要重滚，否则数字会保持上一个月的值不变
                        animationKey = "${selectedPoint.year}-${selectedPoint.month}",
                    )
                }
            }
        }
    }
}

@Composable
private fun SubscriptionForecastBarChart(
    forecast: List<MonthlyForecastPoint>,
    peakMonth: MonthlyForecastPoint?,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
    revealed: Boolean = false,
) {
    if (forecast.isEmpty()) return
    val reduceMotion = rememberReduceMotion()
    val maxCents = forecast.maxOfOrNull { it.totalCentsOrZero() }?.coerceAtLeast(1L) ?: 1L
    val outlineColor = QingOutline
    val labelColor = QingTextSecondary
    val normalBarColor = QingPrimary.copy(alpha = 0.28f)
    val selectedBarColor = QingPrimary
    val chartDesc = bilingual("未来 12 个月续费预测柱状图", "12-month subscription renewal forecast chart")
    // 整张图共用一个进度（900ms 内走完），每根柱子按 index × 55ms 错峰起步，
    // 和支出页日柱图同一套节奏；不做单柱独立弹簧，31 根柱会变成 31 个动画对象。
    val grow = animateQingFloat(
        targetValue = if (revealed) 1f else 0f,
        animationSpec = QingMotionTokens.tweenSpec(
            reduceMotion = reduceMotion,
            durationMillis = QingMotionTokens.durationChart,
            easing = QingMotionTokens.easeProgress,
        ),
        label = "forecast-grow",
    )

    val monthLanguage = AppLanguage.current()
    val monthLabels = remember(forecast, monthLanguage) {
        forecast.map { monthShortLabel(it.month, monthLanguage) }
    }
    Spacer(
        modifier = modifier
            .semantics { contentDescription = chartDesc }
            .pointerInput(forecast) {
                detectTapGestures { position ->
                    val leftPad = 38.dp.toPx()
                    val rightPad = 6.dp.toPx()
                    val chartWidth = size.width.toFloat() - leftPad - rightPad
                    if (chartWidth <= 0f) return@detectTapGestures
                    if (position.x in leftPad..(leftPad + chartWidth)) {
                        val slot = chartWidth / forecast.size
                        val idx = ((position.x - leftPad) / slot).toInt().coerceIn(0, forecast.lastIndex)
                        onSelectIndex(idx)
                    }
                }
            }
            .drawWithCache {
                val leftPad = 38.dp.toPx()
                val rightPad = 6.dp.toPx()
                val topPad = 12.dp.toPx()
                val bottomPad = 20.dp.toPx()
                val chartWidth = (size.width - leftPad - rightPad).coerceAtLeast(1f)
                val chartHeight = (size.height - topPad - bottomPad).coerceAtLeast(1f)
                val slot = chartWidth / forecast.size
                val barWidth = (slot * 0.56f).coerceAtLeast(6f)

                val axisPaint = Paint().apply {
                    color = labelColor.toArgb()
                    textSize = 9.sp.toPx()
                    isAntiAlias = true
                    textAlign = Paint.Align.RIGHT
                }
                val monthPaint = Paint().apply {
                    color = labelColor.toArgb()
                    textSize = 9.sp.toPx()
                    isAntiAlias = true
                    textAlign = Paint.Align.CENTER
                }

                val axisLabels = List(4) { index -> "¥${(maxCents * (3 - index) / 3) / 100}" }
                val gridColor = outlineColor.copy(alpha = 0.7f)
                onDrawBehind {
                    val progress = grow.value
                    for (i in 0..3) {
                        val y = topPad + chartHeight * (i / 3f)
                        drawLine(
                            color = gridColor,
                            start = Offset(leftPad, y),
                            end = Offset(leftPad + chartWidth, y),
                            strokeWidth = 1.dp.toPx(),
                        )
                        drawContext.canvas.nativeCanvas.drawText(
                            axisLabels[i],
                            leftPad - 5.dp.toPx(),
                            y + 3.dp.toPx(),
                            axisPaint,
                        )
                    }

                    forecast.forEachIndexed { index, point ->
                        val x = leftPad + index * slot + (slot - barWidth) / 2f
                        val itemProgress = (((progress * 900f) - index * 55f) / 260f).coerceIn(0f, 1f)
                        val ratio = (point.totalCnyCents.toFloat() / maxCents.toFloat()) * itemProgress
                        val barHeight = (ratio * chartHeight).coerceAtLeast(
                            if (point.totalCnyCents > 0L) 3.dp.toPx() else 0f,
                        )
                        val top = topPad + chartHeight - barHeight
                        val isPeak = peakMonth != null &&
                            point.year == peakMonth.year &&
                            point.month == peakMonth.month
                        val isSelected = index == selectedIndex
                        val color = if (isSelected) selectedBarColor else normalBarColor
                        if (barHeight > 0f) {
                            val radius = min(barWidth / 2f, barHeight / 2f)
                            drawRoundRect(
                                color = color,
                                topLeft = Offset(x, top),
                                size = Size(barWidth, barHeight),
                                cornerRadius = CornerRadius(radius, radius),
                            )
                        }
                        if (index % 2 == 0 || isPeak || isSelected) {
                            drawContext.canvas.nativeCanvas.drawText(
                                monthLabels[index],
                                x + barWidth / 2f,
                                size.height - 3.dp.toPx(),
                                monthPaint,
                            )
                        }
                    }
                }
            },
    )
}

private fun MonthlyForecastPoint.totalCentsOrZero(): Long = totalCnyCents.coerceAtLeast(0L)

@Composable
private fun StatsSummaryCard(
    totalCents: Long,
    dailyAverageCents: Long,
    balanceCents: Long,
    comparison: MonthComparison,
    type: TransactionType,
    period: StatsPeriod,
    isLoaded: Boolean,
) {
    val income = type == TransactionType.INCOME
    val annual = period == StatsPeriod.YEAR
    val totalLabel = when {
        annual && income -> tr("全年总收入")
        annual -> tr("全年总支出")
        income -> tr("本月总收入")
        else -> tr("本月总支出")
    }
    val totalColor = if (income) QingAmountIncome else QingAmountExpense
    val mutedOnContainer = qingColors.textSecondary
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = totalLabel,
            style = MaterialTheme.typography.labelMedium,
            color = mutedOnContainer,
        )
        // 总金额是整页的视觉锚点：进页面从 0 滚到本期总额，换月/换收支方向时
        // 也会重新计数，比数字直接跳变更容易让人确认自己看的是新周期。
        // 不传 animationKey：默认 key 就是金额本身，金额没变不重播，
        // 避免每次数据刷新都把用户已经读到的数字抹回 0。
        // 首帧查询未返回时显示「—」：0.00 会被读成「本月没花钱」。
        if (isLoaded) {
            AnimatedAmountText(
                targetCents = totalCents,
                style = QingTypeTokens.heroAmount,
                color = totalColor,
                fontWeight = FontWeight.Bold,
                startDelayMillis = StatsAmountStartDelayMs,
            )
        } else {
            Text(
                text = "—",
                style = QingTypeTokens.heroAmount,
                color = totalColor,
                fontWeight = FontWeight.Bold,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            SummaryMetric(
                label = if (income) tr("日均收入") else tr("日均支出"),
                modifier = Modifier.weight(1f),
            ) {
                // 日均和总金额同为「金额读数」，滚动规则保持一致；字号仍用 titleMedium，
                // 不抢总金额的层级。
                if (isLoaded) {
                    AnimatedAmountText(
                        targetCents = dailyAverageCents,
                        style = MaterialTheme.typography.titleMedium,
                        color = qingColors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Start,
                        startDelayMillis = StatsAmountStartDelayMs,
                    )
                } else {
                    Text(
                        text = "—",
                        style = MaterialTheme.typography.titleMedium,
                        color = qingColors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Start,
                    )
                }
            }
            SummaryMetric(
                label = tr("结余"),
                modifier = Modifier.weight(1f),
            ) {
                // 正负号不参与滚动：只把绝对值交给 AnimatedAmountText，符号由 formatter
                // 按当前结余补回去。否则负数会被逐帧插值（−100 → +50 之类），
                // 读数会穿过 0，滚动中甚至短暂显示成相反的符号。
                if (isLoaded) {
                    AnimatedAmountText(
                        targetCents = abs(balanceCents),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (balanceCents >= 0) QingAmountIncome else QingAmountExpense,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Start,
                        startDelayMillis = StatsAmountStartDelayMs,
                        formatter = { cents ->
                            (if (balanceCents >= 0) "+" else "−") + formatCny(cents)
                        },
                    )
                } else {
                    Text(
                        text = "—",
                        style = MaterialTheme.typography.titleMedium,
                        color = mutedOnContainer,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Start,
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            SummaryMetric(
                label = if (annual) tr("较上一年") else tr("较上月"),
                modifier = Modifier.weight(1f),
            ) {
                ComparisonValue(comparison = comparison, type = type)
            }
            SummaryMetric(
                label = if (annual) tr("上一年金额") else tr("上月金额"),
                modifier = Modifier.weight(1f),
            ) {
                if (!isLoaded) {
                    // 还没算出来时不能写成「上月无数据」：那是查询后的结论。
                    Text(
                        text = "—",
                        style = MaterialTheme.typography.labelSmall,
                        color = mutedOnContainer,
                        maxLines = 1,
                    )
                } else if (comparison.previousCents > 0L) {
                    // 与上方 KPI 同延迟滚动：同一屏里的金额要么都动、要么都不动，
                    // 只让主数值动而「上月金额」静止，视觉上会显得残缺。
                    AnimatedAmountText(
                        targetCents = comparison.previousCents,
                        style = MaterialTheme.typography.titleMedium,
                        color = mutedOnContainer,
                        textAlign = TextAlign.Start,
                        startDelayMillis = StatsAmountStartDelayMs,
                    )
                } else {
                    Text(
                        text = if (annual) tr("上一年无数据") else tr("上月无数据"),
                        style = MaterialTheme.typography.labelSmall,
                        color = mutedOnContainer,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 汇总卡的单个指标：标签在上、金额在下。
 *
 * 原来是三列平分，结余列只有 ~87dp，`−¥16,310.76` 这类 11 字符金额按字符数分档
 * 不会缩字号，直接被父容器裁掉。改成两行两列后每列 ~138dp，金额完整可见。
 */
@Composable
private fun SummaryMetric(
    label: String,
    modifier: Modifier = Modifier,
    value: @Composable () -> Unit,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = QingPrimaryDeep.copy(alpha = 0.72f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        value()
    }
}

@Composable
private fun DayStatsSummaryCard(
    summary: DayStatsSummary,
) {
    val balance = (if (summary.balanceCents >= 0) "+" else "−") +
        formatCny(abs(summary.balanceCents))
    val (revealModifier, revealed) = rememberViewportReveal()
    WalletCardSurface(
        modifier = Modifier.fillMaxWidth().then(revealModifier),
        hero = true,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DaySummaryMetric(
                    label = tr("当日支出"),
                    value = if (summary.isLoaded) formatCny(summary.expenseCents) else "—",
                    cents = if (summary.isLoaded) summary.expenseCents else null,
                    revealed = revealed,
                    color = QingAmountExpense,
                    modifier = Modifier.weight(1f),
                )
                DaySummaryMetric(
                    label = tr("当日收入"),
                    value = if (summary.isLoaded) formatCny(summary.incomeCents) else "—",
                    cents = if (summary.isLoaded) summary.incomeCents else null,
                    revealed = revealed,
                    color = QingAmountIncome,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DaySummaryMetric(
                    label = tr("当日结余"),
                    value = if (summary.isLoaded) balance else "—",
                    // 结余可正可负：绝对值参与滚动，符号由 formatter 补，
                    // 否则负数的滚动会经过 0 再变负，读起来像先归零再欠钱
                    cents = if (summary.isLoaded) abs(summary.balanceCents) else null,
                    formatter = { (if (summary.balanceCents >= 0) "+" else "−") + formatCny(it) },
                    revealed = revealed,
                    color = if (summary.balanceCents >= 0) QingAmountIncome else QingAmountExpense,
                    modifier = Modifier.weight(1f),
                )
                DaySummaryMetric(
                    label = tr("当日交易笔数"),
                    value = if (summary.isLoaded) "${summary.transactionCount} ${tr("笔")}" else "—",
                    color = QingPrimaryDeep,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun DaySummaryMetric(
    label: String,
    value: String,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier,
    cents: Long? = null,
    formatter: ((Long) -> String)? = null,
    revealed: Boolean = false,
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = QingPrimaryDeep.copy(alpha = 0.72f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // 金额滚，笔数（cents == null）不动：让「3 笔」也数一遍是噪音不是信息。
        when {
            cents == null -> AutoSizeAmountText(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = color,
                fontWeight = FontWeight.Bold,
            )
            else -> AnimatedAmountText(
                targetCents = if (revealed) cents else 0L,
                style = MaterialTheme.typography.titleMedium,
                color = color,
                fontWeight = FontWeight.Bold,
                startDelayMillis = StatsAmountStartDelayMs,
                formatter = formatter ?: ::formatCny,
            )
        }
    }
}

@Composable
private fun ComparisonValue(comparison: MonthComparison, type: TransactionType) {
    // 统一交给 AnimatedTrendBadge：箭头、一位小数，以及「支出涨=红 / 收入涨=绿」的
    // 颜色语义都收在组件里，统计页不再维护第二套环比渲染，两处对同一个百分比的
    // 精度与配色不会漂移。徽章还会等 KPI 数字滚完再弹入，读起来因果更顺。
    // label 传空串：外层 SummaryMetric 已经有「较上月 / 较上一年」标签，
    // 这里只要箭头和百分比，避免同一行出现两遍「较上月」。
    // animationKey 用 comparison：换月时即使百分比恰好相同，也重播一次入场。
    AnimatedTrendBadge(
        percentChange = comparison.percentChange,
        isExpense = type == TransactionType.EXPENSE,
        label = "",
        // 数字本身要等 200ms 才开滚、滚 800ms，徽章再叠在它后面弹入；
        // 否则会出现「百分比已经出来了，金额还在数」的因果倒置。
        startDelayMillis = (StatsAmountStartDelayMs + QingMotionTokens.durationKpi).toInt(),
        animationKey = comparison,
    )
}

/**
 * 分类环图卡片：默认按父分类聚合；点有子分类的父分类下钻到子分类，
 * 并提供明确的返回父层入口。子层里父分类自己直接记账的部分单独列为
 * 「未细分」，保证各段之和仍等于父分类总额，不会留下无解释的空洞。
 */
@Composable
private fun CategoryDonutCard(
    stats: List<CategoryStat>,
    totalCents: Long,
    type: TransactionType,
    transactions: List<TransactionEntity>,
    onCategoryClick: (String) -> Unit,
) {
    val context = LocalContext.current
    val catalog = remember(context) { CategoryCatalog.get(context) }
    val allCategories by catalog.categories.collectAsState()
    val activeCategories = remember(allCategories) { allCategories.filter { !it.isDeleted } }
    // null = 父层；否则是正在下钻查看的父分类 key。
    var drilldownParentKey by remember(stats, totalCents, type) { mutableStateOf<String?>(null) }
    val drilldownParent = drilldownParentKey?.let { key ->
        activeCategories.firstOrNull { it.id == key && it.parentId == null }
    }
    LaunchedEffect(stats, drilldownParentKey) {
        if (drilldownParentKey != null && stats.none { it.categoryKey == drilldownParentKey }) {
            drilldownParentKey = null
        }
    }
    val childStats = remember(transactions, type, drilldownParent, activeCategories) {
        drilldownParent?.let { parent ->
            StatsAggregation.subdivisionStats(
                transactions = transactions,
                type = type,
                parentKey = parent.id,
                childKeys = CategoryHierarchy.childrenOf(activeCategories, parent.id).map { it.id },
            )
        }.orEmpty()
    }
    val visibleStats = if (drilldownParent != null) childStats else stats
    val visibleTotal = if (drilldownParent != null) {
        stats.firstOrNull { it.categoryKey == drilldownParent.id }?.totalCents
            ?: childStats.sumOf { it.totalCents }
    } else {
        totalCents
    }
    // 环图与图例共用同一个选中分类：点扇区高亮、点图例行去账单，两者互不抢状态。
    var selectedCategory by remember(drilldownParentKey, stats) { mutableStateOf<String?>(null) }
    val (revealModifier, revealed) = rememberViewportReveal()
    WalletCardSurface(modifier = Modifier.fillMaxWidth().then(revealModifier)) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (drilldownParent != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(onClick = { drilldownParentKey = null }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = tr("返回全部分类"),
                            tint = QingPrimaryDeep,
                        )
                    }
                    Text(
                        text = "${tr(drilldownParent.name)} · ${tr("子分类")}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = { drilldownParentKey = null }) {
                        Text(tr("返回"))
                    }
                }
            } else {
                SectionHeader(tr("分类占比"))
            }
            CategoryPieChart(
                stats = visibleStats,
                totalCents = visibleTotal,
                centerLabel = if (drilldownParent != null) {
                    "${tr(drilldownParent.name)} · ${tr("子分类")}"
                } else if (type == TransactionType.INCOME) {
                    tr("总收入")
                } else {
                    tr("总支出")
                },
                // 环外不再有引线与标签，高度按圆环本体给：短边一半减去留白就是半径。
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
                selectedCategory = selectedCategory,
                onSliceClick = { clicked ->
                    // 只有父层才有「点父下钻」；子层的点击保持原来的选中/取消行为。
                    if (drilldownParent == null && clicked != null &&
                        CategoryHierarchy.hasChildren(activeCategories, clicked)
                    ) {
                        selectedCategory = null
                        drilldownParentKey = clicked
                    } else {
                        selectedCategory = clicked
                    }
                },
            )
            if (drilldownParent != null && visibleStats.isEmpty()) {
                Text(
                    text = tr("这个父分类下暂无账目。"),
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // 级联而不是齐滚：20 行金额同时跳数字像老虎机，逐行错开 60ms
                // 才读得出「从多到少」的顺序。
                visibleStats.forEachIndexed { index, stat ->
                    val isDirectBucket = drilldownParent != null &&
                        stat.categoryKey == drilldownParent.id
                    val drillable = drilldownParent == null &&
                        CategoryHierarchy.hasChildren(activeCategories, stat.categoryKey)
                    CategoryLegendRow(
                        stat = stat,
                        selected = stat.categoryKey == selectedCategory,
                        revealed = revealed,
                        index = index,
                        label = if (isDirectBucket) {
                            tr("「%s」未细分").format(tr(drilldownParent.name))
                        } else {
                            null
                        },
                        showsDrilldown = drillable,
                        onClick = {
                            when {
                                drillable -> {
                                    selectedCategory = null
                                    drilldownParentKey = stat.categoryKey
                                }
                                else -> onCategoryClick(stat.categoryKey)
                            }
                        },
                    )
                }
            }
        }
    }
}

/** 账户分布列表的金额列定宽（右侧还有 16dp 箭头，故比图例列窄）。 */
private val AccountAmountColumnWidth = 88.dp

/** 百分比列定宽。必须是定值：区间宽会让每行框宽随内容浮动，右边缘就齐不了。 */
private val PercentColumnWidth = 52.dp

/** 金额列定宽。按最长可能值（¥88888.88）留够，宁可有富余也不能随内容浮动。 */
private val AmountColumnWidth = 96.dp

/**
 * 图例行：色块 + 分类名 + 百分比 + 金额。
 *
 * 色块用的是 [categoryColor]，和扇区同一份颜色映射，不在这里另算一遍，
 * 否则图例颜色和饼图对不上时用户就只能靠猜。选中分类时整行铺一层 surfaceVariant，
 * 环图与图例互相指认。
 */
@Composable
private fun CategoryLegendRow(
    stat: CategoryStat,
    selected: Boolean,
    onClick: () -> Unit,
    revealed: Boolean = true,
    index: Int = 0,
    label: String? = null,
    showsDrilldown: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) QingSurfaceVariant else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(50))
                .background(categoryColor(stat.categoryKey)),
        )
        Text(
            text = label ?: tr(categoryDisplayName(stat.categoryKey)),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // 两列宽度必须是**定值**，不能是 widthIn 区间。
        //
        // widthIn(min = 48.dp, max = 52.dp) 看着像"够宽就行"，实际每行的框宽
        // 仍会随内容在 48~52 之间浮动：contentAlignment = CenterEnd 只保证内容
        // 贴住「自己这个框」的右边，框与框的右边缘并不齐。
        // 截图实测：¥2.00 比 ¥4.00 左移 27px，两者字形宽度一模一样；
        // 百分比列的 4.3% 同样比 48.4% 左偏。宽度钉死后右边缘才是常量。
        Box(
            modifier = Modifier.width(PercentColumnWidth),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(
                text = categoryPercentText(stat.percentage),
                style = MaterialTheme.typography.labelMedium,
                color = QingTextSecondary,
                maxLines = 1,
            )
        }
        Box(
            modifier = Modifier.width(AmountColumnWidth),
            contentAlignment = Alignment.CenterEnd,
        ) {
            AnimatedAmountText(
                targetCents = if (revealed) stat.totalCents else 0L,
                style = MaterialTheme.typography.bodyMedium,
                color = QingText,
                fontWeight = FontWeight.SemiBold,
                startDelayMillis = StatsAmountStartDelayMs +
                    QingMotionTokens.staggerDelayMillis(index).toLong(),
            )
        }
        if (showsDrilldown) {
            Icon(
                imageVector = Icons.Filled.KeyboardArrowRight,
                contentDescription = tr("查看子分类"),
                tint = QingTextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun DailyTrendCard(
    dailyTotals: List<DailyTotal>,
    dailyAverageCents: Long,
    monthKey: String,
    onOpenLedger: (Int) -> Unit,
) {
    var selectedDay by remember(dailyTotals, monthKey) {
        mutableIntStateOf(dailyTotals.maxByOrNull { it.totalCents }?.day ?: 1)
    }
    // 图表形态只是展示偏好，不必落库；用 rememberSaveable 保证转屏、切后台回来不重置。
    var lineMode by rememberSaveable(monthKey) { mutableStateOf(false) }
    val chartStyle = if (lineMode) DailyChartStyle.LINE else DailyChartStyle.BARS
    WalletCardSurface(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = tr("每日趋势"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // 柱/线切换：柱状看单日峰值，折线看整月起伏，两种都能读，让人自己选。
                Row(
                    modifier = Modifier.padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ChartStyleChip(text = tr("柱"), selected = !lineMode) { lineMode = false }
                    ChartStyleChip(text = tr("线"), selected = lineMode) { lineMode = true }
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(QingMintSoft)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = tr("日均"),
                        style = MaterialTheme.typography.labelSmall,
                        color = QingPrimaryDeep,
                        maxLines = 1,
                    )
                    AutoSizeAmountText(
                        text = formatCny(dailyAverageCents),
                        style = MaterialTheme.typography.labelSmall,
                        color = QingPrimaryDeep,
                        textAlign = TextAlign.End,
                        modifier = Modifier.widthIn(max = 96.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .pointerInput(dailyTotals, monthKey) {
                        awaitEachGesture {
                            awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            var tappedPosition: Offset? = null
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull() ?: break
                                if (!change.pressed) {
                                    if (!change.isConsumed) tappedPosition = change.position
                                    break
                                }
                            }
                            val up = tappedPosition ?: return@awaitEachGesture
                            // 必须和 DailyBarChart 画布内的 leftPad 一致（都是 4dp）。
                            // 这里原本写 34dp，导致点第 10 天会选中第 11 天左右，越靠右偏得越多。
                            val leftPad = 4.dp.toPx()
                            val rightPad = 4.dp.toPx()
                            val chartWidth = size.width.toFloat() - leftPad - rightPad
                            if (chartWidth <= 0f || dailyTotals.isEmpty()) return@awaitEachGesture
                            if (up.x !in leftPad..(leftPad + chartWidth)) return@awaitEachGesture
                            val slot = chartWidth / dailyTotals.size
                            val index = ((up.x - leftPad) / slot).toInt()
                                .coerceIn(0, dailyTotals.lastIndex)
                            selectedDay = dailyTotals[index].day
                        }
                    },
            ) {
                DailyBarChart(
                    dailyTotals = dailyTotals,
                    monthKey = monthKey,
                    dayText = { day -> dayLabel(monthKey, day) },
                    modifier = Modifier.fillMaxSize(),
                    dailyAverageCents = dailyAverageCents,
                    style = chartStyle,
                )
            }
            TextButton(
                onClick = { onOpenLedger(selectedDay) },
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(tr("查看") + " " + dayLabel(monthKey, selectedDay) + " " + tr("账单"))
            }
        }
    }
}

@Composable
private fun MonthlyTrendCard(
    monthlyTotals: List<MonthlyTotal>,
    year: Int,
    type: TransactionType,
) {
    if (monthlyTotals.isEmpty()) return
    val amountColor = if (type == TransactionType.INCOME) QingAmountIncome else QingAmountExpense
    val (revealModifier, revealed) = rememberViewportReveal()
    var lineMode by rememberSaveable(year) { mutableStateOf(false) }
    val chartStyle = if (lineMode) DailyChartStyle.LINE else DailyChartStyle.BARS
    // 复用日柱图：MonthlyTotal 的 month 正好是 1..12，喂给 DailyTotal.day 就能
    // 得到完全一致的柱宽、圆角、交错生长和折线；月度趋势原先那排横向进度条
    // 是全页唯一竖不起来的图，放在日柱图旁边像两个 App。
    val series = remember(monthlyTotals) {
        monthlyTotals.map { DailyTotal(day = it.month, totalCents = it.totalCents) }
    }
    val monthlyAverage = remember(monthlyTotals) {
        if (monthlyTotals.isEmpty()) 0L else monthlyTotals.sumOf { it.totalCents } / monthlyTotals.size
    }

    WalletCardSurface(
        modifier = Modifier.fillMaxWidth().then(revealModifier),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = tr("月度趋势"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        modifier = Modifier.padding(end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        ChartStyleChip(text = tr("柱"), selected = !lineMode) { lineMode = false }
                        ChartStyleChip(text = tr("线"), selected = lineMode) { lineMode = true }
                    }
                    Text(
                        text = yearLabel(year),
                        style = MaterialTheme.typography.labelSmall,
                        color = QingPrimaryDeep,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(QingMintSoft)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp),
            ) {
                DailyBarChart(
                    dailyTotals = series,
                    monthKey = year.toString(),
                    dayText = { month -> "$month 月" },
                    modifier = Modifier.fillMaxSize(),
                    barColor = amountColor.copy(alpha = 0.30f),
                    selectedColor = amountColor,
                    dailyAverageCents = monthlyAverage,
                    style = chartStyle,
                    labelEvery = { month -> month % 2 == 1 },
                )
            }
        }
    }
}

@Composable
private fun StatsLoadingIndicator() {
    // 首帧数据未到时占位：不画 0.00，也不画「本月还没有支出」。
    // 与账本页加载条目保持一致：整行居中一个进度圈。
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun EmptyStatsCard(
    type: TransactionType,
    period: StatsPeriod,
    onOpenLedger: () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    WalletCardSurface(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(50))
                    .background(QingMintSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ReceiptLong,
                    contentDescription = null,
                    tint = QingPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when (period) {
                        StatsPeriod.DAY -> if (type == TransactionType.INCOME) {
                            tr("这一天还没有收入")
                        } else {
                            tr("这一天还没有支出")
                        }
                        StatsPeriod.MONTH -> if (type == TransactionType.INCOME) {
                            tr("本月还没有收入")
                        } else {
                            tr("本月还没有支出")
                        }
                        StatsPeriod.YEAR -> if (type == TransactionType.INCOME) {
                            tr("该年还没有收入")
                        } else {
                            tr("该年还没有支出")
                        }
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = when (period) {
                        StatsPeriod.DAY -> tr("记账后这里会显示当天的分类构成。")
                        StatsPeriod.MONTH -> tr("记账后这里会显示分类占比和每日趋势。")
                        StatsPeriod.YEAR -> tr("记账后这里会显示分类占比和每月趋势。")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = QingTextSecondary,
                )
                Button(
                    onClick = onOpenLedger,
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Text(tr("去记一笔"))
                }
            }
        }
    }
}

@Composable
private fun CategoryDetailDialog(
    categoryKey: String,
    month: String,
    period: StatsPeriod,
    year: Int,
    selectedDate: StatsDate,
    type: TransactionType,
    transactions: List<TransactionEntity>,
    onDismiss: () -> Unit,
    onOpenLedger: () -> Unit,
    onOpenOtherCleanup: (() -> Unit)? = null,
    onOpenTransaction: (Long) -> Unit,
) {
    val rows = remember(transactions, categoryKey, type) {
        transactions
            .filter {
                it.type == type.name &&
                    it.category == categoryKey &&
                    it.currency == "CNY" &&
                    it.duplicateOfId == null &&
                    it.remoteReviewStatus !in ReviewStatus.NOT_COUNTED_IN_STATS
            }
            .sortedByDescending { it.timestamp }
    }
    val total = rows.sumOf { it.amountCents }
    val monthText = when (period) {
        StatsPeriod.DAY -> statsDateLabel(selectedDate)
        StatsPeriod.YEAR -> yearLabel(year)
        StatsPeriod.MONTH -> monthLabel(month)
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CategoryIcon(categoryKey = categoryKey, size = 40.dp)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 10.dp),
                    ) {
                        Text(
                            text = tr(categoryDisplayName(categoryKey)),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "$monthText · ${rows.size} ${tr("笔")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = QingTextSecondary,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = tr("关闭"))
                    }
                }
                WalletCardSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = if (type == TransactionType.INCOME) {
                                tr("该分类收入")
                            } else {
                                tr("该分类支出")
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = QingTextSecondary,
                        )
                        Text(
                            text = formatCny(total),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (type == TransactionType.INCOME) QingAmountIncome else QingAmountExpense,
                        )
                    }
                }
                if (onOpenOtherCleanup != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = onOpenOtherCleanup,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 46.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = qingColors.surfaceElevated,
                                contentColor = qingColors.textPrimary,
                            ),
                        ) {
                            Text(
                                text = tr("批量整理其他分类"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Button(
                            onClick = onOpenLedger,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 46.dp),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                text = tr("在账单中查看"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    Button(
                        onClick = onOpenLedger,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .heightIn(min = 46.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(tr("在账单中查看"))
                    }
                }
                if (rows.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(tr("该分类暂无记录"), color = QingTextSecondary)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(top = 8.dp),
                        contentPadding = PaddingValues(bottom = 48.dp),
                    ) {
                        items(rows, key = { it.id }) { transaction ->
                            CategoryDetailTransactionRow(
                                transaction = transaction,
                                type = type,
                                onClick = { onOpenTransaction(transaction.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayDetailDialog(
    month: String,
    day: Int,
    type: TransactionType,
    transactions: List<TransactionEntity>,
    onDismiss: () -> Unit,
    onOpenTransaction: (Long) -> Unit,
) {
    val rows = remember(transactions, day, type) {
        val calendar = Calendar.getInstance()
        transactions
            .filter {
                calendar.timeInMillis = it.timestamp
                calendar.get(Calendar.DAY_OF_MONTH) == day &&
                    it.type == type.name &&
                    it.currency == "CNY" &&
                    it.duplicateOfId == null &&
                    it.remoteReviewStatus !in ReviewStatus.NOT_COUNTED_IN_STATS
            }
            .sortedByDescending { it.timestamp }
    }
    val total = rows.sumOf { it.amountCents }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = dayLabel(month, day),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${rows.size} ${tr("笔")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = QingTextSecondary,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = tr("关闭"))
                    }
                }
                WalletCardSurface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = if (type == TransactionType.INCOME) tr("收入") else tr("支出"),
                            style = MaterialTheme.typography.labelMedium,
                            color = QingTextSecondary,
                        )
                        Text(
                            text = formatCny(total),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (type == TransactionType.INCOME) QingAmountIncome else QingAmountExpense,
                        )
                    }
                }
                if (rows.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(tr("暂无记录"), color = QingTextSecondary)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(top = 8.dp),
                        contentPadding = PaddingValues(bottom = 48.dp),
                    ) {
                        items(rows, key = { it.id }) { transaction ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = tr("查看账单详情"),
                                        onClick = { onOpenTransaction(transaction.id) },
                                    )
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CategoryIcon(categoryKey = transaction.category, size = 32.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = transaction.merchant.ifBlank { tr("未知商户") },
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sub = listOfNotNull(
                                        tr(categoryDisplayName(transaction.category)),
                                        SimpleDateFormat("HH:mm", Locale.CHINA)
                                            .format(Date(transaction.timestamp)),
                                        transaction.note.takeIf { it.isNotBlank() },
                                    ).joinToString(" · ")
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = QingTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = (if (type == TransactionType.EXPENSE) "−" else "+") +
                                        formatCny(transaction.amountCents),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (type == TransactionType.EXPENSE) QingAmountExpense else QingAmountIncome,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryDetailTransactionRow(
    transaction: TransactionEntity,
    type: TransactionType,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(
                role = Role.Button,
                onClickLabel = tr("查看账单详情"),
                onClick = onClick,
            )
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                .format(Date(transaction.timestamp)),
            style = MaterialTheme.typography.labelSmall,
            color = QingTextSecondary,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = transaction.merchant.ifBlank { tr("未知商户") },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = transaction.note,
                style = MaterialTheme.typography.labelSmall,
                color = QingTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = (if (type == TransactionType.EXPENSE) "−" else "+") +
                formatCny(transaction.amountCents),
            style = MaterialTheme.typography.titleSmall,
            color = if (type == TransactionType.EXPENSE) QingAmountExpense else QingAmountIncome,
            fontWeight = FontWeight.SemiBold,
        )
    }
    HorizontalDivider(color = QingOutline)
}

@Composable
private fun CompactMonthPickerButton(
    month: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(shape)
            .background(QingSurface)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.CalendarMonth,
            contentDescription = null,
            tint = QingPrimary,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = monthLabel(month),
            style = MaterialTheme.typography.labelMedium,
            color = QingPrimaryDeep,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            imageVector = Icons.Default.ArrowDropDown,
            contentDescription = null,
            tint = QingPrimary,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun CompactDateStepper(
    date: StatsDate,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    val canGoPrevious = date.year > StatsViewModel.MIN_YEAR
    val canGoNext = date.year < StatsViewModel.MAX_YEAR
    Row(
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(shape)
            .background(QingSurface),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onPrevious,
            enabled = canGoPrevious,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowLeft,
                contentDescription = tr("前一天"),
                tint = if (canGoPrevious) QingPrimary else QingTextSecondary.copy(alpha = 0.38f),
                modifier = Modifier.size(17.dp),
            )
        }
        Text(
            text = compactStatsDateLabel(date),
            style = MaterialTheme.typography.labelMedium,
            color = QingPrimaryDeep,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(horizontal = 2.dp, vertical = 6.dp),
        )
        IconButton(
            onClick = onNext,
            enabled = canGoNext,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowRight,
                contentDescription = tr("后一天"),
                tint = if (canGoNext) QingPrimary else QingTextSecondary.copy(alpha = 0.38f),
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

@Composable
private fun CompactYearStepper(
    year: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    val canGoPrevious = year > StatsViewModel.MIN_YEAR
    val canGoNext = year < StatsViewModel.MAX_YEAR
    Row(
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(shape)
            .background(QingSurface),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onPrevious,
            enabled = canGoPrevious,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowLeft,
                contentDescription = tr("上一年"),
                tint = if (canGoPrevious) QingPrimary else QingTextSecondary.copy(alpha = 0.38f),
                modifier = Modifier.size(17.dp),
            )
        }
        Text(
            text = yearLabel(year),
            style = MaterialTheme.typography.labelMedium,
            color = QingPrimaryDeep,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        IconButton(
            onClick = onNext,
            enabled = canGoNext,
            modifier = Modifier.size(32.dp),
        ) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowRight,
                contentDescription = tr("下一年"),
                tint = if (canGoNext) QingPrimary else QingTextSecondary.copy(alpha = 0.38f),
                modifier = Modifier.size(17.dp),
            )
        }
    }
}

private fun bilingual(zh: String, en: String): String =
    if (AppLanguage.current() == AppLanguage.ENGLISH) en else zh

private fun accountDisplayLabel(stat: AccountStat): String {
    if (AppLanguage.current() != AppLanguage.ENGLISH) return stat.displayName
    return when (stat.accountKey) {
        AccountNormalization.UNASSIGNED_ACCOUNT_KEY -> "Uncategorized Account"
        "微信" -> "WeChat"
        "支付宝" -> "Alipay"
        "现金" -> "Cash"
        "银行卡" -> "Bank Card"
        else -> stat.displayName
    }
}

private fun yearMonthShortLabel(year: Int, month: Int): String {
    if (AppLanguage.current() != AppLanguage.ENGLISH) return "${year}年${month}月"
    val cal = Calendar.getInstance().apply {
        clear()
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, month - 1)
    }
    return SimpleDateFormat("MMM yyyy", Locale.ENGLISH).format(cal.time)
}

internal fun compactStatsDateLabel(
    date: StatsDate,
    currentYear: Int = Calendar.getInstance().get(Calendar.YEAR),
    english: Boolean = AppLanguage.current() == AppLanguage.ENGLISH,
): String {
    if (date.year != currentYear) {
        return "%02d/%02d/%02d".format(Locale.US, date.year % 100, date.month, date.day)
    }
    if (!english) {
        return "${date.month}月${date.day}日"
    }
    val calendar = Calendar.getInstance().apply {
        clear()
        set(date.year, date.month - 1, date.day, 12, 0, 0)
    }
    return SimpleDateFormat("MMM d", Locale.ENGLISH).format(calendar.time)
}

private fun yearLabel(year: Int): String =
    if (AppLanguage.current() == AppLanguage.ENGLISH) year.toString() else "${year}年"

private fun monthShortLabel(month: Int, language: String): String {
    if (language != AppLanguage.ENGLISH) return "${month}月"
    val cal = Calendar.getInstance().apply {
        clear()
        set(Calendar.MONTH, month - 1)
    }
    return SimpleDateFormat("MMM", Locale.ENGLISH).format(cal.time)
}

private fun monthLabel(key: String): String {
    val parts = BudgetMonth.parse(key) ?: return key
    val cal = Calendar.getInstance().apply {
        clear()
        set(parts.year, parts.month - 1, 1)
    }
    val pattern = if (AppLanguage.current() == AppLanguage.ENGLISH) "MMM yyyy" else "yyyy年M月"
    val locale = if (AppLanguage.current() == AppLanguage.ENGLISH) Locale.ENGLISH else Locale.CHINA
    return SimpleDateFormat(pattern, locale).format(cal.time)
}

private fun dayLabel(monthKey: String, day: Int): String {
    val parts = BudgetMonth.parse(monthKey) ?: return day.toString()
    return if (AppLanguage.current() == AppLanguage.ENGLISH) {
        val cal = Calendar.getInstance().apply {
            clear()
            set(parts.year, parts.month - 1, 1)
        }
        val month = SimpleDateFormat("MMM", Locale.ENGLISH).format(cal.time)
        "$month $day"
    } else {
        "${parts.month}月${day}日"
    }
}

private fun statsDateLabel(date: StatsDate): String {
    val calendar = Calendar.getInstance().apply {
        clear()
        set(date.year, date.month - 1, date.day, 12, 0, 0)
    }
    val english = AppLanguage.current() == AppLanguage.ENGLISH
    val pattern = if (english) "MMM d, yyyy" else "yyyy年M月d日"
    val locale = if (english) Locale.ENGLISH else Locale.CHINA
    return SimpleDateFormat(pattern, locale).format(calendar.time)
}

/**
 * 柱状 / 折线的小切换片。
 *
 * 做成两个窄片而不是 [QingSegmentedControl]：这里只需要在两个形态之间切，
 * 用分段控件会把卡片标题挤没，视觉重量也过大。
 */
@Composable
private fun ChartStyleChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = if (selected) QingPrimaryDeep else QingTextSecondary,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) QingMintSoft else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/**
 * 订阅页的比例条：进入视口后从 0 长到目标宽度。
 *
 * 参数刻意和支出页柱子保持一致（barTween，无过冲），因为订阅页原先所有条
 * 都是「一出现就是终宽」，切过去像是两个不同的 App 拼起来的。
 */
@Composable
private fun AnimatedRatioBar(
    ratio: Float,
    revealed: Boolean,
    delayMillis: Int,
    color: Color,
    modifier: Modifier = Modifier,
    barHeight: Dp = 6.dp,
) {
    val reduceMotion = rememberReduceMotion()
    val target = if (revealed) ratio.coerceIn(0.03f, 1f) else 0f
    // 用 State 而不是 by 委托：在 graphicsLayer 里读 .value，
    // 动画走绘制阶段，不触发重组（by 会在组合期解包，每帧重组一次）。
    val filled = animateQingFloat(
        targetValue = target,
        animationSpec = QingMotionTokens.barTween<Float>(reduceMotion, delayMillis),
        label = "subscription-ratio-bar",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight)
            .clip(RoundedCornerShape(50))
            .background(QingSurfaceVariant),
    ) {
        // 用 scaleX 而不是 fillMaxWidth(fraction)：改宽度每帧都会触发布局，
        // 改缩放只走绘制阶段。账本页一屏十几根条，这一项省下来的正是掉帧来源。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(barHeight)
                .graphicsLayer {
                    scaleX = filled.value
                    transformOrigin = TransformOrigin(0f, 0.5f)
                }
                .clip(RoundedCornerShape(50))
                .background(color),
        )
    }
}
