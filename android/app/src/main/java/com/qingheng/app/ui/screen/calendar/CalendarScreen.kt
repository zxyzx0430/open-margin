package com.qingheng.app.ui.screen.calendar

import com.qingheng.app.ui.motion.JourneyResponse
import com.qingheng.app.ui.motion.journeyDrawerEntry

import com.qingheng.app.ui.components.QingSwitch
import android.util.LruCache
import androidx.compose.ui.layout.layout
import com.qingheng.app.ui.theme.QingMotionTokens
import com.qingheng.app.ui.theme.qingAnimateTo
import com.qingheng.app.ui.theme.rememberReduceMotion
import com.qingheng.app.ui.theme.QingAmountIncome
import com.qingheng.app.ui.theme.QingAmountExpense
import com.qingheng.app.ui.components.MonthPickerDialog

import android.content.Context
import android.icu.util.ChineseCalendar
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.qingheng.app.data.budget.BudgetMonth
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.SubscriptionEntity
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.i18n.AppLanguage
import com.qingheng.app.i18n.CalendarDateText
import com.qingheng.app.i18n.tr
import com.qingheng.app.ui.components.AutoSizeAmountText
import com.qingheng.app.ui.components.SoftBadge
import com.qingheng.app.ui.components.StatusTone
import com.qingheng.app.ui.components.formatCny
import com.qingheng.app.ui.screen.stats.StatsTransactionPolicy
import com.qingheng.app.ui.screen.subscriptions.EditSubscriptionSheet
import com.qingheng.app.ui.screen.subscriptions.SubscriptionDetailSheet
import com.qingheng.app.ui.screen.subscriptions.SubscriptionHistoryStats
import com.qingheng.app.ui.screen.subscriptions.formatSmartCny
import com.qingheng.app.ui.screen.subscriptions.subscriptionCadenceLabel
import com.qingheng.app.ui.screen.transactions.LedgerTransactionRow
import com.qingheng.app.ui.theme.QingMintSoft
import com.qingheng.app.ui.theme.QingOutline
import com.qingheng.app.ui.theme.QingPrimary
import com.qingheng.app.ui.theme.QingPrimaryDeep
import com.qingheng.app.ui.theme.QingSurfaceVariant
import com.qingheng.app.ui.theme.QingText
import com.qingheng.app.ui.theme.QingTextSecondary
import java.math.BigInteger
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.floor

// 跨月节奏：手指进入空白格后要停够这么久才翻一页。
// 350ms 是「明显能感觉到停了一下、又不觉得卡」的位置；调小会一拖就跳两三个月。
private const val CROSS_MONTH_DWELL_MS = 350L
internal const val CALENDAR_DRAWER_COLLAPSED_FRACTION = 0.40f
internal const val CALENDAR_DRAWER_EXPANDED_FRACTION = 0.85f

private const val CALENDAR_PREFS = "calendar_view_prefs"
private const val KEY_HEATMAP = "heatmap"
private const val KEY_WEEK_START_MONDAY = "week_start_monday"
private const val KEY_LUNAR = "lunar"
private const val KEY_CALENDAR_NUMBERS = "calendar_numbers"

internal enum class HeatmapMode(val label: String) {
    EXPENSE("支出"),
    INCOME("收入"),
    NET("结余"),
    OFF("关闭"),
}

internal enum class CalendarNumberMode(val label: String) {
    EXPENSE("支出"),
    INCOME("收入"),
    NET("结余"),
    OFF("不显示"),
}

internal enum class CalendarDrawerSnapTarget {
    HIDDEN,
    COLLAPSED,
    EXPANDED,
}

internal const val CALENDAR_DRAWER_FLING_THRESHOLD_DP_PER_SECOND = 800f

/** Fast vertical flings take priority; slow drags settle at the closest visible anchor. */
internal fun calendarDrawerSnapTarget(
    currentFraction: Float,
    velocityDpPerSecond: Float,
): CalendarDrawerSnapTarget = when {
    velocityDpPerSecond <= -CALENDAR_DRAWER_FLING_THRESHOLD_DP_PER_SECOND ->
        CalendarDrawerSnapTarget.EXPANDED
    velocityDpPerSecond >= CALENDAR_DRAWER_FLING_THRESHOLD_DP_PER_SECOND ->
        CalendarDrawerSnapTarget.HIDDEN
    abs(currentFraction - CALENDAR_DRAWER_COLLAPSED_FRACTION) <=
        abs(CALENDAR_DRAWER_EXPANDED_FRACTION - currentFraction) ->
        CalendarDrawerSnapTarget.COLLAPSED
    else -> CalendarDrawerSnapTarget.EXPANDED
}

internal fun isCalendarHighlightMenuExpanded(mode: HeatmapMode): Boolean =
    mode != HeatmapMode.OFF

internal fun setCalendarHighlightEnabled(mode: HeatmapMode, enabled: Boolean): HeatmapMode = when {
    !enabled -> HeatmapMode.OFF
    mode == HeatmapMode.OFF -> HeatmapMode.EXPENSE
    else -> mode
}

internal fun toggleCalendarHighlightMode(mode: HeatmapMode): HeatmapMode =
    setCalendarHighlightEnabled(mode, enabled = !isCalendarHighlightMenuExpanded(mode))

internal fun isCalendarNumberMenuExpanded(mode: CalendarNumberMode): Boolean =
    mode != CalendarNumberMode.OFF

internal fun setCalendarNumberEnabled(
    mode: CalendarNumberMode,
    enabled: Boolean,
): CalendarNumberMode = when {
    !enabled -> CalendarNumberMode.OFF
    mode == CalendarNumberMode.OFF -> CalendarNumberMode.EXPENSE
    else -> mode
}

internal fun toggleCalendarNumberMode(mode: CalendarNumberMode): CalendarNumberMode =
    setCalendarNumberEnabled(mode, enabled = !isCalendarNumberMenuExpanded(mode))

internal data class CalendarNumberTotals(
    val expenseCents: Long = 0L,
    val incomeCents: Long = 0L,
    val expenseCount: Int = 0,
    val incomeCount: Int = 0,
)

internal data class CalendarSelectionTotals(
    val expenseCents: Long,
    val incomeCents: Long,
    val netCents: Long,
    val includedCount: Int,
)

internal data class CalendarDrawerDayAmount(
    val type: TransactionType,
    val amountCents: Long,
)

internal fun calendarSelectionTotals(
    transactions: List<TransactionEntity>,
): CalendarSelectionTotals {
    val expenses = StatsTransactionPolicy.filter(transactions, TransactionType.EXPENSE)
    val incomes = StatsTransactionPolicy.filter(transactions, TransactionType.INCOME)
    val expense = expenses.sumOf { it.amountCents }
    val income = incomes.sumOf { it.amountCents }
    return CalendarSelectionTotals(
        expenseCents = expense,
        incomeCents = income,
        netCents = income - expense,
        includedCount = expenses.size + incomes.size,
    )
}

/** A single-day title has room for one direction; mixed days use the larger aggregate. */
internal fun calendarDrawerDayAmount(
    transactions: List<TransactionEntity>,
): CalendarDrawerDayAmount? {
    val totals = calendarSelectionTotals(transactions)
    return when {
        totals.includedCount == 0 -> null
        totals.expenseCents == 0L -> CalendarDrawerDayAmount(
            TransactionType.INCOME,
            totals.incomeCents,
        )
        totals.incomeCents == 0L || totals.expenseCents >= totals.incomeCents ->
            CalendarDrawerDayAmount(TransactionType.EXPENSE, totals.expenseCents)
        else -> CalendarDrawerDayAmount(TransactionType.INCOME, totals.incomeCents)
    }
}

internal fun calendarNumberTotals(transactions: List<TransactionEntity>): CalendarNumberTotals {
    val expenses = StatsTransactionPolicy.filter(transactions, TransactionType.EXPENSE)
    val incomes = StatsTransactionPolicy.filter(transactions, TransactionType.INCOME)
    return CalendarNumberTotals(
        expenseCents = expenses.sumOf { it.amountCents },
        incomeCents = incomes.sumOf { it.amountCents },
        expenseCount = expenses.size,
        incomeCount = incomes.size,
    )
}

internal fun calendarNumberAmount(
    mode: CalendarNumberMode,
    totals: CalendarNumberTotals,
): Long? = when (mode) {
    CalendarNumberMode.EXPENSE -> totals.expenseCents.takeIf { totals.expenseCount > 0 }
    CalendarNumberMode.INCOME -> totals.incomeCents.takeIf { totals.incomeCount > 0 }
    CalendarNumberMode.NET -> (totals.incomeCents - totals.expenseCents).takeIf {
        totals.expenseCount + totals.incomeCount > 0
    }
    CalendarNumberMode.OFF -> null
}

internal fun shouldShowCalendarLunar(showLunar: Boolean, english: Boolean): Boolean =
    showLunar && !english

internal fun calendarNumbersMenuPrefix(english: Boolean): String =
    if (english) "Day numbers: " else "日历数字："

internal fun calendarNumberModeLabel(mode: CalendarNumberMode, english: Boolean): String =
    if (!english) mode.label else when (mode) {
        CalendarNumberMode.EXPENSE -> "Expense"
        CalendarNumberMode.INCOME -> "Income"
        CalendarNumberMode.NET -> "Net"
        CalendarNumberMode.OFF -> "Off"
    }

internal fun calendarHeatmapModeLabel(mode: HeatmapMode, english: Boolean): String =
    when (mode) {
        HeatmapMode.EXPENSE -> if (english) "Expense" else mode.label
        HeatmapMode.INCOME -> if (english) "Income" else mode.label
        HeatmapMode.NET -> if (english) "Net" else mode.label
        HeatmapMode.OFF -> if (english) "Off" else mode.label
    }

internal fun calendarDrawerTitle(
    dateLabel: String,
    itemCount: Int,
    english: Boolean,
    singleDaySummary: String? = null,
): String {
    val countLabel = if (english) {
        "$itemCount ${if (itemCount == 1) "item" else "items"}"
    } else {
        tr("%d 笔").format(itemCount)
    }
    val title = "$dateLabel · $countLabel"
    return if (singleDaySummary.isNullOrBlank()) title else "$title · $singleDaySummary"
}

internal fun calendarDrawerEmptyLabel(isRange: Boolean, english: Boolean): String = when {
    english && isRange -> "No transactions in this range"
    english -> "No transactions for this day"
    isRange -> "这段时间没有记账"
    else -> "这天没有记账"
}

internal fun calendarDrawerClearLabel(english: Boolean): String =
    if (english) "Clear" else "清除"

/** Small, exact-from-cents text for the calendar's narrow day cells. */
internal fun compactCalendarAmount(amountCents: Long, english: Boolean): String {
    val value = BigInteger.valueOf(amountCents).abs()
    val sign = if (amountCents < 0L) "−" else ""
    val body = if (value < BigInteger.valueOf(1_000_000L)) {
        val yuan = value.divide(BigInteger.valueOf(100L))
        val fen = value.remainder(BigInteger.valueOf(100L)).toInt()
        "¥$yuan" + if (fen == 0) "" else "." + fen.toString().padStart(2, '0')
    } else {
        val (unitCents, suffix) = when {
            english && value < BigInteger.valueOf(100_000_000L) -> BigInteger.valueOf(100_000L) to "k"
            english && value < BigInteger.valueOf(100_000_000_000L) -> BigInteger.valueOf(100_000_000L) to "M"
            english && value < BigInteger.valueOf(100_000_000_000_000L) -> BigInteger.valueOf(100_000_000_000L) to "B"
            english -> BigInteger.valueOf(100_000_000_000_000L) to "T"
            value < BigInteger.valueOf(10_000_000_000L) -> BigInteger.valueOf(1_000_000L) to "万"
            value < BigInteger.valueOf(100_000_000_000_000L) -> BigInteger.valueOf(10_000_000_000L) to "亿"
            else -> BigInteger.valueOf(100_000_000_000_000L) to "万亿"
        }
        if (suffix == "万亿") {
            val wholeUnits = value.add(unitCents.divide(BigInteger.valueOf(2L))).divide(unitCents)
            "¥$wholeUnits$suffix"
        } else {
            val tenths = value.multiply(BigInteger.TEN)
                .add(unitCents.divide(BigInteger.valueOf(2L)))
                .divide(unitCents)
            val whole = tenths.divide(BigInteger.TEN)
            val decimal = tenths.remainder(BigInteger.TEN).toInt()
            "¥$whole" + (if (decimal == 0) "" else ".$decimal") + suffix
        }
    }
    return sign + body
}

internal const val CALENDAR_GRID_MIN_ROW_HEIGHT_DP = 44f
internal const val CALENDAR_GRID_MAX_ROW_HEIGHT_DP = 48f
internal const val CALENDAR_MIN_AMOUNT_FONT_SIZE_SP = 2f

internal fun calendarGridRowHeightDp(availableHeightDp: Float): Float =
    (availableHeightDp / 10.5f).coerceIn(
        CALENDAR_GRID_MIN_ROW_HEIGHT_DP,
        CALENDAR_GRID_MAX_ROW_HEIGHT_DP,
    )

internal fun calendarCellAmountFontSizeSp(
    amountLength: Int,
    showBoth: Boolean,
    rowHeightDp: Float,
): Float {
    val baseFontSize = when {
        amountLength > 8 -> 6f
        showBoth -> 7f
        else -> 8f
    }
    val scale = rowHeightDp.coerceIn(
        CALENDAR_GRID_MIN_ROW_HEIGHT_DP,
        CALENDAR_GRID_MAX_ROW_HEIGHT_DP,
    ) / CALENDAR_GRID_MAX_ROW_HEIGHT_DP
    return baseFontSize * scale
}

internal fun nextCalendarAmountFontSizeSp(currentFontSizeSp: Float): Float =
    (currentFontSizeSp - 0.5f).coerceAtLeast(CALENDAR_MIN_AMOUNT_FONT_SIZE_SP)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel = hiltViewModel(),
    onOpenDetail: (Long) -> Unit = {},
    onOpenSubscriptions: (Boolean) -> Unit = {},
) {
    val calendarSnapshot by viewModel.indexedTransactions.collectAsState()
    val transactions = calendarSnapshot.rows
    val allSubscriptions by viewModel.allSubscriptions.collectAsState()
    val fxRates by viewModel.fxRates.collectAsState()
    val rawMonthlyOccurrences by viewModel.monthlyOccurrencesByDay.collectAsState()
    val activeSubscriptionCount by viewModel.activeSubscriptionCount.collectAsState()
    val recurringCandidateCount by viewModel.recurringCandidateCount.collectAsState()
    val historyStatsById by viewModel.historyStatsBySubscriptionId.collectAsState()
    var detailSubscriptionId by remember { mutableStateOf<Long?>(null) }
    var detailIsPaidInCycle by remember { mutableStateOf(false) }
    var editingSubscription by remember { mutableStateOf<SubscriptionEntity?>(null) }
    val context = LocalContext.current
    val prefs = remember(context) {
        context.getSharedPreferences(CALENDAR_PREFS, Context.MODE_PRIVATE)
    }
    var heatmap by remember {
        mutableStateOf(
            runCatching {
                HeatmapMode.valueOf(prefs.getString(KEY_HEATMAP, HeatmapMode.EXPENSE.name)!!)
            }.getOrDefault(HeatmapMode.EXPENSE),
        )
    }
    var weekStartsMonday by remember {
        mutableStateOf(prefs.getBoolean(KEY_WEEK_START_MONDAY, false))
    }
    var showLunar by remember { mutableStateOf(prefs.getBoolean(KEY_LUNAR, true)) }
    var calendarNumberMode by remember {
        mutableStateOf(
            runCatching {
                CalendarNumberMode.valueOf(
                    prefs.getString(KEY_CALENDAR_NUMBERS, CalendarNumberMode.OFF.name)!!,
                )
            }.getOrDefault(CalendarNumberMode.OFF),
        )
    }
    var monthKey by rememberSaveable { mutableStateOf(BudgetMonth.currentKey()) }
    var today by rememberSaveable(stateSaver = CalendarDateSaver) {
        mutableStateOf(currentCalendarDate())
    }
    var rangeStart by rememberSaveable(stateSaver = NullableCalendarDateSaver) {
        mutableStateOf<CalendarDate?>(null)
    }
    var rangeEnd by rememberSaveable(stateSaver = NullableCalendarDateSaver) {
        mutableStateOf<CalendarDate?>(null)
    }
    var hasManuallyNavigatedMonth by rememberSaveable { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showMonthPicker by remember { mutableStateOf(false) }
    val pageScrollState = rememberScrollState()
    var rangeDragActive by remember { mutableStateOf(false) }
    val reducedJourney = rememberReduceMotion()
    val monthDrag = remember { mutableFloatStateOf(0f) }
    var monthDirection by remember { mutableStateOf(0) }
    val monthEntrance = remember(monthKey) {
        Animatable(if (monthDirection == 0 || reducedJourney) 1f else 0f)
    }
    LaunchedEffect(monthKey, reducedJourney) {
        monthEntrance.qingAnimateTo(
            1f,
            QingMotionTokens.tweenSpec<Float>(false, JourneyResponse),
            reducedJourney,
        )
    }
    val monthTravel = with(LocalDensity.current) { 44.dp.toPx() }
    val monthMotion = if (reducedJourney || rangeDragActive) Modifier else Modifier.graphicsLayer {
        val drag = monthDrag.floatValue
        translationX = (drag * 0.44f).coerceIn(-monthTravel, monthTravel) +
            (1f - monthEntrance.value) * monthDirection * monthTravel
        alpha = 0.80f + monthEntrance.value * 0.20f
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val latestToday = rememberUpdatedState(today)
    val latestMonthKey = rememberUpdatedState(monthKey)
    val latestManualNavigation = rememberUpdatedState(hasManuallyNavigatedMonth)
    DisposableEffect(lifecycleOwner) {
        fun refreshToday() {
            val previousToday = latestToday.value
            val refreshedToday = currentCalendarDate()
            if (refreshedToday != previousToday) {
                today = refreshedToday
                val previousTodayMonth = BudgetMonth.keyOf(previousToday.year, previousToday.month)
                val refreshedTodayMonth = BudgetMonth.keyOf(refreshedToday.year, refreshedToday.month)
                if (!latestManualNavigation.value && latestMonthKey.value == previousTodayMonth &&
                    previousTodayMonth != refreshedTodayMonth
                ) {
                    monthDirection = 0
                    monthKey = refreshedTodayMonth
                    rangeStart = null
                    rangeEnd = null
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshToday()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            refreshToday()
        }
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun navigateMonth(nextKey: String, manual: Boolean = true) {
        if (nextKey != monthKey) {
            monthDirection = if (nextKey > monthKey) 1 else -1
            monthKey = nextKey
            rangeStart = null
            rangeEnd = null
            if (manual) hasManuallyNavigatedMonth = true
        }
    }

    val parts = BudgetMonth.parse(monthKey) ?: BudgetMonth.parse(BudgetMonth.currentKey())!!
    val (monthStart, monthEnd) = remember(monthKey) { BudgetMonth.range(monthKey) }
    val monthTransactions = remember(transactions, monthKey) {
        transactions.filter { it.timestamp in monthStart until monthEnd && !it.syncDeleted }
    }
    // Subscription projection runs asynchronously; never paint dots from the previous month.
    val monthlyOccurrencesByDay = remember(rawMonthlyOccurrences, monthStart, monthEnd) {
        rawMonthlyOccurrences.mapValues { (_, occurrences) ->
            occurrences.filter { it.dueMs in monthStart until monthEnd }
        }.filterValues { it.isNotEmpty() }
    }
    val monthlyRenewalSummary = remember(monthlyOccurrencesByDay) {
        val occurrences = monthlyOccurrencesByDay.values.flatten()
        MonthlyRenewalSummary(
            totalCount = occurrences.size,
            totalCnyCents = occurrences.sumOf { it.cnyAmountCents },
            remainingUnpaidCnyCents = occurrences.filterNot { it.isPaidInCycle }.sumOf { it.cnyAmountCents },
        )
    }
    val calendarDateIndex = calendarSnapshot.byDate
    val selectedTransactions = remember(calendarDateIndex, rangeStart, rangeEnd) {
        val start = rangeStart
        val end = rangeEnd
        if (start == null || end == null) emptyList()
        else calendarDateIndex.entries.asSequence().filter { it.key in start..end }
            .flatMap { it.value.asSequence() }.sortedByDescending { it.timestamp }.toList()
    }
    // Keep the drawer stable during selection; the grid itself stays directly under the finger.
    var lastSettledRange by remember { mutableStateOf<Pair<CalendarDate, CalendarDate>?>(null) }
    val currentRange = rangeStart?.let { start -> rangeEnd?.let { end -> start to end } }
    androidx.compose.runtime.SideEffect { if (!rangeDragActive) lastSettledRange = currentRange }
    val drawerRange = if (rangeDragActive) lastSettledRange else currentRange
    val selectionStart = drawerRange?.first
    val selectionEnd = drawerRange?.second

    fun save() {
        prefs.edit()
            .putString(KEY_HEATMAP, heatmap.name)
            .putBoolean(KEY_WEEK_START_MONDAY, weekStartsMonday)
            .putBoolean(KEY_LUNAR, showLunar)
            .putString(KEY_CALENDAR_NUMBERS, calendarNumberMode.name)
            .apply()
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // 顶部状态栏留白由外层 Scaffold 的 innerPadding 负责，这里再加会翻倍
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        val availableHeight = maxHeight
        val gridRowHeight = calendarGridRowHeightDp(availableHeight.value).dp
        Column(
            modifier = Modifier.fillMaxSize(),
        ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = tr("日历"),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        MonthHeader(
            monthKey = monthKey,
            monthMotion = monthMotion,
            onDragOffset = { monthDrag.floatValue = it },
            onPrevious = { navigateMonth(shiftMonth(monthKey, -1)) },
            onNext = { navigateMonth(shiftMonth(monthKey, 1)) },
            onPickMonth = { showMonthPicker = true },
            menu = {
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = tr("日历设置"))
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        val english = AppLanguage.current() == AppLanguage.ENGLISH
                        val highlightEnabled = isCalendarHighlightMenuExpanded(heatmap)
                        DropdownMenuItem(
                            text = {
                                Text(
                                    when {
                                        english && !highlightEnabled -> "Highlight: Off"
                                        english -> "Highlight"
                                        !highlightEnabled -> "日期高亮：关闭"
                                        else -> "日期高亮"
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingIcon = {
                                QingSwitch(
                                    checked = highlightEnabled,
                                    onCheckedChange = { enabled ->
                                        heatmap = setCalendarHighlightEnabled(heatmap, enabled)
                                        save()
                                    },
                                )
                            },
                            onClick = {
                                heatmap = toggleCalendarHighlightMode(heatmap)
                                save()
                            },
                        )
                        if (highlightEnabled) {
                            listOf(HeatmapMode.EXPENSE, HeatmapMode.INCOME, HeatmapMode.NET)
                                .forEach { mode ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                calendarHeatmapModeLabel(mode, english),
                                                modifier = Modifier.padding(start = 20.dp),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        trailingIcon = {
                                            if (heatmap == mode) {
                                                Icon(
                                                    Icons.Filled.Check,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        },
                                        onClick = {
                                            heatmap = mode
                                            save()
                                        },
                                    )
                                }
                        }
                        val numberEnabled = isCalendarNumberMenuExpanded(calendarNumberMode)
                        DropdownMenuItem(
                            text = {
                                Text(
                                    when {
                                        english && !numberEnabled -> "Day numbers: Off"
                                        english -> "Day numbers"
                                        !numberEnabled -> "日历数字：不显示"
                                        else -> "日历数字"
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingIcon = {
                                QingSwitch(
                                    checked = numberEnabled,
                                    onCheckedChange = { enabled ->
                                        calendarNumberMode = setCalendarNumberEnabled(
                                            calendarNumberMode,
                                            enabled,
                                        )
                                        save()
                                    },
                                )
                            },
                            onClick = {
                                calendarNumberMode = toggleCalendarNumberMode(calendarNumberMode)
                                save()
                            },
                        )
                        if (numberEnabled) {
                            listOf(
                                CalendarNumberMode.EXPENSE,
                                CalendarNumberMode.INCOME,
                                CalendarNumberMode.NET,
                            ).forEach { mode ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            calendarNumberModeLabel(mode, english),
                                            modifier = Modifier.padding(start = 20.dp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    trailingIcon = {
                                        if (calendarNumberMode == mode) {
                                            Icon(
                                                Icons.Filled.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    },
                                    onClick = {
                                        calendarNumberMode = mode
                                        save()
                                    },
                                )
                            }
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    (if (english) "Week starts: " else "周起始日：") +
                                        if (english) {
                                            if (weekStartsMonday) "Monday" else "Sunday"
                                        } else if (weekStartsMonday) {
                                            tr("周一")
                                        } else {
                                            tr("周日")
                                        },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            onClick = {
                                weekStartsMonday = !weekStartsMonday
                                save()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    (if (english) "Lunar: " else tr("农历：")) +
                                        if (english) {
                                            if (showLunar) "Show" else "Hide"
                                        } else if (showLunar) {
                                            tr("显示")
                                        } else {
                                            tr("隐藏")
                                        },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            onClick = {
                                showLunar = !showLunar
                                save()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    tr("清除选择"),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            onClick = {
                                rangeStart = null
                                rangeEnd = null
                                menuExpanded = false
                            },
                        )
                    }
                }
            },
        )
        MonthTotalsRow(monthTransactions)
        LaunchedEffect(monthKey) {
            viewModel.setMonthKey(monthKey)
        }
        MonthlySubscriptionCapsuleBar(
            summary = monthlyRenewalSummary,
            activeSubscriptionCount = activeSubscriptionCount,
            recurringCandidateCount = recurringCandidateCount,
            onClick = { onOpenSubscriptions(false) },
        )
        if (showMonthPicker) {
            MonthPickerDialog(
                selectedMonth = monthKey,
                onDismiss = { showMonthPicker = false },
                onSelect = { picked ->
                    navigateMonth(picked)
                    showMonthPicker = false
                },
                calendarPickerActions = true,
            )
        }

        CalendarMonthGrid(
            year = parts.year,
            month = parts.month,
            transactions = monthTransactions,
            occurrencesByDay = monthlyOccurrencesByDay,
            gridRowHeight = gridRowHeight,
            weekStartsMonday = weekStartsMonday,
            showLunar = showLunar,
            calendarNumberMode = calendarNumberMode,
            heatmap = heatmap,
            monthMotion = monthMotion,
            monthSwipe = Modifier.calendarMonthSwipe(
                onDragOffset = { monthDrag.floatValue = it },
                onPrevious = { navigateMonth(shiftMonth(monthKey, -1)) },
                onNext = { navigateMonth(shiftMonth(monthKey, 1)) },
            ),
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            onSelect = { start, end ->
                rangeStart = start
                rangeEnd = end
            },
            onRangeDragStateChange = { rangeDragActive = it },
            onCrossMonth = { targetKey, anchor ->
                // 跨月拖动不调用 navigateMonth：它会把区间清空，而这里必须保留
                // 长按的那个起点，只把终点落到目标月最靠近起点的一天。
                val target = BudgetMonth.parse(targetKey)
                if (target != null) {
                    monthDirection = 0 // The range gesture already supplies spatial continuity.
                    monthKey = targetKey
                    hasManuallyNavigatedMonth = true
                    val boundary = CalendarDate(
                        target.year,
                        target.month,
                        rangeEndDayIn(anchor, target.year, target.month),
                    )
                    rangeStart = minOf(anchor, boundary)
                    rangeEnd = maxOf(anchor, boundary)
                }
            },
        )
        if (selectionStart == null || selectionEnd == null) {
            Spacer(Modifier.height(4.dp))
            SelectionSummary(
                start = null,
                end = null,
                transactions = emptyList(),
                monthFallback = monthTransactions,
                onClear = {},
            )
            Spacer(Modifier.height(16.dp))
        }
        }
        if (selectionStart != null && selectionEnd != null) {
            val selectedDaySubscriptions = if (
                selectionStart == selectionEnd &&
                selectionStart.year == parts.year &&
                selectionStart.month == parts.month
            ) {
                monthlyOccurrencesByDay[selectionStart.day].orEmpty()
            } else {
                emptyList()
            }
            CalendarListDrawer(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().journeyDrawerEntry(),
                availableHeight = availableHeight,
                start = selectionStart,
                end = selectionEnd,
                transactions = selectedTransactions,
                daySubscriptions = selectedDaySubscriptions,
                onClear = {
                    rangeStart = null
                    rangeEnd = null
                },
                onOpenDetail = onOpenDetail,
                onOpenSubscriptionDetail = { occ ->
                    detailSubscriptionId = occ.subscription.id
                    detailIsPaidInCycle = occ.isPaidInCycle
                },
            )
        }
    }

    val activeDetailSubscription = remember(allSubscriptions, detailSubscriptionId) {
        detailSubscriptionId?.let { id -> allSubscriptions.firstOrNull { it.id == id } }
    }
    activeDetailSubscription?.let { sub ->
        SubscriptionDetailSheet(
            subscription = sub,
            historyStats = historyStatsById[sub.id] ?: SubscriptionHistoryStats(),
            fxRates = fxRates,
            isPaidInCurrentCycle = detailIsPaidInCycle,
            onDismiss = { detailSubscriptionId = null },
            onToggleAutoRenew = { viewModel.toggleAutoRenew(sub.id) },
            onTogglePendingCancel = { viewModel.togglePendingCancel(sub.id) },
            onToggleNotify = { viewModel.toggleNotify(sub.id) },
            onUpdateNotifyDaysBefore = { days -> viewModel.setNotifyDaysBefore(sub.id, days) },
            onAdvanceToNextCycle = { viewModel.advanceToNextCycle(sub.id) },
            onEdit = {
                detailSubscriptionId = null
                editingSubscription = sub
            },
            onDeactivate = { viewModel.deactivate(sub.id) },
            onDelete = { viewModel.softDeleteSubscription(sub.id) },
        )
    }

    editingSubscription?.let { sub ->
        EditSubscriptionSheet(
            existing = sub,
            fxRates = fxRates,
            onDismiss = { editingSubscription = null },
            onSave = { updated -> viewModel.saveSubscription(updated) },
            onDelete = { id -> viewModel.softDeleteSubscription(id) },
        )
    }
}

@Composable
private fun MonthHeader(
    monthKey: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPickMonth: () -> Unit,
    monthMotion: Modifier = Modifier,
    onDragOffset: (Float) -> Unit = {},
    menu: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .calendarMonthSwipe(onDragOffset, onPrevious, onNext),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious) {
            Icon(Icons.Filled.KeyboardArrowLeft, contentDescription = tr("上个月"))
        }
        Text(
            text = monthLabel(monthKey),
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onPickMonth)
                .then(monthMotion),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onNext) {
            Icon(Icons.Filled.KeyboardArrowRight, contentDescription = tr("下个月"))
        }
        menu()
    }
}

@Composable
private fun Modifier.calendarMonthSwipe(
    onDragOffset: (Float) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
): Modifier {
    val previous = rememberUpdatedState(onPrevious)
    val next = rememberUpdatedState(onNext)
    val dragOffset = rememberUpdatedState(onDragOffset)
    val threshold = with(LocalDensity.current) { 36.dp.toPx() }
    return pointerInput(threshold) {
        var travel = 0f
        detectHorizontalDragGestures(
            onDragStart = { travel = 0f },
            onDragEnd = {
                dragOffset.value(0f)
                if (travel > threshold) previous.value()
                else if (travel < -threshold) next.value()
            },
            onDragCancel = { dragOffset.value(0f) },
            onHorizontalDrag = { change, delta ->
                change.consume()
                travel += delta
                dragOffset.value(travel)
            },
        )
    }
}

@Composable
private fun MonthTotalsRow(transactions: List<TransactionEntity>) {

    val expense = transactions
        .filter { StatsTransactionPolicy.matches(it, TransactionType.EXPENSE) }
        .sumOf { it.amountCents }
    val income = transactions
        .filter { StatsTransactionPolicy.matches(it, TransactionType.INCOME) }
        .sumOf { it.amountCents }
    val net = income - expense
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
    ) {
        CalendarMetric(tr("支出"), formatCny(expense), QingAmountExpense, Modifier.weight(1f))
        CalendarMetric(tr("收入"), formatCny(income), QingAmountIncome, Modifier.weight(1f))
        CalendarMetric(
            tr("结余"),
            (if (net >= 0) "+" else "−") + formatCny(abs(net)),
            if (net >= 0) QingAmountIncome else QingAmountExpense,
            Modifier.weight(1f),
        )
    }
}

@Composable
private fun CalendarMetric(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        AutoSizeAmountText(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = color,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun MonthlySubscriptionCapsuleBar(
    summary: MonthlyRenewalSummary,
    activeSubscriptionCount: Int,
    recurringCandidateCount: Int,
    onClick: () -> Unit,
) {
    val bgColor = if (activeSubscriptionCount > 0 || recurringCandidateCount > 0) {
        QingMintSoft
    } else {
        QingSurfaceVariant.copy(alpha = 0.65f)
    }
    val textColor = if (activeSubscriptionCount > 0 || recurringCandidateCount > 0) {
        QingPrimaryDeep
    } else {
        QingTextSecondary
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = bgColor,
        border = BorderStroke(
            width = 1.dp,
            color = if (activeSubscriptionCount > 0 || recurringCandidateCount > 0) {
                QingPrimary.copy(alpha = 0.16f)
            } else {
                QingOutline
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                activeSubscriptionCount > 0 -> {
                    // 原先是字符串插值，tr() 按整串查表所以永远翻不掉——英文界面下这块一直是中文。
                    // 改成占位符模板再 format，翻译表里就能放对应条目。
                    val leftText = if (summary.totalCount > 0) {
                        tr("↻ 本月续费 %d 笔 · %s（待扣 %s）").format(
                            summary.totalCount,
                            formatSmartCny(summary.totalCnyCents),
                            formatSmartCny(summary.remainingUnpaidCnyCents),
                        )
                    } else {
                        tr("↻ 本月暂无续费 · 共 %d 项订阅").format(activeSubscriptionCount)
                    }
                    Text(
                        text = leftText,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        fontWeight = FontWeight.Medium,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "全部 ›",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = QingPrimary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                recurringCandidateCount > 0 -> {
                    Text(
                        text = tr("✨ 发现 %d 项疑似自动续费，一键管理 ›").format(recurringCandidateCount),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                else -> {
                    Text(
                        text = "管理周期续费 · 添加 ›",
                        style = MaterialTheme.typography.labelMedium,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun CalendarMonthGrid(
    year: Int,
    month: Int,
    transactions: List<TransactionEntity>,
    occurrencesByDay: Map<Int, List<SubscriptionOccurrence>>,
    gridRowHeight: androidx.compose.ui.unit.Dp,
    weekStartsMonday: Boolean,
    showLunar: Boolean,
    calendarNumberMode: CalendarNumberMode,
    heatmap: HeatmapMode,
    monthMotion: Modifier,
    monthSwipe: Modifier,
    rangeStart: CalendarDate?,
    rangeEnd: CalendarDate?,
    onSelect: (CalendarDate, CalendarDate) -> Unit,
    onRangeDragStateChange: (Boolean) -> Unit,
    onCrossMonth: (targetMonthKey: String, anchor: CalendarDate) -> Unit,
) {
    val daysInMonth = daysInMonth(year, month)
    val firstOffset = firstDayOffset(year, month, weekStartsMonday)
    val density = LocalDensity.current
    val rowHeightPx = with(density) { gridRowHeight.toPx() }
    val reverseCrossDragPx = with(density) { 24.dp.toPx() }
    var gridWidthPx by remember { mutableStateOf(0f) }
    // 手势协程的 key 只有尺寸：跨月会重组，但手指还没松，协程不能重启。
    // 因此月份、日偏移这些易变值统一从最新状态里读。
    val latestYear = rememberUpdatedState(year)
    val latestMonth = rememberUpdatedState(month)
    val latestOffset = rememberUpdatedState(firstOffset)
    val latestDays = rememberUpdatedState(daysInMonth)
    val latestWeekStartsMonday = rememberUpdatedState(weekStartsMonday)
    val latestOnSelect = rememberUpdatedState(onSelect)
    val latestOnRangeDragStateChange = rememberUpdatedState(onRangeDragStateChange)
    val latestOnCrossMonth = rememberUpdatedState(onCrossMonth)
    val latestHaptics = rememberUpdatedState(LocalHapticFeedback.current)
    val byDay = remember(transactions) { transactions.groupBy { dayOf(it.timestamp) } }
    val numberTotalsByDay = remember(byDay) {
        byDay.mapValues { (_, list) -> calendarNumberTotals(list) }
    }
    val heatValues = remember(byDay, heatmap) {
        byDay.mapValues { (_, list) ->
            when (heatmap) {
                HeatmapMode.EXPENSE -> list
                    .filter { StatsTransactionPolicy.matches(it, TransactionType.EXPENSE) }
                    .sumOf { it.amountCents }
                HeatmapMode.INCOME -> list
                    .filter { StatsTransactionPolicy.matches(it, TransactionType.INCOME) }
                    .sumOf { it.amountCents }
                HeatmapMode.NET -> {
                    val income = list
                        .filter { StatsTransactionPolicy.matches(it, TransactionType.INCOME) }
                        .sumOf { it.amountCents }
                    val expense = list
                        .filter { StatsTransactionPolicy.matches(it, TransactionType.EXPENSE) }
                        .sumOf { it.amountCents }
                    abs(income - expense)
                }
                HeatmapMode.OFF -> 0L
            }
        }
    }
    val heatSamples = remember(heatValues) { heatValues.values.filter { it > 0L }.sorted() }
    val cellFontScale = gridRowHeight.value / CALENDAR_GRID_MAX_ROW_HEIGHT_DP
    val labels = if (weekStartsMonday) {
        if (AppLanguage.current() == AppLanguage.ENGLISH) listOf("M", "T", "W", "T", "F", "S", "S")
        else listOf("一", "二", "三", "四", "五", "六", "日")
    } else {
        if (AppLanguage.current() == AppLanguage.ENGLISH) listOf("S", "M", "T", "W", "T", "F", "S")
        else listOf("日", "一", "二", "三", "四", "五", "六")
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth()) {
            labels.forEach { label ->
                Text(
                    text = label,
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(gridRowHeight * 6)
                .onSizeChanged { gridWidthPx = it.width.toFloat() }
                .then(monthSwipe)
                .pointerInput(gridWidthPx, rowHeightPx, reverseCrossDragPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val anchorYear = latestYear.value
                        val anchorMonth = latestMonth.value
                        val anchorDay = dayAt(
                            down.position,
                            gridWidthPx,
                            rowHeightPx,
                            latestOffset.value,
                            latestDays.value,
                        ) ?: return@awaitEachGesture
                        val anchor = CalendarDate(anchorYear, anchorMonth, anchorDay)
                        // 跨月只属于「长按进入区间选择后拖到空白处」：
                        // 普通点按选单日；横滑翻月由外层手势负责，不改选中。
                        val longPress = awaitLongPressOrCancellation(down.id)
                        if (longPress == null) {
                            if (currentEvent.changes.all { !it.pressed && !it.isConsumed }) {
                                latestOnSelect.value(anchor, anchor)
                            }
                            return@awaitEachGesture
                        }
                        latestOnSelect.value(anchor, anchor)
                        // 跨月后手指还在屏幕上，这里用局部变量跟着切换视角月份，
                        // 否则要等下一次重组才能按新月份算日期。
                        var viewYear = anchorYear
                        var viewMonth = anchorMonth
                        var viewOffset = latestOffset.value
                        var viewDays = latestDays.value
                        // 已经跨进过的月份，按顺序记着：往回拖时逐层退回。
                        val crossedMonths = mutableListOf<Pair<String, Boolean>>()
                        // 手指当前所在的空白格方向：+1 月末空白（翻下月），-1 月初空白（翻上月），0 在日期格上。
                        var blankDir = 0
                        // 进入当前空白格 / 反向解锁的时刻，0 表示没在计时。
                        // 两者都只记「从何时开始停」：到点翻一页，翻完重新计时，所以手指一直停着也是一页一页翻。
                        var blankDwellStartMs = 0L
                        var reverseDwellStartMs = 0L
                        // 反向位移只用来解除抑制：够 24dp 才开始反向停留计时，不再立即回翻。
                        var reverseTravelPx = 0f
                        var lastX = longPress.position.x
                        var pointer = longPress.position
                        var lastDay = anchorDay

                        fun showMonth(targetKey: String) {
                            val target = BudgetMonth.parse(targetKey) ?: return
                            viewYear = target.year
                            viewMonth = target.month
                            viewOffset = firstDayOffset(
                                viewYear, viewMonth, latestWeekStartsMonday.value,
                            )
                            viewDays = monthDayCount(viewYear, viewMonth)
                            lastDay = rangeEndDayIn(anchor, viewYear, viewMonth)
                            latestOnCrossMonth.value(targetKey, anchor)
                        }

                        fun flipMonth(forward: Boolean) {
                            val nextKey = shiftMonth(
                                BudgetMonth.keyOf(viewYear, viewMonth),
                                if (forward) 1 else -1,
                            )
                            showMonth(nextKey)
                            crossedMonths.add(nextKey to forward)
                        }

                        // 往回退一页：退掉最近跨进的月份；一个都没跨过就退回长按所在月。
                        fun retreatMonth() {
                            if (crossedMonths.isEmpty()) return
                            crossedMonths.removeAt(crossedMonths.lastIndex)
                            showMonth(
                                crossedMonths.lastOrNull()?.first
                                    ?: BudgetMonth.keyOf(anchorYear, anchorMonth),
                            )
                        }

                        latestOnRangeDragStateChange.value(true)
                        try {
                            while (true) {
                                // 手指停在空白里不会再有指针事件，所以按「还差多少毫秒」等事件：
                                // 等到超时说明已经停够 CROSS_MONTH_DWELL_MS，翻一页。
                                // 停留途中手指出空白格或反向，计时会被清掉，不会翻。
                                val nowMs = SystemClock.uptimeMillis()
                                val blankDueMs = if (blankDwellStartMs > 0L) {
                                    blankDwellStartMs + CROSS_MONTH_DWELL_MS
                                } else {
                                    Long.MAX_VALUE
                                }
                                val reverseDueMs = if (reverseDwellStartMs > 0L) {
                                    reverseDwellStartMs + CROSS_MONTH_DWELL_MS
                                } else {
                                    Long.MAX_VALUE
                                }
                                val dueMs = minOf(blankDueMs, reverseDueMs)
                                val event = when {
                                    dueMs == Long.MAX_VALUE -> awaitPointerEvent()
                                    dueMs <= nowMs -> null
                                    else -> withTimeoutOrNull(dueMs - nowMs) { awaitPointerEvent() }
                                }
                                if (event == null) {
                                    // 停留到点：只翻一页，然后按新月份重新判断手指位置、重新起算停留。
                                    val retreat = reverseDwellStartMs > 0L && reverseDueMs <= blankDueMs
                                    latestHaptics.value.performHapticFeedback(
                                        HapticFeedbackType.LongPress,
                                    )
                                    blankDwellStartMs = 0L
                                    reverseDwellStartMs = 0L
                                    reverseTravelPx = 0f
                                    if (retreat) retreatMonth() else flipMonth(blankDir > 0)
                                    blankDir = blankDirectionAt(
                                        pointer, gridWidthPx, rowHeightPx, viewOffset, viewDays,
                                    )
                                    blankDwellStartMs = if (blankDir != 0) {
                                        SystemClock.uptimeMillis()
                                    } else {
                                        0L
                                    }
                                    continue
                                }
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                pointer = change.position
                                val dx = pointer.x - lastX
                                lastX = pointer.x
                                // 上一次跨月是往右翻的，就往左退回；反之亦然。
                                // 反向位移够 24dp 只解除抑制，还要再停留 350ms 才真的回翻一页。
                                val lastCross = crossedMonths.lastOrNull()
                                val reversing = lastCross != null && dx != 0f &&
                                    (if (lastCross.second) dx < 0f else dx > 0f)
                                if (reversing) {
                                    // 反向优先：先清掉「停在空白里」的正向计时，
                                    // 否则边往回拖边把上一个月又翻过去。
                                    blankDir = 0
                                    blankDwellStartMs = 0L
                                    reverseTravelPx += abs(dx)
                                    if (reverseTravelPx >= reverseCrossDragPx &&
                                        reverseDwellStartMs == 0L
                                    ) {
                                        reverseDwellStartMs = SystemClock.uptimeMillis()
                                    }
                                    change.consume()
                                    continue
                                }
                                if (dx != 0f) {
                                    reverseTravelPx = 0f
                                    reverseDwellStartMs = 0L
                                }
                                // 手指拖进本月「末尾空白格 / 开头空白格」才跨月：
                                // 往右进尾部空白翻下月（终点 1 号），往左进头部空白翻上月（终点月末）。
                                // 不能只看第 0/6 列——像 11 月 30 日在第 6 行第 0 列，
                                // 往右拖是穿过一整行空白，永远到不了第 6 列。
                                val blankDirNow = blankDirectionAt(
                                    pointer, gridWidthPx, rowHeightPx, viewOffset, viewDays,
                                )
                                if (blankDirNow != blankDir) {
                                    // 刚进空白格：开始计时；出空白格回日期格：取消计时。
                                    blankDir = blankDirNow
                                    blankDwellStartMs = if (blankDirNow != 0) {
                                        SystemClock.uptimeMillis()
                                    } else {
                                        0L
                                    }
                                }
                                if (blankDirNow != 0) {
                                    // 停在空白里先不翻，交给上面的超时分支到点再翻。
                                    change.consume()
                                    continue
                                }
                                val day = dayAt(
                                    pointer,
                                    gridWidthPx,
                                    rowHeightPx,
                                    viewOffset,
                                    viewDays,
                                )
                                if (day != null && day != lastDay) {
                                    lastDay = day
                                    val current = CalendarDate(viewYear, viewMonth, day)
                                    latestOnSelect.value(
                                        minOf(anchor, current),
                                        maxOf(anchor, current),
                                    )
                                }
                                change.consume()
                            }
                        } finally {
                            latestOnRangeDragStateChange.value(false)
                        }
                    }
                },
        ) {
            Column(Modifier.fillMaxSize().then(monthMotion)) {
                for (row in 0 until 6) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(gridRowHeight),
                    ) {
                        for (col in 0 until 7) {
                            val day = row * 7 + col - firstOffset + 1
                            val inMonth = day in 1..daysInMonth
                            val date = if (inMonth) CalendarDate(year, month, day) else null
                            val inRange = date != null && rangeStart != null && rangeEnd != null &&
                                date >= rangeStart && date <= rangeEnd
                            val isEdge = date != null &&
                                (date == rangeStart || date == rangeEnd)
                            val english = AppLanguage.current() == AppLanguage.ENGLISH
                            val selectedAmount = if (inMonth) {
                                numberTotalsByDay[day]?.let {
                                    calendarNumberAmount(calendarNumberMode, it)
                                }
                            } else {
                                null
                            }
                            val amountText = selectedAmount?.let {
                                compactCalendarAmount(it, english)
                            }.orEmpty()
                            val lunarText = if (
                                inMonth && shouldShowCalendarLunar(showLunar, english)
                            ) {
                                lunarLabel(year, month, day)
                            } else {
                                ""
                            }
                            val showBoth = lunarText.isNotEmpty() && amountText.isNotEmpty()
                            var amountFontSizeSp by remember(amountText, showBoth, gridRowHeight) {
                                mutableFloatStateOf(
                                    calendarCellAmountFontSizeSp(
                                        amountText.length,
                                        showBoth,
                                        gridRowHeight.value,
                                    ),
                                )
                            }

                            val numberColor = when {
                                isEdge -> MaterialTheme.colorScheme.onPrimary
                                inRange -> MaterialTheme.colorScheme.onPrimaryContainer
                                calendarNumberMode == CalendarNumberMode.EXPENSE -> QingAmountExpense
                                calendarNumberMode == CalendarNumberMode.INCOME -> QingAmountIncome
                                calendarNumberMode == CalendarNumberMode.NET -> if ((selectedAmount ?: 0L) >= 0L) {
                                    QingAmountIncome
                                } else {
                                    QingAmountExpense
                                }
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            val heatAlpha = if (inMonth) {
                                heatmapAlpha(heatValues[day] ?: 0L, heatSamples)
                            } else {
                                0f
                            }
                            val base = when (heatmap) {
                                HeatmapMode.INCOME -> MaterialTheme.colorScheme.primary
                                HeatmapMode.EXPENSE -> MaterialTheme.colorScheme.error
                                HeatmapMode.NET -> MaterialTheme.colorScheme.primary
                                HeatmapMode.OFF -> Color.Transparent
                            }
                            val dayOccurrences = if (inMonth) occurrencesByDay[day].orEmpty() else emptyList()
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .padding(2.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        when {
                                            isEdge -> MaterialTheme.colorScheme.primary
                                            inRange -> MaterialTheme.colorScheme.primaryContainer
                                            // 有支出/收入的日子直接把整格底色染上，不再用底部小条
                                            heatAlpha > 0f -> base.copy(alpha = heatAlpha)
                                            else -> Color.Transparent
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (inMonth) {
                                    if (dayOccurrences.isNotEmpty()) {
                                        val hasPendingCancel = dayOccurrences.any {
                                            it.subscription.pendingCancel
                                        }
                                        val dotColor = if (hasPendingCancel) {
                                            Color(0xFFF59E0B)
                                        } else {
                                            Color(0xFF3B82F6)
                                        }
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(top = 2.dp, end = 2.dp)
                                                .size(8.dp)
                                                .border(1.5.dp, Color.White, CircleShape)
                                                .clip(CircleShape)
                                                .background(dotColor),
                                        )
                                    }
                                    Column(
                                        modifier = Modifier.padding(bottom = 2.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Text(
                                            text = "$day",
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontSize = (if (showBoth) 13f else 14f).times(cellFontScale).sp,
                                                lineHeight = (if (showBoth) 14f else 17f).times(cellFontScale).sp,
                                            ),
                                            fontWeight = if (isEdge || inRange) FontWeight.Bold else FontWeight.Normal,
                                            color = when {
                                                isEdge -> MaterialTheme.colorScheme.onPrimary
                                                inRange -> MaterialTheme.colorScheme.onPrimaryContainer
                                                else -> MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 1,
                                        )
                                        if (lunarText.isNotEmpty()) {
                                            Text(
                                                text = lunarText,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontSize = (if (showBoth) 7f else 8f).times(cellFontScale).sp,
                                                    lineHeight = (if (showBoth) 8f else 10f).times(cellFontScale).sp,
                                                ),
                                                color = when {
                                                    isEdge -> MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                                                    inRange -> MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                maxLines = 1,
                                            )
                                        }
                                        if (amountText.isNotEmpty()) {
                                            Text(
                                                text = amountText,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontSize = amountFontSizeSp.sp,
                                                    lineHeight = (if (showBoth) 8f else 9f)
                                                        .times(cellFontScale).sp,
                                                ),
                                                color = numberColor,
                                                maxLines = 1,
                                                softWrap = false,
                                                onTextLayout = { layout ->
                                                    if (layout.didOverflowWidth || layout.didOverflowHeight) {
                                                        amountFontSizeSp = nextCalendarAmountFontSizeSp(
                                                            amountFontSizeSp,
                                                        )
                                                    }
                                                },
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
    }
}

@Composable
private fun CalendarListDrawer(
    modifier: Modifier,
    availableHeight: androidx.compose.ui.unit.Dp,
    start: CalendarDate,
    end: CalendarDate,
    transactions: List<TransactionEntity>,
    daySubscriptions: List<SubscriptionOccurrence>,
    onClear: () -> Unit,
    onOpenDetail: (Long) -> Unit,
    onOpenSubscriptionDetail: (SubscriptionOccurrence) -> Unit,
) {
    val english = AppLanguage.current() == AppLanguage.ENGLISH
    val density = LocalDensity.current
    val reduceMotion = rememberReduceMotion()
    val heightAnimation = remember { Animatable(CALENDAR_DRAWER_COLLAPSED_FRACTION) }
    var dragFraction by remember { mutableStateOf(CALENDAR_DRAWER_COLLAPSED_FRACTION) }
    var dragging by remember { mutableStateOf(false) }
    val availableHeightPx = with(density) { availableHeight.toPx().coerceAtLeast(1f) }
    val dragState = rememberDraggableState { delta ->
        dragFraction = (dragFraction - delta / availableHeightPx).coerceIn(
            CALENDAR_DRAWER_COLLAPSED_FRACTION,
            CALENDAR_DRAWER_EXPANDED_FRACTION,
        )
    }
    val dayAmount = remember(start, end, transactions) { if (start == end) calendarDrawerDayAmount(transactions) else null }
    val dayAmountLabel = dayAmount?.let {
        val typeLabel = tr(
            if (it.type == TransactionType.EXPENSE) "支出" else "收入",
        )
        "$typeLabel ${formatCny(it.amountCents)}"
    }
    val rangeTotals = remember(transactions) { calendarSelectionTotals(transactions) }
    val title = calendarDrawerTitle(
        calendarDateRangeLabel(start, end, english),
        rangeTotals.includedCount,
        english,
        singleDaySummary = dayAmountLabel,
    )

    val drawerShape = RoundedCornerShape(22.dp)

    Box(
        modifier = modifier
            .layout { measurable, constraints ->
                val fraction = if (dragging) dragFraction else heightAnimation.value
                val h = (availableHeightPx * fraction).toInt().coerceIn(constraints.minHeight, constraints.maxHeight)
                val measured = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                layout(measured.width, measured.height) { measured.placeRelative(0, 0) }
            }
            .clip(drawerShape)
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .draggable(
                        state = dragState,
                        orientation = Orientation.Vertical,
                        onDragStarted = {
                            heightAnimation.stop()
                            dragFraction = heightAnimation.value
                            dragging = true
                        },
                        onDragStopped = { velocity ->
                            val velocityDpPerSecond = with(density) { velocity.toDp().value }
                            val snapTarget = calendarDrawerSnapTarget(
                                dragFraction,
                                velocityDpPerSecond,
                            )
                            when (snapTarget) {
                                CalendarDrawerSnapTarget.HIDDEN -> {
                                    dragging = false
                                    onClear()
                                }
                                CalendarDrawerSnapTarget.COLLAPSED,
                                CalendarDrawerSnapTarget.EXPANDED -> {
                                    val targetFraction = if (
                                        snapTarget == CalendarDrawerSnapTarget.COLLAPSED
                                    ) {
                                        CALENDAR_DRAWER_COLLAPSED_FRACTION
                                    } else {
                                        CALENDAR_DRAWER_EXPANDED_FRACTION
                                    }
                                    heightAnimation.snapTo(dragFraction)
                                    dragging = false
                                    heightAnimation.qingAnimateTo(
                                        targetFraction,
                                        QingMotionTokens.tweenSpec<Float>(
                                            reduceMotion = false,
                                            durationMillis = QingMotionTokens.durationQuick,
                                        ),
                                        reduceMotion,
                                    )
                                }
                            }
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AutoSizeAmountText(
                    text = title,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                )
                TextButton(
                    onClick = onClear,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text(
                        calendarDrawerClearLabel(english),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (start != end) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp, bottom = 4.dp),
                ) {
                    CalendarMetric(
                        tr("支出"),
                        formatCny(rangeTotals.expenseCents),
                        QingAmountExpense,
                        Modifier.weight(1f),
                    )
                    CalendarMetric(
                        tr("收入"),
                        formatCny(rangeTotals.incomeCents),
                        QingAmountIncome,
                        Modifier.weight(1f),
                    )
                    CalendarMetric(
                        if (english) "Net" else tr("结余"),
                        (if (rangeTotals.netCents >= 0) "+" else "−") +
                            formatCny(abs(rangeTotals.netCents)),
                        if (rangeTotals.netCents >= 0) QingAmountIncome else QingAmountExpense,
                        Modifier.weight(1f),
                    )
                }
            }
            if (transactions.isNotEmpty() || daySubscriptions.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(top = 4.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    if (daySubscriptions.isNotEmpty()) {
                        item(key = "day_subscriptions_section") {
                            DaySubscriptionsSection(
                                subscriptions = daySubscriptions,
                                onOpenSubscriptionDetail = onOpenSubscriptionDetail,
                            )
                        }
                        item(key = "day_transactions_divider") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp, bottom = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                )
                                Text(
                                    text = tr("当日流水 · %d 笔").format(transactions.size),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = QingTextSecondary,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                    if (transactions.isNotEmpty()) {
                        items(transactions, key = { it.id }) { transaction ->
                            CalendarTransactionRow(transaction) { onOpenDetail(transaction.id) }
                        }
                    } else if (daySubscriptions.isNotEmpty()) {
                        item(key = "no_day_transactions") {
                            Text(
                                text = calendarDrawerEmptyLabel(start != end, english),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = calendarDrawerEmptyLabel(start != end, english),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun DaySubscriptionsSection(
    subscriptions: List<SubscriptionOccurrence>,
    onOpenSubscriptionDetail: (SubscriptionOccurrence) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = QingSurfaceVariant.copy(alpha = 0.4f),
        border = BorderStroke(1.dp, QingOutline),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "当日续费计划",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = QingPrimaryDeep,
            )
            subscriptions.forEachIndexed { index, occ ->
                val sub = occ.subscription
                val channel = sub.paymentChannel.trim()
                    .takeIf { it.isNotEmpty() && it != "未指定" }
                    ?.let { " · $it" }
                    ?: ""
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenSubscriptionDetail(occ) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = sub.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = if (occ.isPaidInCycle) QingTextSecondary else QingText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (occ.isPaidInCycle) {
                                SoftBadge(text = "✓ 本期已入账", tone = StatusTone.POSITIVE)
                            } else {
                                SoftBadge(
                                    text = if (sub.pendingCancel) "待扣 · 待取消" else "待扣",
                                    tone = if (sub.pendingCancel) StatusTone.WARNING else StatusTone.NEUTRAL,
                                )
                            }
                        }
                        Text(
                            text = "${subscriptionCadenceLabel(sub.cadence)}$channel",
                            style = MaterialTheme.typography.labelSmall,
                            color = QingTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = formatCny(occ.cnyAmountCents),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        fontWeight = FontWeight.SemiBold,
                        color = if (occ.isPaidInCycle) QingTextSecondary else QingText,
                    )
                }
                if (index != subscriptions.lastIndex) {
                    HorizontalDivider(color = QingOutline.copy(alpha = 0.7f))
                }
            }
        }
    }
}

private fun calendarDateRangeLabel(
    start: CalendarDate,
    end: CalendarDate,
    english: Boolean,
): String = when {
    start == end -> CalendarDateText.day(start.year, start.month, start.day, english)
    start.year == end.year && start.month == end.month ->
        "${CalendarDateText.day(start.year, start.month, start.day, english)} – " +
            CalendarDateText.day(end.year, end.month, end.day, english)
    else -> CalendarDateText.crossMonthRange(
        start.year, start.month, start.day,
        end.year, end.month, end.day, english,
    )
}

@Composable
private fun SelectionSummary(
    start: CalendarDate?,
    end: CalendarDate?,
    transactions: List<TransactionEntity>,
    monthFallback: List<TransactionEntity>,
    onClear: () -> Unit,
    showHeading: Boolean = true,
) {

    val hasSelection = start != null && end != null
    val source = if (hasSelection) transactions else monthFallback
    val includedExpenses = source.filter {
        StatsTransactionPolicy.matches(it, TransactionType.EXPENSE)
    }
    val includedIncomes = source.filter {
        StatsTransactionPolicy.matches(it, TransactionType.INCOME)
    }
    val expense = includedExpenses.sumOf { it.amountCents }
    val income = includedIncomes.sumOf { it.amountCents }
    val includedCount = includedExpenses.size + includedIncomes.size
    val net = income - expense
    val startDate = start
    val endDate = end
    val title = when {
        startDate == null || endDate == null -> tr("本月汇总")
        startDate == endDate -> CalendarDateText.day(startDate.year, startDate.month, startDate.day)
        startDate.year == endDate.year && startDate.month == endDate.month ->
            CalendarDateText.sameMonthRange(
                startDate.year,
                startDate.month,
                startDate.day,
                endDate.day,
            )
        else -> CalendarDateText.crossMonthRange(
            startDate.year,
            startDate.month,
            startDate.day,
            endDate.year,
            endDate.month,
            endDate.day,
        )
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showHeading) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (hasSelection) {
                        TextButton(
                            onClick = onClear,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) {
                            Text(
                                tr("清除"),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CalendarMetric(
                    tr("支出"), formatCny(expense), QingAmountExpense, Modifier.weight(1f),
                )
                CalendarMetric(
                    tr("收入"), formatCny(income), QingAmountIncome, Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CalendarMetric(
                    tr("结余"),
                    (if (net >= 0) "+" else "−") + formatCny(abs(net)),
                    if (net >= 0) QingAmountIncome else QingAmountExpense,
                    Modifier.weight(1f),
                )
                CalendarMetric(
                    tr("笔"), includedCount.toString(),
                    MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun CalendarTransactionRow(transaction: TransactionEntity, onClick: () -> Unit) {
    val expense = transaction.type == TransactionType.EXPENSE.name
    val type = when (transaction.type) {
        TransactionType.EXPENSE.name -> TransactionType.EXPENSE
        TransactionType.INCOME.name -> TransactionType.INCOME
        else -> null
    }
    val includedInStats = type?.let { StatsTransactionPolicy.matches(transaction, it) } == true
    val excludedBadge = if (includedInStats) {
        null
    } else {
        when {
            transaction.remoteReviewStatus == ReviewStatus.REFUND -> tr("退款") to StatusTone.WARNING
            transaction.remoteReviewStatus == ReviewStatus.POSSIBLE_DUPLICATE ||
                transaction.duplicateOfId != null -> tr("待确认重复") to StatusTone.WARNING
            transaction.remoteReviewStatus == ReviewStatus.DUPLICATE -> tr("已确认重复") to StatusTone.NEUTRAL
            transaction.remoteReviewStatus == ReviewStatus.TRANSFER ||
                (expense && transaction.category == "TRANSFER") -> tr("转账") to StatusTone.NEUTRAL
            else -> tr("不计入") to StatusTone.NEUTRAL
        }
    }
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val note = remember(transaction.note) { calendarUserNote(transaction.note).takeIf { it.isNotBlank() } }
    LedgerTransactionRow(
        transaction = transaction,
        timeText = timeFormat.format(Date(transaction.timestamp)),
        extraNote = note,
        statusBadge = excludedBadge,
        onClick = onClick,
    )
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 4.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
    )
}

private fun dayAt(
    position: Offset,
    gridWidthPx: Float,
    rowHeightPx: Float,
    firstOffset: Int,
    daysInMonth: Int,
): Int? {
    if (gridWidthPx <= 0f || rowHeightPx <= 0f) return null
    val col = (position.x / (gridWidthPx / 7f)).toInt().coerceIn(0, 6)
    val row = (position.y / rowHeightPx).toInt().coerceIn(0, 5)
    val day = row * 7 + col - firstOffset + 1
    return day.takeIf { it in 1..daysInMonth }
}

/** 手指落在第几列（0=第一天那列，6=最后一天那列），拖出网格时按边界列算。 */
private fun columnAt(x: Float, gridWidthPx: Float): Int =
    if (gridWidthPx <= 0f) 0 else (x / (gridWidthPx / 7f)).toInt().coerceIn(0, 6)

/**
 * 手指落在本月日期格返回 0；落在月初之前的空白格返回 -1；落在月末之后的空白格返回 1。
 * 跨月判断靠这个，而不是「第 0 / 第 6 列」——月末最后一天可能就在第 0 列。
 */
private fun blankDirectionAt(
    position: Offset,
    gridWidthPx: Float,
    rowHeightPx: Float,
    firstOffset: Int,
    daysInMonth: Int,
): Int {
    if (gridWidthPx <= 0f || rowHeightPx <= 0f) return 0
    val cellWidth = gridWidthPx / 7f
    val col = floor(position.x / cellWidth).toInt()
    val row = floor(position.y / rowHeightPx).toInt()
    if (row < 0) return 0
    if (col < 0) return -1
    if (col > 6) return 1
    val day = row * 7 + col - firstOffset + 1
    return when {
        day < 1 -> -1
        day > daysInMonth -> 1
        else -> 0
    }
}

/** 跨月时区间终点取目标月里离起点最近的一天：更早的月取月末，更晚的月取月初。 */
private fun rangeEndDayIn(anchor: CalendarDate, year: Int, month: Int): Int {
    val last = daysInMonth(year, month)
    if (anchor.year == year && anchor.month == month) return anchor.day.coerceIn(1, last)
    return if (CalendarDate(year, month, last) < anchor) last else 1
}

private fun daysInMonth(year: Int, month: Int): Int =
    Calendar.getInstance().apply {
        clear()
        set(year, month - 1, 1)
    }.getActualMaximum(Calendar.DAY_OF_MONTH)

/** 手势协程里用：避开 CalendarMonthGrid 里同名的本地 `daysInMonth` 变量。 */
private fun monthDayCount(year: Int, month: Int): Int = daysInMonth(year, month)

private fun firstDayOffset(year: Int, month: Int, weekStartsMonday: Boolean): Int {
    val dayOfWeek = Calendar.getInstance().apply {
        clear()
        set(year, month - 1, 1)
    }.get(Calendar.DAY_OF_WEEK)
    val first = if (weekStartsMonday) Calendar.MONDAY else Calendar.SUNDAY
    return (dayOfWeek - first + 7) % 7
}

internal data class CalendarDate(
    val year: Int,
    val month: Int,
    val day: Int,
) : Comparable<CalendarDate> {
    override fun compareTo(other: CalendarDate): Int =
        compareValuesBy(this, other, { it.year }, { it.month }, { it.day })
}

private val CalendarDateSaver = Saver<CalendarDate, String>(
    save = { date -> "${date.year}-${date.month}-${date.day}" },
    restore = { value -> parseCalendarDate(value) ?: currentCalendarDate() },
)

private val NullableCalendarDateSaver = Saver<CalendarDate?, String>(
    save = { date -> date?.let { "${it.year}-${it.month}-${it.day}" } ?: "" },
    restore = { value -> parseCalendarDate(value) },
)

private fun parseCalendarDate(value: String): CalendarDate? {
    if (value.isEmpty()) return null
    val parts = value.split('-')
    if (parts.size != 3) return null
    val year = parts[0].toIntOrNull() ?: return null
    val month = parts[1].toIntOrNull() ?: return null
    val day = parts[2].toIntOrNull() ?: return null
    if (year < 1) return null
    if (month !in 1..12 || day !in 1..daysInMonth(year, month)) return null
    return CalendarDate(year, month, day)
}

private fun currentCalendarDate(): CalendarDate =
    Calendar.getInstance().let { cal ->
        CalendarDate(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
        )
    }

/** Alpha for a day, using sorted positive daily values from the current month. */
internal fun heatmapAlpha(value: Long, sortedPositiveDailyValues: List<Long>): Float {
    if (value <= 0L || sortedPositiveDailyValues.isEmpty()) return 0f
    if (sortedPositiveDailyValues.size < 4) return 0.14f

    fun percentile(percent: Int): Long {
        val rank = (sortedPositiveDailyValues.size * percent + 99) / 100
        return sortedPositiveDailyValues[rank - 1]
    }

    val p50 = percentile(50)
    val p75 = percentile(75)
    val p90 = percentile(90)
    return when {
        value <= p50 -> 0.08f
        value <= p75 -> 0.14f
        value <= p90 -> 0.20f
        else -> 0.28f
    }
}

internal fun dateOf(timestamp: Long): CalendarDate =
    Calendar.getInstance().apply { timeInMillis = timestamp }.let { cal ->
        CalendarDate(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
        )
    }

private fun dayOf(timestamp: Long): Int =
    Calendar.getInstance().apply { timeInMillis = timestamp }.get(Calendar.DAY_OF_MONTH)

private fun shiftMonth(monthKey: String, delta: Int): String {
    val parts = BudgetMonth.parse(monthKey) ?: return monthKey
    val cal = Calendar.getInstance().apply {
        clear()
        set(parts.year, parts.month - 1, 1)
        add(Calendar.MONTH, delta)
    }
    return BudgetMonth.keyOf(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
}

private fun monthLabel(key: String): String {
    val parts = BudgetMonth.parse(key) ?: return key
    return CalendarDateText.monthHeading(parts.year, parts.month)
}

private val lunarDateCache by lazy { LruCache<String, String>(512) }

private fun lunarLabel(year: Int, month: Int, day: Int): String {
    val key = java.util.TimeZone.getDefault().id + ":" + year + ":" + month + ":" + day
    lunarDateCache.get(key)?.let { return it }
    return runCatching {
        val cal = Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day)
        }
        val chinese = ChineseCalendar().apply { timeInMillis = cal.timeInMillis }
        val lunarDay = chinese.get(Calendar.DAY_OF_MONTH)
        val lunarMonth = chinese.get(Calendar.MONTH) + 1
        if (lunarDay == 1) {
            val names = arrayOf(
                "正月", "二月", "三月", "四月", "五月", "六月",
                "七月", "八月", "九月", "十月", "冬月", "腊月",
            )
            names[(lunarMonth - 1).coerceIn(0, 11)]
        } else {
            val names = arrayOf(
                "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
                "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
                "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十",
            )
            names[(lunarDay - 1).coerceIn(0, 29)]
        }
    }.getOrDefault("").also { lunarDateCache.put(key, it) }
}
