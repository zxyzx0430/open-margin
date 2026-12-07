package com.qingheng.app.billexport

import java.io.ByteArrayInputStream
import java.util.TimeZone
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun xlsx(
        selection: Set<BillExportField> = BillExportField.ALL_SELECTION,
        totalCents: Long = 6_234L,
    ): Map<String, String> = entries(
        BillExportXlsx.bytes(records, selection, totalCents = totalCents, timeZone = utc),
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

    private fun columnName(index: Int): String {
        var value = index + 1
        val name = StringBuilder()
        while (value > 0) {
            val remainder = (value - 1) % 26
            name.append(('A'.code + remainder).toChar())
            value = (value - 1) / 26
        }
        return name.reverse().toString()
    }

    @Test
    fun packageContainsTheMinimalOoxmlParts() {
        val parts = xlsx()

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
    fun headerRowUsesEverySelectedChineseTitleInFieldOrder() {
        val sheet = xlsx().getValue("xl/worksheets/sheet1.xml")
        val headers = BillExportXlsx.headers(BillExportField.ALL_SELECTION)

        assertEquals(
            listOf(
                "日期", "金额", "收支类型", "分类", "父分类", "标签",
                "账户", "商户", "备注", "来源", "币种", "账单 ID",
            ),
            headers,
        )
        headers.forEachIndexed { index, header ->
            assertTrue(
                "missing $header at ${columnName(index)}",
                sheet.contains(">${header}<"),
            )
        }
        assertTrue(sheet.contains("""<dimension ref="A1:L4"/>"""))
    }

    @Test
    fun datesAreRealExcelDateCells() {
        val sheet = xlsx().getValue("xl/worksheets/sheet1.xml")

        // 1970-01-01 and the following day in Excel's 1900 date system.
        assertTrue(sheet.contains("""<c r="A2" s="3"><v>25569</v></c>"""))
        assertTrue(sheet.contains("""<c r="A3" s="3"><v>25570</v></c>"""))
    }

    @Test
    fun amountsAreNumericCellsWithTheCurrencyStyle() {
        val sheet = xlsx().getValue("xl/worksheets/sheet1.xml")

        assertTrue(sheet.contains("""<c r="B2" s="2"><v>12.34</v></c>"""))
        assertTrue(sheet.contains("""<c r="B3" s="2"><v>50.00</v></c>"""))
    }

    @Test
    fun totalRowWritesTheBillPageTotalNotTheColumnSum() {
        val sheet = xlsx(totalCents = 999L).getValue("xl/worksheets/sheet1.xml")

        // The passed total is 9.99 even though the two data rows add up to
        // 62.34; the export contract is the bill-page figure.
        assertTrue(
            sheet.contains(
                """<c r="A4" s="1" t="inlineStr"><is><t xml:space="preserve">合计</t></is></c>""",
            ),
        )
        assertTrue(sheet.contains("""<c r="B4" s="2"><v>9.99</v></c>"""))
    }

    @Test
    fun subsetSelectionDropsColumnsAndMovesTheTotalToTheAmountColumn() {
        val selection = setOf(
            BillExportField.DATE,
            BillExportField.AMOUNT,
            BillExportField.MERCHANT,
        )
        val sheet = xlsx(selection = selection, totalCents = 999L)
            .getValue("xl/worksheets/sheet1.xml")

        assertTrue(sheet.contains("""<dimension ref="A1:C4"/>"""))
        assertTrue(sheet.contains(">日期<"))
        assertTrue(sheet.contains(">金额<"))
        assertTrue(sheet.contains(">商户<"))
        assertFalse(sheet.contains(">备注<"))
        assertTrue(sheet.contains("""<c r="C2" t="inlineStr"><is><t xml:space="preserve">Cafe</t></is></c>"""))
        // The total stays on 金额's runtime index and no text column gets one.
        assertTrue(sheet.contains("""<c r="B4" s="2"><v>9.99</v></c>"""))
        assertFalse(sheet.contains("<c r=\"C4\""))
    }

    @Test
    fun legacySelectionStillUsesThePillOrderInXlsx() {
        // Only the CSV writer has the byte-identical legacy contract; the xlsx
        // column order always follows the on-screen field order, which puts
        // 账户 before 商户 and 备注 before 来源.
        assertEquals(
            listOf("日期", "金额", "收支类型", "分类", "账户", "商户", "备注", "来源"),
            BillExportXlsx.headers(BillExportField.LEGACY_SELECTION),
        )
    }

    @Test
    fun styleTableDefinesCurrencyAndDateFormats() {
        val styles = xlsx().getValue("xl/styles.xml")

        assertTrue(styles.contains("""<numFmt numFmtId="164" formatCode="¥#,##0.00"/>"""))
        assertTrue(styles.contains("""<numFmt numFmtId="165" formatCode="yyyy-mm-dd"/>"""))
    }

    @Test
    fun xmlSpecialCharactersAreEscaped() {
        val record = records.first().copy(note = """a<b>&"c""")
        val sheet = entries(
            BillExportXlsx.bytes(
                listOf(record),
                setOf(BillExportField.DATE, BillExportField.AMOUNT, BillExportField.NOTE),
                totalCents = 1_234L,
                timeZone = utc,
            ),
        ).getValue("xl/worksheets/sheet1.xml")

        assertTrue(sheet.contains("a&lt;b&gt;&amp;&quot;c"))
        assertWellFormed(sheet)
    }

    @Test
    fun fileNameUsesXlsxSuffix() {
        assertTrue(BillExportXlsx.defaultFileName().endsWith(".xlsx"))
    }
}
