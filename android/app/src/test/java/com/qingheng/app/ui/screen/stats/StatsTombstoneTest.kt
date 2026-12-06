package com.qingheng.app.ui.screen.stats

import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.data.tag.TagSummaryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AC-28 回归：删除后的账单（本地墓碑行）不再计入任何一个统计口径。
 *
 * DAO 的 observeBetween/observeAll 已经带 syncDeleted = 0；这里锁死聚合层
 * 的第二道闸，保证即使有数据源绕过查询（同步缓存、测试夹具、未来新增
 * 的读取入口）也不会把删除的账单算回本月支出 / 分类环图 / 标签 / 账户分布。
 */
class StatsTombstoneTest {

    private fun tx(
        id: Long,
        amountCents: Long,
        category: String = TransactionCategory.OTHER.name,
        account: String? = "微信",
        syncDeleted: Boolean = false,
    ) = TransactionEntity(
        id = id,
        amountCents = amountCents,
        type = TransactionType.EXPENSE.name,
        category = category,
        source = TransactionSource.MANUAL.name,
        account = account,
        timestamp = 1_700_000_000_000L,
        remoteEventId = "evt-$id",
        syncDeleted = syncDeleted,
    )

    @Test
    fun tombstonedRowsAreExcludedFromTotalDonutAndAccountSurfaces() {
        val alive = tx(id = 1L, amountCents = 600L, category = "社团")
        val deleted = tx(id = 2L, amountCents = 400L, category = "社团", syncDeleted = true)

        val core = buildStatsCoreUiState(
            rows = listOf(alive, deleted),
            type = TransactionType.EXPENSE,
            categories = emptyList(),
        )

        assertEquals(600L, core.totalCents)
        assertEquals(600L, core.categories.sumOf { it.totalCents })
        assertEquals(1, core.categories.sumOf { it.count })
        assertEquals(600L, core.accounts.sumOf { it.totalCents })
        assertTrue(core.isLoaded)
    }

    @Test
    fun tombstonedRowsAreExcludedFromTheTagSummary() {
        val alive = tx(id = 1L, amountCents = 600L)
        val deleted = tx(id = 2L, amountCents = 400L, syncDeleted = true)
        val links = mapOf(1L to listOf("社团"), 2L to listOf("社团"))

        val rows = TagSummaryPolicy.summarize(
            transactions = listOf(alive, deleted),
            type = TransactionType.EXPENSE,
            tagNamesByTransaction = links,
            isCounted = StatsTransactionPolicy::matches,
        )

        assertEquals(1, rows.size)
        assertEquals(600L, rows.single().totalCents)
        assertEquals(1, rows.single().count)
    }

    @Test
    fun transactionCountAndPolicyIgnoreTombstones() {
        val alive = tx(id = 1L, amountCents = 600L)
        val deleted = tx(id = 2L, amountCents = 400L, syncDeleted = true)

        assertFalse(StatsTransactionPolicy.matches(deleted, TransactionType.EXPENSE))
        assertEquals(1, StatsAggregation.transactionCount(listOf(alive, deleted)))
    }
}
