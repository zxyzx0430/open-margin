package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class LedgerFilterQueryTest {
    private val zone: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    private fun at(year: Int, month: Int, day: Int): Long = Calendar.getInstance(zone).apply {
        clear()
        set(year, month - 1, day, 0, 0, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun clearedFiltersProduceNoPredicates() {
        val spec = ledgerQuerySpec(
            searchQuery = "",
            type = null,
            category = null,
            merchantQuery = null,
            periodRange = null,
            dateRange = null,
            zone = zone,
        )

        assertTrue(spec.isUnfiltered)
        assertEquals("", spec.query)
        assertEquals("", spec.merchantQuery)
        assertNull(spec.type)
        assertNull(spec.category)
        assertNull(spec.startMs)
        assertNull(spec.endMs)
    }

    @Test
    fun merchantCategoryAndTypeStackInOneSpec() {
        val spec = ledgerQuerySpec(
            searchQuery = "",
            type = TransactionType.EXPENSE,
            category = TransactionCategory.FOOD,
            merchantQuery = "  星巴克 ",
            periodRange = null,
            dateRange = null,
            zone = zone,
        )

        assertFalse(spec.isUnfiltered)
        assertEquals("EXPENSE", spec.type)
        assertEquals("FOOD", spec.category)
        assertEquals("星巴克", spec.merchantQuery)
    }

    @Test
    fun dateRangeBecomesInclusiveLocalDayBounds() {
        val spec = ledgerQuerySpec(
            searchQuery = "",
            type = null,
            category = null,
            merchantQuery = null,
            periodRange = null,
            dateRange = LedgerDateRange(
                start = LedgerDay(2026, 7, 15),
                end = LedgerDay(2026, 7, 15),
            ),
            zone = zone,
        )

        assertEquals(at(2026, 7, 15), spec.startMs)
        assertEquals(at(2026, 7, 16), spec.endMs)
    }

    @Test
    fun periodAndDateRangeIntersect() {
        val spec = ledgerQuerySpec(
            searchQuery = "",
            type = null,
            category = null,
            merchantQuery = null,
            periodRange = at(2026, 7, 1) to at(2026, 8, 1),
            dateRange = LedgerDateRange(start = LedgerDay(2026, 7, 10)),
            zone = zone,
        )

        assertEquals(at(2026, 7, 10), spec.startMs)
        assertEquals(at(2026, 8, 1), spec.endMs)
    }

    @Test
    fun merchantWildcardsAreEscapedForLiteralMatching() {
        val spec = ledgerQuerySpec(
            searchQuery = "",
            type = null,
            category = null,
            merchantQuery = "100%_\\",
            periodRange = null,
            dateRange = null,
            zone = zone,
        )

        // The DAO pattern declares ESCAPE '\', so these are literal characters;
        // a merchant named "1000 Coffee" must not match "100%".
        assertEquals("100\\%\\_\\\\", spec.merchantQuery)
        assertFalse(spec.isUnfiltered)

        val wildcardOnly = ledgerQuerySpec(
            searchQuery = "",
            type = null,
            category = null,
            merchantQuery = "%",
            periodRange = null,
            dateRange = null,
            zone = zone,
        )
        assertEquals("\\%", wildcardOnly.merchantQuery)
    }

    @Test
    fun amountSearchStaysOutOfSql() {
        val spec = ledgerQuerySpec(
            searchQuery = "12.34",
            type = null,
            category = null,
            merchantQuery = null,
            periodRange = null,
            dateRange = null,
            zone = zone,
        )

        // The amount is filtered in memory; passing the digits to SQL would
        // search merchant/note/category text and drop valid amount matches.
        assertEquals("", spec.query)
    }
}
