package com.qingheng.app.ui.screen.transactions

import java.util.Calendar
import java.util.TimeZone

/** A calendar day in the user's local time zone. [month] is 1-based. */
internal data class LedgerDay(val year: Int, val month: Int, val day: Int) : Comparable<LedgerDay> {
    private fun sortKey(): Int = year * 10_000 + month * 100 + day

    override fun compareTo(other: LedgerDay): Int = sortKey().compareTo(other.sortKey())
}

/**
 * Ledger date-range filter, interpreted in the user's local calendar.
 *
 * Both ends are optional: a start only means "from that day on", an end only
 * means "up to and including that day". Boundaries are whole local days —
 * [start 00:00, day after end 00:00) — so a transaction at 23:59 on the end
 * day is included and the next day at 00:00 is not.
 */
internal data class LedgerDateRange(
    val start: LedgerDay? = null,
    val end: LedgerDay? = null,
) {
    val isEmpty: Boolean get() = start == null && end == null

    /** Keeps the interval chronological so the UI never shows a reversed range. */
    fun normalized(): LedgerDateRange {
        val first = start ?: return this
        val last = end ?: return this
        return if (first <= last) this else copy(start = last, end = first)
    }
}

internal object LedgerDateRangePolicy {
    /** The local calendar day containing [timestampMs]. */
    fun dayOf(timestampMs: Long, zone: TimeZone = TimeZone.getDefault()): LedgerDay {
        val cal = Calendar.getInstance(zone).apply { timeInMillis = timestampMs }
        return LedgerDay(
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH) + 1,
            day = cal.get(Calendar.DAY_OF_MONTH),
        )
    }

    /** First millisecond of [day] in [zone]. */
    fun startOfDayMs(day: LedgerDay, zone: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(day.year, day.month - 1, day.day, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    /**
     * First millisecond after [day] in [zone] (the next local midnight).
     *
     * Adding one calendar day instead of 86_400_000 ms keeps the end day
     * inclusive across DST transitions, when a local day can be 23 or 25
     * hours long.
     */
    fun endExclusiveMs(day: LedgerDay, zone: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(day.year, day.month - 1, day.day, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis

    /** Half-open millisecond bounds for the filter; a missing end stays null. */
    fun rangeMs(range: LedgerDateRange?, zone: TimeZone = TimeZone.getDefault()): Pair<Long?, Long?> {
        if (range == null) return null to null
        return range.start?.let { startOfDayMs(it, zone) } to
            range.end?.let { endExclusiveMs(it, zone) }
    }

    /**
     * Intersects the month/year period bounds with the custom date range.
     * Either side may be absent; the result is the tightest active bound.
     */
    fun intersect(
        period: Pair<Long, Long>?,
        custom: Pair<Long?, Long?>,
    ): Pair<Long?, Long?> {
        val start = listOfNotNull(period?.first, custom.first).maxOrNull()
        val end = listOfNotNull(period?.second, custom.second).minOrNull()
        return start to end
    }
}
