package com.qingheng.app.data.repository

import com.qingheng.app.data.local.dao.TagDao
import com.qingheng.app.data.local.dao.TagLinkIdRow
import com.qingheng.app.data.local.dao.TagLinkRow
import com.qingheng.app.data.local.dao.TagUsageRow
import com.qingheng.app.data.local.entity.TagEntity
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionTagEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Covers the atomic edit core behind `TransactionRepository.updateWithTags`.
 *
 * `updateWithTags` itself cannot be constructed in a JVM test: its constructor
 * takes `Context`, `SettingsPreferences` and the Room database, and this module
 * has no mocking framework. Everything that decides correctness lives in
 * [LedgerTagWrite] plus the injected [LedgerTransactionRunner], so the test
 * drives those two with fake DAOs and a runner that reproduces Room's
 * all-or-nothing semantics (snapshot before, restore on throw).
 *
 * The only production concern not exercised here is the enqueue call inside
 * `requestSyncAfterCommit` (WorkManager + SharedPreferences); the "exactly
 * once, only after commit" contract is asserted on the `afterCommit` seam it
 * wraps.
 */
class TransactionRepositoryTest {

    /** Snapshot/restore runner: stands in for Room's rollback in pure JVM tests. */
    private class RollbackRunner(
        private val snapshots: MutableList<() -> Unit> = mutableListOf(),
        private val restores: MutableList<() -> Unit> = mutableListOf(),
    ) : LedgerTransactionRunner {
        var committed = 0
        var rolledBack = 0

        fun track(snapshot: () -> Unit, restore: () -> Unit) {
            snapshots += snapshot
            restores += restore
        }

        override suspend fun <T> run(block: suspend () -> T): T {
            snapshots.forEach { it() }
            return try {
                block().also { committed++ }
            } catch (failure: Throwable) {
                restores.forEach { it() }
                rolledBack++
                throw failure
            }
        }
    }

    private class FakeTagDao : TagDao {
        val tags = linkedMapOf<Long, TagEntity>()
        val links = mutableSetOf<Pair<Long, Long>>()
        val dirtyTransactions = mutableListOf<Long>()
        private var nextId = 1L

        /**
         * Simulates the one failure mode the editor must survive: the tag write
         * blowing up after it already inserted a new tag row. Throwing from
         * [link] (not from [insert]) is deliberate — it proves the runner rolls
         * back writes the tag half made before the failure.
         */
        var failOnLink: Throwable? = null

        /**
         * Mirrors the real SQL of [markTransactionDirty]: `syncDirty = 1`,
         * `syncModifiedMs = nowMs`, `syncMutationId = NULL`. The fake cannot
         * reach the ledger table, so the test wires this to its row map.
         */
        var onMarkDirty: ((transactionId: Long, nowMs: Long) -> Unit)? = null

        /** Captures tag rows and links so a runner can undo a failed transaction. */
        data class Snapshot(val tags: Map<Long, TagEntity>, val links: Set<Pair<Long, Long>>)

        fun snapshot() = Snapshot(tags.toMap(), links.toSet())

        fun restore(snapshot: Snapshot) {
            tags.clear()
            tags.putAll(snapshot.tags)
            links.clear()
            links.addAll(snapshot.links)
        }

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
                TagUsageRow(id = tag.id, name = tag.name, usageCount = links.count { it.second == tag.id })
            },
        )

        override suspend fun findById(id: Long): TagEntity? = tags[id]

        override suspend fun findByName(name: String): TagEntity? =
            tags.values.firstOrNull { it.name.equals(name, ignoreCase = true) }

        override suspend fun findByKey(key: String): TagEntity? =
            tags.values.firstOrNull { it.key == key }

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

        override suspend fun insert(tag: TagEntity): Long {
            val id = if (tag.id > 0L && tags[tag.id] == null) tag.id else nextId++
            nextId = maxOf(nextId, id + 1)
            tags[id] = tag.copy(id = id)
            return id
        }

        override suspend fun restore(id: Long, nowMs: Long) {
            tags[id] = tags.getValue(id).copy(deletedAtMs = null, updatedAtMs = nowMs)
        }

        override suspend fun updateIcon(id: Long, icon: String, nowMs: Long) {
            tags[id] = tags.getValue(id).copy(icon = icon, updatedAtMs = nowMs)
        }

        override suspend fun countAll(): Int = tags.size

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

        override fun observeTagsFor(transactionId: Long): Flow<List<TagEntity>> = flowOf(emptyList())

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

        override suspend fun usageCount(tagId: Long): Int = links.count { it.second == tagId }

        override suspend fun tagIdsFor(transactionId: Long): List<Long> =
            links.filter { it.first == transactionId }.map { it.second }

        override suspend fun link(link: TransactionTagEntity) {
            failOnLink?.let { throw it }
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
            onMarkDirty?.invoke(transactionId, nowMs)
            return 1
        }

        override suspend fun markTransactionsDirtyForCategory(category: String, nowMs: Long): Int = 0
    }

    private fun ledgerEntity(
        id: Long = 7L,
        amountCents: Long = 1_234L,
        category: String = "FOOD",
        merchant: String = "原商户",
        syncDirty: Boolean = false,
        syncMutationId: String? = null,
    ) = TransactionEntity(
        id = id,
        amountCents = amountCents,
        type = "EXPENSE",
        category = category,
        merchant = merchant,
        source = "MANUAL",
        timestamp = 1_000L,
        syncDirty = syncDirty,
        syncMutationId = syncMutationId,
    )

    @Test
    fun failedNewEntryLeavesNothingAndRetryLinksExactlyOneGeneratedRow() = runBlocking {
        val dao = FakeTagDao()
        val runner = RollbackRunner()
        val write = LedgerTagWrite(dao, runner)
        val rows = mutableListOf<Long>()
        var generated = 41L
        val before = dao.snapshot()
        runner.track(snapshot = {}, restore = { rows.clear(); dao.restore(before) })
        suspend fun save() = write.insert(listOf("报销", "报销"), 2_000L) {
            (++generated).also { rows.add(it) }
        }
        dao.failOnLink = IllegalStateException("failed after row insert")
        assertTrue(runCatching { save() }.exceptionOrNull() is IllegalStateException)
        assertTrue(rows.isEmpty() && dao.tags.isEmpty() && dao.links.isEmpty())
        assertEquals(1, runner.rolledBack)
        dao.failOnLink = null
        val id = save()
        assertEquals(43L, id)
        assertEquals(listOf(id), rows)
        assertEquals(setOf(id to dao.tags.keys.single()), dao.links)
        assertEquals(1, runner.committed)
    }

    @Test
    fun newEntryWithoutTagsDoesNotTouchLinks() = runBlocking {
        val dao = FakeTagDao()
        val runner = RollbackRunner()
        val id = LedgerTagWrite(dao, runner).insert(emptyList(), 2_000L) { 42L }
        assertEquals(42L, id)
        assertTrue(dao.tags.isEmpty() && dao.links.isEmpty() && dao.dirtyTransactions.isEmpty())
        assertEquals(1, runner.committed)
    }

    @Test
    fun tagWriteFailureRollsBackTheLedgerRowAndKeepsTheOldLinks() = runBlocking {
        val tagDao = FakeTagDao()
        val oldTag = tagDao.addTag("出差")
        tagDao.link(transactionId = 7L, tagId = oldTag.id)
        val original = ledgerEntity()
        val rows = linkedMapOf(7L to original)

        val runner = RollbackRunner()
        // Room rolls back every write in the transaction, tag links included.
        var tagSnapshot = tagDao.snapshot()
        runner.track(
            snapshot = {
                rows[7L] = rows.getValue(7L)
                tagSnapshot = tagDao.snapshot()
            },
            restore = {
                rows[7L] = original
                tagDao.restore(tagSnapshot)
            },
        )
        // The tag half inserts the new "报销" row, then fails on the link.
        // Both the insert and the row write must be rolled back.
        tagDao.failOnLink = IllegalStateException("tag link failed")

        var afterCommitCalls = 0
        val write = LedgerTagWrite(tagDao, runner)

        val failure = runCatching {
            write.execute(
                transactionId = 7L,
                tags = listOf("出差", "报销"),
                nowMs = 2_000L,
                writeRow = {
                    val marked = original.markedForEdit(
                        latest = rows[7L],
                        nowMs = 2_000L,
                        mutationId = "mutation-1",
                    )
                    rows[7L] = marked
                    marked
                },
                afterCommit = { afterCommitCalls++ },
            )
        }.exceptionOrNull()

        assertTrue("the tag failure must propagate", failure is IllegalStateException)
        val stored = rows.getValue(7L)
        assertEquals("amount must keep its original value", 1_234L, stored.amountCents)
        assertEquals("category must keep its original value", "FOOD", stored.category)
        assertEquals("merchant must keep its original value", "原商户", stored.merchant)
        assertEquals("syncDirty must not be set by a rolled-back edit", false, stored.syncDirty)
        assertNull("syncMutationId must not survive a rolled-back edit", stored.syncMutationId)
        assertEquals("tag links must be unchanged", setOf(7L to oldTag.id), tagDao.links)
        assertEquals("no tag row may be inserted", setOf(oldTag.id), tagDao.tags.keys)
        assertTrue("the tag write must not dirty the row", tagDao.dirtyTransactions.isEmpty())
        assertEquals("sync must not be requested for a rolled-back edit", 0, afterCommitCalls)
        assertEquals(1, runner.rolledBack)
        assertEquals(0, runner.committed)
    }

    @Test
    fun successfulEditWritesFieldsAndTagsAndRequestsSyncOnce() = runBlocking {
        val tagDao = FakeTagDao()
        val existing = tagDao.addTag("出差")
        tagDao.link(transactionId = 7L, tagId = existing.id)
        val original = ledgerEntity()
        val rows = linkedMapOf(7L to original)

        val runner = RollbackRunner()
        runner.track(snapshot = {}, restore = { rows[7L] = original })
        // The real dirtying SQL also nulls syncMutationId; the next push
        // assigns a fresh mutation id. Reproduce that here.
        tagDao.onMarkDirty = { id, nowMs ->
            rows[id] = rows.getValue(id).copy(
                syncDirty = true,
                syncModifiedMs = nowMs,
                syncMutationId = null,
            )
        }

        var afterCommitCalls = 0
        var afterCommitRow: TransactionEntity? = null
        val write = LedgerTagWrite(tagDao, runner)
        val edited = original.copy(amountCents = 9_876L, category = "TRANSPORT", merchant = "新商户")

        val written = write.execute(
            transactionId = 7L,
            tags = listOf("出差", "报销"),
            nowMs = 2_000L,
            writeRow = {
                val marked = edited.markedForEdit(
                    latest = rows[7L],
                    nowMs = 2_000L,
                    mutationId = "mutation-1",
                )
                rows[7L] = marked
                marked
            },
            afterCommit = { row ->
                afterCommitCalls++
                afterCommitRow = row
            },
        )

        val stored = rows.getValue(7L)
        assertEquals(9_876L, stored.amountCents)
        assertEquals("TRANSPORT", stored.category)
        assertEquals("新商户", stored.merchant)
        assertEquals("a local edit must be queued for upload", true, stored.syncDirty)
        // The tag write's dirtying SQL nulls the mutation id; the next push
        // assigns a fresh one. This matches the pre-atomic two-write path.
        assertNull("the tag write must clear the edit's mutation id", stored.syncMutationId)
        assertEquals(2_000L, stored.syncModifiedMs)
        assertEquals(listOf("出差", "报销"), tagDao.tagsFor(7L).map { it.name }.sorted())
        assertEquals(listOf(7L), tagDao.dirtyTransactions)
        assertEquals("sync must be requested exactly once", 1, afterCommitCalls)
        assertEquals("afterCommit receives the row the edit wrote", 9_876L, afterCommitRow?.amountCents)
        assertEquals("afterCommit receives the row the edit wrote", "TRANSPORT", afterCommitRow?.category)
        assertEquals("afterCommit receives the row the edit wrote", "mutation-1", afterCommitRow?.syncMutationId)
        assertEquals("execute returns what writeRow returned", afterCommitRow, written)
        assertEquals(1, runner.committed)
    }

    @Test
    fun tagsOnlyEditLeavesTheRowContentAloneButQueuesTheNewTagSet() = runBlocking {
        val tagDao = FakeTagDao()
        val original = ledgerEntity(syncDirty = false)
        val rows = linkedMapOf(7L to original)

        val runner = RollbackRunner()
        runner.track(snapshot = {}, restore = { rows[7L] = original })
        // A tag-only edit still flips sync bookkeeping (and only that).
        tagDao.onMarkDirty = { id, nowMs ->
            rows[id] = rows.getValue(id).copy(
                syncDirty = true,
                syncModifiedMs = nowMs,
                syncMutationId = null,
            )
        }

        var afterCommitCalls = 0
        val write = LedgerTagWrite(tagDao, runner)

        write.execute<TransactionEntity>(
            transactionId = 7L,
            tags = listOf("报销"),
            nowMs = 2_000L,
            writeRow = null,
            afterCommit = { afterCommitCalls++ },
        )

        val stored = rows.getValue(7L)
        assertEquals("amount must not be rewritten by a tag-only edit", original.amountCents, stored.amountCents)
        assertEquals("category must not be rewritten by a tag-only edit", original.category, stored.category)
        assertEquals("merchant must not be rewritten by a tag-only edit", original.merchant, stored.merchant)
        assertEquals("a tag-only edit must be queued for upload", true, stored.syncDirty)
        assertEquals(listOf("报销"), tagDao.tagsFor(7L).map { it.name })
        assertEquals(listOf(7L), tagDao.dirtyTransactions)
        assertEquals("sync must be requested exactly once", 1, afterCommitCalls)
        assertEquals(1, runner.committed)
    }

    @Test
    fun invalidTagNameWritesNothing() = runBlocking {
        val tagDao = FakeTagDao()
        val original = ledgerEntity()
        val rows = linkedMapOf(7L to original)

        val runner = RollbackRunner()
        runner.track(snapshot = {}, restore = { rows[7L] = original })
        var afterCommitCalls = 0
        val write = LedgerTagWrite(tagDao, runner)

        val failure = runCatching {
            write.execute(
                transactionId = 7L,
                tags = listOf("   "),
                nowMs = 2_000L,
                writeRow = {
                    rows[7L] = original.markedForEdit(latest = original, nowMs = 2_000L)
                    rows[7L]!!
                },
                afterCommit = { afterCommitCalls++ },
            )
        }.exceptionOrNull()

        if (failure !is IllegalArgumentException) {
            fail("expected IllegalArgumentException, got $failure")
        }
        assertEquals("the row must not be written", original, rows.getValue(7L))
        assertTrue(tagDao.links.isEmpty())
        assertEquals(0, afterCommitCalls)
        assertEquals("normalization must happen before the transaction", 0, runner.committed)
    }
}
