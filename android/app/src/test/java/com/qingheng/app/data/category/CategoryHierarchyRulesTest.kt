package com.qingheng.app.data.category

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure aggregation/filter rules layered on top of the catalog hierarchy. */
class CategoryHierarchyRulesTest {

    private val categories = listOf(
        category("FOOD"),
        category("COFFEE", parentId = "FOOD"),
        category("DINING", parentId = "FOOD"),
        category("TRANSPORT"),
        category("DELETED_TOP", deleted = true),
        category("ORPHAN", parentId = "MISSING"),
    )

    @Test
    fun topLevelKeepsActiveParentsOnly() {
        assertEquals(
            listOf("FOOD", "TRANSPORT"),
            CategoryHierarchy.topLevel(categories).map { it.id },
        )
    }

    @Test
    fun childrenOfReturnsActiveDirectChildrenOnly() {
        assertEquals(
            listOf("COFFEE", "DINING"),
            CategoryHierarchy.childrenOf(categories, "FOOD").map { it.id },
        )
        assertTrue(CategoryHierarchy.childrenOf(categories, "COFFEE").isEmpty())
        assertTrue(CategoryHierarchy.childrenOf(categories, "DELETED_TOP").isEmpty())
        assertFalse(CategoryHierarchy.hasChildren(categories, "TRANSPORT"))
        assertTrue(CategoryHierarchy.hasChildren(categories, "FOOD"))
    }

    @Test
    fun topLevelKeyResolvesChildToParentButKeepsUnknownKeys() {
        assertEquals("FOOD", CategoryHierarchy.topLevelKeyOf(categories, "FOOD"))
        assertEquals("FOOD", CategoryHierarchy.topLevelKeyOf(categories, "COFFEE"))
        // A category whose parent is missing must not disappear from totals.
        assertEquals("ORPHAN", CategoryHierarchy.topLevelKeyOf(categories, "ORPHAN"))
        assertEquals("DELETED_TOP", CategoryHierarchy.topLevelKeyOf(categories, "DELETED_TOP"))
        assertEquals("UNKNOWN", CategoryHierarchy.topLevelKeyOf(categories, "UNKNOWN"))
    }

    @Test
    fun parentSelectionCoversWholeBranchAndChildSelectionStaysExact() {
        assertNull(CategoryHierarchy.filterKeysFor(categories, null))
        assertEquals(
            setOf("FOOD", "COFFEE", "DINING"),
            CategoryHierarchy.filterKeysFor(categories, "FOOD"),
        )
        assertEquals(setOf("COFFEE"), CategoryHierarchy.filterKeysFor(categories, "COFFEE"))
        // Unknown/deleted keys stay selectable so historical rows remain reachable.
        assertEquals(setOf("UNKNOWN"), CategoryHierarchy.filterKeysFor(categories, "UNKNOWN"))
        assertEquals(setOf("DELETED_TOP"), CategoryHierarchy.filterKeysFor(categories, "DELETED_TOP"))
    }

    @Test
    fun multiSelectionExpandsEachParentAndKeepsUnknownChildrenReachable() {
        assertNull(CategoryHierarchy.filterKeysForAll(categories, emptySet()))
        assertEquals(
            setOf("FOOD", "COFFEE", "DINING", "TRANSPORT"),
            CategoryHierarchy.filterKeysForAll(categories, setOf("FOOD", "TRANSPORT")),
        )
        // ORPHAN's parent is missing, so it stays an exact key instead of
        // collapsing into a branch that has no catalog row.
        assertEquals(
            setOf("FOOD", "COFFEE", "DINING", "ORPHAN"),
            CategoryHierarchy.filterKeysForAll(categories, setOf("FOOD", "ORPHAN")),
        )
    }

    @Test
    fun childBudgetsFoldIntoParentWithoutDroppingAmounts() {
        val folded = CategoryHierarchy.foldBudgets(
            mapOf(
                "FOOD" to 100_000L,
                "COFFEE" to 20_000L,
                "DINING" to 30_000L,
                "TRANSPORT" to 50_000L,
            ),
            categories,
        )

        assertEquals(150_000L, folded["FOOD"])
        assertEquals(50_000L, folded["TRANSPORT"])
        assertEquals(setOf("FOOD", "TRANSPORT"), folded.keys)
    }

    @Test
    fun foldBudgetsKeepsUnknownKeysAndIgnoresNonPositiveValues() {
        val folded = CategoryHierarchy.foldBudgets(
            mapOf(
                "CUSTOM_PARENT" to 10_000L,
                "COFFEE" to 0L,
                "DINING" to -5L,
            ),
            categories,
        )

        assertEquals(mapOf("CUSTOM_PARENT" to 10_000L), folded)
    }

    private fun category(
        id: String,
        parentId: String? = null,
        deleted: Boolean = false,
    ) = CategoryDefinition(
        id = id,
        name = id,
        iconKey = "more",
        colorArgb = 0L,
        isBuiltIn = false,
        isDeleted = deleted,
        parentId = parentId,
    )
}
