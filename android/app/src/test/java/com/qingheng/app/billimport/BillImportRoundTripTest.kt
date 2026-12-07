package com.qingheng.app.billimport

import com.qingheng.app.billexport.BillExport
import com.qingheng.app.billexport.BillExportField
import com.qingheng.app.billexport.BillExportFields
import com.qingheng.app.data.category.CategoryDefinition
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.ui.screen.billimport.BillImportMapping
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** Spec 6/7.2: a v2 export must import back to the same ledger fields. */
class BillImportRoundTripTest {

    private val categories = listOf(
        CategoryDefinition("FOOD", "餐饮", "restaurant", 0L, isBuiltIn = true),
        CategoryDefinition("咖啡", "咖啡", "cafe", 0L, isBuiltIn = false, parentId = "FOOD"),
        CategoryDefinition("宠物", "宠物", "pets", 0L, isBuiltIn = false),
    )

    private fun record() = BillExport.Record(
        timestampMs = 1_765_000_000_000L,
        type = "EXPENSE",
        amountCents = 1_234L,
        category = "咖啡",
        merchant = "咖啡馆",
        account = "微信",
        source = "WECHAT",
        note = "备注",
        tags = listOf("出差", "a|b"),
        parentCategory = "餐饮",
        reviewStatus = "confirmed",
        currency = "USD",
    )

    @Test
    fun v2RoundTripKeepsCategoryHierarchyTagsStatusAndCurrency() {
        val csv = BillExport.csv(listOf(record()), TimeZone.getTimeZone("Asia/Shanghai"))
        val preview = BillImportParser.parse(
            csv.toByteArray(Charsets.UTF_8),
            "清衡账单-20261201.csv",
        )

        val row = preview.validRows.single()
        assertEquals(listOf("标签", "父分类", "审核状态", "币种"), preview.optionalColumns)
        // Export sorts tags case-insensitively, so the round trip preserves the
        // normalized set in that order rather than the Record insertion order.
        assertEquals(listOf("a|b", "出差"), row.tags)
        assertEquals("餐饮", row.parentCategory)
        assertEquals("已确认", row.reviewStatusRaw)
        assertEquals("USD", row.currency)
        assertEquals("咖啡", row.sourceCategory)

        val entity = BillImportMapping.toTransactionEntity(row, categories)!!
        assertEquals("咖啡", entity.category)
        assertEquals(TransactionCategory.FOOD.name, categories.first { it.id == entity.category }.parentId)
        assertEquals("confirmed", entity.remoteReviewStatus)
        assertEquals("USD", entity.currency)
        assertEquals("咖啡馆", entity.merchant)
        assertEquals("微信", entity.account)
        assertEquals(1_234L, entity.amountCents)
    }

    @Test
    fun fieldSelectedDefaultExportImportsBackWithTheSameLedgerFields() {
        val csv = BillExportFields.csv(
            listOf(
                record().copy(
                    tags = listOf("出差"),
                    parentCategory = "餐饮",
                    reviewStatus = null,
                    currency = "CNY",
                ),
            ),
            BillExportField.DEFAULT_SELECTION,
            TimeZone.getTimeZone("Asia/Shanghai"),
        )

        val preview = BillImportParser.parse(
            csv.toByteArray(Charsets.UTF_8),
            "清衡账单-20261201.csv",
        )
        val row = preview.validRows.single()

        assertEquals(listOf("标签", "父分类", "币种"), preview.optionalColumns)
        assertEquals(BillSource.WECHAT, row.source)
        assertEquals("咖啡馆", row.merchant)
        assertEquals("微信", row.account)
        assertEquals("咖啡", row.sourceCategory)
        assertEquals("餐饮", row.parentCategory)
        assertEquals(listOf("出差"), row.tags)
        assertEquals("CNY", row.currency)
        assertEquals(1_234L, row.amountCents)

        val entity = BillImportMapping.toTransactionEntity(row, categories)!!
        assertEquals(TransactionSource.WECHAT.name, entity.source)
        assertEquals("咖啡", entity.category)
        assertEquals("咖啡馆", entity.merchant)
        assertEquals("微信", entity.account)
        assertEquals(1_234L, entity.amountCents)
    }

    @Test
    fun v1RoundTripKeepsTheEightFrozenFields() {
        val csv = BillExport.csv(
            listOf(record().copy(tags = emptyList(), parentCategory = null,
                reviewStatus = null, currency = "CNY")),
            TimeZone.getTimeZone("Asia/Shanghai"),
            includeOptional = false,
        )
        val row = BillImportParser.parse(
            csv.toByteArray(Charsets.UTF_8),
            "清衡账单-20261201.csv",
        ).validRows.single()

        assertEquals("咖啡", row.sourceCategory)
        assertEquals(1_234L, row.amountCents)
        assertEquals("咖啡馆", row.merchant)
        assertEquals("微信", row.account)
        assertEquals("备注", row.note)
        assertEquals("CNY", row.currency)
        assertEquals(emptyList<String>(), row.tags)
    }
}
