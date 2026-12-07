package com.qingheng.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.qingheng.app.data.local.dao.ProcessedNoticeDao
import com.qingheng.app.data.local.dao.SubscriptionDao
import com.qingheng.app.data.local.dao.TagDao
import com.qingheng.app.data.local.dao.TransactionDiagnosticDao
import com.qingheng.app.data.local.dao.TransactionDao
import com.qingheng.app.data.local.entity.ProcessedNoticeEntity
import com.qingheng.app.data.local.entity.SubscriptionEntity
import com.qingheng.app.data.local.entity.TagEntity
import com.qingheng.app.data.local.entity.TransactionDiagnosticEventEntity
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionTagEntity

// Room 数据库本体。
// entities = 这个库里有哪些"表"
// version = 数据库版本号；每次改 Entity 结构需要 +1 并写 Migration
@Database(
    entities = [
        TransactionEntity::class,
        ProcessedNoticeEntity::class,
        TransactionDiagnosticEventEntity::class,
        SubscriptionEntity::class,
        TagEntity::class,
        TransactionTagEntity::class,
    ],
    version = 19,
    exportSchema = false  // 不导出 schema 文件；正式上线建议开
)
abstract class BookkeepingDatabase : RoomDatabase() {
    // 暴露 DAO 给外部使用。Room 会自动生成实现。
    abstract fun transactionDao(): TransactionDao

    abstract fun processedNoticeDao(): ProcessedNoticeDao

    abstract fun transactionDiagnosticDao(): TransactionDiagnosticDao

    abstract fun subscriptionDao(): SubscriptionDao

    abstract fun tagDao(): TagDao

    companion object {
        const val DB_NAME = "qingheng.db"

        /**
         * Single source of truth for the Room builder. Every caller (Hilt and
         * WorkManager) must register the same migration chain; missing one
         * migration breaks synchronization on app upgrades.
         */
        fun build(context: Context, name: String = DB_NAME): BookkeepingDatabase =
            Room.databaseBuilder(context, BookkeepingDatabase::class.java, name)
                // WorkManager opens its own instance on the same file (sync,
                // retention, reminders). Without cross-instance invalidation a
                // worker write — including a sync-applied delete — never
                // reaches the UI's Room observers, so the ledger and stats
                // keep serving the old rows until the app restarts.
                .enableMultiInstanceInvalidation()
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                    MIGRATION_11_12,
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                    MIGRATION_15_16,
                    MIGRATION_16_17,
                    MIGRATION_17_18,
                    MIGRATION_18_19,
                )
                .build()

        /**
         * Builds the database and forces the upgrade to run now, so a failed
         * migration surfaces as a readable error on a background path instead
         * of an unrelated "no such table" later. The file is never deleted:
         * Room has no destructive fallback, and [DatabaseOpenGuard] only wraps
         * the failure.
         */
        fun openChecked(context: Context, name: String = DB_NAME): BookkeepingDatabase {
            val database = try {
                build(context, name)
            } catch (failure: Exception) {
                throw DatabaseOpenGuard.readable(failure)
            }
            return try {
                database.openHelper.writableDatabase
                database
            } catch (failure: Exception) {
                runCatching { database.close() }
                throw DatabaseOpenGuard.readable(failure)
            }
        }

        /**
         * v19: tag icon key. Additive only; every existing row gets the empty
         * string, which the UI renders as the default tag icon. No destructive
         * fallback, exactly like the previous catalog migrations.
         */
        val MIGRATION_18_19_STATEMENTS = listOf(
            "ALTER TABLE `tags` ADD COLUMN `icon` TEXT NOT NULL DEFAULT ''",
        )

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.beginTransaction()
                try {
                    MIGRATION_18_19_STATEMENTS.forEach { db.execSQL(it) }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }

        /**
         * v18: immutable tag catalog identity plus per-row sync metadata.
         *
         * Additive only and `transactions` is untouched. `key` is backfilled
         * from `name` because the old model used the name as identity; the
         * unique index is safe for the same reason the pre-existing NOCASE
         * name index is. Statements stay as data so the JVM migration test can
         * run the exact same SQL against a real SQLite file.
         */
        val MIGRATION_17_18_STATEMENTS = listOf(
            "ALTER TABLE `tags` ADD COLUMN `key` TEXT NOT NULL DEFAULT ''",
            "UPDATE `tags` SET `key` = `name` WHERE `key` = ''",
            "ALTER TABLE `tags` ADD COLUMN `serverRevision` INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE `tags` ADD COLUMN `pendingSync` INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE `tags` ADD COLUMN `createdBy` TEXT NOT NULL DEFAULT 'local'",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_key` ON `tags` (`key`)",
        )

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Explicit transaction: a failure must leave the v17 database
                // byte-identical, exactly like the 16->17 migration.
                db.beginTransaction()
                try {
                    MIGRATION_17_18_STATEMENTS.forEach { db.execSQL(it) }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }

        /**
         * v17: tags + two-level category hierarchy side tables.
         *
         * Additive only: `transactions` keeps its id, money, category string,
         * timestamp and sync columns; no existing row is rewritten. The tag
         * link is a separate many-to-many table so tagging never changes a
         * total. Statements are kept as data so JVM tests can run exactly the
         * same SQL against a real SQLite file.
         */
        val MIGRATION_16_17_STATEMENTS = listOf(
            """
            CREATE TABLE IF NOT EXISTS `tags` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `name` TEXT NOT NULL COLLATE NOCASE,
                `colorArgb` INTEGER,
                `createdAtMs` INTEGER NOT NULL DEFAULT 0,
                `updatedAtMs` INTEGER NOT NULL DEFAULT 0,
                `deletedAtMs` INTEGER
            )
            """.trimIndent(),
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_tags_name` ON `tags` (`name`)",
            """
            CREATE TABLE IF NOT EXISTS `transaction_tags` (
                `transactionId` INTEGER NOT NULL,
                `tagId` INTEGER NOT NULL,
                PRIMARY KEY(`transactionId`, `tagId`),
                FOREIGN KEY(`transactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                FOREIGN KEY(`tagId`) REFERENCES `tags`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS `index_transaction_tags_tagId` ON `transaction_tags` (`tagId`)",
        )

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // SQLiteOpenHelper already wraps onUpgrade, but the explicit
                // transaction keeps direct callers (tests, tooling) atomic too.
                db.beginTransaction()
                try {
                    MIGRATION_16_17_STATEMENTS.forEach { db.execSQL(it) }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }

        // v16: failure-only OCR geometry evidence chain on the diagnostics table.
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transaction_diagnostic_events ADD COLUMN geometryDump TEXT")
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN serverRevision INTEGER")
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN syncConflict TEXT")
                db.execSQL("ALTER TABLE subscriptions ADD COLUMN restoreOnSync INTEGER NOT NULL DEFAULT 0")
            }
        }

        // v14: recurring subscriptions table for local scheduling, notifications, and Wallos bidirectional sync.
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `subscriptions` (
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
                        `dirty` INTEGER NOT NULL DEFAULT 1
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_subscriptions_syncUuid` ON `subscriptions` (`syncUuid`)",
                )
            }
        }

        // v13: local-only archived screenshot evidence filename for scanned rows.
        // Additive only; existing rows keep NULL and never enter sync payloads.
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN evidenceImageName TEXT")
            }
        }

        // v12: the raw input behind one chain (notification title + body, SMS,
        // page OCR text, manual/ASR utterance) so a user-reported bug can be
        // reproduced. One nullable TEXT column, additive only: every row written
        // before this version keeps NULL and the log screen simply hides the
        // block. Raw text has its own 4000-char bound (DiagnosticRawText), never
        // the 160-char summary clip. The user can null every row from the log
        // screen without losing any summary.
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transaction_diagnostic_events ADD COLUMN rawText TEXT")
            }
        }

        // v11: readable capture chains. Three nullable TEXT columns; every row
        // written before this version keeps NULL and the log screen renders the
        // old shape without empty placeholder lines. Additive only — no table
        // rebuild, no data rewrite, so the drop-and-recreate path never runs.
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transaction_diagnostic_events ADD COLUMN callSite TEXT")
                db.execSQL("ALTER TABLE transaction_diagnostic_events ADD COLUMN inputSummary TEXT")
                db.execSQL("ALTER TABLE transaction_diagnostic_events ADD COLUMN outputSummary TEXT")
            }
        }

        // v10: a synchronized, user-correctable marker for provisional event time.
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE transactions ADD COLUMN eventTimeNeedsConfirmation INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        // v9: device-private, seven-day bill diagnostics. No FK is intentional:
        // tombstoning/deleting a ledger row must leave its short-lived audit trace.
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS `transaction_diagnostic_events` (
                    `eventId` TEXT NOT NULL,
                    `attemptId` TEXT NOT NULL,
                    `transactionId` INTEGER,
                    `occurredAtMs` INTEGER NOT NULL,
                    `stage` TEXT NOT NULL,
                    `result` TEXT NOT NULL,
                    `details` TEXT NOT NULL,
                    PRIMARY KEY(`eventId`)
                )""")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_diagnostic_events_occurredAtMs` ON `transaction_diagnostic_events` (`occurredAtMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_diagnostic_events_transactionId_occurredAtMs` ON `transaction_diagnostic_events` (`transactionId`, `occurredAtMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transaction_diagnostic_events_attemptId_occurredAtMs` ON `transaction_diagnostic_events` (`attemptId`, `occurredAtMs`)")
            }
        }

        // v8: local-only scan metadata. Existing rows keep null.
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN captureConfidence REAL")
                db.execSQL("ALTER TABLE transactions ADD COLUMN captureKind TEXT")
                db.execSQL("ALTER TABLE transactions ADD COLUMN captureObservedAtMs INTEGER")
            }
        }

        // v7: structured official-bill order ID. Local-only, not uploaded;
        // the index supports import deduplication without forcing a merge.
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN sourceTransactionId TEXT")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_transactions_sourceTransactionId " +
                        "ON transactions(sourceTransactionId)",
                )
            }
        }

        // v6: local-only merchant icon metadata. Existing rows keep null and
        // continue to render with their category icon.
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN merchantIconKey TEXT")
                db.execSQL("ALTER TABLE transactions ADD COLUMN merchantIconPath TEXT")
            }
        }

        // v5: local-only duplicate-review marker. Never uploaded; existing
        // rows keep null and are unaffected.
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN duplicateOfId INTEGER")
            }
        }

        // Must never fall back to destructive migration: user's unsynced
        // payment notifications and manually entered expenses live here.
        // Non-destructive: v1/v2 rows are local CNY; new remote rows preserve
        // their original denomination instead of silently becoming yuan.
        // v4（蓝图 D05）：新增已处理通知指纹表，只存哈希与计数，不存原文。
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `processed_notices` (`fingerprint` TEXT NOT NULL, `source` TEXT NOT NULL, `firstSeenMs` INTEGER NOT NULL, `lastSeenMs` INTEGER NOT NULL, `seenCount` INTEGER NOT NULL, `transactionId` INTEGER, PRIMARY KEY(`fingerprint`))"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN currency TEXT NOT NULL DEFAULT 'CNY'")
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN remoteEventId TEXT")
                db.execSQL("ALTER TABLE transactions ADD COLUMN remoteRevision INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transactions ADD COLUMN syncDirty INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transactions ADD COLUMN syncDeleted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transactions ADD COLUMN syncModifiedMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transactions ADD COLUMN remoteReviewStatus TEXT NOT NULL DEFAULT 'unverified'")
                db.execSQL("ALTER TABLE transactions ADD COLUMN syncMutationId TEXT")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_transactions_remoteEventId ON transactions(remoteEventId)")
            }
        }
    }
}
