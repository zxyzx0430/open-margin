package com.qingheng.app.billexport

import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Minimal, dependency-free XLSX writer for the bill export.
 *
 * The workbook is a hand-built OOXML package with exactly the parts Excel,
 * WPS, Numbers and openpyxl need: content types, package/workbook
 * relationships, one worksheet and a tiny style table. Strings are inline
 * (`inlineStr`), so no shared-string table is written.
 *
 * Columns are the user's selected [BillExportField]s in their fixed order:
 * 日期 is a real date cell (`yyyy-mm-dd`), 金额 is numeric (`¥#,##0.00`), and
 * the rest are text. Removing a field removes its column, so the total row's
 * amount cell is placed at the amount column's runtime index instead of a
 * hard-coded letter.
 *
 * The final row is `合计`; the amount cell holds [totalCents], which is the
 * caller's bill-page total ([com.qingheng.app.data.ledger.ledgerTotals]), not a
 * naive sum of the column. The two differ only for rows the bill page excludes
 * from totals (non-CNY, or an expense in the TRANSFER category), and the
 * preview uses the same figure, so the UI and the file agree.
 */
internal object BillExportXlsx {
    private const val STYLE_DEFAULT = 0
    private const val STYLE_HEADER = 1
    private const val STYLE_CURRENCY = 2
    private const val STYLE_DATE = 3

    /** Fixed 1980-01-01 timestamp keeps the zip bytes reproducible for tests. */
    private const val FIXED_ZIP_TIME_MS = 315_532_800_000L

    fun headers(selection: Set<BillExportField>): List<String> =
        BillExportFields.headers(selection)

    fun bytes(
        records: Iterable<BillExport.Record>,
        selection: Set<BillExportField>,
        totalCents: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
        reportOnly: Boolean = false,
    ): ByteArray {
        val fields = BillExportFields.ordered(selection)
        require(fields.isNotEmpty()) { "At least one export field is required" }
        val list = records.toList()
        val formatter = BillExportFieldFormatter(timeZone)
        val rows = ArrayList<String>(list.size + 2)
        rows += row(1, fields.mapIndexed { index, field ->
            val label = if (reportOnly && field == BillExportField.DATE) BillReportContract.DATE_HEADER else field.zh
            inlineCell("${columnName(index)}1", label, STYLE_HEADER)
        })

        list.forEachIndexed { index, record ->
            val rowNumber = index + 2
            val values = fields.mapIndexed { column, field ->
                val reference = "${columnName(column)}$rowNumber"
                when {
                    field == BillExportField.DATE ->
                        numberCell(
                            reference,
                            excelDateSerial(record.timestampMs, timeZone).toString(),
                            STYLE_DATE,
                        )
                    field.numeric ->
                        numberCell(reference, BillExport.formatAmount(record.amountCents), STYLE_CURRENCY)
                    else -> inlineCell(reference, formatter.text(field, record))
                }
            }
            rows += row(rowNumber, values)
        }

        val totalRow = list.size + 2
        // 日期 is locked and always the first column, so the label can live
        // there; every numeric column carries the total at its own index.
        val totalCells = fields.mapIndexedNotNull { column, field ->
            when {
                column == 0 -> inlineCell(
                    "${columnName(column)}$totalRow", "合计", STYLE_HEADER)
                field.numeric -> numberCell(
                    "${columnName(column)}$totalRow",
                    BillExport.formatAmount(totalCents),
                    STYLE_CURRENCY,
                )
                else -> null
            }
        }
        rows += row(totalRow, totalCells)

        return zip(
            linkedMapOf(
                "[Content_Types].xml" to contentTypes(),
                "_rels/.rels" to rootRelationships(),
                "xl/workbook.xml" to workbook(),
                "xl/_rels/workbook.xml.rels" to workbookRelationships(),
                "xl/styles.xml" to styles(),
                "xl/worksheets/sheet1.xml" to worksheet(rows, totalRow, fields.size),
            ),
        )
    }

    fun defaultFileName(
        date: Date = Date(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val dateFormat = SimpleDateFormat("yyyyMMdd", Locale.ROOT).apply {
            this.timeZone = timeZone
        }
        return "清衡账单-${dateFormat.format(date)}.xlsx"
    }

    private fun worksheet(rows: List<String>, lastRow: Int, columnCount: Int): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<dimension ref="A1:${columnName(columnCount - 1)}$lastRow"/>
<sheetData>${rows.joinToString("")}</sheetData>
</worksheet>"""

    private fun row(number: Int, cells: List<String>): String =
        "<row r=\"$number\">${cells.joinToString("")}</row>"

    private fun inlineCell(reference: String, value: String, style: Int = STYLE_DEFAULT): String {
        val styleAttribute = if (style == STYLE_DEFAULT) "" else " s=\"$style\""
        return "<c r=\"$reference\"$styleAttribute t=\"inlineStr\"><is><t xml:space=\"preserve\">" +
            escapeXml(value) + "</t></is></c>"
    }

    private fun numberCell(reference: String, value: String, style: Int): String =
        "<c r=\"$reference\" s=\"$style\"><v>$value</v></c>"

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

    /**
     * Excel's 1900 date system counts days from 1899-12-30. Converting the
     * local calendar fields through a civil-date day count avoids DST-sized
     * errors that a millisecond division would introduce.
     */
    private fun excelDateSerial(timestampMs: Long, timeZone: TimeZone): Long {
        val calendar = Calendar.getInstance(timeZone).apply { timeInMillis = timestampMs }
        val daysSinceEpoch = daysFromCivil(
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
        )
        return daysSinceEpoch + 25_569L
    }

    /** Howard Hinnant's days_from_civil: days since 1970-01-01. */
    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        var adjustedYear = year
        if (month <= 2) adjustedYear -= 1
        val era = (if (adjustedYear >= 0) adjustedYear else adjustedYear - 399) / 400
        val yearOfEra = adjustedYear - era * 400
        val dayOfYear = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
        val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
        return era.toLong() * 146_097L + dayOfEra - 719_468L
    }

    private fun escapeXml(value: String): String = buildString(value.length) {
        value.forEach { character ->
            when (character) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\t', '\n', '\r' -> append(character)
                else -> if (character.code >= 0x20) append(character)
            }
        }
    }

    private fun zip(parts: Map<String, String>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            parts.forEach { (name, content) ->
                val entry = ZipEntry(name).apply { time = FIXED_ZIP_TIME_MS }
                zip.putNextEntry(entry)
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun contentTypes(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
</Types>"""

    private fun rootRelationships(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

    private fun workbook(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<sheets><sheet name="账单" sheetId="1" r:id="rId1"/></sheets>
</workbook>"""

    private fun workbookRelationships(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""

    private fun styles(): String =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<numFmts count="2">
<numFmt numFmtId="164" formatCode="¥#,##0.00"/>
<numFmt numFmtId="165" formatCode="yyyy-mm-dd"/>
</numFmts>
<fonts count="2">
<font><sz val="11"/><name val="Calibri"/></font>
<font><b/><sz val="11"/><name val="Calibri"/></font>
</fonts>
<fills count="2">
<fill><patternFill patternType="none"/></fill>
<fill><patternFill patternType="gray125"/></fill>
</fills>
<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
<cellXfs count="4">
<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
<xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/>
<xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
<xf numFmtId="165" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
</cellXfs>
<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
</styleSheet>"""
}
