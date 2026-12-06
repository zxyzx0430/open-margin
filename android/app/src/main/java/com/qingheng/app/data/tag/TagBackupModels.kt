package com.qingheng.app.data.tag

/**
 * One tag definition as carried by a full backup.
 *
 * `id` is the device-local tag id. It is exported so a backup restored onto an
 * empty ledger can reproduce the exact catalog and links; [TagRepository]
 * falls back to a name match / fresh id whenever the id is already taken.
 */
data class TagBackupEntry(
    val id: Long,
    val name: String,
    val colorArgb: Long? = null,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
)

/** One many-to-many link between an exported ledger row and a backup tag. */
data class TransactionTagBackupEntry(
    val transactionId: Long,
    val tagId: Long,
)

data class TagRestoreResult(
    val restoredTags: Int = 0,
    val restoredLinks: Int = 0,
    val skippedLinks: Int = 0,
)
