package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.category.CategoryHierarchy
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerFilterTest {
    private fun tx(
        amount: Long = 1234,
        type: String = "EXPENSE",
        category: String = "FOOD",
        merchant: String = "星巴克",
        note: String = "",
        timestamp: Long = 1_000_000L,
    ) = TransactionEntity(
        amountCents = amount,
        type = type,
        category = category,
        merchant = merchant,
        note = note,
        source = "MANUAL",
        timestamp = timestamp,
    )

    @Test fun parsesYuanIntoExactCents() {
        assertEquals(1234L, LedgerFilter.parseAmountCents("12.34"))
        assertEquals(1200L, LedgerFilter.parseAmountCents("12"))
        assertNull(LedgerFilter.parseAmountCents("12.345"))
        assertNull(LedgerFilter.parseAmountCents("abc"))
        assertNull(LedgerFilter.parseAmountCents(""))
    }

    @Test fun matchesAmountMerchantNoteAndCategory() {
        val row = tx()
        assertTrue(LedgerFilter.matches(row, "12.34", null, null, null, null))
        assertTrue(LedgerFilter.matches(row, "星巴克", null, null, null, null))
        assertTrue(LedgerFilter.matches(row, "FOOD", null, null, null, null))
        assertTrue(LedgerFilter.matches(row, "咖啡", null, null, null, null).not())
    }

    @Test fun filtersTypeCategoryAndTimeRange() {
        val row = tx(timestamp = 2_000L)
        assertTrue(LedgerFilter.matches(row, "", TransactionType.EXPENSE, setOf("FOOD"), 1_000L, 3_000L))
        assertFalse(LedgerFilter.matches(row, "", TransactionType.INCOME, null, null, null))
        assertFalse(LedgerFilter.matches(row, "", null, setOf("TRANSPORT"), null, null))
        assertFalse(LedgerFilter.matches(row, "", null, null, 3_000L, 4_000L))
        assertFalse(LedgerFilter.matches(row, "", null, null, null, 2_000L))
    }

    @Test fun textQueryUsesNoteToo() {
        val row = tx(note = "午餐报销")
        assertTrue(LedgerFilter.matches(row, "报销", null, null, null, null))
    }

    @Test fun merchantFilterUsesContainsMatchingOnMerchantOnly() {
        val row = tx(merchant = "星巴克臻选", note = "星巴克")
        assertTrue(LedgerFilter.matches(row, "", null, null, null, null, merchantQuery = "星巴克"))
        assertTrue(LedgerFilter.matches(row, "", null, null, null, null, merchantQuery = " 巴克 "))
        assertFalse(LedgerFilter.matches(row, "", null, null, null, null, merchantQuery = "瑞幸"))

        // The merchant dimension never borrows matches from note or category.
        val other = tx(merchant = "瑞幸", category = "FOOD", note = "星巴克")
        assertFalse(LedgerFilter.matches(other, "", null, null, null, null, merchantQuery = "星巴克"))
    }

    @Test fun merchantStacksWithTypeCategoryAndRange() {
        val row = tx(
            type = "EXPENSE",
            category = "FOOD",
            merchant = "星巴克臻选",
            timestamp = 2_000L,
        )
        assertTrue(
            LedgerFilter.matches(
                row, "", TransactionType.EXPENSE, setOf("FOOD"), 1_000L, 3_000L,
                merchantQuery = "星巴克",
            )
        )
        assertFalse(
            LedgerFilter.matches(
                row, "", TransactionType.INCOME, setOf("FOOD"), 1_000L, 3_000L,
                merchantQuery = "星巴克",
            )
        )
        assertFalse(
            LedgerFilter.matches(
                row, "", TransactionType.EXPENSE, setOf("TRANSPORT"), 1_000L, 3_000L,
                merchantQuery = "星巴克",
            )
        )
        assertFalse(
            LedgerFilter.matches(
                row, "", TransactionType.EXPENSE, setOf("FOOD"), 3_000L, 4_000L,
                merchantQuery = "星巴克",
            )
        )
    }

    private fun category(id: String, parentId: String? = null) = CategoryDefinition(
        id = id,
        name = id,
        iconKey = "more",
        colorArgb = 0L,
        isBuiltIn = false,
        parentId = parentId,
    )

    @Test fun clearedFiltersMatchEveryRow() {
        // Clearing every dimension must leave the full ledger visible.
        val rows = listOf(
            tx(type = "EXPENSE", category = "FOOD", merchant = "星巴克", timestamp = 1_000L),
            tx(type = "INCOME", category = "SALARY", merchant = "公司", timestamp = 5_000L),
            tx(type = "EXPENSE", category = "TRANSFER", merchant = "", timestamp = 99_000L),
        )
        rows.forEach { row ->
            assertTrue(LedgerFilter.matches(row, "", null, null, null, null))
            assertTrue(LedgerFilter.matchesDisplayed(row, "", null, null, null, null))
        }
    }

    @Test fun parentFilterCoversChildrenButChildFilterStaysExact() {
        val categories = listOf(
            category("FOOD"),
            category("COFFEE", parentId = "FOOD"),
            category("DINING", parentId = "FOOD"),
        )
        val parentOnly = tx(category = "FOOD")
        val coffee = tx(category = "COFFEE")
        val dining = tx(category = "DINING")
        val parentKeys = CategoryHierarchy.filterKeysFor(categories, "FOOD")
        val childKeys = CategoryHierarchy.filterKeysFor(categories, "COFFEE")

        assertTrue(LedgerFilter.matches(parentOnly, "", null, parentKeys, null, null))
        assertTrue(LedgerFilter.matches(coffee, "", null, parentKeys, null, null))
        assertTrue(LedgerFilter.matches(dining, "", null, parentKeys, null, null))

        assertTrue(LedgerFilter.matches(coffee, "", null, childKeys, null, null))
        assertFalse(LedgerFilter.matches(parentOnly, "", null, childKeys, null, null))
        assertFalse(LedgerFilter.matches(dining, "", null, childKeys, null, null))
    }

    @Test fun merchantFilterAlsoAppliesToDisplayedRows() {
        val row = tx(merchant = "星巴克臻选")
        assertTrue(LedgerFilter.matchesDisplayed(row, "", null, null, null, null, merchantQuery = "星巴克"))
        assertFalse(LedgerFilter.matchesDisplayed(row, "", null, null, null, null, merchantQuery = "瑞幸"))
    }
}
