package com.qingheng.app.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v1.49.4 (Room v17) -> catalog sync (Room v18) on a real SQLite file.
 *
 * Only `tags` changes: four additive columns plus a unique key index. The
 * ledger table, its indices and every row must stay byte-for-byte identical,
 * and a failure at any statement must roll the whole migration back (the file
 * bytes and the v17 schema stay untouched), which is what `openChecked`
 * promises to the user.
 */
class LedgerMigration17To18Test {

    @Test
    fun `migration backfills keys and preserves ledger plus tag links`() {
        withFixture { file, before ->
            open(file).use { connection ->
                runMigration(connection)

                assertEquals(
                    "id/amount/category/timestamp and all sync columns must survive",
                    before.ledgerDigest,
                    ledgerDigest(connection),
                )
                assertEquals(before.tableInfo, tableInfo(connection, "transactions"))
                assertEquals(before.categoryTotals, categoryTotals(connection))

                // Old tag columns are untouched; the new ones carry migration defaults.
                assertEquals(before.legacyTagRows, legacyTagRows(connection))
                assertEquals(
                    listOf(
                        "1|咖啡|咖啡|0|local",
                        "2|工作|工作|0|local",
                    ),
                    queryStrings(
                        connection,
                        """SELECT id || '|' || name || '|' || `key` || '|' ||
                                  serverRevision || '|' || createdBy
                           FROM tags ORDER BY id""",
                    ),
                )
                assertEquals(
                    2L,
                    queryLong(
                        connection,
                        "SELECT COUNT(*) FROM tags WHERE pendingSync = 0 AND `key` = name",
                    ),
                )
                assertEquals(
                    listOf("1|工作", "2|咖啡"),
                    queryStrings(
                        connection,
                        """SELECT tt.transactionId || '|' || t.name
                           FROM transaction_tags tt JOIN tags t ON t.id = tt.tagId
                           ORDER BY tt.transactionId""",
                    ),
                )
                assertEquals("index", objectNamed(connection, "index", "index_tags_key"))
            }
        }
    }

    @Test
    fun `new unique key index rejects a duplicate key`() {
        withFixture { file, _ ->
            open(file).use { connection ->
                runMigration(connection)
                try {
                    connection.createStatement().use { statement ->
                        statement.executeUpdate(
                            "INSERT INTO tags(name,`key`,createdAtMs,updatedAtMs) " +
                                "VALUES('另一个名字','咖啡',1,1)",
                        )
                    }
                    fail("a duplicate key must be rejected by index_tags_key")
                } catch (expected: Exception) {
                    // SQLite reports a UNIQUE constraint failure; no row was added.
                }
                assertEquals(2L, queryLong(connection, "SELECT COUNT(*) FROM tags"))
            }
        }
    }

    @Test
    fun `a failing statement rolls the whole migration back and keeps file bytes identical`() {
        withFixture(injectFailure = true) { file, before ->
            val fileBytesBefore = sha256(file.readBytes())
            // The fixture already created the conflicting view before the run.
            open(file).use { connection ->
                try {
                    runMigration(connection)
                    fail("the conflicting view must make the migration fail")
                } catch (expected: Exception) {
                    // Expected: CREATE UNIQUE INDEX index_tags_key collides with it.
                }

                assertTrue(
                    "every ALTER TABLE/add-column must be rolled back",
                    tableInfo(connection, "tags").none { it.startsWith("key:") },
                )
                assertTrue(
                    tableInfo(connection, "tags").none { it.startsWith("serverRevision:") },
                )
                assertTrue(
                    tableInfo(connection, "tags").none { it.startsWith("pendingSync:") },
                )
                assertTrue(
                    tableInfo(connection, "tags").none { it.startsWith("createdBy:") },
                )
                assertEquals(before.ledgerDigest, ledgerDigest(connection))
                assertEquals(before.categoryTotals, categoryTotals(connection))
                assertEquals(before.legacyTagRows, legacyTagRows(connection))
                assertEquals(2L, queryLong(connection, "SELECT COUNT(*) FROM transaction_tags"))
            }
            assertEquals(
                "a rolled-back migration must not rewrite the database file",
                fileBytesBefore,
                sha256(file.readBytes()),
            )
        }
    }

    @Test
    fun `migration statements are additive and touch only the tag table`() {
        val statements = BookkeepingDatabase.MIGRATION_17_18_STATEMENTS
        assertEquals(6, statements.size)
        assertTrue(statements[0].contains("ALTER TABLE `tags` ADD COLUMN `key`"))
        assertTrue(statements[1].contains("UPDATE `tags` SET `key` = `name`"))
        assertTrue(statements[2].contains("ADD COLUMN `serverRevision`"))
        assertTrue(statements[3].contains("ADD COLUMN `pendingSync`"))
        assertTrue(statements[4].contains("ADD COLUMN `createdBy`"))
        assertTrue(statements[5].contains("CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_key`"))

        statements.forEach { sql ->
            val upper = sql.uppercase()
            assertFalse("must not touch the ledger: $sql", sql.contains("transactions"))
            assertFalse("must not drop anything: $sql", Regex("""\bDROP\b""").containsMatchIn(upper))
            assertFalse(
                "must not delete rows: $sql",
                Regex("""\bDELETE\s+FROM\b""").containsMatchIn(upper),
            )
        }
    }

    // ---------------------------------------------------------------------
    // v17 fixture
    // ---------------------------------------------------------------------

    private data class Before(
        val ledgerDigest: String,
        val categoryTotals: List<String>,
        val tableInfo: List<String>,
        val legacyTagRows: List<String>,
    )

    private fun withFixture(
        injectFailure: Boolean = false,
        block: (File, Before) -> Unit,
    ) {
        val directory = Files.createTempDirectory("ledger-migration-17-18").toFile()
        val file = File(directory, "qingheng.db")
        try {
            open(file).use { connection ->
                createV17Schema(connection)
                seedV17Rows(connection)
                if (injectFailure) {
                    connection.createStatement().use {
                        it.execute("CREATE VIEW index_tags_key AS SELECT 1 AS tag_key")
                    }
                }
            }
            val before = open(file).use { connection ->
                Before(
                    ledgerDigest = ledgerDigest(connection),
                    categoryTotals = categoryTotals(connection),
                    tableInfo = tableInfo(connection, "transactions"),
                    legacyTagRows = legacyTagRows(connection),
                )
            }
            block(file, before)
        } finally {
            file.delete()
            directory.delete()
        }
    }

    private fun createV17Schema(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.executeUpdate(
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
            statement.executeUpdate(
                "CREATE UNIQUE INDEX `index_transactions_remoteEventId` " +
                    "ON `transactions` (`remoteEventId`)",
            )
            statement.executeUpdate(
                "CREATE INDEX `index_transactions_sourceTransactionId` " +
                    "ON `transactions` (`sourceTransactionId`)",
            )
            statement.executeUpdate(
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
            statement.executeUpdate(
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
            statement.executeUpdate(
                "CREATE INDEX `index_transaction_diagnostic_events_occurredAtMs` " +
                    "ON `transaction_diagnostic_events` (`occurredAtMs`)",
            )
            statement.executeUpdate(
                "CREATE INDEX `index_transaction_diagnostic_events_transactionId_occurredAtMs` " +
                    "ON `transaction_diagnostic_events` (`transactionId`, `occurredAtMs`)",
            )
            statement.executeUpdate(
                "CREATE INDEX `index_transaction_diagnostic_events_attemptId_occurredAtMs` " +
                    "ON `transaction_diagnostic_events` (`attemptId`, `occurredAtMs`)",
            )
            statement.executeUpdate(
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
            statement.executeUpdate(
                "CREATE UNIQUE INDEX `index_subscriptions_syncUuid` " +
                    "ON `subscriptions` (`syncUuid`)",
            )
            statement.executeUpdate(
                """CREATE TABLE `tags` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL COLLATE NOCASE,
                    `colorArgb` INTEGER,
                    `createdAtMs` INTEGER NOT NULL DEFAULT 0,
                    `updatedAtMs` INTEGER NOT NULL DEFAULT 0,
                    `deletedAtMs` INTEGER
                )""",
            )
            statement.executeUpdate(
                "CREATE UNIQUE INDEX `index_tags_name` ON `tags` (`name`)",
            )
            statement.executeUpdate(
                """CREATE TABLE `transaction_tags` (
                    `transactionId` INTEGER NOT NULL,
                    `tagId` INTEGER NOT NULL,
                    PRIMARY KEY(`transactionId`, `tagId`),
                    FOREIGN KEY(`transactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(`tagId`) REFERENCES `tags`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )""",
            )
            statement.executeUpdate(
                "CREATE INDEX `index_transaction_tags_tagId` " +
                    "ON `transaction_tags` (`tagId`)",
            )
            statement.executeUpdate("PRAGMA user_version = 17")
        }
    }

    private fun seedV17Rows(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.executeUpdate(
                """INSERT INTO transactions (
                    id, amountCents, type, category, merchant, note, source, account,
                    timestamp, currency, remoteEventId, remoteRevision, syncDirty,
                    syncDeleted, syncModifiedMs, remoteReviewStatus, syncMutationId,
                    duplicateOfId, sourceTransactionId, captureObservedAtMs,
                    evidenceImageName, eventTimeNeedsConfirmation
                ) VALUES (
                    1, 1234, 'EXPENSE', 'FOOD', '星巴克', 'local note', 'WECHAT',
                    '微信', 1700000000000, 'CNY', 'android:install:1', 3, 0,
                    0, 0, 'confirmed', NULL, NULL, 'order-1', NULL, 'evidence.jpg', 1
                )""",
            )
            statement.executeUpdate(
                """INSERT INTO transactions (
                    id, amountCents, type, category, merchant, note, source,
                    timestamp, currency, remoteEventId, remoteRevision, syncDirty,
                    syncDeleted, syncModifiedMs, remoteReviewStatus, syncMutationId
                ) VALUES (
                    2, 2500, 'EXPENSE', '咖啡', 'Manner', '', 'MANUAL',
                    1700000001000, 'CNY', NULL, 0, 1,
                    0, 1700000002000, 'unverified', 'mutation-2'
                )""",
            )
            statement.executeUpdate(
                """INSERT INTO transactions (
                    id, amountCents, type, category, merchant, note, source,
                    timestamp, currency, remoteEventId, remoteRevision, syncDirty,
                    syncDeleted, syncModifiedMs, remoteReviewStatus
                ) VALUES (
                    3, 500000, 'INCOME', 'SALARY', '工资', '', 'MANUAL',
                    1700000003000, 'CNY', 'android:install:3', 1, 0,
                    0, 0, 'unverified'
                )""",
            )
            statement.executeUpdate(
                """INSERT INTO processed_notices
                   (fingerprint, source, firstSeenMs, lastSeenMs, seenCount, transactionId)
                   VALUES ('notice-hash', 'WECHAT', 100, 200, 3, 1)""",
            )
            statement.executeUpdate(
                """INSERT INTO transaction_diagnostic_events
                   (eventId, attemptId, transactionId, occurredAtMs, stage, result, details)
                   VALUES ('event-1', 'attempt-1', 1, 123, 'parse', 'success', 'ok')""",
            )
            statement.executeUpdate(
                """INSERT INTO subscriptions
                   (syncUuid, name, amountCents, currency, cadence, nextDueMs, updatedAtMs)
                   VALUES ('uuid-1', 'Music', 1000, 'CNY', 'monthly', 1700000000000, 1700000000000)""",
            )
            statement.executeUpdate(
                """INSERT INTO tags (id, name, colorArgb, createdAtMs, updatedAtMs)
                   VALUES (1, '咖啡', 16800000, 10, 20)""",
            )
            statement.executeUpdate(
                """INSERT INTO tags (id, name, createdAtMs, updatedAtMs, deletedAtMs)
                   VALUES (2, '工作', 30, 40, NULL)""",
            )
            statement.executeUpdate(
                "INSERT INTO transaction_tags(transactionId, tagId) VALUES (1, 2)",
            )
            statement.executeUpdate(
                "INSERT INTO transaction_tags(transactionId, tagId) VALUES (2, 1)",
            )
        }
    }

    // ---------------------------------------------------------------------
    // Migration execution through the real SupportSQLiteDatabase contract
    // ---------------------------------------------------------------------

    private fun runMigration(connection: Connection) {
        JdbcSupportDatabase(connection).run(BookkeepingDatabase.MIGRATION_17_18)
    }

    private class JdbcSupportDatabase(private val connection: Connection) {
        private var successful = false

        private val database: SupportSQLiteDatabase = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            when (method.name) {
                "execSQL" -> {
                    val sql = args!![0] as String
                    val bindArgs = args.getOrNull(1) as? Array<*>
                    if (bindArgs == null) {
                        connection.createStatement().use { it.execute(sql) }
                    } else {
                        connection.prepareStatement(sql).use { prepared ->
                            bindArgs.forEachIndexed { index, value ->
                                prepared.setObject(index + 1, value)
                            }
                            prepared.execute()
                        }
                    }
                    null
                }
                "beginTransaction" -> {
                    connection.autoCommit = false
                    null
                }
                "setTransactionSuccessful" -> {
                    successful = true
                    null
                }
                "endTransaction" -> {
                    try {
                        if (successful) connection.commit() else connection.rollback()
                    } finally {
                        successful = false
                        connection.autoCommit = true
                    }
                    null
                }
                "inTransaction" -> !connection.autoCommit
                "toString" -> "JdbcSupportDatabase"
                "hashCode" -> System.identityHashCode(connection)
                "equals" -> false
                else -> defaultFor(method.returnType)
            }
        } as SupportSQLiteDatabase

        fun run(migration: Migration) {
            migration.migrate(database)
        }

        private fun defaultFor(type: Class<*>): Any? = when (type) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Short::class.javaPrimitiveType -> 0.toShort()
            Byte::class.javaPrimitiveType -> 0.toByte()
            Double::class.javaPrimitiveType -> 0.0
            Float::class.javaPrimitiveType -> 0f
            Char::class.javaPrimitiveType -> '\u0000'
            else -> null
        }
    }

    // ---------------------------------------------------------------------
    // Hashing / inspection helpers
    // ---------------------------------------------------------------------

    private val ledgerColumns = listOf(
        "id", "amountCents", "type", "category", "merchant", "note", "source",
        "account", "timestamp", "currency", "remoteEventId", "remoteRevision",
        "syncDirty", "syncDeleted", "syncModifiedMs", "remoteReviewStatus",
        "syncMutationId", "duplicateOfId", "merchantIconKey", "merchantIconPath",
        "sourceTransactionId", "captureConfidence", "captureKind",
        "captureObservedAtMs", "evidenceImageName", "eventTimeNeedsConfirmation",
    )

    private fun ledgerDigest(connection: Connection): String {
        val builder = StringBuilder()
        connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT ${ledgerColumns.joinToString(",")} FROM transactions ORDER BY id",
            ).use { rows ->
                while (rows.next()) {
                    ledgerColumns.forEach { column ->
                        builder.append(column)
                            .append('=')
                            .append(rows.getObject(column)?.toString() ?: "<null>")
                            .append('\u001f')
                    }
                    builder.append('\n')
                }
            }
        }
        return sha256(builder.toString())
    }

    private fun categoryTotals(connection: Connection): List<String> {
        val totals = mutableListOf<String>()
        connection.createStatement().use { statement ->
            statement.executeQuery(
                """SELECT category, type, COUNT(*), COALESCE(SUM(amountCents),0)
                   FROM transactions GROUP BY category, type ORDER BY category, type""",
            ).use { rows ->
                while (rows.next()) {
                    totals += "${rows.getString(1)}|${rows.getString(2)}|" +
                        "${rows.getLong(3)}|${rows.getLong(4)}"
                }
            }
        }
        return totals
    }

    private fun tableInfo(connection: Connection, table: String): List<String> {
        val columns = mutableListOf<String>()
        connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA table_info(`$table`)").use { rows ->
                while (rows.next()) {
                    columns += "${rows.getString(2)}:${rows.getString(3)}:" +
                        "${rows.getInt(4)}:${rows.getObject(5) ?: "<null>"}"
                }
            }
        }
        return columns
    }

    /** The v17 tag columns only; new columns are asserted separately. */
    private fun legacyTagRows(connection: Connection): List<String> = queryStrings(
        connection,
        """SELECT id || '|' || name || '|' || COALESCE(colorArgb,'null') || '|' ||
                  createdAtMs || '|' || updatedAtMs || '|' ||
                  COALESCE(deletedAtMs,'null')
           FROM tags ORDER BY id""",
    )

    private fun objectNamed(connection: Connection, type: String, name: String): String? {
        connection.prepareStatement(
            "SELECT type FROM sqlite_master WHERE type=? AND name=?",
        ).use { statement ->
            statement.setString(1, type)
            statement.setString(2, name)
            statement.executeQuery().use { rows ->
                return if (rows.next()) rows.getString(1) else null
            }
        }
    }

    private fun queryLong(connection: Connection, sql: String): Long =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                rows.next()
                rows.getLong(1)
            }
        }

    private fun queryStrings(connection: Connection, sql: String): List<String> {
        val values = mutableListOf<String>()
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                while (rows.next()) values += rows.getString(1)
            }
        }
        return values
    }

    private fun open(file: File): Connection =
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath.replace('\\', '/')}")

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun sha256(text: String): String = sha256(text.toByteArray(Charsets.UTF_8))
}
