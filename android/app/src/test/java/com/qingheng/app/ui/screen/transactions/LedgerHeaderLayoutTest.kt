package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.data.budget.BudgetCalculations
import com.qingheng.app.data.budget.BudgetMonth
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.ui.components.StatusTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerHeaderLayoutTest {

    @Test
    fun `duplicates index equals the number of rendered header sections`() {
        val layout = ledgerHeaderLayout(
            showStatusRow = true,
            hasSiteUpdateBanner = true,
            hasCaptureReviewSection = true,
        )
        assertEquals(
            listOf(
                "summary",
                "status",
                "site_update_banner",
                "capture_review",
                "search",
                "filters",
            ),
            layout.keys,
        )
        // The index is the rendered list's size, not a separately maintained count.
        assertEquals(layout.keys.size, layout.duplicatesIndex)
        assertEquals(layout.keys.size, layout.dayGroupsStartIndex(hasDuplicates = false))
        assertEquals(layout.keys.size + 1, layout.dayGroupsStartIndex(hasDuplicates = true))
    }

    @Test
    fun `no permission banner slot is reserved`() {
        // The old index added one when notification access or page recognition was
        // off, but that banner was never rendered. Permission state must not add a
        // header slot at all.
        val allOn = ledgerHeaderLayout(
            showStatusRow = false,
            hasSiteUpdateBanner = false,
            hasCaptureReviewSection = false,
        )
        assertEquals(listOf("summary", "search", "filters"), allOn.keys)
        assertFalse(allOn.keys.any { it == "permission_banner" })
    }

    @Test
    fun `a conditional header shifts the index only when it renders`() {
        val base = ledgerHeaderLayout(false, false, false)

        assertEquals(
            base.duplicatesIndex + 1,
            ledgerHeaderLayout(false, true, false).duplicatesIndex,
        )
        assertEquals(
            base.duplicatesIndex + 1,
            ledgerHeaderLayout(true, false, false).duplicatesIndex,
        )
        assertEquals(
            base.duplicatesIndex + 1,
            ledgerHeaderLayout(false, false, true).duplicatesIndex,
        )
    }

    @Test
    fun `filtered ledger omits whole month but preserves its status and row indexes`() {
        val layout = ledgerHeaderLayout(true, true, true, showSummary = false)
        assertEquals(listOf("status", "site_update_banner", "capture_review", "search", "filters"), layout.keys)
        assertEquals(5, layout.duplicatesIndex)
        assertEquals(6, layout.dayGroupsStartIndex(hasDuplicates = true))
    }

    @Test
    fun `budget remainder excludes transfers and stays separate from ledger totals`() {
        val month = "2026-12"
        val (start, end) = BudgetMonth.range(month)
        val purchase = TransactionEntity(
            amountCents = 30_000L,
            type = "EXPENSE",
            category = "FOOD",
            source = "MANUAL",
            timestamp = start,
        )
        val transfer = purchase.copy(amountCents = 50_000L, remoteReviewStatus = ReviewStatus.TRANSFER)
        val salary = purchase.copy(amountCents = 600_000L, type = "INCOME", category = "SALARY")
        val outsideMonth = purchase.copy(timestamp = end)
        val duplicate = purchase.copy(duplicateOfId = 123L)
        val summary = ledgerMonthSummary(listOf(purchase, transfer, salary, outsideMonth, duplicate), month)
        assertEquals(80_000L, summary.totals.expenseCents)
        assertEquals(600_000L, summary.totals.incomeCents)
        assertEquals(30_000L, summary.budgetSpentCents)
        assertEquals(70_000L, BudgetCalculations.summary(month, 100_000L, summary.budgetSpentCents).remainingCents)
    }

    @Test
    fun `collapsed status shows an unhealthy sync instead of healthy capture`() {
        assertTrue(prioritizeLedgerSyncStatus(StatusTone.POSITIVE, StatusTone.ERROR))
        assertFalse(prioritizeLedgerSyncStatus(StatusTone.ERROR, StatusTone.POSITIVE))
    }
}
