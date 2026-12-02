package com.bookkeeping.app.ui.screen.stats

import com.bookkeeping.app.data.local.entity.TransactionCategory
import com.bookkeeping.app.data.local.entity.TransactionEntity
import com.bookkeeping.app.data.local.entity.TransactionSource
import com.bookkeeping.app.data.local.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

/**
 * StatsInsights 纯计算层单测。
 *
 * 所有时间都显式传入时区 Asia/Shanghai 和时间戳，保证在任何 CI 机器/任何日期跑都得到同样结果。
 */
class StatsInsightsTest {

    // -----------------------------------------------------------------------
    // 1) 本月进度双轨
    // -----------------------------------------------------------------------

    @Test
    fun monthPaceAtOneThirdOfMonthWithSixtyPercentSpentIsOverPace() {
        // 2026-11 共 30 天，11 月 10 日 = 过了 10 天（1/3），却已花 60%
        val pace = computeMonthPace(
            monthKey = "2026-11",
            spentCents = 60_000L,
            budgetCents = 100_000L,
            nowMs = ms(2026, 11, 10),
            timeZone = TZ,
        )

        assertEquals(10, pace.elapsedDays)
        assertEquals(30, pace.totalDays)
        assertEquals(10f / 30f, pace.timeRatio, 0.0001f)
        assertEquals(60_000L, pace.spentCents)
        assertEquals(0.6f, pace.spendRatio!!, 0.0001f)
        assertTrue(pace.overPace)
    }

    @Test
    fun monthPaceBelowTimeProgressIsNotOverPace() {
        val pace = computeMonthPace(
            monthKey = "2026-11",
            spentCents = 20_000L,
            budgetCents = 100_000L,
            nowMs = ms(2026, 11, 10),
            timeZone = TZ,
        )

        assertEquals(0.2f, pace.spendRatio!!, 0.0001f)
        assertFalse(pace.overPace)
    }

    @Test
    fun monthPaceWithoutBudgetHasNullSpendRatio() {
        // 预算未设置（0）时不能算使用率，也不能判定超支
        val pace = computeMonthPace(
            monthKey = "2026-11",
            spentCents = 60_000L,
            budgetCents = 0L,
            nowMs = ms(2026, 11, 10),
            timeZone = TZ,
        )

        assertNull(pace.spendRatio)
        assertFalse(pace.overPace)
        assertEquals(10f / 30f, pace.timeRatio, 0.0001f)
    }

    @Test
    fun monthPaceNegativeBudgetIsTreatedAsUnset() {
        val pace = computeMonthPace(
            monthKey = "2026-11",
            spentCents = 1_000L,
            budgetCents = -500L,
            nowMs = ms(2026, 11, 10),
            timeZone = TZ,
        )

        assertNull(pace.spendRatio)
        assertFalse(pace.overPace)
    }

    @Test
    fun monthPaceNegativeSpendIsClampedToZero() {
        // 退款净额为负时，使用率按 0 处理，不能出现 -5%
        val pace = computeMonthPace(
            monthKey = "2026-11",
            spentCents = -5_000L,
            budgetCents = 100_000L,
            nowMs = ms(2026, 11, 10),
            timeZone = TZ,
        )

        assertEquals(0f, pace.spendRatio!!, 0.0001f)
        assertFalse(pace.overPace)
    }

    @Test
    fun monthPacePastMonthIsFullyElapsed() {
        // 选中 10 月（31 天），当前是 11 月 → 整月都已过去
        val pace = computeMonthPace(
            monthKey = "2026-10",
            spentCents = 1_000L,
            budgetCents = 100_000L,
            nowMs = ms(2026, 11, 10),
            timeZone = TZ,
        )

        assertEquals(31, pace.elapsedDays)
        assertEquals(31, pace.totalDays)
        assertEquals(1f, pace.timeRatio, 0.0001f)
    }

    @Test
    fun monthPaceFutureMonthHasNoElapsedDays() {
        // 未来月份：时间进度 0，不能显示成「已过 100%」
        val pace = computeMonthPace(
            monthKey = "2026-12",
            spentCents = 0L,
            budgetCents = 100_000L,
            nowMs = ms(2026, 11, 10),
            timeZone = TZ,
        )

        assertEquals(0, pace.elapsedDays)
        assertEquals(31, pace.totalDays)
        assertEquals(0f, pace.timeRatio, 0.0001f)
        assertFalse(pace.overPace)
    }

    @Test
    fun monthPaceLeapFebruaryHasTwentyNineDays() {
        val pace = computeMonthPace(
            monthKey = "2024-02",
            spentCents = 0L,
            budgetCents = 0L,
            nowMs = ms(2024, 2, 29),
            timeZone = TZ,
        )

        assertEquals(29, pace.totalDays)
        assertEquals(29, pace.elapsedDays)
        assertEquals(1f, pace.timeRatio, 0.0001f)
    }

    @Test
    fun monthPaceInvalidKeyReturnsZeroDays() {
        val pace = computeMonthPace(
            monthKey = "2026-13",
            spentCents = 1_000L,
            budgetCents = 10_000L,
            nowMs = ms(2026, 11, 10),
            timeZone = TZ,
        )

        assertEquals(0, pace.elapsedDays)
        assertEquals(0, pace.totalDays)
        assertEquals(0f, pace.timeRatio, 0.0001f)
        // 预算本身有效，使用率仍可算
        assertEquals(0.1f, pace.spendRatio!!, 0.0001f)
    }

    // -----------------------------------------------------------------------
    // 2) 分类环比变化榜
    // -----------------------------------------------------------------------

    @Test
    fun categoryShiftsComputeDeltaAndSortByRatioMagnitude() {
        val current = listOf(
            stat(TransactionCategory.FOOD, 12_000L),      // 10_000 -> 12_000, +20%
            stat(TransactionCategory.SHOPPING, 5_000L),   // 9_000 -> 5_000, -44.4%
            stat(TransactionCategory.TRANSPORT, 3_000L),  // 无变化，应被过滤
        )
        val previous = listOf(
            stat(TransactionCategory.FOOD, 10_000L),
            stat(TransactionCategory.SHOPPING, 9_000L),
            stat(TransactionCategory.TRANSPORT, 3_000L),
        )

        val shifts = computeCategoryShifts(current, previous)

        assertEquals(2, shifts.size)
        // |−44.4%| > |+20%|，降幅更大的购物排第一
        assertEquals("SHOPPING", shifts[0].category)
        assertEquals(5_000L, shifts[0].currentCents)
        assertEquals(9_000L, shifts[0].previousCents)
        assertEquals(-4_000L, shifts[0].deltaCents)
        assertEquals(-4_000f / 9_000f, shifts[0].deltaRatio, 0.0001f)
        assertEquals("FOOD", shifts[1].category)
        assertEquals(2_000L, shifts[1].deltaCents)
        assertEquals(0.2f, shifts[1].deltaRatio, 0.0001f)
    }

    @Test
    fun categoryShiftFromZeroPreviousUsesMaxValue() {
        // 上期为 0（新出现的分类）→ 不能除以 0，用 Float.MAX_VALUE 表示「新增」
        val shifts = computeCategoryShifts(
            current = listOf(stat(TransactionCategory.ENTERTAINMENT, 8_000L)),
            previous = emptyList(),
        )

        assertEquals(1, shifts.size)
        assertEquals(Float.MAX_VALUE, shifts[0].deltaRatio, 0f)
        assertEquals(8_000L, shifts[0].deltaCents)
        assertTrue(shifts[0].isNewCategory)
    }

    @Test
    fun categoryShiftDroppingToZeroIsMinusOne() {
        // 本期归零 = 跌 100%，这是有限且准确的表达（区别于上期为 0 的 MAX_VALUE）
        val shifts = computeCategoryShifts(
            current = emptyList(),
            previous = listOf(stat(TransactionCategory.FOOD, 10_000L)),
        )

        assertEquals(1, shifts.size)
        assertEquals(-1f, shifts[0].deltaRatio, 0.0001f)
        assertEquals(-10_000L, shifts[0].deltaCents)
        assertEquals(0L, shifts[0].currentCents)
        assertFalse(shifts[0].isNewCategory)
    }

    @Test
    fun categoryShiftsIgnoreTinyRatioAndTinyAmount() {
        // 10_000 -> 10_300：+3%（< 5%）且 +300 分（< 10 元），属于噪音
        val shifts = computeCategoryShifts(
            current = listOf(stat(TransactionCategory.FOOD, 10_300L)),
            previous = listOf(stat(TransactionCategory.FOOD, 10_000L)),
        )

        assertTrue(shifts.isEmpty())
    }

    @Test
    fun categoryShiftsIgnoreBigRatioOnTinyAmount() {
        // 1 元变 2 元是 +100%，但金额太小，不该上榜
        val shifts = computeCategoryShifts(
            current = listOf(stat(TransactionCategory.FOOD, 200L)),
            previous = listOf(stat(TransactionCategory.FOOD, 100L)),
        )

        assertTrue(shifts.isEmpty())
    }

    @Test
    fun categoryShiftsKeepLargeAmountWithSmallRatio() {
        // 10_000 元 -> 11_000 元：+10%（>=5%）且 +1_000 元，金额够大，应上榜
        val shifts = computeCategoryShifts(
            current = listOf(stat(TransactionCategory.HOUSING, 1_100_000L)),
            previous = listOf(stat(TransactionCategory.HOUSING, 1_000_000L)),
        )

        assertEquals(1, shifts.size)
        assertEquals(100_000L, shifts[0].deltaCents)
        assertEquals(0.1f, shifts[0].deltaRatio, 0.0001f)
    }

    @Test
    fun categoryShiftsMergeDuplicateCategoryEntries() {
        // 上游若把同一分类拆成多条，金额应合并后再算环比
        val shifts = computeCategoryShifts(
            current = listOf(
                stat(TransactionCategory.FOOD, 6_000L),
                stat(TransactionCategory.FOOD, 6_000L),
            ),
            previous = listOf(stat(TransactionCategory.FOOD, 10_000L)),
        )

        assertEquals(1, shifts.size)
        assertEquals(12_000L, shifts[0].currentCents)
        assertEquals(2_000L, shifts[0].deltaCents)
    }

    @Test
    fun categoryShiftsOnEmptyInputsReturnEmptyList() {
        assertTrue(computeCategoryShifts(emptyList(), emptyList()).isEmpty())
    }

    // -----------------------------------------------------------------------
    // 3) 消费频次
    // -----------------------------------------------------------------------

    @Test
    fun spendRhythmCountsActiveDaysAndPeakDay() {
        val transactions = listOf(
            tx(1_000L, at = ms(2026, 11, 1, hour = 10)),
            tx(2_000L, at = ms(2026, 11, 1, hour = 18)),
            tx(3_000L, at = ms(2026, 11, 3)),
        )

        val rhythm = computeSpendRhythm(transactions, TZ)

        assertEquals(3, rhythm.txCount)
        assertEquals(2, rhythm.activeDays)
        assertEquals(1.5f, rhythm.perDayCount, 0.0001f)
        assertEquals(2_000L, rhythm.avgPerTxCents) // 6000 / 3
        assertEquals(2, rhythm.peakDayCount)
    }

    @Test
    fun spendRhythmOnEmptyListIsAllZeros() {
        val rhythm = computeSpendRhythm(emptyList(), TZ)

        assertEquals(0, rhythm.txCount)
        assertEquals(0, rhythm.activeDays)
        assertEquals(0f, rhythm.perDayCount, 0f)
        assertEquals(0L, rhythm.avgPerTxCents)
        assertEquals(0, rhythm.peakDayCount)
    }

    @Test
    fun spendRhythmIgnoresIncomeAndNonCountedRows() {
        // 收入、外币、重复、被排除的行都不算消费频次（与统计页金额口径一致）
        val transactions = listOf(
            tx(1_000L, at = ms(2026, 11, 1, hour = 10)),
            tx(9_999L, type = TransactionType.INCOME, at = ms(2026, 11, 2)),
            tx(500L, at = ms(2026, 11, 2), currency = "USD"),
            tx(500L, at = ms(2026, 11, 2), duplicateOfId = 1L),
            tx(500L, at = ms(2026, 11, 2), reviewStatus = "excluded"),
        )

        val rhythm = computeSpendRhythm(transactions, TZ)

        assertEquals(1, rhythm.txCount)
        assertEquals(1, rhythm.activeDays)
        assertEquals(1, rhythm.peakDayCount)
        assertEquals(1_000L, rhythm.avgPerTxCents)
    }

    @Test
    fun spendRhythmGroupsDaysByGivenTimeZone() {
        // 上海时间 11-01 23:30 和 11-02 00:30 → 跨了两天；换成 UTC（15:30 / 16:30 同日）只算一天
        val lateNight = ms(2026, 11, 1, hour = 23, minute = 30, timeZone = TZ)
        val afterMidnight = ms(2026, 11, 2, hour = 0, minute = 30, timeZone = TZ)
        val transactions = listOf(tx(1_000L, at = lateNight), tx(1_000L, at = afterMidnight))

        assertEquals(2, computeSpendRhythm(transactions, TZ).activeDays)
        assertEquals(1, computeSpendRhythm(transactions, TimeZone.getTimeZone("UTC")).activeDays)
    }

    // -----------------------------------------------------------------------
    // 4) 同比对比
    // -----------------------------------------------------------------------

    @Test
    fun yoyComparesSameMonthAcrossYears() {
        val current = twelveMonths(month11 = 120_000L)
        val lastYear = twelveMonths(month11 = 100_000L)

        val yoy = computeYoY(current, "2026-11", lastYear)

        assertEquals(120_000L, yoy.currentCents)
        assertEquals(100_000L, yoy.lastYearCents)
        assertEquals(0.2f, yoy.deltaRatio!!, 0.0001f)
    }

    @Test
    fun yoyWithoutLastYearDataHasNullRatio() {
        // 去年整年没有数据（例如刚导入 App）：同比无法计算，返回 null 而不是 0%
        val yoy = computeYoY(twelveMonths(month11 = 120_000L), "2026-11")

        assertEquals(120_000L, yoy.currentCents)
        assertEquals(0L, yoy.lastYearCents)
        assertNull(yoy.deltaRatio)
    }

    @Test
    fun yoyWithZeroLastYearHasNullRatio() {
        val yoy = computeYoY(twelveMonths(month11 = 120_000L), "2026-11", twelveMonths(month11 = 0L))

        assertEquals(0L, yoy.lastYearCents)
        assertNull(yoy.deltaRatio)
    }

    @Test
    fun yoyHandlesJanuaryAcrossYearBoundary() {
        // 跨年：2026-01 vs 2025-01，月份序号都是 1
        val yoy = computeYoY(
            monthlyTotals = twelveMonths(month1 = 50_000L),
            currentMonthKey = "2026-01",
            lastYearMonthlyTotals = twelveMonths(month1 = 40_000L),
        )

        assertEquals(50_000L, yoy.currentCents)
        assertEquals(40_000L, yoy.lastYearCents)
        assertEquals(0.25f, yoy.deltaRatio!!, 0.0001f)
    }

    @Test
    fun yoyWithNoCurrentSpendIsMinusOne() {
        val yoy = computeYoY(
            monthlyTotals = twelveMonths(month11 = 0L),
            currentMonthKey = "2026-11",
            lastYearMonthlyTotals = twelveMonths(month11 = 80_000L),
        )

        assertEquals(0L, yoy.currentCents)
        assertEquals(-1f, yoy.deltaRatio!!, 0.0001f)
    }

    @Test
    fun yoyWithEmptyCurrentTotalsStillReportsRatio() {
        val yoy = computeYoY(emptyList(), "2026-11", twelveMonths(month11 = 10_000L))

        assertEquals(0L, yoy.currentCents)
        assertEquals(-1f, yoy.deltaRatio!!, 0.0001f)
    }

    @Test
    fun yoyInvalidMonthKeyReturnsNullRatio() {
        val yoy = computeYoY(twelveMonths(month11 = 1_000L), "2026-1", twelveMonths(month11 = 1_000L))

        assertEquals(0L, yoy.currentCents)
        assertEquals(0L, yoy.lastYearCents)
        assertNull(yoy.deltaRatio)
    }

    // -----------------------------------------------------------------------
    // 5) 瀑布拆解
    // -----------------------------------------------------------------------

    @Test
    fun waterfallSplitsMixedShiftsAndRowsSumToTotalDelta() {
        val current = listOf(
            stat(TransactionCategory.FOOD, 12_000L),      // 10_000 -> 12_000, +2_000
            stat(TransactionCategory.SHOPPING, 5_000L),    // 9_000 -> 5_000, -4_000
            stat(TransactionCategory.TRANSPORT, 3_000L),   // 无变化，不占行
        )
        val previous = listOf(
            stat(TransactionCategory.FOOD, 10_000L),
            stat(TransactionCategory.SHOPPING, 9_000L),
            stat(TransactionCategory.TRANSPORT, 3_000L),
        )

        val waterfall = buildWaterfall(current, previous)

        assertEquals(20_000L, waterfall.currentTotalCents)
        assertEquals(22_000L, waterfall.previousTotalCents)
        assertEquals(-2_000L, waterfall.deltaCents)
        assertEquals(-2_000f / 22_000f, waterfall.deltaRatio!!, 0.0001f)
        // 降幅更大的购物排第一，且没有合计行
        assertEquals(listOf("SHOPPING", "FOOD"), waterfall.rows.map { it.category })
        assertEquals(-4_000L, waterfall.rows[0].deltaCents)
        assertEquals(2_000L, waterfall.rows[1].deltaCents)
        assertFalse(waterfall.hasRest)
        assertSortedByAbsDelta(waterfall.rows)
        assertBalanced(waterfall)
    }

    @Test
    fun waterfallMergesTinyShiftsIntoRestRow() {
        // 只有一个分类的变化够 5 元，其余三个都是几百的零头 → 应合成一行「其余 3 项」
        val current = listOf(
            stat(TransactionCategory.FOOD, 105_000L),      // +5_000
            stat(TransactionCategory.SHOPPING, 29_700L),   // -300
            stat(TransactionCategory.TRANSPORT, 10_000L),  // -300
            stat(TransactionCategory.OTHER, 5_400L),       // +400
        )
        val previous = listOf(
            stat(TransactionCategory.FOOD, 100_000L),
            stat(TransactionCategory.SHOPPING, 30_000L),
            stat(TransactionCategory.TRANSPORT, 10_300L),
            stat(TransactionCategory.OTHER, 5_000L),
        )

        val waterfall = buildWaterfall(current, previous)

        assertEquals(4_800L, waterfall.deltaCents)
        assertEquals(listOf("FOOD", WATERFALL_REST_CATEGORY), waterfall.rows.map { it.category })
        val rest = waterfall.rows.last()
        assertEquals(-200L, rest.deltaCents) // -300 - 300 + 400
        assertEquals(3, rest.mergedCount)
        assertTrue(waterfall.hasRest)
        assertBalanced(waterfall)
    }

    @Test
    fun waterfallPutsRowsBeyondMaxRowsIntoRest() {
        val current = listOf(
            stat(TransactionCategory.FOOD, 10_000L),
            stat(TransactionCategory.ENTERTAINMENT, 9_000L),
            stat(TransactionCategory.SHOPPING, 8_000L),
            stat(TransactionCategory.TRANSPORT, 6_000L),
            stat(TransactionCategory.HEALTH, 1_000L),
        )

        val waterfall = buildWaterfall(current = current, previous = emptyList(), maxRows = 3)

        assertEquals(34_000L, waterfall.deltaCents)
        assertEquals(
            listOf("FOOD", "ENTERTAINMENT", "SHOPPING", WATERFALL_REST_CATEGORY),
            waterfall.rows.map { it.category },
        )
        // 超出的两个（交通 6_000、医疗 1_000）进合计行，且合计行固定在末尾
        assertEquals(7_000L, waterfall.rows.last().deltaCents)
        assertEquals(2, waterfall.rows.last().mergedCount)
        assertSortedByAbsDelta(waterfall.rows)
        assertBalanced(waterfall)
    }

    @Test
    fun waterfallWithEmptyPreviousCountsEverythingAsGrowth() {
        // 上期没有任何数据：previousTotal = 0，没有分母，比例必须是 null 而不是 0/∞
        val waterfall = buildWaterfall(
            current = listOf(stat(TransactionCategory.FOOD, 12_000L), stat(TransactionCategory.TRANSPORT, 800L)),
            previous = emptyList(),
        )

        assertEquals(0L, waterfall.previousTotalCents)
        assertEquals(12_800L, waterfall.currentTotalCents)
        assertEquals(12_800L, waterfall.deltaCents)
        assertNull(waterfall.deltaRatio)
        assertEquals(2, waterfall.rows.size)
        assertTrue(waterfall.rows.all { it.deltaCents > 0L })
        assertFalse(waterfall.hasRest)
        assertBalanced(waterfall)
    }

    @Test
    fun waterfallWithEmptyCurrentCountsEverythingAsDrop() {
        val waterfall = buildWaterfall(
            current = emptyList(),
            previous = listOf(stat(TransactionCategory.FOOD, 10_000L), stat(TransactionCategory.SHOPPING, 3_000L)),
        )

        assertEquals(13_000L, waterfall.previousTotalCents)
        assertEquals(0L, waterfall.currentTotalCents)
        assertEquals(-13_000L, waterfall.deltaCents)
        assertEquals(-1f, waterfall.deltaRatio!!, 0.0001f)
        assertEquals(2, waterfall.rows.size)
        assertTrue(waterfall.rows.all { it.deltaCents < 0L })
        assertBalanced(waterfall)
    }

    @Test
    fun waterfallHandlesCategoriesThatOnlyExistOnOneSide() {
        // 娱乐只在当前期（新增），购物只在上期（消失），餐饮没变化
        val waterfall = buildWaterfall(
            current = listOf(stat(TransactionCategory.FOOD, 10_000L), stat(TransactionCategory.ENTERTAINMENT, 6_000L)),
            previous = listOf(stat(TransactionCategory.FOOD, 10_000L), stat(TransactionCategory.SHOPPING, 4_000L)),
        )

        assertEquals(2_000L, waterfall.deltaCents)
        assertEquals(listOf("ENTERTAINMENT", "SHOPPING"), waterfall.rows.map { it.category })
        assertEquals(6_000L, waterfall.rows[0].deltaCents)
        assertEquals(-4_000L, waterfall.rows[1].deltaCents)
        assertFalse(waterfall.hasRest)
        assertBalanced(waterfall)
    }

    @Test
    fun waterfallOnEmptyInputsIsEmptyAndNeutral() {
        val waterfall = buildWaterfall(emptyList(), emptyList())

        assertEquals(0L, waterfall.previousTotalCents)
        assertEquals(0L, waterfall.currentTotalCents)
        assertEquals(0L, waterfall.deltaCents)
        assertNull(waterfall.deltaRatio)
        assertTrue(waterfall.rows.isEmpty())
        assertFalse(waterfall.hasRest)
        // 空图的缩放基准兜底为 1，UI 直接拿它做除法也不会除零
        assertEquals(1L, waterfall.maxAbsDeltaCents)
    }

    @Test
    fun waterfallMergesDuplicateCategoryEntries() {
        // 上游把 FOOD 拆成两条时先求和，再算差额（与 computeCategoryShifts 同口径）
        val waterfall = buildWaterfall(
            current = listOf(stat(TransactionCategory.FOOD, 6_000L), stat(TransactionCategory.FOOD, 6_000L)),
            previous = listOf(stat(TransactionCategory.FOOD, 10_000L)),
        )

        assertEquals(12_000L, waterfall.currentTotalCents)
        assertEquals(1, waterfall.rows.size)
        assertEquals("FOOD", waterfall.rows[0].category)
        assertEquals(2_000L, waterfall.rows[0].deltaCents)
        // mergedCount 数的是「被合并的分类」，不是上游条数
        assertEquals(1, waterfall.rows[0].mergedCount)
        assertBalanced(waterfall)
    }

    @Test
    fun waterfallKeepsRowExactlyAtThreshold() {
        // 过滤条件是严格小于：|delta| == minRowCents 时仍单独占行
        val waterfall = buildWaterfall(
            current = listOf(stat(TransactionCategory.FOOD, 10_500L)),
            previous = listOf(stat(TransactionCategory.FOOD, 10_000L)),
            minRowCents = 500L,
        )

        assertEquals(1, waterfall.rows.size)
        assertEquals("FOOD", waterfall.rows[0].category)
        assertEquals(500L, waterfall.rows[0].deltaCents)
        assertFalse(waterfall.hasRest)
    }

    @Test
    fun waterfallOmitsRestRowWhenMergedShiftsCancelOut() {
        // 两个零头一涨一跌，净额为 0：合计行不画（高度为 0 的柱子没有信息量），
        // 但 rows 之和仍必须精确等于总差额
        val waterfall = buildWaterfall(
            current = listOf(stat(TransactionCategory.FOOD, 10_300L), stat(TransactionCategory.TRANSPORT, 9_700L)),
            previous = listOf(stat(TransactionCategory.FOOD, 10_000L), stat(TransactionCategory.TRANSPORT, 10_000L)),
        )

        assertEquals(0L, waterfall.deltaCents)
        assertTrue(waterfall.rows.isEmpty())
        assertFalse(waterfall.hasRest)
        assertBalanced(waterfall)
    }

    @Test
    fun waterfallWithZeroMaxRowsKeepsOnlyRestRow() {
        // maxRows = 0：不给任何真实分类占行，全部并进合计行，但总额不能丢
        val waterfall = buildWaterfall(
            current = listOf(stat(TransactionCategory.FOOD, 12_000L), stat(TransactionCategory.SHOPPING, 3_000L)),
            previous = emptyList(),
            maxRows = 0,
        )

        assertEquals(1, waterfall.rows.size)
        assertEquals(WATERFALL_REST_CATEGORY, waterfall.rows[0].category)
        assertEquals(2, waterfall.rows[0].mergedCount)
        assertEquals(15_000L, waterfall.rows[0].deltaCents)
        assertEquals(15_000L, waterfall.maxAbsDeltaCents)
        assertTrue(waterfall.hasRest)
        assertBalanced(waterfall)
    }

    @Test
    fun waterfallMaxAbsDeltaUsesLargestRow() {
        // 缩放基准取单行最大 |delta|，不是总差额（否则最大那根柱子永远只有半截高）
        val waterfall = buildWaterfall(
            current = listOf(stat(TransactionCategory.FOOD, 10_000L), stat(TransactionCategory.SHOPPING, 1_000L)),
            previous = listOf(stat(TransactionCategory.FOOD, 100L)),
        )

        assertEquals(9_900L, waterfall.rows[0].deltaCents)
        assertEquals(9_900L, waterfall.maxAbsDeltaCents)
        assertBalanced(waterfall)
    }

    // -----------------------------------------------------------------------
    // 工具
    // -----------------------------------------------------------------------

    /**
     * 瀑布图的硬约束：每行 delta 相加必须精确等于总差额（合计行负责兑平），
     * 且总差额必须等于两侧总额之差。任何一条不成立，UI 画出来的首尾都接不上。
     */
    private fun assertBalanced(breakdown: WaterfallBreakdown) {
        assertEquals(breakdown.deltaCents, breakdown.rows.sumOf { it.deltaCents })
        assertEquals(breakdown.currentTotalCents - breakdown.previousTotalCents, breakdown.deltaCents)
    }

    /** 真实分类行（不含末尾合计行）必须按 |delta| 降序。 */
    private fun assertSortedByAbsDelta(rows: List<WaterfallRow>) {
        rows.filter { it.category != WATERFALL_REST_CATEGORY }
            .zipWithNext()
            .forEach { (left, right) ->
                assertTrue(
                    "rows 未按 |delta| 降序：${left.category}=${left.deltaCents}, ${right.category}=${right.deltaCents}",
                    abs(left.deltaCents) >= abs(right.deltaCents),
                )
            }
    }

    private fun stat(category: TransactionCategory, totalCents: Long): CategoryStat =
        CategoryStat(
            category = category,
            totalCents = totalCents,
            count = 1,
            percentage = 1f,
        )

    /** 生成 1..12 月的 MonthlyTotal，方便同比测试只关心其中一个月份。 */
    private fun twelveMonths(
        month1: Long = 0L,
        month11: Long = 0L,
    ): List<MonthlyTotal> = (1..12).map { month ->
        MonthlyTotal(
            month = month,
            totalCents = when (month) {
                1 -> month1
                11 -> month11
                else -> 0L
            },
        )
    }

    private fun tx(
        amountCents: Long,
        type: TransactionType = TransactionType.EXPENSE,
        at: Long,
        category: TransactionCategory = TransactionCategory.FOOD,
        currency: String = "CNY",
        duplicateOfId: Long? = null,
        reviewStatus: String = "unverified",
    ): TransactionEntity = TransactionEntity(
        amountCents = amountCents,
        type = type.name,
        category = category.name,
        note = "",
        source = TransactionSource.MANUAL.name,
        timestamp = at,
        currency = currency,
        remoteReviewStatus = reviewStatus,
        duplicateOfId = duplicateOfId,
    )

    private fun ms(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
        minute: Int = 0,
        timeZone: TimeZone = TZ,
    ): Long = Calendar.getInstance(timeZone).apply {
        clear()
        set(year, month - 1, day, hour, minute, 0)
    }.timeInMillis

    private companion object {
        val TZ: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")
    }
}
