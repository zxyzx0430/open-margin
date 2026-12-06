// Evidence harness: runs the real Android BillExport.kt against a ledger TSV
// so the MCP CSV export can be compared byte-for-byte with the App exporter.
//
// Input columns (tab separated, no header):
//   timestampMs  type  amountCents  category  merchant  source
// Account and note are intentionally empty: the backend sync protocol never
// receives those device-local fields.
package com.qingheng.app.billexport

import java.io.File
import java.util.TimeZone

fun main(args: Array<String>) {
    require(args.size == 2) { "usage: AppExportMainKt <input.tsv> <output.csv>" }
    val records = File(args[0]).readLines(Charsets.UTF_8)
        .filter { it.isNotBlank() }
        .map { line ->
            val parts = line.split('\t')
            require(parts.size == 6) { "expected 6 tab-separated columns: $line" }
            BillExport.Record(
                timestampMs = parts[0].toLong(),
                type = parts[1],
                amountCents = parts[2].toLong(),
                category = parts[3],
                merchant = parts[4],
                account = null,
                source = parts[5],
                note = "",
            )
        }
    File(args[1]).writeBytes(
        BillExport.csvBytes(records, TimeZone.getTimeZone("Asia/Shanghai")),
    )
}
