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
 * One `tag_refs` entry from a transaction payload. [key] is the immutable
 * catalog identity; [name] is the current display name. An old server omits
 * the whole array, which means "fall back to `tags` names".
 */
data class TagRef(
    val key: String,
    val name: String,
    /** Empty when the peer predates tag icons; local value is then kept. */
    val icon: String = "",
)

/** One tag row from `GET /api/v2/sync/catalog`; already JSON-decoded. */
data class TagCatalogRow(
    val key: String,
    val name: String,
    val colorArgb: Long? = null,
    val icon: String = "",
    val deletedAtMs: Long? = null,
    val revision: Long = 0L,
    val createdBy: String? = null,
)

data class TagCatalogApplyResult(
    val adopted: Int = 0,
    val updated: Int = 0,
    val ignored: Int = 0,
    val tombstones: Int = 0,
)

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

    /** Full entities for the push payload: the wire also carries immutable keys. */
    suspend fun tagEntitiesFor(transactionId: Long): List<TagEntity> =
        tagDao.tagsFor(transactionId)

    suspend fun activeTags(): List<TagEntity> = tagDao.active()

    /**
     * Writes the six built-in tags once, and only when the tag table — including
     * tombstones — is completely empty. The caller owns the persistent
     * "already seeded" marker so deleting every tag later never brings them
     * back. Runs atomically so a crash cannot leave a half-seeded table.
     */
    suspend fun seedBuiltInTagsIfEmpty(nowMs: Long = System.currentTimeMillis()): Boolean =
        transactionRunner.run {
            if (tagDao.countAll() > 0) return@run false
            for (preset in TagPresets.BUILT_INS) {
                tagDao.insert(
                    TagEntity(
                        name = preset.name,
                        key = preset.name,
                        icon = preset.iconKey,
                        createdAtMs = nowMs,
                        updatedAtMs = nowMs,
                    ),
                )
            }
            true
        }

    suspend fun usageCount(tagId: Long): Int = tagDao.usageCount(tagId)

    suspend fun transactionIdsForTag(rawName: String): List<Long> =
        tagDao.transactionIdsForTagName(TagNames.normalizeName(rawName))

    /**
     * Creates a tag, or revives the tombstone with the same name. Restoring the
     * old row keeps its device-local id and any stale links harmless, matching
     * what attaching a previously deleted name already does in [ensureTagId].
     */
    suspend fun createTag(
        rawName: String,
        icon: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): TagEntity {
        val name = TagNames.normalizeName(rawName)
        val iconKey = icon.trim()
        return transactionRunner.run {
            val existing = tagDao.findByName(name)
            when {
                existing == null -> {
                    // Keys are a permanent namespace (plan §5): a renamed tag
                    // keeps its creation key, so a new tag with that name would
                    // collide on index_tags_key and split the server identity.
                    // Explicit creation is rejected instead of crashing on the
                    // insert.
                    if (tagDao.findByKey(name) != null) {
                        throw IllegalArgumentException("标签名称已存在")
                    }
                    val id = tagDao.insert(
                        TagEntity(
                            name = name,
                            icon = iconKey,
                            createdAtMs = nowMs,
                            updatedAtMs = nowMs,
                        ),
                    )
                    TagEntity(id = id, name = name, icon = iconKey, createdAtMs = nowMs, updatedAtMs = nowMs)
                }
                existing.deletedAtMs != null -> {
                    tagDao.restore(existing.id, nowMs)
                    if (iconKey.isNotEmpty()) tagDao.updateIcon(existing.id, iconKey, nowMs)
                    existing.copy(
                        deletedAtMs = null,
                        icon = iconKey.ifEmpty { existing.icon },
                        updatedAtMs = nowMs,
                    )
                }
                else -> throw IllegalArgumentException("标签名称已存在")
            }
        }
    }

    /**
     * Renames a tag in place. The immutable key is the catalog identity; the
     * name is only its display value, so every row carrying the tag is queued
     * for upload with the new name while the key stays put.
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
     * Applies the keyed tag set (`tag_refs`) from a newer server.
     *
     * Keys are preferred over names so a rename on another device keeps the
     * same local row. A server key this device has never seen is inserted as
     * an implicit tag (`createdBy = "transaction"`) with no revision; the
     * catalog snapshot fills it in later. Tombstoned rows are never revived
     * from a stale transaction record.
     *
     * Returns the canonical names now linked, so callers can compare payloads.
     */
    suspend fun replaceRefsFromSync(
        transactionId: Long,
        refs: List<TagRef>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<String> = transactionRunner.run {
        val resolved = mutableListOf<TagEntity>()
        val seenNames = mutableSetOf<String>()
        val seenKeys = mutableSetOf<String>()
        for (ref in refs) {
            if (resolved.size >= TagNames.MAX_TAGS_PER_TRANSACTION) break
            val name = runCatching { TagNames.normalizeName(ref.name) }.getOrNull() ?: continue
            val key = ref.key.trim().ifEmpty { name }
            val icon = ref.icon.trim()
            if (!seenNames.add(name.lowercase())) continue
            if (!seenKeys.add(key)) continue
            val byKey = tagDao.findByKey(key)
            val tag = byKey ?: tagDao.findByName(name)
            if (tag != null) {
                if (tag.deletedAtMs != null) continue
                if (icon.isNotEmpty() && icon != tag.icon) {
                    tagDao.updateIcon(tag.id, icon, nowMs)
                }
                resolved += if (icon.isNotEmpty()) tag.copy(icon = icon) else tag
            } else {
                val id = tagDao.insert(
                    TagEntity(
                        name = name,
                        key = key,
                        icon = icon,
                        createdAtMs = nowMs,
                        updatedAtMs = nowMs,
                        createdBy = "transaction",
                    ),
                )
                resolved += TagEntity(
                    id = id,
                    name = name,
                    key = key,
                    icon = icon,
                    createdAtMs = nowMs,
                    updatedAtMs = nowMs,
                    createdBy = "transaction",
                )
            }
        }
        val before = tagDao.tagIdsFor(transactionId).toSet()
        val wanted = resolved.map { it.id }.toSet()
        if (before != wanted) {
            for (tagId in before - wanted) tagDao.unlink(transactionId, tagId)
            for (tagId in wanted - before) {
                tagDao.link(TransactionTagEntity(transactionId = transactionId, tagId = tagId))
            }
        }
        resolved.map { it.name }
    }

    /**
     * Applies the tag half of a catalog snapshot, keyed by the immutable
     * `key`. Revision is the merge guard: a row is only applied when the
     * server revision is newer than the one last stored, so re-applying the
     * same snapshot is a no-op and an old snapshot cannot roll a rename back.
     *
     * A tombstone removes the local links without marking any ledger row
     * dirty: the server already unlinked them, and the next transaction pull
     * carries the same empty tag set.
     */
    suspend fun applyCatalog(
        rows: List<TagCatalogRow>,
        nowMs: Long = System.currentTimeMillis(),
    ): TagCatalogApplyResult = transactionRunner.run {
        var adopted = 0
        var updated = 0
        var ignored = 0
        var tombstones = 0
        for (row in rows) {
            val key = row.key.trim()
            if (key.isEmpty()) {
                ignored++
                continue
            }
            val local = tagDao.findByKey(key)
            if (local == null) {
                if (row.deletedAtMs != null) {
                    ignored++
                    continue
                }
                val name = runCatching { TagNames.normalizeName(row.name) }.getOrNull()
                if (name == null) {
                    ignored++
                    continue
                }
                // A same-named row with a different key is the legacy
                // name-identity case; phase 3's alias map resolves it. Do not
                // merge two identities behind the user's back.
                if (tagDao.findByName(name) != null) {
                    ignored++
                    continue
                }
                tagDao.insert(
                    TagEntity(
                        name = name,
                        key = key,
                        colorArgb = row.colorArgb,
                        icon = row.icon.trim(),
                        createdAtMs = nowMs,
                        updatedAtMs = nowMs,
                        serverRevision = row.revision,
                        pendingSync = false,
                        createdBy = row.createdBy?.takeIf { it.isNotBlank() } ?: "unknown",
                    ),
                )
                adopted++
                continue
            }
            if (row.revision <= local.serverRevision) {
                ignored++
                continue
            }
            if (row.deletedAtMs != null) {
                tagDao.applyCatalogRow(
                    id = local.id,
                    key = key,
                    name = local.name,
                    colorArgb = local.colorArgb,
                    icon = local.icon,
                    deletedAtMs = row.deletedAtMs,
                    serverRevision = row.revision,
                    createdBy = row.createdBy?.takeIf { it.isNotBlank() } ?: local.createdBy,
                    nowMs = nowMs,
                )
                tagDao.unlinkAllForTag(local.id)
                tombstones++
                continue
            }
            val candidate = runCatching { TagNames.normalizeName(row.name) }.getOrNull()
            val conflict = candidate?.let { tagDao.findByName(it) }
            val name = if (candidate == null || (conflict != null && conflict.id != local.id)) {
                local.name
            } else {
                candidate
            }
            tagDao.applyCatalogRow(
                id = local.id,
                key = key,
                name = name,
                colorArgb = row.colorArgb ?: local.colorArgb,
                icon = row.icon.trim().ifEmpty { local.icon },
                deletedAtMs = null,
                serverRevision = row.revision,
                createdBy = row.createdBy?.takeIf { it.isNotBlank() } ?: local.createdBy,
                nowMs = nowMs,
            )
            updated++
        }
        TagCatalogApplyResult(
            adopted = adopted,
            updated = updated,
            ignored = ignored,
            tombstones = tombstones,
        )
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
            if (existing == null && tagDao.findByKey(name) != null) {
                // The backup name is occupied as another tag's immutable key
                // (that tag was renamed, so its display name differs). Keying
                // a restore by it would merge two identities; skip the entry
                // and report its links as skipped instead of failing the
                // whole restore on index_tags_key.
                continue
            }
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
    ) = tagDao.replaceLinksForTransaction(transactionId, names, markDirty, nowMs)
}

/**
 * Replaces one ledger row's tag links. The caller owns the transaction, so the
 * editor can write the ledger row and its tags atomically.
 *
 * Shared by [TagRepository.setTags] and `TransactionRepository.updateWithTags`
 * so there is exactly one implementation of the attach/detach rules.
 */
internal suspend fun TagDao.replaceLinksForTransaction(
    transactionId: Long,
    names: List<String>,
    markDirty: Boolean,
    nowMs: Long,
) {
    val before = tagIdsFor(transactionId).toSet()
    val wanted = names.map { ensureTagId(it, nowMs) }.toSet()
    if (before == wanted) return
    for (tagId in before - wanted) unlink(transactionId, tagId)
    for (tagId in wanted - before) {
        link(TransactionTagEntity(transactionId = transactionId, tagId = tagId))
    }
    if (markDirty) markTransactionDirty(transactionId, nowMs)
}

internal suspend fun TagDao.ensureTagId(name: String, nowMs: Long): Long {
    // The old name of a renamed tag is still its immutable key; resolving
    // it to the same row matches the server alias rule and avoids a
    // PRIMARY KEY collision on index_tags_key when the name is re-attached.
    val existing = findByName(name) ?: findByKey(name)
    if (existing != null) {
        if (existing.deletedAtMs != null) restore(existing.id, nowMs)
        return existing.id
    }
    return insert(TagEntity(name = name, createdAtMs = nowMs, updatedAtMs = nowMs))
}
