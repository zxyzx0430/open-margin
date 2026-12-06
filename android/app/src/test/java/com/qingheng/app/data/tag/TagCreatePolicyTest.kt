package com.qingheng.app.data.tag

import org.junit.Assert.assertEquals
import org.junit.Test

class TagCreatePolicyTest {

    @Test
    fun `new names are normalized before creation`() {
        assertEquals(
            TagCreatePlan.Create("咖啡"),
            TagCreatePolicy.plan("  咖啡  ", existingTags = emptyList(), selected = emptySet()),
        )
        assertEquals(
            TagCreatePlan.Create("冰 美式"),
            TagCreatePolicy.plan("冰   美式", existingTags = emptyList(), selected = emptySet()),
        )
    }

    @Test
    fun `existing names are selected with their stored spelling`() {
        // Case-insensitive identity is the same rule TagNames uses for sync.
        assertEquals(
            TagCreatePlan.Select("Coffee"),
            TagCreatePolicy.plan("coffee", existingTags = listOf("Coffee", "茶"), selected = emptySet()),
        )
        // The existing tag may be hidden by the current search; the plan still
        // sees the full catalog.
        assertEquals(
            TagCreatePlan.Select("旅行"),
            TagCreatePolicy.plan("旅行", existingTags = listOf("旅行"), selected = setOf("咖啡")),
        )
    }

    @Test
    fun `an already selected name is a no-op even at the cap`() {
        val selected = (1..TagNames.MAX_TAGS_PER_TRANSACTION).map { "tag-$it" }.toSet()
        assertEquals(
            TagCreatePlan.AlreadySelected,
            TagCreatePolicy.plan("TAG-1", existingTags = emptyList(), selected = selected),
        )
    }

    @Test
    fun `the per-transaction cap blocks both creation and selecting another tag`() {
        val selected = (1..TagNames.MAX_TAGS_PER_TRANSACTION).map { "tag-$it" }.toSet()
        assertEquals(
            TagCreatePlan.AtLimit,
            TagCreatePolicy.plan("新标签", existingTags = emptyList(), selected = selected),
        )
        assertEquals(
            TagCreatePlan.AtLimit,
            TagCreatePolicy.plan("Coffee", existingTags = listOf("Coffee"), selected = selected),
        )
        // One slot left: creation is still allowed and existing tags are selectable.
        val oneSlotLeft = selected - "tag-${TagNames.MAX_TAGS_PER_TRANSACTION}"
        assertEquals(
            TagCreatePlan.Create("新标签"),
            TagCreatePolicy.plan("新标签", existingTags = emptyList(), selected = oneSlotLeft),
        )
    }

    @Test
    fun `invalid names keep the repository's readable errors`() {
        assertEquals(
            "标签名称不能为空",
            failureOf { TagCreatePolicy.plan("   ", existingTags = emptyList(), selected = emptySet()) },
        )
        assertEquals(
            "标签名称最多 ${TagNames.MAX_NAME_LENGTH} 个字",
            failureOf {
                TagCreatePolicy.plan(
                    "店".repeat(TagNames.MAX_NAME_LENGTH + 1),
                    existingTags = emptyList(),
                    selected = emptySet(),
                )
            },
        )
    }

    private fun failureOf(block: () -> Unit): String? =
        try {
            block()
            null
        } catch (failure: IllegalArgumentException) {
            failure.message
        }
}
