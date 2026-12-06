package com.qingheng.app.backup

import com.qingheng.app.data.local.entity.ReviewStatus
import com.qingheng.app.data.local.entity.TransactionCategory
import com.qingheng.app.data.local.entity.TransactionEntity
import com.qingheng.app.data.local.entity.TransactionSource
import com.qingheng.app.data.local.entity.TransactionType
import com.qingheng.app.sync.UploadPayload
import com.qingheng.app.ui.screen.transactions.TransactionEditFields
import com.qingheng.app.ui.screen.transactions.TransactionEditRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 审核状态只有一份词表：存（编辑写回）→ 读（实体）→ 上传（v1 首传 / v2 记录）→
 * 备份导出/恢复 → 再上传，每个合法状态都必须保持一致。
 *
 * 这是纯 JVM 测试；Room 只是把 String 原样存进 TEXT 列，不参与值转换。
 */
class ReviewStatusRoundTripTest {

    private fun entity(status: String) = TransactionEntity(
        id = 42L,
        amountCents = 1_234L,
        type = TransactionType.EXPENSE.name,
        category = TransactionCategory.FOOD.name,
        merchant = "测试商户",
        note = "",
        source = TransactionSource.MANUAL.name,
        timestamp = 1_760_000_000_000L,
        remoteEventId = null,
        remoteReviewStatus = status,
    )

    private fun fields(status: String): TransactionEditFields {
        val record = entity(status)
        return TransactionEditFields(
            amountCents = record.amountCents,
            type = record.type,
            category = record.category,
            merchant = record.merchant,
            note = record.note,
            account = "",
            source = record.source,
            timestampMs = record.timestamp,
            reviewStatus = status,
        )
    }

    @Test
    fun everyStatusSurvivesEditUploadBackupAndRestore() {
        for (status in ReviewStatus.ALL) {
            assertNull(TransactionEditRules.reviewStatusError(status))

            // 1. Write: the edit screen accepts the status and writes it back unchanged.
            val original = entity(status)
            val saved = TransactionEditRules.applyTo(original, fields(status))
            assertEquals(status, saved.remoteReviewStatus)

            // 2. Read/persist: the entity keeps the exact token.
            assertEquals(status, saved.copy().remoteReviewStatus)

            // 3. Upload: no filtering, no rewriting, no null.
            assertEquals(status, UploadPayload.v2Record(saved).reviewStatus)
            // v1 is the first upload for an untouched row; only the undecided
            // default is omitted (the server's own default is the same token).
            if (status == ReviewStatus.UNVERIFIED) {
                assertNull(UploadPayload.v1Event(saved, "install").reviewStatus)
            } else {
                assertEquals(status, UploadPayload.v1Event(saved, "install").reviewStatus)
            }

            // 4. Backup export -> restore -> upload again.
            val bytes = BackupTransactionRecords.encode(listOf(saved)) { false }
            val restored = BackupTransactionRecords.decode(bytes, 1).single()
            assertEquals(status, restored.remoteReviewStatus)
            assertEquals(status, UploadPayload.v2Record(restored).reviewStatus)
        }
    }

    @Test
    fun vocabularyIsUniqueAndStable() {
        assertEquals(ReviewStatus.ALL.size, ReviewStatus.ALL.toSet().size)
        assertEquals(ReviewStatus.ALL.toSet(), ReviewStatus.STORED)
        assertEquals(ReviewStatus.STORED, ReviewStatus.UPLOADABLE)
        assertEquals(ReviewStatus.STORED, TransactionEditRules.STORED_REVIEW_STATUSES)
        assertTrue(ReviewStatus.USER_SELECTABLE.all { it in ReviewStatus.STORED })
        // 自动/历史状态可以存、可以上传，但不能从下拉框里新造。
        assertTrue(ReviewStatus.POSSIBLE_DUPLICATE in ReviewStatus.STORED)
        assertTrue(ReviewStatus.DUPLICATE in ReviewStatus.STORED)
        assertTrue(ReviewStatus.POSSIBLE_DUPLICATE !in ReviewStatus.USER_SELECTABLE)
        assertTrue(ReviewStatus.DUPLICATE !in ReviewStatus.USER_SELECTABLE)
    }

    @Test
    fun unknownStatusIsRejectedByWritesAndBackupsButNeverSilentlyMapped() {
        val unknown = "future_status"
        assertEquals("请选择有效审核状态", TransactionEditRules.reviewStatusError(unknown))

        // 上传层原样保留，让服务端以可见的 422 拒绝；不偷偷改成 unverified/excluded/null。
        assertEquals(unknown, UploadPayload.v2Record(entity(unknown)).reviewStatus)
        assertEquals(unknown, UploadPayload.v1Event(entity(unknown), "install").reviewStatus)

        // 备份恢复遇到未知值直接报错，而不是回落成 unverified。
        val bytes = BackupTransactionRecords.encode(listOf(entity(unknown))) { false }
        assertThrows(IllegalArgumentException::class.java) {
            BackupTransactionRecords.decode(bytes, 1)
        }
    }
}
