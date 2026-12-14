package com.qingheng.app.billexport

import java.util.TimeZone

/** Report identity travels with the worksheet even after a file is renamed.
 * Keep the plain CSV writer available for ZIP backups and historical import.
 */
internal object BillReportContract {
    const val DATE_HEADER = "清衡报表日期"
    private const val TIME_HEADER = "清衡报表时间"

    fun reportName(legacyFileName: String): String =
        legacyFileName.replaceFirst("清衡账单-", "清衡报表-")

    fun csvBytes(
        records: Iterable<BillExport.Record>,
        fields: Set<BillExportField>,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): ByteArray {
        // Change only the locked first header, never any transaction cells.
        val csv = BillExportFields.csv(records, fields, timeZone)
        val marker = if (fields == BillExportField.LEGACY_SELECTION) TIME_HEADER else DATE_HEADER
        return ("\uFEFF" + marker + csv.substring(csv.indexOf(','))).toByteArray(Charsets.UTF_8)
    }

    fun isReport(rows: List<List<String>>, fileName: String?, checkHistorical: Boolean): Boolean {
        val first = rows.firstOrNull { row -> row.any { it.isNotBlank() } } ?: return false
        val headers = first.map { it.trim().trimStart('\uFEFF') }
        if (headers.firstOrNull() == DATE_HEADER || headers.firstOrNull() == TIME_HEADER) return true
        if (!checkHistorical) return false
        val nativeHeaders = BillExportField.FIXED_ORDER.map { it.zh }
        val default = BillExportFields.headers(BillExportField.DEFAULT_SELECTION)
        val all = BillExportFields.headers(BillExportField.ALL_SELECTION)
        if (headers == default || headers == all) return true
        // A prior custom report with an unchanged app-supplied name: require
        // the native day-only schema too; never infer format from a filename alone.
        return headers.take(2) == listOf("日期", "金额") &&
            headers == nativeHeaders.filter { it in headers } &&
            fileName.orEmpty().matches(Regex("""清衡账单-\d{8}(?: \(\d+\))?\.(?:csv|xlsx)""", RegexOption.IGNORE_CASE))
    }
}
