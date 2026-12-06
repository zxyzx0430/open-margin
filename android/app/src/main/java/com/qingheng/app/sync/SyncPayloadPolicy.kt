package com.qingheng.app.sync

import org.json.JSONArray
import org.json.JSONObject

/**
 * Wire-shape rules for the v1.49.4 category/tag fields.
 *
 * Both fields are optional on the wire in both directions:
 * - an old client omits them, so the server must keep whatever it already has;
 * - an old server never sends them, so this client must keep its local value.
 *
 * Absence and an explicit empty value are therefore different things:
 * `"tags": []` clears the set, a missing `tags` preserves it.
 */
object SyncPayloadPolicy {

    sealed interface ParentField {
        /** The local catalog does not know this category; send nothing. */
        data object Omit : ParentField
        /** The catalog knows it; `null` explicitly promotes it to top level. */
        data class Value(val parentId: String?) : ParentField
    }

    sealed interface RemoteParent {
        /** Field absent (old server): keep the local catalog hierarchy. */
        data object Absent : RemoteParent
        /** Field present; `null` means the server made this category top-level. */
        data class Present(val parentId: String?) : RemoteParent
    }

    fun tagsJson(names: List<String>): JSONArray = JSONArray().apply {
        names.forEach { put(it) }
    }

    /** `null` means absent (old server), so callers must preserve local links. */
    fun parseTags(record: JSONObject?): List<String>? {
        if (record == null || !record.has("tags") || record.isNull("tags")) return null
        val array = record.optJSONArray("tags") ?: return emptyList()
        val names = mutableListOf<String>()
        for (index in 0 until array.length()) {
            val name = array.optString(index).trim()
            if (name.isNotEmpty()) names += name
        }
        return names
    }

    fun parentField(category: String, parents: Map<String, String?>): ParentField =
        if (parents.containsKey(category)) {
            ParentField.Value(parents[category])
        } else {
            ParentField.Omit
        }

    fun parseParent(record: JSONObject?): RemoteParent {
        if (record == null || !record.has("category_parent_id")) return RemoteParent.Absent
        if (record.isNull("category_parent_id")) return RemoteParent.Present(null)
        return RemoteParent.Present(
            record.optString("category_parent_id").trim().ifEmpty { null },
        )
    }

    /** Tag identity is the name, compared case-insensitively like the server. */
    fun sameTags(left: List<String>, right: List<String>): Boolean =
        left.map { it.lowercase() }.toSet() == right.map { it.lowercase() }.toSet()
}
