package com.qingheng.app.data.tag

import androidx.room.withTransaction
import com.qingheng.app.data.local.BookkeepingDatabase
import com.qingheng.app.data.local.dao.TagDao
import com.qingheng.app.data.local.dao.TagLinkRow
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.data.local.entity.TagEntity
import com.qingheng.app.data.local.entity.TransactionTagEntity
import kotlinx.coroutines.flow.Flow

/**
 * Pure name rules shared by the editor, the DAO layer and the sync client.
 *
 * These bounds are the same ones the server enforces (`ledger_catalog.py`):
 * 24 characters per tag, 20 tags per transaction. Keeping them in one place
 * means a locally accepted tag can never make a whole sync batch fail.
 */
object TagNames {
    const val MAX_NAME_LENGTH = 24
    const val MAX_TAGS_PER_TRANSACTION = 20

    fun normalizeName(raw: String): String {
        val name = raw.trim().split(Regex("\\s+")).joinToString(" ")
        require(name.isNotEmpty()) { "标签名称不能为空" }
        require(name.length <= MAX_NAME_LENGTH) { "标签名称最多 $MAX_NAME_LENGTH 个字" }
        require(name.none { it.code < 32 }) { "标签名称包含非法字符" }
        return name
    }

    /**
     * Trim, collapse inner whitespace and de-duplicate case-insensitively.
     *
     * `strict` is for user input and throws a readable error. Sync application
     * uses `strict = false`: one malformed tag from a newer server must not
     * wedge the whole pull, so invalid names are skipped and the list is
     * capped instead.
     */
    fun normalize(rawNames: List<String>, strict: Boolean = true): List<String> {
        val names = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for (raw in rawNames) {
            val name = if (strict) {
                normalizeName(raw)
            } else {
                val candidate = raw.trim().split(Regex("\\s+")).joinToString(" ")
                if (candidate.isEmpty() ||
                    candidate.length > MAX_NAME_LENGTH ||
                    candidate.any { it.code < 32 }
                ) {
                    continue
                }
                candidate
            }
            if (!seen.add(name.lowercase())) continue
            if (names.size >= MAX_TAGS_PER_TRANSACTION) {
                if (strict) {
                    throw IllegalArgumentException("一笔交易最多 $MAX_TAGS_PER_TRANSACTION 个标签")
                }
                break
            }
            names += name
        }
        return names
    }

    /** Tag identity is case-insensitive, so comparisons ignore spelling case. */
    fun sameTags(left: List<String>, right: List<String>): Boolean =
        left.map { it.lowercase() }.toSet() == right.map { it.lowercase() }.toSet()
}

/**
 * Runs a tag mutation atomically. Production uses Room's transaction; tests
 * inject a direct runner so the attach/detach/delete rules are unit-testable
 * without an Android database.
 */
internal interface TagTransactionRunner {
    suspend fun <T> run(block: suspend () -> T): T
}

internal object DirectTagTransactionRunner : TagTransactionRunner {
    override suspend fun <T> run(block: suspend () -> T): T = block()
}

private class RoomTagTransactionRunner(
    private val database: BookkeepingDatabase,
) : TagTransactionRunner {
    override suspend fun <T> run(block: suspend () -> T): T =
        database.withTransaction { block() }
}

/**
 * Tag attach/detach/delete against Room.
 *
 * User edits mark the ledger row dirty so the existing mutation queue uploads
 * the new tag set. Pulls use [replaceFromSync], which never marks the row dirty
 * (the server value is the new baseline, not an unsent local edit).
 */
class TagRepository internal constructor(
    private val tagDao: TagDao,
    private val transactionRunner: TagTransactionRunner,
) {
    constructor(database: BookkeepingDatabase) : this(
        tagDao = database.tagDao(),
        transactionRunner = RoomTagTransactionRunner(database),
    )

    fun observeActiveTags(): Flow<List<TagEntity>> = tagDao.observeActive()

    fun observeActiveWithUsage(): Flow<List<TagUsageRow>> = tagDao.observeActiveWithUsage()

    fun observeLinks(): Flow<List<TagLinkRow>> = tagDao.observeLinks()

    fun observeTagsFor(transactionId: Long): Flow<List<TagEntity>> =
        tagDao.observeTagsFor(transactionId)

    suspend fun tagsFor(transactionId: Long): List<String> =
        tagDao.tagsFor(transactionId).map { it.name }

    suspend fun activeTags(): List<TagEntity> = tagDao.active()

    suspend fun usageCount(tagId: Long): Int = tagDao.usageCount(tagId)

    suspend fun transactionIdsForTag(rawName: String): List<Long> =
        tagDao.transactionIdsForTagName(TagNames.normalizeName(rawName))

    /**
     * Creates a tag, or revives the tombstone with the same name. Restoring the
     * old row keeps its device-local id and any stale links harmless, matching
     * what attaching a previously deleted name already does in [ensureTagId].
     */
    suspend fun createTag(rawName: String, nowMs: Long = System.currentTimeMillis()): TagEntity {
        val name = TagNames.normalizeName(rawName)
        return transactionRunner.run {
            val existing = tagDao.findByName(name)
            when {
                existing == null -> {
                    val id = tagDao.insert(
                        TagEntity(name = name, createdAtMs = nowMs, updatedAtMs = nowMs),
                    )
                    TagEntity(id = id, name = name, createdAtMs = nowMs, updatedAtMs = nowMs)
                }
                existing.deletedAtMs != null -> {
                    tagDao.restore(existing.id, nowMs)
                    existing.copy(deletedAtMs = null, updatedAtMs = nowMs)
                }
                else -> throw IllegalArgumentException("标签名称已存在")
            }
        }
    }

    /**
     * Renames a tag in place. The name is tag identity in the sync payload, so
     * every row carrying it is queued for upload with the new name.
     *
     * A tombstoned tag holding the target name is revived and the current links
     * move onto it; this avoids an invisible unique-index conflict after the
     * user deleted a tag with that name earlier.
     */
    suspend fun renameTag(
        tagId: Long,
        rawName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val name = TagNames.normalizeName(rawName)
        return transactionRunner.run {
            val tag = tagDao.findById(tagId)
                ?: throw IllegalArgumentException("标签不存在")
            if (tag.deletedAtMs != null) throw IllegalArgumentException("标签不存在")
            if (tag.name == name) return@run name
            val conflict = tagDao.findByName(name)
            if (conflict != null && conflict.id != tagId) {
                if (conflict.deletedAtMs == null) {
                    throw IllegalArgumentException("标签名称已存在")
                }
                mergeIntoTombstone(sourceId = tagId, targetId = conflict.id, nowMs = nowMs)
                return@run name
            }
            val affected = tagDao.transactionIdsForTag(tagId)
            tagDao.rename(tagId, name, nowMs)
            affected.forEach { tagDao.markTransactionDirty(it, nowMs) }
            name
        }
    }

    /** Replaces the tag set; returns the canonical names actually stored. */
    suspend fun setTags(
        transactionId: Long,
        rawNames: List<String>,
        markDirty: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): List<String> {
        val names = TagNames.normalize(rawNames)
        return transactionRunner.run {
            replaceLinks(transactionId, names, markDirty, nowMs)
            names
        }
    }

    /** Applies the server's tag set without pretending it is a local edit. */
    suspend fun replaceFromSync(
        transactionId: Long,
        rawNames: List<String>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val names = TagNames.normalize(rawNames, strict = false)
        transactionRunner.run {
            replaceLinks(transactionId, names, markDirty = false, nowMs = nowMs)
        }
    }

    /**
     * Restores a full-backup tag catalog and its transaction links.
     *
     * Identity rules mirror normal writes: an existing name wins (including a
     * tombstone, which is revived) and a backup id is reused only when no local
     * tag has claimed it. [transactionIdMap] maps the ledger ids stored in the
     * archive to the ids actually present after restore, so links follow the
     * row even when its original id was taken. Every row that receives a link
     * is marked dirty: restoring a transaction already queues it for upload,
     * and the push payload reads tags at push time, so without this flag a
     * push that wins the race would upload an empty tag set and a later pull
     * would erase the links we just restored.
     */
    suspend fun restoreFromBackup(
        entries: List<TagBackupEntry>,
        links: List<TransactionTagBackupEntry>,
        transactionIdMap: Map<Long, Long>,
    ): TagRestoreResult = transactionRunner.run {
        val nowMs = System.currentTimeMillis()
        val tagIdMap = mutableMapOf<Long, Long>()
        var restoredTags = 0
        for (entry in entries) {
            val name = runCatching { TagNames.normalizeName(entry.name) }.getOrNull()
                ?: continue
            val createdAt = entry.createdAtMs.takeIf { it > 0L } ?: nowMs
            val updatedAt = entry.updatedAtMs.takeIf { it > 0L } ?: nowMs
            val existing = tagDao.findByName(name)
            val localId = when {
                existing != null -> {
                    if (existing.deletedAtMs != null) {
                        tagDao.restore(existing.id, maxOf(updatedAt, nowMs))
                    }
                    existing.id
                }
                entry.id > 0L && tagDao.findById(entry.id) == null ->
                    tagDao.insert(
                        TagEntity(
                            id = entry.id,
                            name = name,
                            colorArgb = entry.colorArgb,
                            createdAtMs = createdAt,
                            updatedAtMs = updatedAt,
                        ),
                    )
                else -> tagDao.insert(
                    TagEntity(
                        name = name,
                        colorArgb = entry.colorArgb,
                        createdAtMs = createdAt,
                        updatedAtMs = updatedAt,
                    ),
                )
            }
            if (entry.id > 0L) tagIdMap[entry.id] = localId
            restoredTags++
        }

        var restoredLinks = 0
        var skippedLinks = 0
        val linkedTransactionIds = linkedSetOf<Long>()
        for (link in links) {
            val transactionId = transactionIdMap[link.transactionId]
            val tagId = tagIdMap[link.tagId]
            if (transactionId == null || tagId == null) {
                skippedLinks++
                continue
            }
            tagDao.link(TransactionTagEntity(transactionId = transactionId, tagId = tagId))
            linkedTransactionIds += transactionId
            restoredLinks++
        }
        linkedTransactionIds.forEach { tagDao.markTransactionDirty(it, nowMs) }
        TagRestoreResult(
            restoredTags = restoredTags,
            restoredLinks = restoredLinks,
            skippedLinks = skippedLinks,
        )
    }

    /** Tombstones the tag and detaches it from every ledger row. */
    suspend fun deleteTag(tagId: Long, nowMs: Long = System.currentTimeMillis()) {
        transactionRunner.run {
            val affected = tagDao.transactionIdsForTag(tagId)
            tagDao.markDeleted(tagId, nowMs)
            tagDao.unlinkAllForTag(tagId)
            affected.forEach { tagDao.markTransactionDirty(it, nowMs) }
        }
    }

    private suspend fun mergeIntoTombstone(sourceId: Long, targetId: Long, nowMs: Long) {
        val affected = tagDao.transactionIdsForTag(sourceId)
        for (transactionId in affected) {
            tagDao.unlink(transactionId, sourceId)
            tagDao.link(TransactionTagEntity(transactionId = transactionId, tagId = targetId))
            tagDao.markTransactionDirty(transactionId, nowMs)
        }
        tagDao.restore(targetId, nowMs)
        tagDao.markDeleted(sourceId, nowMs)
    }

    private suspend fun replaceLinks(
        transactionId: Long,
        names: List<String>,
        markDirty: Boolean,
        nowMs: Long,
    ) {
        val before = tagDao.tagIdsFor(transactionId).toSet()
        val wanted = names.map { ensureTagId(it, nowMs) }.toSet()
        if (before == wanted) return
        for (tagId in before - wanted) tagDao.unlink(transactionId, tagId)
        for (tagId in wanted - before) {
            tagDao.link(TransactionTagEntity(transactionId = transactionId, tagId = tagId))
        }
        if (markDirty) tagDao.markTransactionDirty(transactionId, nowMs)
    }

    private suspend fun ensureTagId(name: String, nowMs: Long): Long {
        val existing = tagDao.findByName(name)
        if (existing != null) {
            if (existing.deletedAtMs != null) tagDao.restore(existing.id, nowMs)
            return existing.id
        }
        return tagDao.insert(TagEntity(name = name, createdAtMs = nowMs, updatedAtMs = nowMs))
    }
}
