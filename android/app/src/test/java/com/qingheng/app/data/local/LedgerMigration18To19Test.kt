package com.qingheng.app.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Room v18 (catalog sync keys) -> v19 (tag icon key) on a real SQLite file.
 *
 * Only one additive column changes. Every pre-existing tag row, its key and
 * every transaction link must survive untouched; the new column defaults to
 * the empty string, which the UI reads as "use the default tag icon".
 */
class LedgerMigration18To19Test {

    @Test
    fun `migration adds an empty icon column and preserves tags plus links`() {
        withFixture { file, before ->
            open(file).use { connection ->
                runMigration(connection)

                assertEquals(
                    "existing tag columns must survive byte-for-byte",
                    before.tableInfo,
                    tableInfo(connection, "tags").filterNot { it.startsWith("icon:") },
                )
                assertEquals(
                    listOf("icon:TEXT:1:''"),
                    tableInfo(connection, "tags").filter { it.startsWith("icon:") },
                )
                assertEquals(2L, queryLong(connection, "SELECT COUNT(*) FROM tags"))
                assertEquals(2L, queryLong(connection, "SELECT COUNT(*) FROM tags WHERE icon = ''"))
                assertEquals(
                    listOf(
                        "1|咖啡|咖啡|咖啡|0|local",
                        "2|工作|工作|工作|0|local",
                    ),
                    queryStrings(
                        connection,
                        """SELECT id || '|' || name || '|' || `key` || '|' || icon || '|' ||
                                  serverRevision || '|' || createdBy
                           FROM tags ORDER BY id""",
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
                assertEquals(
                    before.linkCount,
                    queryLong(connection, "SELECT COUNT(*) FROM transaction_tags"),
                )
            }
        }
    }

    @Test
    fun `migration statements are additive and touch only the tag table`() {
        val statements = BookkeepingDatabase.MIGRATION_18_19_STATEMENTS
        assertEquals(1, statements.size)
        assertEquals(
            "ALTER TABLE `tags` ADD COLUMN `icon` TEXT NOT NULL DEFAULT ''",
            statements.single(),
        )
        statements.forEach { sql ->
            val upper = sql.uppercase()
            assertFalse("must not drop anything: $sql", Regex("""\bDROP\b""").containsMatchIn(upper))
            assertFalse(
                "must not delete rows: $sql",
                Regex("""\bDELETE\s+FROM\b""").containsMatchIn(upper),
            )
            assertFalse("must not touch the ledger: $sql", sql.contains("transactions"))
        }
    }

    // ---------------------------------------------------------------------
    // v18 fixture
    // ---------------------------------------------------------------------

    private data class Before(
        val tableInfo: List<String>,
        val linkCount: Long,
    )

    private fun withFixture(block: (File, Before) -> Unit) {
        val directory = Files.createTempDirectory("ledger-migration-18-19").toFile()
        val file = File(directory, "qingheng.db")
        try {
            open(file).use { connection ->
                createV18Schema(connection)
                seedV18Rows(connection)
            }
            val before = open(file).use { connection ->
                Before(
                    tableInfo = tableInfo(connection, "tags"),
                    linkCount = queryLong(connection, "SELECT COUNT(*) FROM transaction_tags"),
                )
            }
            block(file, before)
        } finally {
            file.delete()
            directory.delete()
        }
    }

    private fun createV18Schema(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.executeUpdate(
                """CREATE TABLE `transactions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL
                )""",
            )
            statement.executeUpdate(
                """CREATE TABLE `tags` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL COLLATE NOCASE,
                    `colorArgb` INTEGER,
                    `createdAtMs` INTEGER NOT NULL DEFAULT 0,
                    `updatedAtMs` INTEGER NOT NULL DEFAULT 0,
                    `deletedAtMs` INTEGER,
                    `key` TEXT NOT NULL DEFAULT '',
                    `serverRevision` INTEGER NOT NULL DEFAULT 0,
                    `pendingSync` INTEGER NOT NULL DEFAULT 0,
                    `createdBy` TEXT NOT NULL DEFAULT 'local'
                )""",
            )
            statement.executeUpdate(
                "CREATE UNIQUE INDEX `index_tags_name` ON `tags` (`name`)",
            )
            statement.executeUpdate(
                "CREATE UNIQUE INDEX `index_tags_key` ON `tags` (`key`)",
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
            statement.executeUpdate("PRAGMA user_version = 18")
        }
    }

    private fun seedV18Rows(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.executeUpdate(
                "INSERT INTO transactions(id) VALUES (1), (2)",
            )
            statement.executeUpdate(
                """INSERT INTO tags
                   (id, name, colorArgb, createdAtMs, updatedAtMs, `key`,
                    serverRevision, pendingSync, createdBy)
                   VALUES (1, '咖啡', 16800000, 10, 20, '咖啡', 3, 1, 'local')""",
            )
            statement.executeUpdate(
                """INSERT INTO tags
                   (id, name, createdAtMs, updatedAtMs, deletedAtMs, `key`,
                    serverRevision, pendingSync, createdBy)
                   VALUES (2, '工作', 30, 40, NULL, 'work', 2, 0, 'catalog')""",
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
        JdbcSupportDatabase(connection).run(BookkeepingDatabase.MIGRATION_18_19)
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
    // Inspection helpers
    // ---------------------------------------------------------------------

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
}
