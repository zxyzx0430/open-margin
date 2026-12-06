package com.qingheng.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.qingheng.app.data.local.entity.TagEntity
import com.qingheng.app.data.local.entity.TransactionTagEntity

/**
 * Tag storage. Tag identity is the normalized name; ids stay device-local.
 *
 * Marking a ledger row dirty lives here (instead of in the tag table) because a
 * tag edit is an edit of that ledger row from the sync layer's point of view:
 * `syncDirty` makes the existing push queue pick it up, `syncMutationId` is
 * cleared so the next payload is a fresh mutation, and money columns are never
 * touched.
 */
@Dao
interface TagDao {

    @Query("SELECT * FROM tags WHERE deletedAtMs IS NULL ORDER BY name COLLATE NOCASE")
    suspend fun active(): List<TagEntity>

    @Query("SELECT * FROM tags WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun findByName(name: String): TagEntity?

    @Insert
    suspend fun insert(tag: TagEntity): Long

    @Query("UPDATE tags SET deletedAtMs = NULL, updatedAtMs = :nowMs WHERE id = :id")
    suspend fun restore(id: Long, nowMs: Long)

    @Query("UPDATE tags SET deletedAtMs = :nowMs, updatedAtMs = :nowMs WHERE id = :id")
    suspend fun markDeleted(id: Long, nowMs: Long)

    @Query(
        """SELECT t.* FROM tags t
           INNER JOIN transaction_tags tt ON tt.tagId = t.id
           WHERE tt.transactionId = :transactionId AND t.deletedAtMs IS NULL
           ORDER BY t.name COLLATE NOCASE""",
    )
    suspend fun tagsFor(transactionId: Long): List<TagEntity>

    @Query("SELECT tagId FROM transaction_tags WHERE transactionId = :transactionId")
    suspend fun tagIdsFor(transactionId: Long): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun link(link: TransactionTagEntity)

    @Query("DELETE FROM transaction_tags WHERE transactionId = :transactionId AND tagId = :tagId")
    suspend fun unlink(transactionId: Long, tagId: Long)

    @Query("DELETE FROM transaction_tags WHERE tagId = :tagId")
    suspend fun unlinkAllForTag(tagId: Long)

    @Query("SELECT DISTINCT transactionId FROM transaction_tags WHERE tagId = :tagId")
    suspend fun transactionIdsForTag(tagId: Long): List<Long>

    @Query(
        """SELECT DISTINCT tt.transactionId FROM transaction_tags tt
           INNER JOIN tags t ON t.id = tt.tagId
           WHERE t.name = :name COLLATE NOCASE AND t.deletedAtMs IS NULL""",
    )
    suspend fun transactionIdsForTagName(name: String): List<Long>

    @Query(
        """UPDATE transactions
           SET syncDirty = 1, syncModifiedMs = :nowMs, syncMutationId = NULL
           WHERE id = :transactionId AND syncDeleted = 0""",
    )
    suspend fun markTransactionDirty(transactionId: Long, nowMs: Long): Int

    /**
     * Queues every ledger row of one category after a local hierarchy edit.
     *
     * Category parent changes travel piggybacked on transaction payloads, so a
     * re-parented category with no other edits would otherwise never reach the
     * server. This only flips sync bookkeeping; money columns are untouched.
     */
    @Query(
        """UPDATE transactions
           SET syncDirty = 1, syncModifiedMs = :nowMs, syncMutationId = NULL
           WHERE category = :category AND syncDeleted = 0""",
    )
    suspend fun markTransactionsDirtyForCategory(category: String, nowMs: Long): Int
}
