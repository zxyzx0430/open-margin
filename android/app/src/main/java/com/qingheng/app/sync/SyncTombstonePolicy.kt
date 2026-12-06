package com.qingheng.app.sync

import com.qingheng.app.data.local.entity.TransactionEntity

/**
 * A local delete is final until the user explicitly restores the row.
 *
 * The pull path maps every server `upsert` to `syncDeleted = false`
 * ([BidirectionalSyncClient.serverValue]) and only guards rows that still have
 * unsent local edits. Once the delete push has been acknowledged the row is
 * clean, so a later server upsert for the same event would silently revive a
 * tombstone. Deleting must not be undone by a background sync (AC-38), so the
 * client keeps the tombstone and re-queues the delete against the revision it
 * just observed; the two sides then converge on "deleted" instead of the phone
 * showing the row again.
 */
internal object SyncTombstonePolicy {

    /** True when [previous] is a local tombstone and the incoming change is not a delete. */
    fun localTombstoneWins(previous: TransactionEntity?, action: String): Boolean =
        previous?.syncDeleted == true && action != "delete"

    /**
     * Re-arms the delete against [revision] (the server revision that tried to
     * revive the row). The next push sends `action=delete` with that revision
     * as its base, so the server accepts it instead of conflicting.
     */
    fun reassertDelete(
        previous: TransactionEntity,
        revision: Long,
        nowMs: Long,
        mutationId: String,
    ): TransactionEntity = previous.copy(
        remoteRevision = revision,
        syncDeleted = true,
        syncDirty = true,
        syncModifiedMs = nowMs,
        syncMutationId = mutationId,
    )
}
