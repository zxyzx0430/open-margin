package com.qingheng.app.data.tag

import com.qingheng.app.data.local.dao.TagDao
import com.qingheng.app.data.local.dao.TagLinkIdRow
import com.qingheng.app.data.local.dao.TagLinkRow
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.data.local.entity.TagEntity
import com.qingheng.app.data.local.entity.TransactionTagEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TagRepositoryTest {
    private class FakeTagDao : TagDao {
        val tags = linkedMapOf<Long, TagEntity>()
        val links = mutableSetOf<Pair<Long, Long>>()
        val dirtyTransactions = mutableListOf<Long>()
        private var nextId = 1L

        fun addTag(name: String, deletedAtMs: Long? = null): TagEntity {
            val tag = TagEntity(id = nextId++, name = name, deletedAtMs = deletedAtMs)
            tags[tag.id] = tag
            return tag
        }

        fun link(transactionId: Long, tagId: Long) {
            links += transactionId to tagId
        }

        private fun activeTags(): List<TagEntity> =
            tags.values.filter { it.deletedAtMs == null }.sortedBy { it.name.lowercase() }

        override suspend fun active(): List<TagEntity> = activeTags()

        override fun observeActive(): Flow<List<TagEntity>> = flowOf(activeTags())

        override fun observeActiveWithUsage(): Flow<List<TagUsageRow>> = flowOf(
            activeTags().map { tag ->
                TagUsageRow(
                    id = tag.id,
                    name = tag.name,
                    usageCount = links.count { it.second == tag.id },
                )
            },
        )

        override suspend fun findById(id: Long): TagEntity? = tags[id]

        override suspend fun findByName(name: String): TagEntity? =
            tags.values.firstOrNull { it.name.equals(name, ignoreCase = true) }

        override suspend fun findByKey(key: String): TagEntity? =
            tags.values.firstOrNull { it.key == key }

        override suspend fun countAll(): Int = tags.size

        override suspend fun applyCatalogRow(
            id: Long,
            key: String,
            name: String,
            colorArgb: Long?,
            icon: String,
            deletedAtMs: Long?,
            serverRevision: Long,
            createdBy: String,
            nowMs: Long,
        ) {
            tags[id] = tags.getValue(id).copy(
                key = key,
                name = name,
                colorArgb = colorArgb,
                icon = icon,
                deletedAtMs = deletedAtMs,
                serverRevision = serverRevision,
                pendingSync = false,
                createdBy = createdBy,
                updatedAtMs = nowMs,
            )
        }

        override suspend fun updateIcon(id: Long, icon: String, nowMs: Long) {
            tags[id] = tags.getValue(id).copy(icon = icon, updatedAtMs = nowMs)
        }

        override suspend fun insert(tag: TagEntity): Long {
            val id = if (tag.id > 0L && tags[tag.id] == null) tag.id else nextId++
            nextId = maxOf(nextId, id + 1)
            tags[id] = tag.copy(id = id)
            return id
        }

        override suspend fun restore(id: Long, nowMs: Long) {
            tags[id] = tags.getValue(id).copy(deletedAtMs = null, updatedAtMs = nowMs)
        }

        override suspend fun rename(id: Long, name: String, nowMs: Long) {
            tags[id] = tags.getValue(id).copy(name = name, updatedAtMs = nowMs)
        }

        override suspend fun markDeleted(id: Long, nowMs: Long) {
            tags[id] = tags.getValue(id).copy(deletedAtMs = nowMs, updatedAtMs = nowMs)
        }

        override suspend fun tagsFor(transactionId: Long): List<TagEntity> {
            val ids = links.filter { it.first == transactionId }.map { it.second }.toSet()
            return tags.values.filter { it.id in ids && it.deletedAtMs == null }
                .sortedBy { it.name.lowercase() }
        }

        override fun observeTagsFor(transactionId: Long): Flow<List<TagEntity>> =
            flowOf(emptyList())

        override fun observeLinks(): Flow<List<TagLinkRow>> = flowOf(
            links.mapNotNull { (transactionId, tagId) ->
                tags[tagId]?.takeIf { it.deletedAtMs == null }?.let {
                    TagLinkRow(transactionId = transactionId, name = it.name)
                }
            },
        )

        override suspend fun activeIdLinks(): List<TagLinkIdRow> =
            links.mapNotNull { (transactionId, tagId) ->
                tags[tagId]?.takeIf { it.deletedAtMs == null }?.let {
                    TagLinkIdRow(transactionId = transactionId, tagId = tagId)
                }
            }

        override suspend fun usageCount(tagId: Long): Int =
            links.count { it.second == tagId }.let { if (it == 0) 0 else it }

        override suspend fun tagIdsFor(transactionId: Long): List<Long> =
            links.filter { it.first == transactionId }.map { it.second }

        override suspend fun link(link: TransactionTagEntity) {
            links += link.transactionId to link.tagId
        }

        override suspend fun unlink(transactionId: Long, tagId: Long) {
            links -= transactionId to tagId
        }

        override suspend fun unlinkAllForTag(tagId: Long) {
            links.removeAll { it.second == tagId }
        }

        override suspend fun transactionIdsForTag(tagId: Long): List<Long> =
            links.filter { it.second == tagId }.map { it.first }.distinct().sorted()

        override suspend fun transactionIdsForTagName(name: String): List<Long> {
            val tag = tags.values.firstOrNull {
                it.deletedAtMs == null && it.name.equals(name, ignoreCase = true)
            } ?: return emptyList()
            return transactionIdsForTag(tag.id)
        }

        override suspend fun markTransactionDirty(transactionId: Long, nowMs: Long): Int {
            dirtyTransactions += transactionId
            return 1
        }

        override suspend fun markTransactionsDirtyForCategory(category: String, nowMs: Long): Int = 0
    }

    private fun repository(dao: FakeTagDao) = TagRepository(dao, DirectTagTransactionRunner)

    @Test
    fun setTagsReplacesLinksAndMarksTheRowDirty() = runBlocking {
        val dao = FakeTagDao()
        val repo = repository(dao)

        val stored = repo.setTags(transactionId = 7L, rawNames = listOf("出差", " 报销 ", "出差"))

        assertEquals(listOf("出差", "报销"), stored)
        assertEquals(2, dao.links.size)
        assertEquals(listOf(7L), dao.dirtyTransactions)
        assertEquals(listOf("出差", "报销"), dao.tagsFor(7L).map { it.name }.sorted())
    }

    @Test
    fun deletingATagTombstonesItUnlinksEveryRowAndQueuesThoseRows() = runBlocking {
        val dao = FakeTagDao()
        val tag = dao.addTag("出差")
        dao.link(transactionId = 11L, tagId = tag.id)
        dao.link(transactionId = 12L, tagId = tag.id)
        val repo = repository(dao)

        repo.deleteTag(tag.id)

        assertTrue(dao.tags.getValue(tag.id).deletedAtMs != null)
        assertTrue(dao.links.isEmpty())
        assertEquals(listOf(11L, 12L), dao.dirtyTransactions.sorted())
    }

    @Test
    fun renamingATagKeepsLinksAndQueuesEveryAffectedRow() = runBlocking {
        val dao = FakeTagDao()
        val tag = dao.addTag("出差")
        dao.link(transactionId = 21L, tagId = tag.id)
        dao.link(transactionId = 22L, tagId = tag.id)
        val repo = repository(dao)

        val renamed = repo.renameTag(tag.id, "差旅")

        assertEquals("差旅", renamed)
        assertEquals("差旅", dao.tags.getValue(tag.id).name)
        assertEquals("the catalog key is immutable across a rename", "出差", dao.tags.getValue(tag.id).key)
        assertEquals(setOf(21L to tag.id, 22L to tag.id), dao.links)
        assertEquals(listOf(21L, 22L), dao.dirtyTransactions.sorted())
    }

    @Test
    fun creatingTheOldNameOfARenamedTagIsRejectedInsteadOfHittingTheKeyIndex() = runBlocking {
        val dao = FakeTagDao()
        val tag = dao.addTag("出差")
        val repo = repository(dao)
        repo.renameTag(tag.id, "差旅")

        // `出差` is still this row's immutable key, so inserting a fresh row
        // with key=出差 would violate index_tags_key.
        val failure = runCatching { repo.createTag("出差") }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals("标签名称已存在", failure?.message)
        assertEquals(1, dao.tags.size)
        assertEquals("出差", dao.tags.getValue(tag.id).key)
    }

    @Test
    fun duplicateActiveNameIsRejectedCaseInsensitively() = runBlocking {
        val dao = FakeTagDao()
        dao.addTag("出差")
        val repo = repository(dao)

        val failure = runCatching { repo.createTag("出差") }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals("标签名称已存在", failure?.message)
        assertEquals(1, dao.tags.size)
    }

    @Test
    fun creatingANameHeldByATombstoneRevivesThatRow() = runBlocking {
        val dao = FakeTagDao()
        val old = dao.addTag("出差", deletedAtMs = 1_000L)
        val repo = repository(dao)

        val created = repo.createTag("出差", nowMs = 2_000L)

        assertEquals(old.id, created.id)
        assertEquals(null, dao.tags.getValue(old.id).deletedAtMs)
    }

    @Test
    fun backupRestoreKeepsFreeIdsAndRemapsLinksToTheRestoredRows() = runBlocking {
        val dao = FakeTagDao()
        val repo = repository(dao)

        val result = repo.restoreFromBackup(
            entries = listOf(
                TagBackupEntry(
                    id = 5L,
                    name = "咖啡",
                    colorArgb = 0xFF123456L,
                    createdAtMs = 100L,
                    updatedAtMs = 200L,
                ),
                TagBackupEntry(id = 6L, name = "工作", createdAtMs = 300L, updatedAtMs = 400L),
            ),
            links = listOf(
                TransactionTagBackupEntry(transactionId = 11L, tagId = 5L),
                TransactionTagBackupEntry(transactionId = 11L, tagId = 6L),
                TransactionTagBackupEntry(transactionId = 12L, tagId = 5L),
            ),
            transactionIdMap = mapOf(11L to 101L, 12L to 102L),
        )

        assertEquals(2, result.restoredTags)
        assertEquals(3, result.restoredLinks)
        assertEquals(0, result.skippedLinks)
        assertEquals(setOf(5L, 6L), dao.tags.keys)
        assertEquals(0xFF123456L, dao.tags.getValue(5L).colorArgb)
        assertEquals(100L, dao.tags.getValue(5L).createdAtMs)
        assertEquals(
            setOf(101L to 5L, 101L to 6L, 102L to 5L),
            dao.links,
        )
        // Restored links are local edits from the sync layer's point of view:
        // they must ride the push that the restored transactions already queued.
        assertEquals(listOf(101L, 102L), dao.dirtyTransactions.distinct().sorted())
    }

    @Test
    fun backupRestoreReusesAnExistingNameAndSkipsUnmappedLinks() = runBlocking {
        val dao = FakeTagDao()
        val existing = dao.addTag("咖啡", deletedAtMs = 1_000L)
        val repo = repository(dao)

        val result = repo.restoreFromBackup(
            entries = listOf(TagBackupEntry(id = 5L, name = "咖啡")),
            links = listOf(
                TransactionTagBackupEntry(transactionId = 7L, tagId = 5L),
                TransactionTagBackupEntry(transactionId = 99L, tagId = 5L),
            ),
            transactionIdMap = mapOf(7L to 7L),
        )

        assertEquals(1, result.restoredTags)
        assertEquals(1, result.restoredLinks)
        assertEquals(1, result.skippedLinks)
        assertEquals(listOf(existing.id), dao.tags.keys.toList())
        assertEquals(null, dao.tags.getValue(existing.id).deletedAtMs)
        assertEquals(setOf(7L to existing.id), dao.links)
        assertEquals(listOf(7L), dao.dirtyTransactions.distinct())
    }

    @Test
    fun backupRestoreSkipsANameOccupiedAsAnotherTagsKey() = runBlocking {
        val dao = FakeTagDao()
        val tag = dao.addTag("出差")
        val repo = repository(dao)
        repo.renameTag(tag.id, "差旅")

        val result = repo.restoreFromBackup(
            entries = listOf(TagBackupEntry(id = 5L, name = "出差")),
            links = listOf(TransactionTagBackupEntry(transactionId = 7L, tagId = 5L)),
            transactionIdMap = mapOf(7L to 7L),
        )

        assertEquals(0, result.restoredTags)
        assertEquals(0, result.restoredLinks)
        assertEquals(1, result.skippedLinks)
        assertEquals(1, dao.tags.size)
    }

    @Test
    fun attachingTheOldNameOfARenamedTagResolvesToTheSameIdentity() = runBlocking {
        val dao = FakeTagDao()
        val tag = dao.addTag("出差")
        val repo = repository(dao)
        repo.renameTag(tag.id, "差旅")

        // `出差` is the immutable key, so the alias resolves to the renamed
        // row instead of inserting a colliding duplicate. setTags returns the
        // names the caller asked for; the stored link points at the row whose
        // current display name is `差旅`.
        val stored = repo.setTags(transactionId = 7L, rawNames = listOf("出差"))

        assertEquals(listOf("出差"), stored)
        assertEquals(listOf("差旅"), dao.tagsFor(7L).map { it.name })
        assertEquals(setOf(7L to tag.id), dao.links)
        assertEquals(1, dao.tags.size)
    }

    @Test
    fun catalogSnapshotAdoptsByKeyAndIsRevisionGuarded() = runBlocking {
        val dao = FakeTagDao()
        val repo = repository(dao)

        val first = repo.applyCatalog(
            listOf(TagCatalogRow(key = "coffee", name = "咖啡", colorArgb = 1L, revision = 1)),
        )
        assertEquals(1, first.adopted)
        val tag = dao.tags.values.single()
        assertEquals("coffee", tag.key)
        assertEquals("咖啡", tag.name)
        assertEquals(1L, tag.serverRevision)

        val replay = repo.applyCatalog(
            listOf(TagCatalogRow(key = "coffee", name = "咖啡", revision = 1)),
        )
        assertEquals(1, replay.ignored)

        val renamed = repo.applyCatalog(
            listOf(TagCatalogRow(key = "coffee", name = "咖啡豆", revision = 2)),
        )
        assertEquals(1, renamed.updated)
        val updated = dao.tags.getValue(tag.id)
        assertEquals("coffee", updated.key)
        assertEquals("咖啡豆", updated.name)
        assertEquals(2L, updated.serverRevision)
    }

    @Test
    fun catalogTombstoneUnlinksRowsWithoutDirtyingTheLedger() = runBlocking {
        val dao = FakeTagDao()
        val tag = dao.addTag("咖啡")
        dao.tags[tag.id] = tag.copy(key = "coffee")
        dao.link(transactionId = 7L, tagId = tag.id)
        val repo = repository(dao)

        val result = repo.applyCatalog(
            listOf(
                TagCatalogRow(
                    key = "coffee",
                    name = "咖啡",
                    deletedAtMs = 1_234L,
                    revision = 2,
                ),
            ),
        )

        assertEquals(1, result.tombstones)
        assertTrue(dao.tags.getValue(tag.id).deletedAtMs != null)
        assertTrue(dao.links.isEmpty())
        assertTrue(
            "the server already unlinked this row; it is not a local edit",
            dao.dirtyTransactions.isEmpty(),
        )
    }

    @Test
    fun keyedTagRefsReuseTheImmutableKeyAcrossANameChange() = runBlocking {
        val dao = FakeTagDao()
        val tag = dao.addTag("咖啡")
        val repo = repository(dao)

        val names = repo.replaceRefsFromSync(
            transactionId = 7L,
            refs = listOf(
                TagRef(key = "咖啡", name = "咖啡豆"),
                TagRef(key = "", name = "工作"),
            ),
        )

        // Resolved in ref order: the existing row first, then the implicit one.
        assertEquals(listOf("咖啡", "工作"), names)
        assertTrue(dao.links.contains(7L to tag.id))
        assertEquals("the key finds the same row; the catalog owns renames", "咖啡", dao.tags.getValue(tag.id).name)
        val implicit = dao.tags.values.first { it.name == "工作" }
        assertEquals("工作", implicit.key)
        assertEquals("transaction", implicit.createdBy)
        assertTrue(dao.dirtyTransactions.isEmpty())
    }

    @Test
    fun builtInTagsAreSeededOnceAndOnlyIntoAClosedEmptyTable() = runBlocking {
        val dao = FakeTagDao()
        val repo = repository(dao)

        assertTrue(repo.seedBuiltInTagsIfEmpty(nowMs = 1_000L))
        assertEquals(TagPresets.BUILT_INS.size, dao.tags.size)
        for (preset in TagPresets.BUILT_INS) {
            val seeded = dao.tags.values.first { it.name == preset.name }
            assertEquals(preset.iconKey, seeded.icon)
            assertEquals("a seeded tag is a normal catalog identity", preset.name, seeded.key)
            assertEquals(1_000L, seeded.updatedAtMs)
        }

        // The marker lives outside the repository; even without it, a second
        // call must not duplicate or re-add anything to a non-empty table.
        assertTrue(!repo.seedBuiltInTagsIfEmpty(nowMs = 2_000L))
        assertEquals(TagPresets.BUILT_INS.size, dao.tags.size)

        // Tombstones count as "the user already had tags": deleting every tag
        // must never resurrect the preset set.
        val tombstoned = FakeTagDao()
        tombstoned.addTag("出差", deletedAtMs = 1L)
        assertTrue(!repository(tombstoned).seedBuiltInTagsIfEmpty(nowMs = 2_000L))
    }

    @Test
    fun syncedTagRefIconUpdatesTheRowButAnEmptyIconKeepsIt() = runBlocking {
        val dao = FakeTagDao()
        val tag = dao.addTag("咖啡")
        dao.tags[tag.id] = tag.copy(key = "coffee", icon = "cafe")
        val repo = repository(dao)

        repo.replaceRefsFromSync(
            transactionId = 7L,
            refs = listOf(
                // An old peer sends no icon; the local icon must survive.
                TagRef(key = "coffee", name = "咖啡", icon = ""),
                TagRef(key = "gift", name = "礼物", icon = "gift"),
            ),
        )

        assertEquals("cafe", dao.tags.getValue(tag.id).icon)
        val implicit = dao.tags.values.first { it.name == "礼物" }
        assertEquals("gift", implicit.icon)
    }

    @Test
    fun catalogSnapshotKeepsTheLocalIconWhenTheServerOmitsIt() = runBlocking {
        val dao = FakeTagDao()
        val repo = repository(dao)
        repo.applyCatalog(
            listOf(TagCatalogRow(key = "coffee", name = "咖啡", icon = "cafe", revision = 1)),
        )
        val tag = dao.tags.values.single()
        assertEquals("cafe", tag.icon)

        repo.applyCatalog(
            listOf(TagCatalogRow(key = "coffee", name = "咖啡豆", icon = "", revision = 2)),
        )
        assertEquals(
            "an old server row without icon must not erase the local icon",
            "cafe",
            dao.tags.getValue(tag.id).icon,
        )

        repo.applyCatalog(
            listOf(TagCatalogRow(key = "coffee", name = "咖啡豆", icon = "gift", revision = 3)),
        )
        assertEquals("gift", dao.tags.getValue(tag.id).icon)
    }
}
