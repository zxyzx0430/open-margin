package com.qingheng.app.data.entry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryTagSectionPolicyTest {

    @Test
    fun emptyTagListKeepsSectionWhenManagerIsReachable() {
        // 新用户唯一的「新建标签」入口藏在「更多」→「管理标签」里，
        // 所以零标签也不能把整段藏掉。
        assertTrue(shouldShowTagSection(tagCount = 0, hasTagManager = true))
    }

    @Test
    fun emptyTagListWithoutManagerKeepsHistoricalHiddenBehavior() {
        assertFalse(shouldShowTagSection(tagCount = 0, hasTagManager = false))
    }

    @Test
    fun tagsAlwaysShowSectionEvenWithoutManager() {
        assertTrue(shouldShowTagSection(tagCount = 1, hasTagManager = false))
    }

    @Test
    fun moreSheetPutsSelectedTagsFirstWithoutReorderingEitherGroup() {
        val tags = listOf("早餐", "通勤", "工作", "旅行")

        val order = tagMoreOrder(tags) { it == "工作" || it == "早餐" }

        assertEquals(listOf("早餐", "工作"), order.selected)
        assertEquals(listOf("通勤", "旅行"), order.rest)
    }

    @Test
    fun moreSheetPlacesEveryTagInExactlyOneGroupEvenForDuplicateNames() {
        val tags = listOf("a", "b", "a")

        val order = tagMoreOrder(tags) { it == "a" }

        assertEquals(listOf("a", "a"), order.selected)
        assertEquals(listOf("b"), order.rest)
        assertEquals(tags.size, order.selected.size + order.rest.size)
    }

    @Test
    fun moreSheetWithNoTagsHasNoTilesButKeepsGroups() {
        val order = tagMoreOrder(emptyList<String>()) { true }

        assertTrue(order.selected.isEmpty())
        assertTrue(order.rest.isEmpty())
    }

    @Test
    fun editFormRenameSyncsSelectedTagNameIgnoringCase() {
        // 改名后表单里已选中的旧名必须跟着换，否则保存会按旧名把标签建回来。
        val selected = listOf("工作", "早餐", "Wifi")

        assertEquals(
            listOf("工作", "通勤", "Wifi"),
            syncSelectedTagOnRename(selected, previousName = "早餐", newName = "通勤"),
        )
        assertEquals(
            listOf("工作", "早餐", "WiFi"),
            syncSelectedTagOnRename(selected, previousName = "wifi", newName = "WiFi"),
        )
    }

    @Test
    fun editFormRenameLeavesUnselectedTagsUntouched() {
        val selected = listOf("早餐", "旅行")

        assertEquals(
            selected,
            syncSelectedTagOnRename(selected, previousName = "工作", newName = "通勤"),
        )
    }

    @Test
    fun editFormDeleteRemovesSelectedTagIgnoringCase() {
        assertEquals(
            listOf("早餐", "旅行"),
            syncSelectedTagsOnDelete(listOf("早餐", "工作", "旅行"), deletedName = "工作"),
        )
        assertEquals(
            listOf("早餐", "工作"),
            syncSelectedTagsOnDelete(listOf("早餐", "wifi", "工作"), deletedName = "WIFI"),
        )
    }

    @Test
    fun editFormZeroTagsShowsTagSectionWhenManagerIsWired() {
        val available = canManageTags(
            hasCreate = true,
            hasRename = true,
            hasDelete = true,
            hasUsageCount = true,
        )

        assertTrue(available)
        assertTrue(shouldShowTagSection(tagCount = 0, hasTagManager = available))
    }

    @Test
    fun editFormMissingAnyManagerCallbackKeepsZeroTagSectionHidden() {
        assertFalse(
            canManageTags(
                hasCreate = true,
                hasRename = true,
                hasDelete = true,
                hasUsageCount = false,
            )
        )
        assertFalse(shouldShowTagSection(tagCount = 0, hasTagManager = false))
    }
}
