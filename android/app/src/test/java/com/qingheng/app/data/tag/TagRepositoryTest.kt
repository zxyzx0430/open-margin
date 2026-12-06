package com.qingheng.app.data.tag

import com.qingheng.app.data.local.dao.TagDao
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

        override suspend fun insert(tag: TagEntity): Long {
            val id = nextId++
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
        assertEquals(setOf(21L to tag.id, 22L to tag.id), dao.links)
        assertEquals(listOf(21L, 22L), dao.dirtyTransactions.sorted())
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
}
