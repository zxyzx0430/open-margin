package com.qingheng.app.data.tag

import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.ui.screen.stats.StatsAggregation
import com.qingheng.app.ui.screen.stats.StatsTransactionPolicy
import com.qingheng.app.ui.screen.transactions.LedgerFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagFilterSummaryTest {

    private fun transaction(
        id: Long,
        amountCents: Long = 1_000L,
        type: TransactionType = TransactionType.EXPENSE,
        category: String = TransactionCategory.FOOD.name,
        merchant: String = "星巴克",
        currency: String = "CNY",
        reviewStatus: String = "unverified",
        duplicateOfId: Long? = null,
        timestamp: Long = 1_000L,
    ) = TransactionEntity(
        id = id,
        amountCents = amountCents,
        type = type.name,
        category = category,
        merchant = merchant,
        source = "MANUAL",
        currency = currency,
        remoteReviewStatus = reviewStatus,
        duplicateOfId = duplicateOfId,
        timestamp = timestamp,
    )

    @Test
    fun multipleSelectedTagsMatchAnyOneOfThem() {
        val tags = setOf("出差", "报销")
        assertTrue(TagFilterPolicy.matches(listOf("报销"), tags))
        assertTrue(TagFilterPolicy.matches(listOf("出差"), tags))
        assertFalse(TagFilterPolicy.matches(listOf("团建"), tags))
        assertTrue(TagFilterPolicy.matches(emptyList(), emptySet()))
    }

    @Test
    fun tagDimensionStacksWithTypeCategoryDateAndMerchant() {
        val row = transaction(id = 1L, timestamp = 5_000L)

        assertTrue(
            LedgerFilter.matches(
                transaction = row,
                query = "",
                type = TransactionType.EXPENSE,
                categoryKeys = setOf(TransactionCategory.FOOD.name),
                startMs = 1_000L,
                endMs = 6_000L,
                merchantQuery = "星巴",
                transactionTags = listOf("出差", "报销"),
                selectedTags = setOf("报销"),
            ),
        )
        assertFalse(
            LedgerFilter.matches(
                transaction = row,
                query = "",
                type = TransactionType.INCOME,
                categoryKeys = setOf(TransactionCategory.FOOD.name),
                startMs = 1_000L,
                endMs = 6_000L,
                merchantQuery = "星巴",
                transactionTags = listOf("出差"),
                selectedTags = setOf("出差"),
            ),
        )
        assertFalse(
            LedgerFilter.matches(
                transaction = row,
                query = "",
                type = TransactionType.EXPENSE,
                categoryKeys = setOf(TransactionCategory.FOOD.name),
                startMs = 1_000L,
                endMs = 6_000L,
                merchantQuery = "星巴",
                transactionTags = listOf("团建"),
                selectedTags = setOf("出差"),
            ),
        )
    }

    @Test
    fun summaryUsesCnyDirectionAndDuplicateExclusions() {
        val rows = listOf(
            transaction(id = 1L, amountCents = 1_200L),
            transaction(id = 2L, amountCents = 800L),
            transaction(id = 3L, amountCents = 5_000L, currency = "USD"),
            transaction(id = 4L, amountCents = 9_000L, reviewStatus = "excluded"),
            transaction(id = 5L, amountCents = 7_000L, duplicateOfId = 1L),
            transaction(id = 6L, amountCents = 3_000L, type = TransactionType.INCOME, category = "SALARY"),
        )
        val tagNames = mapOf(
            1L to listOf("出差", "报销"),
            2L to listOf("出差"),
            3L to listOf("出差"),
            4L to listOf("出差"),
            5L to listOf("出差"),
            6L to listOf("出差"),
        )

        val summary = TagSummaryPolicy.summarize(
            rows,
            TransactionType.EXPENSE,
            tagNames,
            StatsTransactionPolicy::matches,
        )

        val travel = summary.first { it.name == "出差" }
        assertEquals(2_000L, travel.totalCents)
        assertEquals(2, travel.count)
        val reimbursement = summary.first { it.name == "报销" }
        assertEquals(1_200L, reimbursement.totalCents)
        assertEquals(1, reimbursement.count)
        assertEquals(2, summary.size)
    }

    @Test
    fun transactionsForTagAgreesWithTheSummaryRowItCameFrom() {
        val rows = listOf(
            transaction(id = 1L, amountCents = 1_200L),
            transaction(id = 2L, amountCents = 800L),
            // 以下三行会被同一个 isCounted 口径排除，弹窗与图例必须都不算它们。
            transaction(id = 3L, amountCents = 5_000L, currency = "USD"),
            transaction(id = 4L, amountCents = 9_000L, reviewStatus = "excluded"),
            transaction(id = 6L, amountCents = 3_000L, type = TransactionType.INCOME, category = "SALARY"),
        )
        val tagNames = mapOf(
            1L to listOf(" 出差 "),
            2L to listOf("出差", "报销"),
            3L to listOf("出差"),
            4L to listOf("出差"),
            6L to listOf("出差"),
        )

        val summary = TagSummaryPolicy.summarize(
            rows,
            TransactionType.EXPENSE,
            tagNames,
            StatsTransactionPolicy::matches,
        )
        val travel = summary.first { it.name == "出差" }
        val drillRows = TagSummaryPolicy.transactionsForTag(
            transactions = rows,
            type = TransactionType.EXPENSE,
            tagNamesByTransaction = tagNames,
            tagName = travel.name,
            isCounted = StatsTransactionPolicy::matches,
        )

        assertEquals(travel.count, drillRows.size)
        assertEquals(travel.totalCents, drillRows.sumOf { it.amountCents })
        assertEquals(listOf(1L, 2L), drillRows.map { it.id })
    }

    @Test
    fun applyingTagsDoesNotChangeCategoryTotals() {
        val rows = listOf(
            transaction(id = 1L, amountCents = 1_200L),
            transaction(id = 2L, amountCents = 800L),
            transaction(id = 3L, amountCents = 3_000L, type = TransactionType.INCOME, category = "SALARY"),
        )
        val before = StatsAggregation.categoryStats(rows, TransactionType.EXPENSE)

        TagSummaryPolicy.summarize(
            rows,
            TransactionType.EXPENSE,
            mapOf(1L to listOf("出差"), 2L to listOf("出差", "报销")),
            StatsTransactionPolicy::matches,
        )

        val after = StatsAggregation.categoryStats(rows, TransactionType.EXPENSE)
        assertEquals(before, after)
        assertEquals(2_000L, after.single().totalCents)
        assertEquals(2, after.single().count)
    }
}
