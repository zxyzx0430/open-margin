package com.qingheng.app.billexport

import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shared fixture with the backend export tests (backend/test_export_filters.py).
 * Both sides must keep these counts and totals in sync.
 *
 * The default filter now exports every review status, so rows 4 (possible
 * duplicate) and 5 (excluded) are included as rows. They still do not add to
 * the bill-page total. Row 7 is USD and row 8 is a TRANSFER-category expense:
 * both export as rows but do not add to the total either.
 */
class BillExportFilterTest {

    private val categories = listOf(
        category("FOOD", "餐饮"),
        category("FOOD_COFFEE", "咖啡", parentId = "FOOD"),
        category("TRANSPORT", "交通"),
    )

    private val transactions = listOf(
        tx(1, "FOOD_COFFEE", "Cafe", 1_000, 1_000, source = "WECHAT"),
        tx(2, "FOOD", "食堂", 2_000, 2_000, status = ReviewStatus.UNVERIFIED, source = "ALIPAY"),
        tx(3, "TRANSPORT", "Taxi", 3_000, 3_000, source = "BANK_SMS"),
        tx(4, "FOOD", "Cafe", 4_000, 4_000, status = ReviewStatus.POSSIBLE_DUPLICATE, source = "WECHAT"),
        tx(5, "FOOD", "Cafe", 5_000, 5_000, status = ReviewStatus.EXCLUDED, source = "ALIPAY"),
        tx(6, "SALARY", "Boss", 6_000, 6_000, type = TransactionType.INCOME.name),
        tx(7, "TRANSPORT", "Metro", 7_000, 7_000, source = "WECHAT", currency = "USD"),
        tx(8, "TRANSFER", "Self", 8_000, 8_000, source = "MANUAL"),
    )

    private val tagsByTransaction = mapOf(
        1L to listOf("出差"),
        2L to listOf("出差"),
        4L to listOf("出差"),
    )

    private val snapshot = BillExportSnapshot(
        transactions = transactions,
        tagsByTransaction = tagsByTransaction,
        categories = categories,
    )

    @Test
    fun defaultScopeExportsEveryReviewStatus() {
        assertSummary(BillExportFilter(), count = 8, totalCents = 12_000)
        assertEquals(
            listOf(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L),
            BillExportFilter().filtered(snapshot).map { it.id },
        )
    }

    @Test
    fun tagFilterIsAUnionOfSelectedTags() {
        assertSummary(BillExportFilter(tagNames = setOf("出差")), count = 3, totalCents = 3_000)
        // An unknown tag matches nothing rather than falling back to "all".
        assertSummary(BillExportFilter(tagNames = setOf("不存在")), count = 0, totalCents = 0)
    }

    @Test
    fun parentCategoryCoversItsChildren() {
        assertSummary(BillExportFilter(categoryKeys = setOf("FOOD")), count = 4, totalCents = 3_000)
        assertSummary(BillExportFilter(categoryKeys = setOf("FOOD_COFFEE")), count = 1, totalCents = 1_000)
    }

    @Test
    fun selectingSeveralCategoriesUnionsTheirBranches() {
        assertSummary(
            BillExportFilter(categoryKeys = setOf("FOOD", "TRANSPORT")),
            count = 6,
            totalCents = 6_000,
        )
    }

    @Test
    fun merchantMatchingIgnoresCaseAndSurroundingSpace() {
        assertSummary(BillExportFilter(merchants = setOf(" cafe ")), count = 3, totalCents = 1_000)
    }

    @Test
    fun accountFilterUsesTheEffectiveAccount() {
        // Rows 1, 4 and 7 come from WECHAT and resolve to 微信; rows 4 and 7
        // do not add to the total (possible duplicate / USD).
        assertSummary(BillExportFilter(accounts = setOf("微信")), count = 3, totalCents = 1_000)
        assertSummary(BillExportFilter(accounts = setOf("支付宝")), count = 2, totalCents = 2_000)
    }

    @Test
    fun amountRangeIsInclusive() {
        assertSummary(
            BillExportFilter(minAmountCents = 2_000, maxAmountCents = 6_000),
            count = 5,
            totalCents = 11_000,
        )
    }

    @Test
    fun timeRangeIsHalfOpen() {
        assertSummary(
            BillExportFilter(startMs = 2_000, endMs = 5_000),
            count = 3,
            totalCents = 5_000,
        )
    }

    @Test
    fun statusSelectionCanReachExcludedAndDuplicateRows() {
        assertSummary(
            BillExportFilter(reviewStatuses = setOf(ReviewStatus.EXCLUDED)),
            count = 1,
            totalCents = 0,
        )
        assertSummary(
            BillExportFilter(reviewStatuses = setOf(ReviewStatus.CONFIRMED)),
            count = 5,
            totalCents = 10_000,
        )
        // Deselecting every status matches nothing instead of silently
        // reverting to the default set.
        assertSummary(
            BillExportFilter(reviewStatuses = emptySet()),
            count = 0,
            totalCents = 0,
        )
    }

    @Test
    fun syncDeletedRowsAreNeverExported() {
        val deleted = tx(99, "FOOD", "Cafe", 100, 9_000, syncDeleted = true)
        val withDeleted = snapshot.copy(transactions = snapshot.transactions + deleted)

        val summary = BillExportFilter().summarize(withDeleted)
        assertEquals(8, summary.count)
        assertEquals(12_000L, summary.totals.grossCents)
    }

    @Test
    fun selectionBuildsTheSameRecordsTheCsvWriterUses() {
        val selection = BillExportFilter(tagNames = setOf("出差")).select(snapshot)

        assertEquals(3, selection.count)
        assertEquals(3_000L, selection.totals.grossCents)
        val first = selection.records.first()
        assertEquals(1L, first.id)
        assertEquals(listOf("出差"), first.tags)
        assertEquals("餐饮", first.parentCategory)
        assertEquals(ReviewStatus.CONFIRMED, first.reviewStatus)
        assertEquals("CNY", first.currency)
    }

    @Test
    fun totalsKeepExpenseAndIncomeSeparate() {
        val totals = BillExportFilter().summarize(snapshot).totals

        assertEquals(6_000L, totals.expenseCents)
        assertEquals(6_000L, totals.incomeCents)
        assertEquals(0L, totals.balanceCents)
        assertEquals(12_000L, totals.grossCents)
    }

    private fun assertSummary(filter: BillExportFilter, count: Int, totalCents: Long) {
        val summary = filter.summarize(snapshot)
        assertEquals(count, summary.count)
        assertEquals(totalCents, summary.totals.grossCents)
    }

    private fun category(id: String, name: String, parentId: String? = null) = CategoryDefinition(
        id = id,
        name = name,
        iconKey = "more",
        colorArgb = 0L,
        isBuiltIn = false,
        parentId = parentId,
    )

    private fun tx(
        id: Long,
        category: String,
        merchant: String,
        amountCents: Long,
        timestamp: Long,
        type: String = TransactionType.EXPENSE.name,
        source: String = "MANUAL",
        status: String = ReviewStatus.CONFIRMED,
        currency: String = "CNY",
        syncDeleted: Boolean = false,
    ): TransactionEntity = TransactionEntity(
        id = id,
        amountCents = amountCents,
        type = type,
        category = category,
        merchant = merchant,
        source = source,
        timestamp = timestamp,
        currency = currency,
        remoteReviewStatus = status,
        syncDeleted = syncDeleted,
    )
}
