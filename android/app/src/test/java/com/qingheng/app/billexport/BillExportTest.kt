package com.qingheng.app.billexport

import java.util.TimeZone
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BillExportTest {
    @Test
    fun csvEscapesQuotesCommasAndLineBreaks() {
        assertEquals("\"说\"\"好,继续\r\n下一行\"", BillExport.escapeCsv("说\"好,继续\r\n下一行"))
    }

    @Test
    fun amountUsesExactTwoDecimalPlacesWithoutGrouping() {
        assertEquals("0.01", BillExport.formatAmount(1L))
        assertEquals("1234.56", BillExport.formatAmount(123_456L))
        assertEquals("-0.01", BillExport.formatAmount(-1L))
    }

    @Test
    fun blankMerchantAndAccountStayEmptyInExportRow() {
        val row = BillExport.rows(
            listOf(
                BillExport.Record(
                    timestampMs = 0L,
                    type = "EXPENSE",
                    amountCents = 1L,
                    category = "FOOD",
                    merchant = "",
                    account = null,
                    source = "WECHAT",
                    note = "",
                ),
            ),
            timeZone = TimeZone.getTimeZone("UTC"),
        ).single()

        assertEquals("1970-01-01 00:00:00", row[0])
        assertEquals("支出", row[1])
        assertEquals("0.01", row[2])
        assertEquals("餐饮", row[3])
        assertEquals("", row[4])
        assertEquals("", row[5])
        assertEquals("微信", row[6])
        assertEquals("", row[7])
    }

    @Test
    fun csvStartsWithUtf8BomAndUsesChineseHeaders() {
        val bytes = BillExport.csvBytes(emptyList())

        assertArrayEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.copyOfRange(0, 3))
        assertTrue(String(bytes, Charsets.UTF_8).contains(BillExport.headers.joinToString(",")))
    }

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

    @Test
    fun optionalColumnsOffIsByteIdenticalToTheFrozenV1Contract() {
        val text = BillExport.csv(listOf(record), TimeZone.getTimeZone("UTC"), includeOptional = false)
        assertEquals(
            "﻿时间,类型,金额（元）,分类,商户,账户,来源,备注\r\n" +
                "1970-01-01 00:00:00,支出,0.01,咖啡,Cafe,,手动,备注\r\n",
            text,
        )
    }

    @Test
    fun optionalColumnsOffMatchesTheFrozenV1Sha256() {
        // Evidence for the v1 contract: the full-backup path and the export
        // sheet's 旧版 8 列 preset (via BillExportFields) both call csvBytes
        // with includeOptional = false, so this hash pins the exact bytes.
        val bytes = BillExport.csvBytes(
            listOf(record),
            TimeZone.getTimeZone("UTC"),
            includeOptional = false,
        )
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        assertEquals(
            "3d8944dc7237186fd553224bf04fdd6dac9ee325800f89d4783b294edb48a20b",
            digest.joinToString("") { "%02x".format(it) },
        )
    }

    @Test
    fun optionalColumnsOnAppendExactlyFourColumnsAfterV1() {
        val text = BillExport.csv(listOf(record), TimeZone.getTimeZone("UTC"))
        val lines = text.removePrefix("﻿").split("\r\n")
        assertEquals(
            "时间,类型,金额（元）,分类,商户,账户,来源,备注,标签,父分类,审核状态,币种",
            lines[0],
        )
        assertEquals(
            "1970-01-01 00:00:00,支出,0.01,咖啡,Cafe,,手动,备注,a\\|b|c\\\\d,餐饮,已确认,USD",
            lines[1],
        )
    }

    @Test
    fun tagsAreNormalizedSortedAndSkippedWhenInvalid() {
        val tooLong = "x".repeat(25)
        val many = (1..21).map { "t$it" }
        val encoded = BillExport.encodeTags(
            listOf("B", "a", "A", " a ", tooLong) + many,
        )
        assertEquals(20, encoded.split("|").size)
        assertTrue(encoded.split("|").take(2) == listOf("a", "B"))
        assertTrue(encoded.split("|").none { it == tooLong })
    }

    @Test
    fun blankCurrencyFallsBackToCny() {
        assertEquals("CNY", BillExport.normalizeCurrency("  "))
        assertEquals("USD", BillExport.normalizeCurrency("usd"))
    }
}
