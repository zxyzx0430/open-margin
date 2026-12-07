package com.qingheng.app.billexport

import java.io.ByteArrayInputStream
import java.util.TimeZone
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Structural checks on the hand-written OOXML package. The reader side
 * (backend/xlsx_reader.py) is tested separately with the same layout.
 */
class BillExportXlsxTest {

    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    private val records = listOf(
        BillExport.Record(
            timestampMs = 0L,
            type = "EXPENSE",
            amountCents = 1_234L,
            category = "FOOD",
            merchant = "Cafe",
            account = null,
            source = "MANUAL",
            note = "备注",
            tags = listOf("出差"),
            parentCategory = "餐饮",
            reviewStatus = "confirmed",
            currency = "CNY",
        ),
        BillExport.Record(
            timestampMs = 86_400_000L,
            type = "INCOME",
            amountCents = 5_000L,
            category = "SALARY",
            merchant = "Boss",
            account = "现金",
            source = "MANUAL",
            note = "",
            reviewStatus = "unverified",
        ),
    )

    private fun entries(bytes: ByteArray): Map<String, String> = buildMap {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                put(entry.name, zip.readBytes().toString(Charsets.UTF_8))
            }
        }
    }

    private fun assertWellFormed(xml: String) {
        DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun packageContainsTheMinimalOoxmlParts() {
        val parts = entries(BillExportXlsx.bytes(records, totalCents = 6_234L, timeZone = utc))

        assertEquals(
            setOf(
                "[Content_Types].xml",
                "_rels/.rels",
                "xl/workbook.xml",
                "xl/_rels/workbook.xml.rels",
                "xl/styles.xml",
                "xl/worksheets/sheet1.xml",
            ),
            parts.keys,
        )
        parts.values.forEach(::assertWellFormed)
    }

    @Test
    fun headerRowUsesChineseTitles() {
        val sheet = entries(BillExportXlsx.bytes(records, totalCents = 6_234L, timeZone = utc))
            .getValue("xl/worksheets/sheet1.xml")

        BillExportXlsx.headers.forEachIndexed { index, header ->
            val column = ('A' + index).toString()
            assertTrue("missing $header at $column", sheet.contains(">$header<"))
        }
    }

    @Test
    fun datesAreRealExcelDateCells() {
        val sheet = entries(BillExportXlsx.bytes(records, totalCents = 6_234L, timeZone = utc))
            .getValue("xl/worksheets/sheet1.xml")

        // 1970-01-01 and the following day in Excel's 1900 date system.
        assertTrue(sheet.contains("""<c r="A2" s="3"><v>25569</v></c>"""))
        assertTrue(sheet.contains("""<c r="A3" s="3"><v>25570</v></c>"""))
    }

    @Test
    fun amountsAreNumericCellsWithTheCurrencyStyle() {
        val sheet = entries(BillExportXlsx.bytes(records, totalCents = 6_234L, timeZone = utc))
            .getValue("xl/worksheets/sheet1.xml")

        assertTrue(sheet.contains("""<c r="D2" s="2"><v>12.34</v></c>"""))
        assertTrue(sheet.contains("""<c r="D3" s="2"><v>50.00</v></c>"""))
    }

    @Test
    fun totalRowWritesTheBillPageTotalNotTheColumnSum() {
        val sheet = entries(BillExportXlsx.bytes(records, totalCents = 999L, timeZone = utc))
            .getValue("xl/worksheets/sheet1.xml")

        // The passed total is 9.99 even though the two data rows add up to
        // 62.34; the export contract is the bill-page figure.
        assertTrue(sheet.contains("""<c r="A4" s="1" t="inlineStr"><is><t xml:space="preserve">合计</t></is></c>"""))
        assertTrue(sheet.contains("""<c r="D4" s="2"><v>9.99</v></c>"""))
    }

    @Test
    fun styleTableDefinesCurrencyAndDateFormats() {
        val styles = entries(BillExportXlsx.bytes(records, totalCents = 6_234L, timeZone = utc))
            .getValue("xl/styles.xml")

        assertTrue(styles.contains("""<numFmt numFmtId="164" formatCode="¥#,##0.00"/>"""))
        assertTrue(styles.contains("""<numFmt numFmtId="165" formatCode="yyyy-mm-dd"/>"""))
    }

    @Test
    fun xmlSpecialCharactersAreEscaped() {
        val record = records.first().copy(note = """a<b>&"c""")
        val sheet = entries(BillExportXlsx.bytes(listOf(record), totalCents = 1_234L, timeZone = utc))
            .getValue("xl/worksheets/sheet1.xml")

        assertTrue(sheet.contains("a&lt;b&gt;&amp;&quot;c"))
        assertWellFormed(sheet)
    }

    @Test
    fun fileNameUsesXlsxSuffix() {
        assertTrue(BillExportXlsx.defaultFileName().endsWith(".xlsx"))
    }
}
