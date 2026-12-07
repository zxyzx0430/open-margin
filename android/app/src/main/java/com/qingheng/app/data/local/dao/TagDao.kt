package com.qingheng.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.qingheng.app.data.local.entity.TagEntity
import com.qingheng.app.data.local.entity.TransactionTagEntity
import kotlinx.coroutines.flow.Flow

/**
 * One active tag plus the numbers the entry tag row needs:
 * how many live ledger rows carry it and when it was last used.
 *
 * [lastUsedAtMs] is the newest linked transaction timestamp, not the tag's own
 * updatedAtMs (a rename would otherwise look like fresh usage). Zero means the
 * tag has never been attached to a live row.
 */
data class TagUsageRow(
    val id: Long,
    val name: String,
    val icon: String = "",
    val usageCount: Int,
    val lastUsedAtMs: Long = 0L,
)

/** One active transaction-tag link, flattened for UI-side filtering and summaries. */
data class TagLinkRow(
    val transactionId: Long,
    val name: String,
)

/** One active transaction-tag link by id, used by the full backup payload. */
data class TagLinkIdRow(
    val transactionId: Long,
    val tagId: Long,
)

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

    @Query("SELECT * FROM tags WHERE deletedAtMs IS NULL ORDER BY name COLLATE NOCASE")
    fun observeActive(): Flow<List<TagEntity>>

    /**
     * Active tags with their live usage count and newest live transaction
     * timestamp. The manager uses the same query that backs the picker, so the
     * "N transactions" subtitle cannot drift from the actual link table.
     * Tombstoned ledger rows are not counted: deleting a transaction keeps its
     * links, but the user no longer sees that row.
     */
    @Query(
        """SELECT t.id AS id, t.name AS name, t.icon AS icon,
                  COUNT(DISTINCT tr.id) AS usageCount,
                  COALESCE(MAX(tr.timestamp), 0) AS lastUsedAtMs
           FROM tags t
           LEFT JOIN transaction_tags tt ON tt.tagId = t.id
           LEFT JOIN transactions tr ON tr.id = tt.transactionId AND tr.syncDeleted = 0
           WHERE t.deletedAtMs IS NULL
           GROUP BY t.id, t.name, t.icon
           ORDER BY t.name COLLATE NOCASE""",
    )
    fun observeActiveWithUsage(): Flow<List<TagUsageRow>>

    @Query("SELECT * FROM tags WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): TagEntity?

    /** Includes tombstones: preset seeding only runs when the whole table is empty. */
    @Query("SELECT COUNT(*) FROM tags")
    suspend fun countAll(): Int

    @Query("SELECT * FROM tags WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun findByName(name: String): TagEntity?

    /** Catalog identity lookup; a rename never changes this key. */
    @Query("SELECT * FROM tags WHERE `key` = :key LIMIT 1")
    suspend fun findByKey(key: String): TagEntity?

    @Insert
    suspend fun insert(tag: TagEntity): Long

    /**
     * Applies one server catalog row. Used only by the catalog snapshot: it
     * never marks any ledger row dirty because the server row is the new
     * baseline, not a local edit.
     */
    @Query(
        """UPDATE tags
           SET `key` = :key, name = :name, colorArgb = :colorArgb, icon = :icon,
               deletedAtMs = :deletedAtMs, serverRevision = :serverRevision,
               pendingSync = 0, createdBy = :createdBy, updatedAtMs = :nowMs
           WHERE id = :id""",
    )
    suspend fun applyCatalogRow(
        id: Long,
        key: String,
        name: String,
        colorArgb: Long?,
        icon: String,
        deletedAtMs: Long?,
        serverRevision: Long,
        createdBy: String,
        nowMs: Long,
    )

    /** Applies an icon that arrived with a transaction's `tag_refs`. */
    @Query("UPDATE tags SET icon = :icon, updatedAtMs = :nowMs WHERE id = :id")
    suspend fun updateIcon(id: Long, icon: String, nowMs: Long)

    @Query("UPDATE tags SET deletedAtMs = NULL, updatedAtMs = :nowMs WHERE id = :id")
    suspend fun restore(id: Long, nowMs: Long)

    // `key` is immutable catalog identity: a rename only changes the display
    // name, so a later snapshot can still find this row by its creation key.
    // The key namespace stays occupied, which is why createTag() rejects a
    // name that matches another row's key instead of letting index_tags_key
    // fail mid-insert.
    @Query("UPDATE tags SET name = :name, updatedAtMs = :nowMs WHERE id = :id")
    suspend fun rename(id: Long, name: String, nowMs: Long)

    @Query("UPDATE tags SET deletedAtMs = :nowMs, updatedAtMs = :nowMs WHERE id = :id")
    suspend fun markDeleted(id: Long, nowMs: Long)

    @Query(
        """SELECT t.* FROM tags t
           INNER JOIN transaction_tags tt ON tt.tagId = t.id
           WHERE tt.transactionId = :transactionId AND t.deletedAtMs IS NULL
           ORDER BY t.name COLLATE NOCASE""",
    )
    suspend fun tagsFor(transactionId: Long): List<TagEntity>

    @Query(
        """SELECT t.* FROM tags t
           INNER JOIN transaction_tags tt ON tt.tagId = t.id
           WHERE tt.transactionId = :transactionId AND t.deletedAtMs IS NULL
           ORDER BY t.name COLLATE NOCASE""",
    )
    fun observeTagsFor(transactionId: Long): Flow<List<TagEntity>>

    /**
     * Every active link with its tag name. The ledger needs the whole relation
     * to filter rows by tag; a per-row query would be N+1 inside a Flow.
     */
    @Query(
        """SELECT tt.transactionId AS transactionId, t.name AS name
           FROM transaction_tags tt
           INNER JOIN tags t ON t.id = tt.tagId
           WHERE t.deletedAtMs IS NULL
           ORDER BY t.name COLLATE NOCASE""",
    )
    fun observeLinks(): Flow<List<TagLinkRow>>

    /**
     * Every live link by id. The backup exporter filters this down to the
     * transactions it actually wrote, so a tombstoned ledger row never leaks
     * a dangling association into the archive.
     */
    @Query(
        """SELECT tt.transactionId AS transactionId, tt.tagId AS tagId
           FROM transaction_tags tt
           INNER JOIN tags t ON t.id = tt.tagId
           WHERE t.deletedAtMs IS NULL
           ORDER BY tt.transactionId, tt.tagId""",
    )
    suspend fun activeIdLinks(): List<TagLinkIdRow>

    @Query(
        """SELECT COUNT(DISTINCT tt.transactionId) FROM transaction_tags tt
           INNER JOIN transactions tr ON tr.id = tt.transactionId
           WHERE tt.tagId = :tagId AND tr.syncDeleted = 0""",
    )
    suspend fun usageCount(tagId: Long): Int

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
