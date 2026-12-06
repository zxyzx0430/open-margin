package com.qingheng.app.sync

import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AC-38 回归：本地墓碑行不得被服务端 upsert 复活。
 *
 * 同步拉取的 applyChange 在 revision gate 之后调用这里的判定；策略本身不碰
 * Room，因此可以直接覆盖「新行 / 活跃行 / 墓碑行 × delete / upsert / 未知事件」。
 */
class SyncTombstonePolicyTest {

    private fun entity(
        syncDeleted: Boolean = false,
        syncDirty: Boolean = false,
        remoteRevision: Long = 3L,
        syncMutationId: String? = null,
        note: String = "原备注",
    ) = TransactionEntity(
        id = 7L,
        amountCents = 400L,
        type = TransactionType.EXPENSE.name,
        category = TransactionCategory.OTHER.name,
        source = TransactionSource.MANUAL.name,
        timestamp = 1_760_000_000_000L,
        remoteEventId = "evt-7",
        remoteRevision = remoteRevision,
        syncDirty = syncDirty,
        syncDeleted = syncDeleted,
        syncMutationId = syncMutationId,
        note = note,
    )

    @Test
    fun onlyAnExistingLocalTombstoneIgnoresRemoteWrites() {
        // 新行（本地没有）照常落库，否则首次拉取什么都同步不进来。
        assertFalse(SyncTombstonePolicy.localTombstoneWins(null, "upsert"))
        assertFalse(SyncTombstonePolicy.localTombstoneWins(null, "delete"))

        // 活跃行照常接受远端写入。
        assertFalse(SyncTombstonePolicy.localTombstoneWins(entity(), "upsert"))
        assertFalse(SyncTombstonePolicy.localTombstoneWins(entity(), "delete"))

        // 墓碑行：远端 upsert 与未知事件都不能把它写回活跃。
        assertTrue(SyncTombstonePolicy.localTombstoneWins(entity(syncDeleted = true), "upsert"))
        assertTrue(SyncTombstonePolicy.localTombstoneWins(entity(syncDeleted = true), ""))
        // 远端 delete 本来就是幂等的，不需要挡。
        assertFalse(SyncTombstonePolicy.localTombstoneWins(entity(syncDeleted = true), "delete"))
    }

    @Test
    fun reassertDeleteKeepsTheTombstoneAndSchedulesAPush() {
        val tombstone = entity(
            syncDeleted = true,
            syncDirty = false,
            remoteRevision = 3L,
            syncMutationId = "old-mutation",
            note = "原备注",
        )
        val reasserted = SyncTombstonePolicy.reassertDelete(
            previous = tombstone,
            revision = 9L,
            nowMs = 1_800_000_000_000L,
            mutationId = "new-mutation",
        )

        assertTrue(reasserted.syncDeleted)
        // 必须在本地保持未推送，才能把 delete 重新推给服务端。
        assertTrue(reasserted.syncDirty)
        assertEquals(9L, reasserted.remoteRevision)
        assertEquals(1_800_000_000_000L, reasserted.syncModifiedMs)
        assertEquals("new-mutation", reasserted.syncMutationId)
        // 只动同步元数据：账单内容不得被远端 upsert 的载荷篡改。
        assertEquals(tombstone.id, reasserted.id)
        assertEquals(tombstone.amountCents, reasserted.amountCents)
        assertEquals(tombstone.category, reasserted.category)
        assertEquals(tombstone.note, reasserted.note)
        assertEquals(tombstone.remoteEventId, reasserted.remoteEventId)
    }
}
