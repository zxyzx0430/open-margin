package com.qingheng.app.billexport

import com.qingheng.app.backup.BackupTransactionRecords
import com.qingheng.app.billimport.BillImportParser
import com.qingheng.app.billimport.BillParserOptions
import com.qingheng.app.data.ledger.ledgerTotals
import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import org.junit.Assert.*
import org.junit.Test
import java.util.TimeZone

class BillReportSafetyTest {
    private val tz = TimeZone.getTimeZone("Asia/Shanghai")
    private val day = 1_765_000_000_000L
    private val options = BillParserOptions(rejectHistoricalReports = true)

    private fun records() = listOf(
        record(1, 8_000, "面馆", day),
        record(2, 12_000, "酒店", day + 60_000, ReviewStatus.EXCLUDED),
        record(3, 1_800, "咖啡", day + 120_000),
        record(4, 1_800, "咖啡", day + 180_000),
    )

    private fun record(id: Long, cents: Long, shop: String, ms: Long, status: String = ReviewStatus.CONFIRMED) =
        TransactionEntity(id = id, amountCents = cents, merchant = shop, timestamp = ms,
            type = "EXPENSE", category = "FOOD", source = "MANUAL", remoteReviewStatus = status)

    private fun reportRows() = records().map {
        BillExport.Record(timestampMs = it.timestamp, amountCents = it.amountCents,
            merchant = it.merchant, type = it.type, category = it.category,
            source = it.source, account = it.account, note = "", reviewStatus = it.remoteReviewStatus, id = it.id)
    }

    @Test
    fun reportsCannotSilentlyBecomeBillsEvenAfterRenaming() {
        for (fields in listOf(BillExportField.DEFAULT_SELECTION, BillExportField.ALL_SELECTION,
            BillExportField.LEGACY_SELECTION, setOf(BillExportField.DATE, BillExportField.AMOUNT))) {
            val csv = BillReportContract.csvBytes(reportRows(), fields, tz)
            val xlsx = BillExportXlsx.bytes(reportRows(), fields, 11_600, tz, reportOnly = true)
            for ((bytes, name) in listOf(csv to "renamed.csv", xlsx to "renamed.xlsx")) {
                val result = BillImportParser.parse(bytes, name, options)
                assertTrue(result.reportOnly)
                assertTrue(result.importableRows.isEmpty())
            }
        }
    }

    @Test
    fun knownHistoricalReportsAreBlockedButPaymentAndLegacyBackupFilesRemainReadable() {
        val old = BillExportFields.csvBytes(reportRows(), BillExportField.DEFAULT_SELECTION, tz)
        assertTrue(BillImportParser.parse(old, "renamed.csv", options).reportOnly)
        val legacyBackup = BillExport.csvBytes(reportRows(), tz, includeOptional = true)
        val unpacked = BillImportParser.parse(legacyBackup, "transactions.csv", options)
        assertFalse(unpacked.reportOnly)
        assertEquals(4, unpacked.validRows.size)
        val external = "交易时间,交易对方,金额,收支,交易状态,商户单号\n2026-12-14 13:18:29,咖啡店,18.00,支出,支付成功,W-100"
        val wechat = BillImportParser.parseText(external, "微信支付账单.csv", options)
        assertFalse(wechat.reportOnly)
        assertEquals(1, wechat.validRows.size)
    }

    @Test
    fun zipRecordContractRetainsStatusTimesAndSameShopSameDayRows() {
        val original = records()
        val restored = BackupTransactionRecords.decode(BackupTransactionRecords.encode(original) { false }, original.size)
        assertEquals(original.map { it.timestamp }, restored.map { it.timestamp })
        assertEquals(original.map { it.remoteReviewStatus }, restored.map { it.remoteReviewStatus })
        assertEquals(8_000L, restored.take(2).ledgerTotals().expenseCents)
        assertEquals(3_600L, restored.drop(2).ledgerTotals().expenseCents)
        assertEquals(4, BackupTransactionRecords.match(restored, emptyList()).size)
    }
}
