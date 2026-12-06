package com.qingheng.app.data.tag

import androidx.room.withTransaction
import com.qingheng.app.data.local.BookkeepingDatabase
import com.qingheng.app.data.local.entity.TagEntity
import com.qingheng.app.data.local.entity.TransactionTagEntity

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
 * Tag attach/detach/delete against Room.
 *
 * User edits mark the ledger row dirty so the existing mutation queue uploads
 * the new tag set. Pulls use [replaceFromSync], which never marks the row dirty
 * (the server value is the new baseline, not an unsent local edit).
 */
class TagRepository(private val database: BookkeepingDatabase) {
    private val tagDao = database.tagDao()

    suspend fun tagsFor(transactionId: Long): List<String> =
        tagDao.tagsFor(transactionId).map { it.name }

    suspend fun activeTags(): List<TagEntity> = tagDao.active()

    suspend fun transactionIdsForTag(rawName: String): List<Long> =
        tagDao.transactionIdsForTagName(TagNames.normalizeName(rawName))

    /** Replaces the tag set; returns the canonical names actually stored. */
    suspend fun setTags(
        transactionId: Long,
        rawNames: List<String>,
        markDirty: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): List<String> {
        val names = TagNames.normalize(rawNames)
        return database.withTransaction {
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
        database.withTransaction {
            replaceLinks(transactionId, names, markDirty = false, nowMs = nowMs)
        }
    }

    /** Tombstones the tag and detaches it from every ledger row. */
    suspend fun deleteTag(tagId: Long, nowMs: Long = System.currentTimeMillis()) {
        database.withTransaction {
            val affected = tagDao.transactionIdsForTag(tagId)
            tagDao.markDeleted(tagId, nowMs)
            tagDao.unlinkAllForTag(tagId)
            affected.forEach { tagDao.markTransactionDirty(it, nowMs) }
        }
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
