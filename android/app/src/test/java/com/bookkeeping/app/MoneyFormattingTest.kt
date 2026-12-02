package com.bookkeeping.app

import com.bookkeeping.app.ui.components.formatCny
import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class MoneyFormattingTest {
    @Test
    fun matchesExistingOutputAcrossSignsGroupingAndFastPathBoundary() {
        val boundary = 100_000_000_000_000L
        val edgeAmounts = listOf(
            Long.MIN_VALUE, -boundary - 1, -boundary, -boundary + 1,
            -100_001L, -100_000L, -99_999L, -101L, -100L, -99L, -1L,
            0L, 1L, 9L, 10L, 99L, 100L, 101L, 99_999L, 100_000L, 100_001L,
            boundary - 1, boundary, boundary + 1, Long.MAX_VALUE,
        )
        val random = Random(106)
        val sampledAmounts = List(1_000) { random.nextLong(-boundary, boundary) }
        for (cents in edgeAmounts + sampledAmounts) {
            val expected = "¥" + "%,.2f".format(Locale.CHINA, cents / 100.0)
            assertEquals("cents=$cents", expected, formatCny(cents))
        }
    }
}
