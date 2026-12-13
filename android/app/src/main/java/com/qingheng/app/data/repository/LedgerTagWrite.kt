package com.qingheng.app.data.repository

import androidx.room.withTransaction
import com.qingheng.app.data.local.BookkeepingDatabase
import com.qingheng.app.data.local.dao.TagDao
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.tag.TagNames
import com.qingheng.app.data.tag.replaceLinksForTransaction
import java.util.UUID

/**
 * Runs a ledger+tag write atomically. Production uses Room's transaction;
 * unit tests inject a runner that mirrors Room's all-or-nothing semantics on
 * top of fake DAOs.
 */
internal interface LedgerTransactionRunner {
    suspend fun <T> run(block: suspend () -> T): T
}

internal class RoomLedgerTransactionRunner(
    private val database: BookkeepingDatabase,
) : LedgerTransactionRunner {
    override suspend fun <T> run(block: suspend () -> T): T =
        database.withTransaction { block() }
}

/**
 * One edit of a ledger row plus its tag links, all-or-nothing.
 *
 * The editor used to call `repository.update(...)` and `tagRepository.setTags(...)`
 * separately. If the tag write failed, the row's amount/category/merchant were
 * already persisted while the UI reported "保存失败", and a retry re-applied the
 * same edit. Both writes now share one transaction: the ledger row goes first
 * (through the repository's normal edit path), then the tag links, and any
 * failure rolls the whole edit back.
 *
 * Tag names are normalized before the transaction starts, so an invalid name
 * never writes the ledger row either.
 */
internal class LedgerTagWrite(
    private val tagDao: TagDao,
    private val runner: LedgerTransactionRunner,
) {
    /** For a new row the link key is the ID allocated inside this transaction. */
    suspend fun insert(
        tags: List<String>,
        nowMs: Long,
        writeRow: suspend () -> Long,
    ): Long {
        val names = TagNames.normalize(tags)
        return runner.run {
            val id = writeRow()
            check(id > 0) { "Ledger row was not inserted" }
            if (names.isNotEmpty()) {
                tagDao.replaceLinksForTransaction(id, names, markDirty = true, nowMs = nowMs)
            }
            id
        }
    }

    /**
     * Runs [writeRow] and the tag write in one transaction, returning whatever
     * [writeRow] returned.
     *
     * - [writeRow] is the caller's ledger write. `null` means the row's content
     *   did not change (tags-only edit); the tag write still marks the row
     *   dirty, so the new tag set is uploaded.
     * - [tags] `null` means the caller does not manage tags for this edit; the
     *   link table is left untouched.
     * - [afterCommit] runs once, only after the runner returned normally. The
     *   repository uses it to enqueue sync, which is why it must never run for
     *   a rolled-back edit.
     *
     * Anything thrown by [writeRow] or the tag write propagates, so the caller
     * can report the save as failed knowing nothing was persisted.
     */
    suspend fun <T> execute(
        transactionId: Long,
        tags: List<String>?,
        nowMs: Long,
        writeRow: (suspend () -> T)? = null,
        afterCommit: suspend (T?) -> Unit = {},
    ): T? {
        // Normalize before the transaction: an invalid name must not write the
        // ledger row either.
        val names = tags?.let { TagNames.normalize(it) }
        val written = runner.run {
            val row = writeRow?.invoke()
            if (names != null) {
                tagDao.replaceLinksForTransaction(
                    transactionId = transactionId,
                    names = names,
                    markDirty = true,
                    nowMs = nowMs,
                )
            }
            row
        }
        afterCommit(written)
        return written
    }
}

/**
 * The sync bookkeeping every local edit gets. Kept in one place so the plain
 * edit path and the atomic edit path produce the same row shape.
 *
 * `remoteEventId` / `remoteRevision` come from the freshest stored row: a stale
 * entity passed by the editor must not roll the server revision back.
 */
internal fun TransactionEntity.markedForEdit(
    latest: TransactionEntity?,
    nowMs: Long,
    mutationId: String = UUID.randomUUID().toString(),
): TransactionEntity = copy(
    remoteEventId = latest?.remoteEventId ?: remoteEventId,
    remoteRevision = maxOf(latest?.remoteRevision ?: 0L, remoteRevision),
    syncDirty = true,
    syncModifiedMs = nowMs,
    syncMutationId = mutationId,
)
