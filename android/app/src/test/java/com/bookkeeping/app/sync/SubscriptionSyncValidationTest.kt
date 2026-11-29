package com.bookkeeping.app.sync

import com.bookkeeping.app.data.local.entity.SubscriptionCadence
import com.bookkeeping.app.data.local.entity.SubscriptionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionSyncValidationTest {
    private val sample = SubscriptionEntity(
        syncUuid = "audit-monthly", name = "Monthly subscription", amountCents = 100L,
        cadence = SubscriptionCadence.MONTHLY, nextDueMs = 1_800_000_000_000L,
        updatedAtMs = 1_800_000_000_000L,
    )

    @Test
    fun countsUnicodeCharactersLikeTheServer() {
        assertNull(SubscriptionSyncValidation.problem(sample.copy(note = "🙂".repeat(500))))
        assertNotNull(SubscriptionSyncValidation.problem(sample.copy(note = "🙂".repeat(501))))
    }

    @Test
    fun invalidExistingContentCanStillBeDeletedByIdentity() {
        val deleted = sample.copy(note = "x".repeat(501), deletedAtMs = 1_800_000_000_001L,
            serverRevision = 4L, wallosId = 2L)
        val upload = SubscriptionSyncValidation.forUpload(deleted)
        assertNull(SubscriptionSyncValidation.problem(upload))
        assertEquals(deleted.syncUuid, upload.syncUuid)
        assertEquals(deleted.serverRevision, upload.serverRevision)
        assertEquals(deleted.wallosId, upload.wallosId)
        assertEquals(deleted.deletedAtMs, upload.deletedAtMs)
    }
}
