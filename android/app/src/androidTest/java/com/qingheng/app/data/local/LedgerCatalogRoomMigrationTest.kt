package com.qingheng.app.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qingheng.app.data.local.entity.TagEntity
import com.qingheng.app.data.local.entity.TransactionTagEntity
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device-side proof that the real Room open path accepts the v18 schema and
 * that a failed upgrade is readable and non-destructive.
 *
 * The JVM tests in `src/test` run the same migration SQL against SQLite, but
 * only Room itself can validate the entity/table/index/foreign-key match and
 * the `room_master_table` identity. This test is instrumentation-only; the
 * regular CI build does not run connectedAndroidTest, so it is supplementary
 * evidence and is stated as not executed in the PR.
 */
@RunWith(AndroidJUnit4::class)
class LedgerCatalogRoomMigrationTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun migration16To18PreservesRowsAndEnablesTags() = runBlocking {
        val name = "ledger-catalog-${UUID.randomUUID()}.db"
        createV16Database(name)
        val database = Room.databaseBuilder(context, BookkeepingDatabase::class.java, name)
            .addMigrations(
                BookkeepingDatabase.MIGRATION_16_17,
                BookkeepingDatabase.MIGRATION_17_18,
            )
            .build()
        try {
            val row = database.transactionDao().getById(1L)
            assertEquals(1234L, row?.amountCents)
            assertEquals("咖啡", row?.category)
            assertEquals(1_700_000_000_000L, row?.timestamp)

            val tagDao = database.tagDao()
            val tagId = tagDao.insert(TagEntity(name = "咖啡", createdAtMs = 1, updatedAtMs = 1))
            tagDao.link(TransactionTagEntity(transactionId = 1L, tagId = tagId))
            assertEquals(listOf("咖啡"), tagDao.tagsFor(1L).map { it.name })
            // New catalog identity: a tag inserted through the existing paths
            // defaults key to its creation name and starts at revision 0 /
            // pendingSync=false / createdBy=local.
            val inserted = tagDao.findByKey("咖啡")
            assertEquals(tagId, inserted?.id)
            assertEquals(false, inserted?.pendingSync)
            assertEquals(0L, inserted?.serverRevision)
            assertEquals("local", inserted?.createdBy)

            // Tagging must not change a category total.
            database.openHelper.readableDatabase.query(
                """SELECT COALESCE(SUM(amountCents),0) FROM transactions
                   WHERE type='EXPENSE' AND category='咖啡'""",
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1234L, cursor.getLong(0))
            }
            database.openHelper.readableDatabase.query("PRAGMA user_version").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(18, cursor.getInt(0))
            }
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun migration17To18BackfillsKeysForExistingTags() = runBlocking {
        val name = "ledger-catalog-17-${UUID.randomUUID()}.db"
        createV17Database(name)
        val database = Room.databaseBuilder(context, BookkeepingDatabase::class.java, name)
            .addMigrations(BookkeepingDatabase.MIGRATION_17_18)
            .build()
        try {
            val tag = database.tagDao().findByName("咖啡")
            assertEquals("咖啡", tag?.key)
            assertEquals(0L, tag?.serverRevision)
            assertEquals(false, tag?.pendingSync)
            assertEquals("local", tag?.createdBy)
            database.openHelper.readableDatabase.query("PRAGMA user_version").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(18, cursor.getInt(0))
            }
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun failedMigrationGivesReadableErrorAndKeepsOriginalRows() {
        val name = "ledger-catalog-failure-${UUID.randomUUID()}.db"
        createV16Database(name, injectFailure = true)

        try {
            BookkeepingDatabase.openChecked(context, name).close()
            fail("the conflicting view must make the v17 migration fail")
        } catch (failure: DatabaseMigrationException) {
            assertEquals(DatabaseOpenGuard.READABLE_MESSAGE, failure.message)
            assertTrue(failure.cause != null)
        }

        val file = context.getDatabasePath(name)
        assertTrue("the database file must not be deleted", file.isFile)
        val reopened = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            reopened.rawQuery("PRAGMA user_version", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("the failed upgrade must not bump the version", 16, cursor.getInt(0))
            }
            reopened.rawQuery("SELECT amountCents,category FROM transactions WHERE id=1", null)
                .use { cursor ->
                    assertTrue("the original ledger row must still be there", cursor.moveToFirst())
                    assertEquals(1234L, cursor.getLong(0))
                    assertEquals("咖啡", cursor.getString(1))
                }
        } finally {
            reopened.close()
            context.deleteDatabase(name)
        }
    }

    /** v17 = the v16 fixture plus the real 16->17 statements and one old tag. */
    private fun createV17Database(name: String) {
        createV16Database(name)
        val file = context.getDatabasePath(name)
        val database = SQLiteDatabase.openDatabase(
            file.path,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )
        try {
            BookkeepingDatabase.MIGRATION_16_17_STATEMENTS.forEach {
                database.execSQL(it)
            }
            database.execSQL(
                """INSERT INTO tags(name,colorArgb,createdAtMs,updatedAtMs)
                   VALUES('咖啡',16800000,1,1)""",
            )
            database.version = 17
        } finally {
            database.close()
        }
    }

    /**
     * The complete v1.49.3 (Room v16) schema. Room validates every table after
     * the migration, so the fixture mirrors every entity, index and default.
     */
    private fun createV16Database(name: String, injectFailure: Boolean = false) {
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        val database = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            database.execSQL(
                """CREATE TABLE `transactions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `amountCents` INTEGER NOT NULL,
                    `type` TEXT NOT NULL,
                    `category` TEXT NOT NULL,
                    `merchant` TEXT NOT NULL,
                    `note` TEXT NOT NULL,
                    `source` TEXT NOT NULL,
                    `account` TEXT,
                    `timestamp` INTEGER NOT NULL,
                    `currency` TEXT NOT NULL DEFAULT 'CNY',
                    `remoteEventId` TEXT,
                    `remoteRevision` INTEGER NOT NULL DEFAULT 0,
                    `syncDirty` INTEGER NOT NULL DEFAULT 0,
                    `syncDeleted` INTEGER NOT NULL DEFAULT 0,
                    `syncModifiedMs` INTEGER NOT NULL DEFAULT 0,
                    `remoteReviewStatus` TEXT NOT NULL DEFAULT 'unverified',
                    `syncMutationId` TEXT,
                    `duplicateOfId` INTEGER,
                    `merchantIconKey` TEXT,
                    `merchantIconPath` TEXT,
                    `sourceTransactionId` TEXT,
                    `captureConfidence` REAL,
                    `captureKind` TEXT,
                    `captureObservedAtMs` INTEGER,
                    `evidenceImageName` TEXT,
                    `eventTimeNeedsConfirmation` INTEGER NOT NULL DEFAULT 0
                )""",
            )
            database.execSQL(
                "CREATE UNIQUE INDEX `index_transactions_remoteEventId` " +
                    "ON `transactions` (`remoteEventId`)",
            )
            database.execSQL(
                "CREATE INDEX `index_transactions_sourceTransactionId` " +
                    "ON `transactions` (`sourceTransactionId`)",
            )
            database.execSQL(
                """CREATE TABLE `processed_notices` (
                    `fingerprint` TEXT NOT NULL,
                    `source` TEXT NOT NULL,
                    `firstSeenMs` INTEGER NOT NULL,
                    `lastSeenMs` INTEGER NOT NULL,
                    `seenCount` INTEGER NOT NULL,
                    `transactionId` INTEGER,
                    PRIMARY KEY(`fingerprint`)
                )""",
            )
            database.execSQL(
                """CREATE TABLE `transaction_diagnostic_events` (
                    `eventId` TEXT NOT NULL,
                    `attemptId` TEXT NOT NULL,
                    `transactionId` INTEGER,
                    `occurredAtMs` INTEGER NOT NULL,
                    `stage` TEXT NOT NULL,
                    `result` TEXT NOT NULL,
                    `details` TEXT NOT NULL,
                    `callSite` TEXT,
                    `inputSummary` TEXT,
                    `outputSummary` TEXT,
                    `rawText` TEXT,
                    `geometryDump` TEXT,
                    PRIMARY KEY(`eventId`)
                )""",
            )
            database.execSQL(
                "CREATE INDEX `index_transaction_diagnostic_events_occurredAtMs` " +
                    "ON `transaction_diagnostic_events` (`occurredAtMs`)",
            )
            database.execSQL(
                "CREATE INDEX `index_transaction_diagnostic_events_transactionId_occurredAtMs` " +
                    "ON `transaction_diagnostic_events` (`transactionId`, `occurredAtMs`)",
            )
            database.execSQL(
                "CREATE INDEX `index_transaction_diagnostic_events_attemptId_occurredAtMs` " +
                    "ON `transaction_diagnostic_events` (`attemptId`, `occurredAtMs`)",
            )
            database.execSQL(
                """CREATE TABLE `subscriptions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `syncUuid` TEXT NOT NULL,
                    `wallosId` INTEGER,
                    `name` TEXT NOT NULL,
                    `amountCents` INTEGER NOT NULL,
                    `currency` TEXT NOT NULL DEFAULT 'CNY',
                    `cnyEstimateCents` INTEGER,
                    `cadence` TEXT NOT NULL,
                    `nextDueMs` INTEGER NOT NULL,
                    `startMs` INTEGER,
                    `paymentChannel` TEXT NOT NULL DEFAULT '',
                    `autoRenew` INTEGER NOT NULL DEFAULT 1,
                    `pendingCancel` INTEGER NOT NULL DEFAULT 0,
                    `notifyEnabled` INTEGER NOT NULL DEFAULT 1,
                    `notifyDaysBefore` INTEGER NOT NULL DEFAULT 3,
                    `active` INTEGER NOT NULL DEFAULT 1,
                    `note` TEXT NOT NULL DEFAULT '',
                    `updatedAtMs` INTEGER NOT NULL,
                    `deletedAtMs` INTEGER,
                    `dirty` INTEGER NOT NULL DEFAULT 1,
                    `serverRevision` INTEGER,
                    `syncConflict` TEXT,
                    `restoreOnSync` INTEGER NOT NULL DEFAULT 0
                )""",
            )
            database.execSQL(
                "CREATE UNIQUE INDEX `index_subscriptions_syncUuid` " +
                    "ON `subscriptions` (`syncUuid`)",
            )
            database.execSQL(
                """INSERT INTO transactions (
                    id, amountCents, type, category, merchant, note, source,
                    timestamp, currency, remoteRevision, syncDirty, syncDeleted,
                    syncModifiedMs, remoteReviewStatus
                ) VALUES (
                    1, 1234, 'EXPENSE', '咖啡', 'Manner', '', 'MANUAL',
                    1700000000000, 'CNY', 0, 1, 0, 1700000001000, 'unverified'
                )""",
            )
            if (injectFailure) {
                database.execSQL("CREATE VIEW transaction_tags AS SELECT 1 AS tx_id")
            }
            database.version = 16
        } finally {
            database.close()
        }
    }
}
