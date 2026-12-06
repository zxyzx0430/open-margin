package com.qingheng.app.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * Many-to-many link between a ledger row and a tag.
 *
 * Tags are intentionally not a column on `transactions`: attaching or removing
 * a tag must never rewrite an amount, a timestamp or a category, and a tag
 * change must not make the money columns look edited. Both sides cascade so a
 * hard-deleted transaction or tag cannot leave an orphan link.
 */
@Entity(
    tableName = "transaction_tags",
    primaryKeys = ["transactionId", "tagId"],
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    // The composite primary key already indexes transactionId; the reverse
    // lookup (all rows carrying one tag) needs its own index.
    indices = [Index(value = ["tagId"])],
)
data class TransactionTagEntity(
    val transactionId: Long,
    val tagId: Long,
)
