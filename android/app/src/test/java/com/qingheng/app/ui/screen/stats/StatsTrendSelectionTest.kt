package com.qingheng.app.ui.screen.stats

import com.qingheng.app.data.budget.BudgetCalculations
import com.qingheng.app.data.budget.BudgetMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StatsTrendSelectionTest {
    private val prior = listOf(
        MonthlyTotal(1, 4_000L),
        MonthlyTotal(10, 6_000L),
        MonthlyTotal(11, 8_000L),
        MonthlyTotal(12, 10_000L),
    )
    private val current = listOf(
        MonthlyTotal(1, 12_000L),
        MonthlyTotal(2, 14_000L),
        MonthlyTotal(3, 15_000L),
        MonthlyTotal(4, 16_000L),
        MonthlyTotal(12, 99_900L), // 同一月号，错误选到本年就会把上涨算成下跌。
    )

    @Test
    fun januaryInBothCardsUsesDecemberAndShowsTwentyPercentGrowth() {
        val key = "2026-01"
        val header = BudgetCalculations.comparison(12_000L, 10_000L)
        val detail = computeBaselineComparison(current, key, 1, prior)

        assertEquals(BudgetMonth.previousKey(key), comparisonMonthKey(key, 1))
        assertEquals("2025-12", comparisonMonthKey(key, 1))
        assertEquals(header.currentCents, detail.currentCents)
        assertEquals(header.previousCents, detail.lastYearCents)
        assertEquals(20f, requireNotNull(header.percentChange), 0.001f)
        assertEquals(20f, requireNotNull(detail.deltaRatio) * 100f, 0.001f)
    }

    @Test
    fun twoAndThreeMonthOffsetsUseTheCorrectYearOnBothSidesOfTheBoundary() {
        fun checkBaseline(key: String, back: Int?, label: String, cents: Long) {
            assertEquals(label, comparisonMonthKey(key, back))
            assertEquals(cents, computeBaselineComparison(current, key, back, prior).lastYearCents)
        }
        checkBaseline("2026-01", 2, "2025-11", 8_000L)
        checkBaseline("2026-01", 3, "2025-10", 6_000L)
        checkBaseline("2026-02", 2, "2025-12", 10_000L)
        checkBaseline("2026-02", 3, "2025-11", 8_000L)
        checkBaseline("2026-03", 2, "2026-01", 12_000L)
        checkBaseline("2026-03", 3, "2025-12", 10_000L)
        checkBaseline("2026-04", 3, "2026-01", 12_000L)
        checkBaseline("2026-01", null, "2025-01", 4_000L)
    }

    @Test
    fun noFakeDeltaForMissingZeroOrOutOfRangeBaseline() {
        assertNull(computeBaselineComparison(current, "2026-01", 1).deltaRatio)
        assertNull(computeBaselineComparison(current, "2026-01", 1, listOf(MonthlyTotal(12, 0L))).deltaRatio)
        assertNull(comparisonMonthKey("2000-01", 1))
        assertNull(comparisonMonthKey("2026-13", 2))
        assertNull(computeBaselineComparison(current, "2000-01", 1, prior).deltaRatio)
    }

    @Test
    fun explicitSelectionSurvivesAnUpdatedPeakAndAZeroAmount() {
        val initial = listOf(DailyTotal(day = 14, totalCents = 0L), DailyTotal(day = 15, totalCents = 12_000L), DailyTotal(day = 16, totalCents = 0L))
        val peak = requireNotNull(resolveTrendSelection(initial, null))
        assertEquals(15, peak.day)
        val next = requireNotNull(adjacentTrendDay(initial, peak.day, 1))
        assertEquals(16, next.day)
        assertEquals(0L, next.totalCents)
        val updated = listOf(DailyTotal(day = 14, totalCents = 20_000L), DailyTotal(day = 15, totalCents = 12_000L), DailyTotal(day = 16, totalCents = 0L))
        assertEquals(16, requireNotNull(resolveTrendSelection(updated, next.day)).day)
        assertEquals(15, requireNotNull(adjacentTrendDay(updated, next.day, -1)).day)
    }

    @Test
    fun adjacentDaysStopAtMonthEdgesAndInvalidFocusResetsToThisMonth() {
        val leapFebruary = (1..29).map { DailyTotal(day = it, totalCents = if (it == 2) 100L else 0L) }
        assertNull(adjacentTrendDay(leapFebruary, 1, -1))
        assertNull(adjacentTrendDay(leapFebruary, 29, 1))
        assertEquals(29, requireNotNull(adjacentTrendDay(leapFebruary, 28, 1)).day)
        assertNull(resolveTrendSelection(emptyList(), null))
        assertEquals(2, requireNotNull(resolveTrendSelection(leapFebruary, 31)).day)
    }
}
