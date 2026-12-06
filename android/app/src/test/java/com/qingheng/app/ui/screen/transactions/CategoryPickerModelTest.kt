package com.qingheng.app.ui.screen.transactions

import com.qingheng.app.data.category.CategoryDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryPickerModelTest {

    private val categories = listOf(
        category("FOOD"),
        category("COFFEE", parentId = "FOOD"),
        category("DINING", parentId = "FOOD"),
        category("TRANSPORT"),
    )

    @Test
    fun parentOnlySelectionIsKeptAsParent() {
        val state = buildCategoryPickerState(categories, "FOOD")

        assertEquals(listOf("FOOD", "TRANSPORT"), state.topLevel.map { it.id })
        assertEquals("FOOD", state.selectedParentKey)
        assertNull(state.selectedChildKey)
        assertEquals(listOf("COFFEE", "DINING"), state.childOptions.map { it.id })
    }

    @Test
    fun childSelectionShowsParentAndChild() {
        val state = buildCategoryPickerState(categories, "COFFEE")

        assertEquals("FOOD", state.selectedParentKey)
        assertEquals("COFFEE", state.selectedChildKey)
        assertEquals(listOf("COFFEE", "DINING"), state.childOptions.map { it.id })
    }

    @Test
    fun parentWithoutChildrenHasNoSubdivisionOptions() {
        val state = buildCategoryPickerState(categories, "TRANSPORT")

        assertEquals("TRANSPORT", state.selectedParentKey)
        assertNull(state.selectedChildKey)
        assertTrue(state.childOptions.isEmpty())
    }

    @Test
    fun unknownOrMissingSelectionFallsBackToNoSelection() {
        val unknown = buildCategoryPickerState(categories, "GONE")
        assertNull(unknown.selectedParentKey)
        assertNull(unknown.selectedChildKey)
        assertTrue(unknown.childOptions.isEmpty())

        val none = buildCategoryPickerState(categories, null)
        assertNull(none.selectedParentKey)
        assertNull(none.selectedChildKey)
        assertTrue(none.childOptions.isEmpty())
    }

    private fun category(id: String, parentId: String? = null) = CategoryDefinition(
        id = id,
        name = id,
        iconKey = "more",
        colorArgb = 0L,
        isBuiltIn = false,
        parentId = parentId,
    )
}
