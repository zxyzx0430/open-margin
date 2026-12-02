package com.bookkeeping.app.ui.screen.stats

import com.bookkeeping.app.data.local.entity.TransactionEntity
import com.bookkeeping.app.data.local.entity.TransactionType
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 统计页「数据洞察」纯计算层。
 *
 * 设计约定（重要）：
 * 1. 全部是纯函数：不读写数据库、不碰 Compose、不持有状态，输入相同则输出相同，方便单测。
 * 2. 不依赖 Android framework。时间计算用 [java.util.Calendar] 而不是 java.time：
 *    App 的 minSdk = 24 且没有开启 core library desugaring，java.time 在 API 24/25 上会
 *    直接 NoClassDefFoundError；项目现有代码（BudgetMonth、StatsAggregation）同样用 Calendar，
 *    这里保持一致，避免线上崩溃。
 * 3. 金额单位统一是「分」（Long），不要在这里做元/分换算。
 * 4. 每个函数都把「当前时间 / 时区」作为可选参数暴露出来，默认取系统值；
 *    单测传入固定值即可得到确定性结果（不会因为跑测试的日期不同而失败）。
 */

// ---------------------------------------------------------------------------
// 1) 本月进度双轨：时间过了多少 vs 预算花了多少
// ---------------------------------------------------------------------------

/**
 * 本月「时间进度 / 花钱进度」双轨对比结果。
 *
 * 业务含义：光看「已花 60%」没有意义——月初花 60% 是失控，月末花 60% 是节制。
 * 把时间轴和预算轴放在一起，才能回答「我是不是花得比时间快」。
 */
data class MonthPace(
    /** 本月已经过去的天数（含今天；今天已经在花钱，所以算作已过）。过去月份 = 全月天数，未来月份 = 0。 */
    val elapsedDays: Int,
    /** 本月总天数（28/29/30/31）。monthKey 非法时为 0。 */
    val totalDays: Int,
    /** 时间进度 = elapsedDays / totalDays，范围 [0,1]。1.0 表示这个月已经过完。 */
    val timeRatio: Float,
    /** 已花金额（分），负数已夹到 0。原样带出来，避免 UI 用 spendRatio × budget 反推产生浮点误差。 */
    val spentCents: Long,
    /** 预算使用率 = 已花 / 月预算。月预算未设置（<= 0）时为 null——没有分母就不该编一个 0% 出来。 */
    val spendRatio: Float?,
    /** 是否「花超了时间进度」：spendRatio 存在且大于 timeRatio。预算未设置时恒为 false。 */
    val overPace: Boolean,
)

/**
 * 计算某个月的预算双轨进度。
 *
 * @param monthKey 月份键，格式必须是 "yyyy-MM"（如 "2026-11"，与 BudgetMonth.keyOf 一致）。
 * @param spentCents 该月已花金额（分）。传负数（退款净额为负）按 0 处理，避免出现负的使用率。
 * @param budgetCents 该月总预算（分）。<= 0 视为「未设置」，spendRatio 返回 null。
 * @param nowMs 当前时间戳，默认系统时间；单测传固定值保证可重复。
 * @param timeZone 判定「今天」和「当月天数」用的时区，默认设备时区。
 */
fun computeMonthPace(
    monthKey: String,
    spentCents: Long,
    budgetCents: Long,
    nowMs: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault(),
): MonthPace {
    val spendRatio: Float? =
        if (budgetCents > 0L) spentCents.coerceAtLeast(0L).toFloat() / budgetCents.toFloat()
        else null

    val parts = parseMonthKey(monthKey)
        ?: // 非法月份键（调用方 bug）：不抛异常，返回全零结构，UI 只需按「无数据」展示。
        return MonthPace(
            elapsedDays = 0,
            totalDays = 0,
            timeRatio = 0f,
            spentCents = spentCents.coerceAtLeast(0L),
            spendRatio = spendRatio,
            overPace = spendRatio != null && spendRatio > 0f,
        )

    val totalDays = daysInMonth(parts.year, parts.month, timeZone)
    val elapsedDays = elapsedDaysOf(parts.year, parts.month, totalDays, nowMs, timeZone)
    // totalDays 恒 > 0（合法的 1..12 月），这里仍做一次防御，避免未来改动引入除零。
    val timeRatio = if (totalDays > 0) elapsedDays.toFloat() / totalDays.toFloat() else 0f

    return MonthPace(
        elapsedDays = elapsedDays,
        totalDays = totalDays,
        timeRatio = timeRatio.coerceIn(0f, 1f),
        spentCents = spentCents.coerceAtLeast(0L),
        spendRatio = spendRatio,
        // 预算没设置时 spendRatio 为 null，不能参与比较——否则「没预算」会被误判成「超支」。
        overPace = spendRatio != null && spendRatio > timeRatio,
    )
}

// ---------------------------------------------------------------------------
// 2) 分类环比变化榜：这个月和上个月，各分类涨了多少 / 降了多少
// ---------------------------------------------------------------------------

/**
 * 单个分类的环比变化。
 *
 * 业务含义：总额环比只告诉你「多花了 300 元」，这个结构告诉你「多花的 300 元里，
 * 餐饮 +450、购物 -150」——用户才知道该收哪个口子。
 */
data class CategoryShift(
    /** 分类枚举名（"FOOD" / "TRANSPORT" / ...），稳定 key；UI 可用 TransactionCategory.valueOf 取中文名。 */
    val category: String,
    /** 本期该分类金额（分）。 */
    val currentCents: Long,
    /** 上期该分类金额（分）。上期没有该分类时为 0。 */
    val previousCents: Long,
    /**
     * 相对上期的变化比例：deltaCents / previousCents。
     * - 上期为 0 且本期 > 0：返回 [Float.MAX_VALUE] 表示「新增分类」（除零无法表达成有限数）。
     * - 上期为 0 且本期也为 0：不会出现在结果里（被过滤）。
     */
    val deltaRatio: Float,
    /** 绝对变化额 = 本期 - 上期（分），正数是涨、负数是降。 */
    val deltaCents: Long,
) {
    /** 本期新出现的分类（上期金额为 0）。UI 可以显示「新增」而不是「+∞%」。 */
    val isNewCategory: Boolean get() = previousCents <= 0L && currentCents > 0L
}

/** 上期为 0 时用这个值代表「新增」，避免 0 做分母。 */
const val CATEGORY_SHIFT_NEW_RATIO: Float = Float.MAX_VALUE

/**
 * 计算分类环比变化榜。
 *
 * 过滤规则（两个条件同时满足才算「变动明显」，否则榜单会被噪音淹没）：
 * - 金额变化绝对值 >= [minDeltaCents]（默认 1000 分 = 10 元）：1 元变 2 元虽然 +100%，但对用户没意义；
 * - 比例变化绝对值 >= [minDeltaRatio]（默认 5%）：涨 500 元但基数 10 万（+0.5%）也不值得提醒。
 *
 * 排序：按 |deltaRatio| 降序（「变化幅度」的字面含义），比例相同再按 |deltaCents| 降序。
 * 新增分类的 deltaRatio = Float.MAX_VALUE，因此会排在最前面——这正是用户最需要看到的。
 *
 * @param current 本期分类统计（StatsViewModel.categoryStats）。
 * @param previous 上期分类统计（同结构）。
 */
fun computeCategoryShifts(
    current: List<CategoryStat>,
    previous: List<CategoryStat>,
    minDeltaRatio: Float = 0.05f,
    minDeltaCents: Long = 1_000L,
): List<CategoryShift> {
    // 用 groupBy 求和而不是 associateBy：同一分类万一出现多条（例如上游没合并），也不会丢金额。
    val currentByCategory = current.groupBy { it.category.name }
        .mapValues { (_, stats) -> stats.sumOf { it.totalCents } }
    val previousByCategory = previous.groupBy { it.category.name }
        .mapValues { (_, stats) -> stats.sumOf { it.totalCents } }

    val categories = currentByCategory.keys + previousByCategory.keys
    return categories.mapNotNull { category ->
        val currentCents = currentByCategory[category] ?: 0L
        val previousCents = previousByCategory[category] ?: 0L
        val deltaCents = currentCents - previousCents
        if (deltaCents == 0L) return@mapNotNull null

        val deltaRatio = when {
            previousCents > 0L -> deltaCents.toFloat() / previousCents.toFloat()
            currentCents > 0L -> CATEGORY_SHIFT_NEW_RATIO // 上期为 0（或为负的退款净额）→ 新增
            else -> -1f // 本期归零：跌 100%，这是有限且准确的表达
        }

        val notable = abs(deltaCents) >= minDeltaCents && abs(deltaRatio) >= minDeltaRatio
        if (!notable) null
        else CategoryShift(
            category = category,
            currentCents = currentCents,
            previousCents = previousCents,
            deltaRatio = deltaRatio,
            deltaCents = deltaCents,
        )
    }.sortedWith(
        compareByDescending<CategoryShift> { abs(it.deltaRatio) }
            .thenByDescending { abs(it.deltaCents) },
    )
}

// ---------------------------------------------------------------------------
// 3) 消费频次：多少笔、多少天、一天几笔、单日最多几笔
// ---------------------------------------------------------------------------

/**
 * 消费节奏（频次）画像。
 *
 * 业务含义：金额相同，「一个月 3 笔大额」和「30 天每天 10 笔小额」是完全不同的消费习惯；
 * 频次数据用来解释金额背后的行为模式。
 */
data class SpendRhythm(
    /** 期间内的支出笔数。 */
    val txCount: Int,
    /** 有支出的天数（按 [timeZone] 归到本地自然日）。 */
    val activeDays: Int,
    /** 平均每个「有消费的日子」的笔数 = txCount / activeDays；没有消费时为 0。 */
    val perDayCount: Float,
    /** 单笔平均金额（分）= 总支出 / 笔数；没有消费时为 0。 */
    val avgPerTxCents: Long,
    /** 单日最多笔数（最「密集」的一天）。 */
    val peakDayCount: Int,
)

/**
 * 计算消费频次。
 *
 * 只统计支出（type == "EXPENSE"），并且复用统计页统一口径 [StatsTransactionPolicy]：
 * 外币、重复、被用户排除的行不计入，保证「频次」和页面上的「金额」是同一批数据。
 *
 * @param transactions 当前周期全部原始交易（StatsViewModel.periodTransactions）。
 * @param timeZone 把时间戳归到哪一天用的时区，默认设备时区（跨时区旅行/测试时显式传入）。
 */
fun computeSpendRhythm(
    transactions: List<TransactionEntity>,
    timeZone: TimeZone = TimeZone.getDefault(),
): SpendRhythm {
    val expenses = StatsTransactionPolicy.filter(transactions, TransactionType.EXPENSE)
    if (expenses.isEmpty()) {
        return SpendRhythm(txCount = 0, activeDays = 0, perDayCount = 0f, avgPerTxCents = 0L, peakDayCount = 0)
    }

    val countByDay = expenses.groupingBy { dayKey(it.timestamp, timeZone) }.eachCount()
    val totalCents = expenses.sumOf { it.amountCents }
    val txCount = expenses.size

    return SpendRhythm(
        txCount = txCount,
        activeDays = countByDay.size,
        perDayCount = txCount.toFloat() / countByDay.size.toFloat(), // size >= 1，无除零
        avgPerTxCents = (totalCents.toDouble() / txCount).roundToLong(),
        peakDayCount = countByDay.values.max(),
    )
}

// ---------------------------------------------------------------------------
// 4) 同比：今年这个月 vs 去年这个月
// ---------------------------------------------------------------------------

/**
 * 同比对比结果。
 *
 * 业务含义：环比会被「上个月有没有大促/有没有交房租」干扰；同比对齐 12 个月周期，
 * 更能看出真实趋势（例如今年 11 月比去年 11 月少花 15%）。
 */
data class YoYComparison(
    /** 今年本月金额（分）。 */
    val currentCents: Long,
    /** 去年同月金额（分）。没有数据时为 0。 */
    val lastYearCents: Long,
    /** 同比变化比例 = (今年 - 去年) / 去年。去年为 0 或没有数据时为 null（不能除以 0，也不能假装是 0%）。 */
    val deltaRatio: Float?,
)

/**
 * 计算同比。
 *
 * 注意 [MonthlyTotal] 只有 `month`（1..12）没有年份字段，它表示「某一年」的 12 个月
 * （见 StatsAggregation.monthlyTotals）。所以去年数据必须由调用方另外查询后通过
 * [lastYearMonthlyTotals] 传入：UI 侧用 `StatsAggregation.yearRange(currentYear - 1)`
 * 查一遍去年整年，再用 `StatsAggregation.monthlyTotals(rows, type, currentYear - 1)` 聚合。
 *
 * @param monthlyTotals 今年 12 个月的合计（缺失的月份按 0 处理）。
 * @param currentMonthKey 当前选中的月份键 "yyyy-MM"，用它取月份序号（1..12）。
 * @param lastYearMonthlyTotals 去年 12 个月的合计；为空表示去年没有任何可比数据。
 */
fun computeYoY(
    monthlyTotals: List<MonthlyTotal>,
    currentMonthKey: String,
    lastYearMonthlyTotals: List<MonthlyTotal> = emptyList(),
): YoYComparison {
    val month = parseMonthKey(currentMonthKey)?.month
        ?: return YoYComparison(currentCents = 0L, lastYearCents = 0L, deltaRatio = null)

    // 求和而不是 firstOrNull：防御上游传入重复月份时只取到其中一条。
    val currentCents = monthlyTotals.filter { it.month == month }.sumOf { it.totalCents }
    val lastYearCents = lastYearMonthlyTotals.filter { it.month == month }.sumOf { it.totalCents }

    val deltaRatio = if (lastYearCents > 0L) {
        (currentCents - lastYearCents).toFloat() / lastYearCents.toFloat()
    } else {
        null // 去年同月没花钱 / 没数据：同比无意义，交给 UI 显示「—」
    }

    return YoYComparison(
        currentCents = currentCents,
        lastYearCents = lastYearCents,
        deltaRatio = deltaRatio,
    )
}

// ---------------------------------------------------------------------------
// 内部工具：月份解析与日历计算（全部纯函数，无 Android 依赖）
// ---------------------------------------------------------------------------

private data class MonthParts(val year: Int, val month: Int)

/**
 * 解析 "yyyy-MM"。与 BudgetMonth.parse 的规则保持一致（年份 2000..2099、月份 1..12、格式必须严格），
 * 但在这里内置一份，避免计算层反向依赖 data 层。
 */
private fun parseMonthKey(monthKey: String): MonthParts? {
    if (monthKey.length != 7 || monthKey[4] != '-') return null
    val year = monthKey.substring(0, 4).toIntOrNull() ?: return null
    val month = monthKey.substring(5, 7).toIntOrNull() ?: return null
    if (year !in 2000..2099 || month !in 1..12) return null
    return MonthParts(year, month)
}

/** 当月天数。用 clear() 重置到 1 号再取最大值，避开 31 号等越界问题。 */
private fun daysInMonth(year: Int, month: Int, timeZone: TimeZone): Int =
    Calendar.getInstance(timeZone).apply {
        clear()
        set(year, month - 1, 1)
    }.getActualMaximum(Calendar.DAY_OF_MONTH)

/**
 * 已过天数：
 * - 选中月 == 当前月：取今天是几号（今天算已过，因为今天的钱已经花出去了）；
 * - 选中月 < 当前月：整月都过完了，返回总天数；
 * - 选中月 > 当前月（未来月份）：0，避免「未来的月份显示 100% 时间进度」。
 */
private fun elapsedDaysOf(
    year: Int,
    month: Int,
    totalDays: Int,
    nowMs: Long,
    timeZone: TimeZone,
): Int {
    val now = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
    val nowYear = now.get(Calendar.YEAR)
    val nowMonth = now.get(Calendar.MONTH) + 1
    return when {
        year == nowYear && month == nowMonth -> now.get(Calendar.DAY_OF_MONTH).coerceIn(0, totalDays)
        year < nowYear || (year == nowYear && month < nowMonth) -> totalDays
        else -> 0
    }
}

/** 把时间戳压成「本地时区的自然日」整数键：yyyyMMdd。比字符串 key 省内存，也比 LocalDate 兼容性好。 */
private fun dayKey(timestampMs: Long, timeZone: TimeZone): Long {
    val calendar = Calendar.getInstance(timeZone).apply { timeInMillis = timestampMs }
    return calendar.get(Calendar.YEAR).toLong() * 10_000L +
        (calendar.get(Calendar.MONTH) + 1).toLong() * 100L +
        calendar.get(Calendar.DAY_OF_MONTH).toLong()
}
