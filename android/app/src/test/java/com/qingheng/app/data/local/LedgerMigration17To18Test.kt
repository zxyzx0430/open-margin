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
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/**
 * Room v17 -> v18 (`tags` gains the catalog-sync columns).
 *
 * CI runs `testDebugUnitTest` on the JVM and Room's `MigrationTestHelper` is
 * device-only, so this test builds the exact v17 schema, runs the real
 * [BookkeepingDatabase.MIGRATION_17_18] through a JDBC-backed
 * [SupportSQLiteDatabase], and hashes the ledger and tag rows before/after.
 * The instrumentation test proves the real Room validation path separately.
 */
class LedgerMigration17To18Test {

    @Test
    fun `migration backfills key from name and preserves tag and ledger rows`() {
        withFixture { file, before ->
            open(file).use { connection ->
                runRoomLikeUpgrade(connection)

                assertEquals(
                    "tag count must not change",
                    before.tagCount,
                    queryLong(connection, "SELECT COUNT(*) FROM tags"),
                )
                assertEquals(
                    "id/name/color/timestamps/tombstone must survive",
                    before.tagDigest,
                    tagDigest(connection),
                )
                assertEquals(
                    listOf(
                        "1|咖啡|咖啡|0|0|local",
                        "2|学习|学习|0|0|local",
                        "3|旧标签|旧标签|0|0|local",
                    ),
                    queryStrings(
                        connection,
                        """SELECT id, name, key, serverRevision, pendingSync, createdBy
                           FROM tags ORDER BY id""",
                    ),
                )
                assertEquals(
                    "the v18 column shape must match the Room entity",
                    listOf(
                        "id:INTEGER:1:<null>",
                        "name:TEXT:1:<null>",
                        "colorArgb:INTEGER:0:<null>",
                        "createdAtMs:INTEGER:1:0",
                        "updatedAtMs:INTEGER:1:0",
                        "deletedAtMs:INTEGER:0:<null>",
                        "key:TEXT:1:''",
                        "serverRevision:INTEGER:1:0",
                        "pendingSync:INTEGER:1:0",
                        "createdBy:TEXT:1:'local'",
                    ),
                    tableInfo(connection, "tags"),
                )

                // transactions is zero-change: identical columns, rows and
                // category totals.
                assertEquals(
                    "transaction count must not change",
                    before.transactionCount,
                    queryLong(connection, "SELECT COUNT(*) FROM transactions"),
                )
                assertEquals(before.ledgerDigest, ledgerDigest(connection))
                assertEquals(before.categoryTotals, categoryTotals(connection))
                assertEquals(before.transactionTableInfo, tableInfo(connection, "transactions"))

                // key is unique: the index exists and rejects a duplicate.
                assertEquals(
                    1L,
                    queryLong(
                        connection,
                        """SELECT COUNT(*) FROM sqlite_master
                           WHERE type='index' AND name='index_tags_key'""",
                    ),
                )
                try {
                    connection.createStatement().use {
                        it.executeUpdate("INSERT INTO tags(name,key) VALUES('别的名字','咖啡')")
                    }
                    fail("index_tags_key must reject a duplicate key")
                } catch (expected: Exception) {
                    // Expected: UNIQUE constraint failed.
                }
                assertEquals(before.tagCount, queryLong(connection, "SELECT COUNT(*) FROM tags"))
            }
        }
    }

    @Test
    fun `reopening an upgraded database does not migrate twice`() {
        withFixture { file, before ->
            open(file).use { connection -> runRoomLikeUpgrade(connection) }
            val upgradedTags = open(file).use { connection -> tagDigest(connection) }

            open(file).use { connection ->
                // Room only runs the migration while user_version < 18.
                runRoomLikeUpgrade(connection)

                assertEquals(upgradedTags, tagDigest(connection))
                assertEquals(before.ledgerDigest, ledgerDigest(connection))
                assertEquals(before.categoryTotals, categoryTotals(connection))
                assertEquals(18L, queryLong(connection, "PRAGMA user_version"))
                assertEquals(
                    listOf("咖啡", "学习", "旧标签"),
                    queryStrings(connection, "SELECT key FROM tags ORDER BY id"),
                )
            }
        }
    }

    @Test
    fun `a failed index build rolls back every column and keeps the v17 file readable`() {
        withFixture(injectFailure = true) { file, before ->
            val fileBytesBefore = sha256(file.readBytes())
            open(file).use { connection ->
                try {
                    runMigration(connection)
                    fail("the conflicting view must make the v18 migration fail")
                } catch (expected: Exception) {
                    // Expected: CREATE UNIQUE INDEX collides with the view.
                }

                assertEquals(
                    "the four ALTERs and the key backfill must be rolled back too",
                    before.tagTableInfo,
                    tableInfo(connection, "tags"),
                )
                assertNull(columnNamed(connection, "tags", "key"))
                assertEquals(before.tagDigest, tagDigest(connection))
                assertEquals(before.ledgerDigest, ledgerDigest(connection))
                assertEquals(before.categoryTotals, categoryTotals(connection))
                assertEquals(
                    "the failed upgrade must not bump the version",
                    17L,
                    queryLong(connection, "PRAGMA user_version"),
                )
            }
            assertEquals(
                "a rolled-back migration must not rewrite the database file",
                fileBytesBefore,
                sha256(file.readBytes()),
            )

            // The v17 file is still openable and its rows still readable.
            open(file).use { connection ->
                assertEquals(3L, queryLong(connection, "SELECT COUNT(*) FROM tags"))
                assertEquals(
                    listOf("咖啡", "学习", "旧标签"),
                    queryStrings(connection, "SELECT name FROM tags ORDER BY id"),
                )
                assertEquals(before.ledgerDigest, ledgerDigest(connection))
            }
        }
    }

    @Test
    fun `migration 17 to 18 only adds tag columns and backfills key from name`() {
        val statements = BookkeepingDatabase.MIGRATION_17_18_STATEMENTS
        assertEquals(
            listOf(
                "ALTER TABLE `tags` ADD COLUMN `key` TEXT NOT NULL DEFAULT ''",
                "ALTER TABLE `tags` ADD COLUMN `serverRevision` INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE `tags` ADD COLUMN `pendingSync` INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE `tags` ADD COLUMN `createdBy` TEXT NOT NULL DEFAULT 'local'",
                "UPDATE `tags` SET `key` = `name`",
                "CREATE UNIQUE INDEX `index_tags_key` ON `tags` (`key`)",
            ),
            statements,
        )

        // The ledger table is intentionally untouched by this migration.
        statements.forEach { sql ->
            val upper = sql.uppercase()
            assertFalse("must not mention transactions: $sql", upper.contains("TRANSACTIONS"))
            assertFalse("must not drop anything: $sql", Regex("""\bDROP\b""").containsMatchIn(upper))
            assertFalse(
                "must not delete rows: $sql",
                Regex("""\bDELETE\s+FROM\b""").containsMatchIn(upper),
            )
            Regex("""\bALTER\s+TABLE\s+`?(\w+)`?""").findAll(upper).forEach { match ->
                assertEquals("only tags may be altered: $sql", "TAGS", match.groupValues[1])
            }
        }
        // The only row write is the documented key backfill on tags.
        assertEquals(1, statements.count { it.uppercase().contains("UPDATE ") })
        assertEquals("UPDATE `tags` SET `key` = `name`", statements[4])
    }

    // ---------------------------------------------------------------------
    // v17 fixture
    // ---------------------------------------------------------------------

    private data class Before(
        val ledgerDigest: String,
        val categoryTotals: List<String>,
        val transactionCount: Long,
        val transactionTableInfo: List<String>,
        val tagDigest: String,
        val tagTableInfo: List<String>,
        val tagCount: Long,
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
                        // Index names share the schema namespace, so this view
                        // makes CREATE UNIQUE INDEX index_tags_key fail after
                        // the ALTERs have run, exercising rollback.
                        it.execute("CREATE VIEW index_tags_key AS SELECT 1 AS x")
                    }
                }
            }
            val before = open(file).use { connection ->
                Before(
                    ledgerDigest = ledgerDigest(connection),
                    categoryTotals = categoryTotals(connection),
                    transactionCount = queryLong(connection, "SELECT COUNT(*) FROM transactions"),
                    transactionTableInfo = tableInfo(connection, "transactions"),
                    tagDigest = tagDigest(connection),
                    tagTableInfo = tableInfo(connection, "tags"),
                    tagCount = queryLong(connection, "SELECT COUNT(*) FROM tags"),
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
            // v16 -> v17 adds the tag tables; run the same statements the app
            // used so the fixture is a real v17 schema, not a hand copy.
            BookkeepingDatabase.MIGRATION_16_17_STATEMENTS.forEach {
                statement.executeUpdate(it)
            }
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
                """INSERT INTO tags(id, name, colorArgb, createdAtMs, updatedAtMs, deletedAtMs)
                   VALUES
                     (1, '咖啡', 4294901760, 100, 200, NULL),
                     (2, '学习', NULL, 300, 400, NULL),
                     (3, '旧标签', NULL, 500, 600, 700)""",
            )
            statement.executeUpdate("INSERT INTO transaction_tags(transactionId, tagId) VALUES(2, 1)")
        }
    }

    // ---------------------------------------------------------------------
    // Migration execution through the real SupportSQLiteDatabase contract
    // ---------------------------------------------------------------------

    /** Runs only while the version is old, like Room's upgrade check. */
    private fun runRoomLikeUpgrade(connection: Connection) {
        if (queryLong(connection, "PRAGMA user_version") >= 18L) return
        runMigration(connection)
        connection.createStatement().use { it.execute("PRAGMA user_version = 18") }
    }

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

    private val tagColumns = listOf(
        "id", "name", "colorArgb", "createdAtMs", "updatedAtMs", "deletedAtMs",
    )

    private fun ledgerDigest(connection: Connection): String =
        columnDigest(connection, "transactions", ledgerColumns)

    private fun tagDigest(connection: Connection): String =
        columnDigest(connection, "tags", tagColumns)

    private fun columnDigest(connection: Connection, table: String, columns: List<String>): String {
        val builder = StringBuilder()
        connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT ${columns.joinToString(",")} FROM $table ORDER BY id",
            ).use { rows ->
                while (rows.next()) {
                    columns.forEach { column ->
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

    private fun columnNamed(connection: Connection, table: String, column: String): String? =
        tableInfo(connection, table).firstOrNull { it.startsWith("$column:") }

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
                while (rows.next()) {
                    values += (1..rows.metaData.columnCount).joinToString("|") { index ->
                        rows.getObject(index)?.toString() ?: "<null>"
                    }
                }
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
