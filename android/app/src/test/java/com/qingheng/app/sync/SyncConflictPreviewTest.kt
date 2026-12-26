package com.qingheng.app.sync

import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.i18n.EnglishUiText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncConflictPreviewTest {
    private val row = TransactionEntity(
        id = 18L, amountCents = 1_800L, type = "EXPENSE", category = "FOOD",
        merchant = "测试咖啡店", source = "MANUAL", timestamp = 1_797_217_200_000L,
        remoteEventId = "qa-conflict", syncDirty = true, syncMutationId = "qa-local",
        syncModifiedMs = 1_797_217_200_000L, remoteReviewStatus = ReviewStatus.EXCLUDED,
        note = "local-note", account = "local-account",
    )

    private fun record() = JSONObject()
        .put("timestamp_ms", row.timestamp).put("amount_cents", row.amountCents)
        .put("merchant", row.merchant).put("currency", row.currency).put("category", row.category)
        .put("source", row.source).put("direction", row.type)
        .put("review_status", row.remoteReviewStatus).put("event_time_needs_confirmation", false)

    private fun entry(record: JSONObject) = conflictPreview(
        "qa-conflict", row,
        JSONObject().put("action", "upsert").put("revision", 7L).put("record", record),
        missingOnServer = false,
    )

    private fun diff(e: ConflictEntry, tags: List<String>? = null) =
        SyncConflictDiff.differingFields(requireNotNull(e.phone).copy(tags = tags), requireNotNull(e.server))

    @Test fun onlyReviewChangesAtSameMerchantTimeAndAmount() {
        val e = entry(record().put("review_status", ReviewStatus.CONFIRMED))
        assertEquals(listOf(SyncConflictField.REVIEW), diff(e))
        val line = conflictFieldLine(diff(e).single(), requireNotNull(e.phone), requireNotNull(e.server))
        assertTrue(line.contains("本机 不计入统计"))
        assertTrue(line.contains("服务器 已确认 · 计入统计"))
        assertFalse(line.contains("local-"))
        assertTrue(e.canResolve)
        assertTrue(SyncConflictField.entries.all { EnglishUiText.hasTranslation(it.label) })
    }

    @Test fun changingDirectionAloneOrSourceAndTimeCheckIsVisible() {
        assertEquals(
            listOf(SyncConflictField.DIRECTION),
            diff(entry(record().put("direction", "INCOME"))),
        )
        val e = entry(record().put("source", "WECHAT").put("event_time_needs_confirmation", true))
        assertEquals(listOf(SyncConflictField.SOURCE, SyncConflictField.TIME_CHECK), diff(e))
    }

    @Test fun timeConfirmationConflictUsesNeutralLabels() {
        val line = conflictFieldLine(
            SyncConflictField.TIME_CHECK,
            SyncConflictSide(needsTimeCheck = true),
            SyncConflictSide(needsTimeCheck = false),
        )
        assertTrue(line.contains("时间确认状态不同："))
        assertTrue(line.contains("本机 未确认"))
        assertTrue(line.contains("服务器 已确认"))
        assertFalse(line.contains("时间待确认"))
        assertFalse(line.contains("时间无需确认"))
        assertEquals("Unconfirmed", EnglishUiText.translate("未确认"))
        assertEquals("Confirmed", EnglishUiText.translate("已确认"))
    }

    @Test fun explicitClearDiffersFromMissingTagsAndUnloadedLocalTags() {
        val absent = entry(record())
        assertNull(absent.server?.tags)
        assertTrue(diff(absent, listOf("午餐")).isEmpty())
        assertTrue(absent.canResolve)
        val clear = entry(record().put("tags", JSONArray()))
        assertFalse(clear.canResolve)
        assertTrue(clear.waitingForTags)
        assertEquals(listOf(SyncConflictField.TAGS), diff(clear, listOf("午餐")))
        val loaded = clear.copy(phone = clear.phone?.copy(tags = listOf("午餐")))
        assertTrue(loaded.canResolve)
        val line = conflictFieldLine(SyncConflictField.TAGS, requireNotNull(loaded.phone), requireNotNull(loaded.server))
        assertTrue(line.contains("午餐"))
        assertTrue(line.contains("无标签"))
    }

    @Test fun refsOverrideLegacyTagsAndMatchCaseInsensitiveSets() {
        val refs = JSONArray().put(JSONObject().put("key", "hidden-1").put("name", "Travel"))
            .put(JSONObject().put("key", "hidden-2").put("name", "午餐"))
        val e = entry(record().put("tag_refs", refs).put("tags", JSONArray().put("旧名称")))
        assertTrue(diff(e, listOf("午餐", "travel")).isEmpty())
        assertEquals(listOf(SyncConflictField.TAGS), diff(e, listOf("旧名称")))
        assertEquals(listOf("Travel", "午餐"), e.server?.tags)
    }

    @Test fun invalidPreviewDoesNotOfferAChoiceAndMissingIsNotDeletion() {
        val absent = conflictPreview("qa-conflict", row, null, missingOnServer = false)
        assertFalse(absent.canResolve)
        assertFalse(absent.missingOnServer)
        assertFalse(absent.serverDeleted)
        assertFalse(entry(record().apply { remove("amount_cents") }).canResolve)
        assertFalse(entry(record().put("tag_refs", "not-an-array")).canResolve)
        assertFalse(entry(record().put("tags", JSONArray().put(JSONObject.NULL))).canResolve)
        val deletion = JSONObject().put("revision", 8L).put("action", "delete")
        val e = conflictPreview("qa-conflict", row, deletion, missingOnServer = false)
        assertTrue(e.serverDeleted)
        assertTrue(e.canResolve)
        assertFalse(e.copy(missingOnServer = true).canResolve)
        assertFalse(e.copy(row = row.copy(syncMutationId = null)).canResolve)
    }

    @Test fun oldRecordUsesSyncDefaultsButAbsentTimeCheckPreservesLocal() {
        val old = entry(record().apply {
            remove("review_status")
            remove("event_time_needs_confirmation")
        })
        assertTrue(requireNotNull(old.server).usesDefaults)
        assertEquals(ReviewStatus.UNVERIFIED, old.server?.reviewStatus)
        assertNull(old.server?.needsTimeCheck)
        assertEquals(listOf(SyncConflictField.REVIEW), diff(old))
    }
}
