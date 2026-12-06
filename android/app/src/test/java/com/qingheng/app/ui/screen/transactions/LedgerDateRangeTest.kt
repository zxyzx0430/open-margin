package com.qingheng.app.ui.screen.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class LedgerDateRangeTest {
    private val shanghai: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    private fun at(
        day: LedgerDay,
        hour: Int = 0,
        minute: Int = 0,
        zone: TimeZone = shanghai,
    ): Long = Calendar.getInstance(zone).apply {
        clear()
        set(day.year, day.month - 1, day.day, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun sameDayRangeCoversWholeDayOnly() {
        val day = LedgerDay(2026, 7, 15)
        val range = LedgerDateRange(start = day, end = day)
        val (startMs, endMs) = LedgerDateRangePolicy.rangeMs(range, shanghai)

        assertEquals(at(day), startMs)
        assertEquals(at(day, hour = 23, minute = 59), endMs!! - 60_000L)
        assertTrue(at(day, hour = 0) >= startMs!!)
        assertTrue(at(day, hour = 23, minute = 59) < endMs!!)
        // The next local midnight belongs to the next day, not the range.
        assertEquals(LedgerDay(2026, 7, 16), LedgerDateRangePolicy.dayOf(endMs, shanghai))
    }

    @Test
    fun crossMonthRangeIncludesLastDayAndExcludesTheNext() {
        val range = LedgerDateRange(
            start = LedgerDay(2026, 1, 30),
            end = LedgerDay(2026, 2, 2),
        )
        val (startMs, endMs) = LedgerDateRangePolicy.rangeMs(range, shanghai)

        assertTrue(at(LedgerDay(2026, 1, 29), hour = 23, minute = 59) < startMs!!)
        assertTrue(at(LedgerDay(2026, 1, 30)) >= startMs)
        assertTrue(at(LedgerDay(2026, 2, 2), hour = 23, minute = 59) < endMs!!)
        assertTrue(at(LedgerDay(2026, 2, 3)) >= endMs)
    }

    @Test
    fun startOnlyLeavesTheEndOpen() {
        val range = LedgerDateRange(start = LedgerDay(2026, 3, 1))
        val (startMs, endMs) = LedgerDateRangePolicy.rangeMs(range, shanghai)

        assertEquals(at(LedgerDay(2026, 3, 1)), startMs)
        assertNull(endMs)
    }

    @Test
    fun endOnlyLeavesTheStartOpen() {
        val range = LedgerDateRange(end = LedgerDay(2026, 3, 31))
        val (startMs, endMs) = LedgerDateRangePolicy.rangeMs(range, shanghai)

        assertNull(startMs)
        assertEquals(at(LedgerDay(2026, 4, 1)), endMs)
    }

    @Test
    fun reversedRangeIsStoredChronologically() {
        val reversed = LedgerDateRange(
            start = LedgerDay(2026, 5, 20),
            end = LedgerDay(2026, 5, 1),
        ).normalized()

        assertEquals(LedgerDay(2026, 5, 1), reversed.start)
        assertEquals(LedgerDay(2026, 5, 20), reversed.end)
    }

    @Test
    fun dstDayStillEndsAtTheNextLocalMidnight() {
        val newYork = TimeZone.getTimeZone("America/New_York")
        val dstDay = LedgerDay(2026, 3, 8) // 23-hour day: clocks jump 02:00 -> 03:00.
        val (startMs, endMs) = LedgerDateRangePolicy.rangeMs(
            LedgerDateRange(start = dstDay, end = dstDay),
            newYork,
        )

        assertEquals(23 * 60 * 60 * 1000L, endMs!! - startMs!!)
        assertEquals(LedgerDay(2026, 3, 9), LedgerDateRangePolicy.dayOf(endMs, newYork))
    }

    @Test
    fun periodAndCustomRangeIntersect() {
        val period = at(LedgerDay(2026, 7, 1)) to at(LedgerDay(2026, 8, 1))
        val custom = LedgerDateRangePolicy.rangeMs(
            LedgerDateRange(start = LedgerDay(2026, 7, 10), end = LedgerDay(2026, 7, 20)),
            shanghai,
        )

        val (startMs, endMs) = LedgerDateRangePolicy.intersect(period, custom)
        assertEquals(at(LedgerDay(2026, 7, 10)), startMs)
        assertEquals(at(LedgerDay(2026, 7, 21)), endMs)
    }

    @Test
    fun missingRangeAddsNoBounds() {
        val (startMs, endMs) = LedgerDateRangePolicy.rangeMs(null, shanghai)
        assertNull(startMs)
        assertNull(endMs)
        assertTrue(LedgerDateRange().isEmpty)
        assertFalse(LedgerDateRange(start = LedgerDay(2026, 1, 1)).isEmpty)
    }
}
