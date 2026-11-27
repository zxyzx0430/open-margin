package com.bookkeeping.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.bookkeeping.app.data.local.entity.SubscriptionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SubscriptionDao {

    @Query(
        """
        SELECT * FROM subscriptions
        WHERE deletedAtMs IS NULL AND active = 1
        ORDER BY nextDueMs ASC, id ASC
        """,
    )
    fun observeActive(): Flow<List<SubscriptionEntity>>

    @Query(
        """
        SELECT * FROM subscriptions
        WHERE deletedAtMs IS NULL
        ORDER BY active DESC, nextDueMs ASC, id ASC
        """,
    )
    fun observeAllNonDeleted(): Flow<List<SubscriptionEntity>>

    @Query(
        """
        SELECT * FROM subscriptions
        WHERE deletedAtMs IS NULL
        ORDER BY active DESC, nextDueMs ASC, id ASC
        """,
    )
    suspend fun getAllNonDeleted(): List<SubscriptionEntity>

    @Query(
        """
        SELECT * FROM subscriptions
        WHERE deletedAtMs IS NULL AND active = 1
        ORDER BY nextDueMs ASC, id ASC
        """,
    )
    suspend fun getActiveNonDeleted(): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE dirty = 1 AND syncConflict IS NULL ORDER BY updatedAtMs ASC, id ASC")
    suspend fun getDirty(): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE dirty = 1 AND syncConflict IS NOT NULL ORDER BY id")
    fun observeSyncConflicts(): Flow<List<SubscriptionEntity>>

    @Query("UPDATE subscriptions SET serverRevision=NULL, syncConflict=NULL, restoreOnSync=0")
    suspend fun resetServerRevisionsAfterRestore()

    @Query("SELECT COUNT(*) FROM subscriptions WHERE dirty = 1")
    suspend fun dirtyCount(): Int

    @Query("SELECT COUNT(*) FROM subscriptions WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>

    @Query("SELECT * FROM subscriptions WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): SubscriptionEntity?

    @Query("SELECT * FROM subscriptions WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun getBySyncUuid(syncUuid: String): SubscriptionEntity?

    @Query("SELECT * FROM subscriptions WHERE wallosId = :wallosId LIMIT 1")
    suspend fun getByWallosId(wallosId: Long): SubscriptionEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(subscription: SubscriptionEntity): Long

    @Update
    suspend fun update(subscription: SubscriptionEntity)

    @Transaction
    suspend fun upsert(subscription: SubscriptionEntity): Long {
        val existing = when {
            subscription.id > 0L -> getById(subscription.id) ?: getBySyncUuid(subscription.syncUuid)
            else -> getBySyncUuid(subscription.syncUuid)
        }
        return if (existing == null) {
            insert(subscription.copy(id = 0L))
        } else {
            update(subscription.copy(id = existing.id))
            existing.id
        }
    }

    @Query(
        """
        UPDATE subscriptions
        SET deletedAtMs = :deletedAtMs, updatedAtMs = :updatedAtMs, dirty = 1
        WHERE id = :id
        """,
    )
    suspend fun softDelete(id: Long, deletedAtMs: Long, updatedAtMs: Long = deletedAtMs)

    @Transaction
    suspend fun acknowledge(sent: SubscriptionEntity, wallosId: Long?, revision: Long?) {
        val current = getBySyncUuid(sent.syncUuid) ?: return
        if (current == sent) {
            update(current.copy(wallosId = wallosId ?: current.wallosId, serverRevision = revision,
                dirty = false, syncConflict = null, restoreOnSync = false))
        }
    }

    @Transaction
    suspend fun holdConflict(sent: SubscriptionEntity, preview: String) {
        val current = getBySyncUuid(sent.syncUuid) ?: return
        if (current == sent) update(current.copy(syncConflict = preview))
    }

    @Transaction
    suspend fun mergeRemote(remote: SubscriptionEntity) {
        val current = getBySyncUuid(remote.syncUuid) ?: if (remote.serverRevision == null) {
            remote.wallosId?.let { getByWallosId(it) }
        } else null
        if (current?.dirty == true || (current == null && remote.deletedAtMs != null)) return
        if (current?.serverRevision != null && remote.serverRevision != null &&
            remote.serverRevision < current.serverRevision) return
        if (current == null) insert(remote) else update(remote.copy(id = current.id))
    }

    @Transaction
    suspend fun resolveConflict(reviewed: SubscriptionEntity, resolved: SubscriptionEntity): Boolean {
        val current = getById(reviewed.id) ?: return false
        if (current != reviewed || current.syncConflict == null) return false
        update(resolved)
        return true
    }
}
