package com.qingheng.app.ui.screen.stats

import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * First entry into the Stats page must not render the placeholder state as a
 * real "no expenses this month" result. These tests pin both halves of that
 * contract: the placeholder is explicitly not loaded, and readiness travels
 * in the same emission as the aggregated numbers.
 */
class StatsFirstFrameStateTest {

    @Test
    fun placeholderStateIsLoadingNotAnEmptyPeriod() {
        val placeholder = StatsCoreUiState()

        // The placeholder deliberately carries zeros; isLoaded is the only
        // signal that separates "not computed yet" from "the query returned 0".
        assertFalse(placeholder.isLoaded)
        assertEquals(0L, placeholder.totalCents)
        assertEquals(
            StatsBodyState.LOADING,
            statsBodyState(placeholder.isLoaded, placeholder.categories.isNotEmpty()),
        )
    }

    @Test
    fun loadedAggregateCarriesDataAndReadyFlagTogether() {
        val state = buildStatsCoreUiState(
            rows = listOf(tx(amountCents = 21_830L)),
            type = TransactionType.EXPENSE,
            categories = emptyList(),
        )

        assertTrue(state.isLoaded)
        assertEquals(21_830L, state.totalCents)
        assertEquals(
            StatsBodyState.READY,
            statsBodyState(state.isLoaded, state.categories.isNotEmpty()),
        )
    }

    @Test
    fun loadedButEmptyPeriodIsEmptyNotLoading() {
        val state = buildStatsCoreUiState(
            rows = emptyList(),
            type = TransactionType.EXPENSE,
            categories = emptyList(),
        )

        // Only a completed query may show "本月还没有支出".
        assertTrue(state.isLoaded)
        assertEquals(
            StatsBodyState.EMPTY,
            statsBodyState(state.isLoaded, state.categories.isNotEmpty()),
        )
    }

    private fun tx(amountCents: Long): TransactionEntity = TransactionEntity(
        amountCents = amountCents,
        type = TransactionType.EXPENSE.name,
        category = TransactionCategory.FOOD.name,
        source = "MANUAL",
        account = "微信",
        timestamp = 1_700_000_000_000L,
    )
}
