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

    // Catalog-sync identity (Room v18). `key` defaults to the name and is
    // unique, so a tag created through the existing paths stays addressable
    // without the sync layer having to backfill it. Rename keeps it in step
    // (see TagDao.rename).
    @ColumnInfo(defaultValue = "''")
    val key: String = name,
    @ColumnInfo(defaultValue = "0")
    val serverRevision: Long = 0,
    @ColumnInfo(defaultValue = "0")
    val pendingSync: Boolean = false,
    @ColumnInfo(defaultValue = "'local'")
    val createdBy: String = "local",
)
