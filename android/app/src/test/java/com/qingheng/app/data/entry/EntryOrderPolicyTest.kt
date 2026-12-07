package com.qingheng.app.data.entry

import org.junit.Assert.assertEquals
import org.junit.Test

class EntryOrderPolicyTest {

    private data class Row(val id: String, val label: String)

    private data class UsageRow(
        val id: String,
        val name: String,
        val usageCount: Int,
        val lastUsedAtMs: Long,
    )

    @Test
    fun defaultUsageOrderSortsByUseThenRecencyThenName() {
        val rows = listOf(
            UsageRow("a", "Beta", usageCount = 1, lastUsedAtMs = 10L),
            UsageRow("b", "alpha", usageCount = 1, lastUsedAtMs = 20L),
            UsageRow("c", "Gamma", usageCount = 3, lastUsedAtMs = 1L),
            UsageRow("d", "Delta", usageCount = 1, lastUsedAtMs = 20L),
        )

        assertEquals(
            listOf("c", "b", "d", "a"),
            defaultUsageOrder(rows, { it.usageCount }, { it.lastUsedAtMs }, { it.name })
                .map { it.id },
        )
    }

    @Test
    fun defaultUsageOrderIsDeterministicForEqualInputs() {
        val rows = listOf(
            UsageRow("x", "同名", usageCount = 0, lastUsedAtMs = 0L),
            UsageRow("y", "同名", usageCount = 0, lastUsedAtMs = 0L),
        )

        val first = defaultUsageOrder(rows, { it.usageCount }, { it.lastUsedAtMs }, { it.name })
        val second = defaultUsageOrder(rows, { it.usageCount }, { it.lastUsedAtMs }, { it.name })
        assertEquals(first.map { it.id }, second.map { it.id })
    }

    @Test
    fun storedIdsLeadAndUnknownRowsKeepTheirRelativeOrder() {
        val rows = listOf(Row("a", "A"), Row("b", "B"), Row("c", "C"), Row("d", "D"))

        assertEquals(
            listOf("c", "a", "b", "d"),
            applyStoredOrder(rows, listOf("c")) { it.id }.map { it.id },
        )
        assertEquals(
            listOf("c", "d", "a", "b"),
            applyStoredOrder(rows, listOf("c", "d")) { it.id }.map { it.id },
        )
    }

    @Test
    fun renameDoesNotChangePositionBecauseOnlyIdsAreStored() {
        val before = listOf(Row("tag-1", "日常"), Row("tag-2", "工作"))
        val after = listOf(Row("tag-1", "生活"), Row("tag-2", "项目"))

        assertEquals(
            listOf("tag-2", "tag-1"),
            applyStoredOrder(before, listOf("tag-2", "tag-1")) { it.id }.map { it.id },
        )
        assertEquals(
            listOf("tag-2", "tag-1"),
            applyStoredOrder(after, listOf("tag-2", "tag-1")) { it.id }.map { it.id },
        )
    }

    @Test
    fun deletedOrMissingStoredIdsAreIgnored() {
        val rows = listOf(Row("a", "A"), Row("b", "B"))

        assertEquals(
            listOf("b", "a"),
            applyStoredOrder(rows, listOf("gone", "b", "a")) { it.id }.map { it.id },
        )
        assertEquals(rows, applyStoredOrder(rows, emptyList()) { it.id })
    }

    @Test
    fun moveStoredIdReordersInBothDirections() {
        val ids = listOf("a", "b", "c", "d")

        assertEquals(listOf("b", "a", "c", "d"), moveStoredId(ids, 0, 1))
        assertEquals(listOf("a", "c", "d", "b"), moveStoredId(ids, 1, 3))
        assertEquals(listOf("d", "a", "b", "c"), moveStoredId(ids, 3, 0))
    }

    @Test
    fun moveStoredIdIgnoresOutOfRangeOrSameIndex() {
        val ids = listOf("a", "b")

        assertEquals(ids, moveStoredId(ids, -1, 0))
        assertEquals(ids, moveStoredId(ids, 0, 2))
        assertEquals(ids, moveStoredId(ids, 1, 1))
    }
}
