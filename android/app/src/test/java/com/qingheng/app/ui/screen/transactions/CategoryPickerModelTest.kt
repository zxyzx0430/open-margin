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

    @Test
    fun categoryChoicesFollowCatalogOrderAndKeepChildrenWithTheirParent() {
        val choices = buildCategoryChoices(categories)

        assertEquals(listOf("FOOD", "COFFEE", "DINING", "TRANSPORT"), choices.map { it.key })
        assertNull(choices.first { it.key == "FOOD" }.parentName)
        // 子分类带上父级名，选择器用同一套目录拼「父 · 子」，不另造显示名。
        assertEquals("FOOD", choices.first { it.key == "COFFEE" }.parentName)
        assertEquals("FOOD", choices.first { it.key == "DINING" }.parentName)
        assertNull(choices.first { it.key == "TRANSPORT" }.parentName)
    }

    @Test
    fun categoryChoicesDropDeletedCategoriesEverywhere() {
        val withDeleted = categories +
            category("GONE", isDeleted = true) +
            category("OLD_CHILD", parentId = "FOOD", isDeleted = true)

        // AC-26/27：新建与编辑账单的选择器只出现目录里的活跃分类。
        val choices = buildCategoryChoices(withDeleted, selectedKey = "COFFEE")

        assertEquals(listOf("FOOD", "COFFEE", "DINING", "TRANSPORT"), choices.map { it.key })
    }

    @Test
    fun categoryChoicesPreserveAnUnknownSelectionInsteadOfRewritingIt() {
        // AC-35：账单指向已删除/未知 key 时，编辑页原样保留该 key，不静默回落 OTHER。
        val choices = buildCategoryChoices(categories, selectedKey = "社团")

        assertEquals(
            listOf("FOOD", "COFFEE", "DINING", "TRANSPORT", "社团"),
            choices.map { it.key },
        )
        assertEquals("社团", choices.last().name)
    }

    @Test
    fun categoryChoicesNeverDuplicateTheSelectedOrBlankKey() {
        assertEquals(
            listOf("FOOD", "COFFEE", "DINING", "TRANSPORT"),
            buildCategoryChoices(categories, selectedKey = "FOOD").map { it.key },
        )
        assertEquals(
            listOf("FOOD", "COFFEE", "DINING", "TRANSPORT"),
            buildCategoryChoices(categories, selectedKey = "   ").map { it.key },
        )
        assertEquals(
            listOf("FOOD", "COFFEE", "DINING", "TRANSPORT"),
            buildCategoryChoices(categories, selectedKey = null).map { it.key },
        )
    }

    private fun category(
        id: String,
        parentId: String? = null,
        isDeleted: Boolean = false,
    ) = CategoryDefinition(
        id = id,
        name = id,
        iconKey = "more",
        colorArgb = 0L,
        isBuiltIn = false,
        isDeleted = isDeleted,
        parentId = parentId,
    )
}
