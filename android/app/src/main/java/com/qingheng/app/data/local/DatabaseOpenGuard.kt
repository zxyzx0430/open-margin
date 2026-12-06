package com.qingheng.app.data.local

/**
 * A schema upgrade that failed. The message is written for the person holding
 * the phone: it must say that their ledger is still there, so they do not
 * "fix" the app by clearing its data.
 */
class DatabaseMigrationException(
    val readableMessage: String,
    cause: Throwable,
) : IllegalStateException(readableMessage, cause)

/**
 * One place that converts any database-open failure into [DatabaseMigrationException].
 *
 * The database is never deleted or recreated here. Room is built without a
 * destructive fallback, so a failed migration leaves the original file (and
 * every unsynced ledger row) untouched; this guard only makes the failure
 * readable and keeps the cause for diagnostics.
 */
object DatabaseOpenGuard {
    const val READABLE_MESSAGE =
        "本地账本升级失败：原有账目仍保留在手机中，请勿清除应用数据。" +
            "请安装最新版本后重试；若仍失败，请把这条提示反馈给支持。"

    fun readable(failure: Throwable): DatabaseMigrationException =
        DatabaseMigrationException(READABLE_MESSAGE, failure)

    inline fun <T> open(open: () -> T): T =
        try {
            open()
        } catch (failure: DatabaseMigrationException) {
            throw failure
        } catch (failure: Exception) {
            throw readable(failure)
        }
}
