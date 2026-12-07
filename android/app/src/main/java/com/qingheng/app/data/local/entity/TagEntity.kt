package com.qingheng.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One user-visible tag.
 *
 * The name is the sync identity: it is what the server stores and what another
 * device sends, so no numeric id ever leaves the phone. `COLLATE NOCASE` makes
 * "Coffee" and "coffee" the same tag without rewriting the user's spelling.
 * Deleting a tag is a tombstone so a later pull cannot resurrect it and so a
 * fresh device can tell "deleted" apart from "never existed".
 */
@Entity(
    tableName = "tags",
    indices = [
        Index(value = ["name"], unique = true),
        Index(value = ["key"], unique = true),
    ],
)
data class TagEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(collate = ColumnInfo.NOCASE)
    val name: String,
    val colorArgb: Long? = null,
    @ColumnInfo(defaultValue = "0")
    val createdAtMs: Long = 0,
    @ColumnInfo(defaultValue = "0")
    val updatedAtMs: Long = 0,
    val deletedAtMs: Long? = null,
    /**
     * Immutable catalog identity. A rename only changes [name]; [key] keeps
     * pointing at the same server row. Rows created before Room 18 are
     * backfilled with `key = name`, which is exactly how the old model
     * identified them.
     */
    @ColumnInfo(defaultValue = "''")
    val key: String = name,
    /**
     * Icon key from `CategoryIconCatalog`. Empty means "use the default tag
     * icon"; old rows and servers that predate the field stay readable.
     */
    @ColumnInfo(defaultValue = "''")
    val icon: String = "",
    @ColumnInfo(defaultValue = "0")
    val serverRevision: Long = 0,
    @ColumnInfo(defaultValue = "0")
    val pendingSync: Boolean = false,
    @ColumnInfo(defaultValue = "'local'")
    val createdBy: String = "local",
)
