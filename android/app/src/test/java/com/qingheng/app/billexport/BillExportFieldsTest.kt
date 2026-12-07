package com.qingheng.app.billexport

import java.security.MessageDigest
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BillExportFieldsTest {

    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    private val record = BillExport.Record(
        timestampMs = 0L,
        type = "EXPENSE",
        amountCents = 1L,
        category = "咖啡",
        merchant = "Cafe",
        account = null,
        source = "MANUAL",
        note = "备注",
        tags = listOf("c\\d", "a|b", "A|B"),
        parentCategory = "餐饮",
        reviewStatus = "confirmed",
        currency = "usd",
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun lines(text: String): List<String> =
        text.removePrefix("﻿").split("\r\n").dropLast(1)

    @Test
    fun fixedOrderMatchesTheProductSpec() {
        assertEquals(
            listOf(
                "日期", "金额", "收支类型", "分类", "父分类", "标签",
                "账户", "商户", "备注", "来源", "币种", "账单 ID",
            ),
            BillExportField.FIXED_ORDER.map { it.zh },
        )
    }

    @Test
    fun defaultSelectionIsEveryFieldExceptBillId() {
        assertEquals(11, BillExportField.DEFAULT_SELECTION.size)
        assertFalse(BillExportField.BILL_ID in BillExportField.DEFAULT_SELECTION)
        assertTrue(BillExportField.DATE in BillExportField.DEFAULT_SELECTION)
        assertTrue(BillExportField.CURRENCY in BillExportField.DEFAULT_SELECTION)
        assertEquals(12, BillExportField.ALL_SELECTION.size)
    }

    @Test
    fun legacyPresetIsTheFrozenEightColumns() {
        assertEquals(
            setOf(
                BillExportField.DATE,
                BillExportField.AMOUNT,
                BillExportField.TYPE,
                BillExportField.CATEGORY,
                BillExportField.MERCHANT,
                BillExportField.ACCOUNT,
                BillExportField.SOURCE,
                BillExportField.NOTE,
            ),
            BillExportField.LEGACY_SELECTION,
        )
    }

    /**
     * The compatibility claim: the 旧版 8 列 preset is byte-identical to the
     * frozen v1 CSV. The same fixture pins the same SHA-256 as
     * [BillExportTest.optionalColumnsOffMatchesTheFrozenV1Sha256], but through
     * the new field-based entry point.
     */
    @Test
    fun legacyPresetIsByteIdenticalToTheFrozenV1Writer() {
        val legacy = BillExportFields.csvBytes(
            listOf(record),
            BillExportField.LEGACY_SELECTION,
            utc,
        )
        val frozen = BillExport.csvBytes(
            listOf(record),
            utc,
            includeOptional = false,
        )

        assertEquals(String(frozen, Charsets.UTF_8), String(legacy, Charsets.UTF_8))
        assertEquals(
            "3d8944dc7237186fd553224bf04fdd6dac9ee325800f89d4783b294edb48a20b",
            sha256(legacy),
        )
    }

    @Test
    fun defaultSelectionWritesThePillOrderNotTheLegacyCsvOrder() {
        val text = BillExportFields.csv(listOf(record), BillExportField.DEFAULT_SELECTION, utc)

        assertEquals(
            listOf(
                "日期,金额,收支类型,分类,父分类,标签,账户,商户,备注,来源,币种",
                "1970-01-01,0.01,支出,咖啡,餐饮,a\\|b|c\\\\d,,Cafe,备注,手动录入,USD",
            ),
            lines(text),
        )
    }

    @Test
    fun columnOrderIsFixedNoMatterWhichOrderFieldsWereSelectedIn() {
        val selection = setOf(
            BillExportField.NOTE,
            BillExportField.DATE,
            BillExportField.TYPE,
            BillExportField.AMOUNT,
        )
        val text = BillExportFields.csv(listOf(record), selection, utc)

        assertEquals("日期,金额,收支类型,备注", lines(text).first())
        assertEquals("1970-01-01,0.01,支出,备注", lines(text).last())
    }

    @Test
    fun billIdIsExportedOnlyWhenSelected() {
        val withId = record.copy(id = 42L)
        val all = lines(
            BillExportFields.csv(listOf(withId), BillExportField.ALL_SELECTION, utc),
        ).last()
        val withoutId = lines(
            BillExportFields.csv(listOf(withId), BillExportField.DEFAULT_SELECTION, utc),
        ).last()

        assertTrue(all.endsWith(",42"))
        assertFalse(withoutId.endsWith(",42"))
        assertEquals(12, all.split(",").size)
        assertEquals(11, withoutId.split(",").size)
    }

    @Test
    fun sourceUsesOnlyTheFiveExistingValues() {
        assertEquals("手动录入", BillExportFieldFormatter.sourceLabel("MANUAL"))
        assertEquals("自动采集·支付宝", BillExportFieldFormatter.sourceLabel("ALIPAY"))
        assertEquals("自动采集·微信", BillExportFieldFormatter.sourceLabel("WECHAT"))
        assertEquals("自动采集·银行短信", BillExportFieldFormatter.sourceLabel("BANK_SMS"))
        assertEquals("其他", BillExportFieldFormatter.sourceLabel("OTHER"))
    }

    @Test
    fun unknownSourceFallsBackToOtherWithoutInventingAChannel() {
        assertEquals("其他", BillExportFieldFormatter.sourceLabel("IMPORT"))
        assertEquals("其他", BillExportFieldFormatter.sourceLabel("SYNC"))
        assertEquals("其他", BillExportFieldFormatter.sourceLabel(""))
    }

    @Test
    fun storedSelectionRoundTripsInFixedOrder() {
        val selection = setOf(
            BillExportField.BILL_ID,
            BillExportField.NOTE,
            BillExportField.DATE,
            BillExportField.AMOUNT,
            BillExportField.MERCHANT,
        )

        val encoded = BillExportField.encodeStored(selection)

        assertEquals("DATE,AMOUNT,MERCHANT,NOTE,BILL_ID", encoded)
        assertEquals(selection, BillExportField.parseStored(encoded))
    }

    @Test
    fun storedSelectionIsSanitizedAndUnknownNamesAreIgnored() {
        assertEquals(
            setOf(BillExportField.DATE, BillExportField.AMOUNT, BillExportField.NOTE),
            BillExportField.parseStored("NOTE,FUTURE"),
        )
        assertEquals("DATE,AMOUNT", BillExportField.encodeStored(emptySet()))
    }

    @Test
    fun blankOrUnreadableStoredSelectionFallsBackToTheDefault() {
        assertEquals(BillExportField.DEFAULT_SELECTION, BillExportField.parseStored(null))
        assertEquals(BillExportField.DEFAULT_SELECTION, BillExportField.parseStored(""))
        assertEquals(BillExportField.DEFAULT_SELECTION, BillExportField.parseStored("FUTURE"))
    }
}
