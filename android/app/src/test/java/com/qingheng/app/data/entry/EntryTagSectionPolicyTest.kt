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
}
