package com.bookkeeping.app.backup

import com.bookkeeping.app.billimport.BillDirection
import com.bookkeeping.app.billimport.BillImportRow
import com.bookkeeping.app.billimport.BillSource
import com.bookkeeping.app.billimport.BillStatus
import com.bookkeeping.app.data.local.entity.TransactionCategory
import com.bookkeeping.app.data.local.entity.TransactionEntity
import com.bookkeeping.app.data.local.entity.TransactionSource
import com.bookkeeping.app.data.local.entity.TransactionType
import com.bookkeeping.app.ui.screen.billimport.BillImportMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The restore path must use the same duplicate rule as bill import. Official
 * exports only keep second precision, while a captured row keeps real
 * milliseconds; treating that as a difference re-inserted most transactions.
 */
class RestoreDedupWindowTest {

    private fun tx(
        id: Long = 0L,
        amountCents: Long = 700L,
        merchant: String = "蜜雪冰城",
        timestamp: Long,
        source: String = TransactionSource.WECHAT.name,
        type: String = TransactionType.EXPENSE.name,
        currency: String = "CNY",
        orderId: String? = null,
        syncDeleted: Boolean = false,
    ) = TransactionEntity(
        id = id,
        amountCents = amountCents,
        type = type,
        category = TransactionCategory.FOOD.name,
        merchant = merchant,
        source = source,
        timestamp = timestamp,
        currency = currency,
        sourceTransactionId = orderId,
        syncDeleted = syncDeleted,
    )

    @Test
    fun secondPrecisionExportRowIsRecognisedAsTheCapturedMillisecondRow() {
        val captured = tx(id = 1L, timestamp = 1_763_000_000_437L, merchant = "蜜雪冰城")
        // Same payment as written by a CSV import: whole second, trailing space.
        val exported = tx(timestamp = 1_763_000_000_000L, merchant = "蜜雪冰城 ")

        val matches = BackupTransactionRecords.match(listOf(exported), listOf(captured))

        assertEquals(1, matches.size)
        assertNotNull(matches.single().existing)
        assertEquals(1L, matches.single().existing?.id)
    }

    @Test
    fun csvImportAndZipRestoreReachTheSameVerdictOnTheSameRow() {
        val captured = tx(id = 1L, timestamp = 1_763_000_000_437L, merchant = "蜜雪冰城")
        val exported = tx(timestamp = 1_763_000_000_000L, merchant = "蜜雪冰城 ")
        val csvRow = BillImportRow(
            source = BillSource.WECHAT,
            rowNumber = 1,
            occurredAtMs = 1_763_000_000_000L,
            merchant = "蜜雪冰城 ",
            amountCents = 700L,
            direction = BillDirection.EXPENSE,
            status = BillStatus.SUCCESS,
            orderId = null,
        )

        // Both paths must agree: the CSV import flags it, the ZIP restore skips it.
        assertTrue(BillImportMapping.isAlreadyPresent(csvRow, listOf(captured)))
        assertNotNull(BackupTransactionRecords.match(listOf(exported), listOf(captured)).single().existing)
    }

    @Test
    fun twoGenuineRepeatPaymentsAreMatchedOneToOneNotCollapsed() {
        val base = 1_763_000_000_000L
        val ledger = listOf(
            tx(id = 1L, timestamp = base + 437L),
            tx(id = 2L, timestamp = base + 10_437L),
        )
        val backup = listOf(
            tx(timestamp = base),
            tx(timestamp = base + 10_000L),
        )

        val matches = BackupTransactionRecords.match(backup, ledger)

        assertEquals(2, matches.size)
        assertEquals(listOf(1L, 2L), matches.map { it.existing?.id })
    }

    @Test
    fun oneLedgerRowCannotAbsorbTwoBackupRows() {
        val row = tx(id = 7L, timestamp = 1_763_000_000_437L)
        val matches = BackupTransactionRecords.match(
            listOf(tx(timestamp = 1_763_000_000_000L), tx(timestamp = 1_763_000_000_500L)),
            listOf(row),
        )

        assertEquals(7L, matches[0].existing?.id)
        assertNull(matches[1].existing)
    }

    @Test
    fun sameOrderIdMatchesEvenWhenTheAmountDiffers() {
        val ledger = listOf(
            tx(id = 3L, amountCents = 700L, timestamp = 1_763_000_000_437L, orderId = "ORDER-9"),
        )
        val backup = tx(amountCents = 800L, timestamp = 1_763_000_000_000L, orderId = "ORDER-9")

        assertEquals(3L, BackupTransactionRecords.match(listOf(backup), ledger).single().existing?.id)
    }

    @Test
    fun differentOrderIdsNeverMatchEvenWhenEverythingElseIsEqual() {
        val ledger = listOf(
            tx(id = 4L, timestamp = 1_763_000_000_437L, orderId = "ORDER-2"),
        )
        val backup = tx(timestamp = 1_763_000_000_000L, orderId = "ORDER-1")

        assertNull(BackupTransactionRecords.match(listOf(backup), ledger).single().existing)
    }

    @Test
    fun deletedLedgerRowsAreNotRestoredAgainst() {
        val ledger = listOf(
            tx(id = 5L, timestamp = 1_763_000_000_437L, syncDeleted = true),
        )
        val backup = tx(timestamp = 1_763_000_000_000L)

        assertNull(BackupTransactionRecords.match(listOf(backup), ledger).single().existing)
    }

    @Test
    fun sameAmountFromAnotherPlatformOrDirectionIsNotADuplicate() {
        val ledger = listOf(tx(id = 6L, timestamp = 1_763_000_000_437L))
        val otherSource = tx(timestamp = 1_763_000_000_000L, source = TransactionSource.ALIPAY.name)
        val otherType = tx(timestamp = 1_763_000_000_000L, type = TransactionType.INCOME.name)
        val otherCurrency = tx(timestamp = 1_763_000_000_000L, currency = "USD")

        assertNull(BackupTransactionRecords.match(listOf(otherSource), ledger).single().existing)
        assertNull(BackupTransactionRecords.match(listOf(otherType), ledger).single().existing)
        assertNull(BackupTransactionRecords.match(listOf(otherCurrency), ledger).single().existing)
    }

    @Test
    fun differentMerchantsWithoutOrderIdsAreNotADuplicate() {
        val ledger = listOf(tx(id = 8L, merchant = "另一家店", timestamp = 1_763_000_060_000L))
        val backup = tx(merchant = "印象小店", timestamp = 1_763_000_000_000L)

        assertNull(BackupTransactionRecords.match(listOf(backup), ledger).single().existing)
    }
}
