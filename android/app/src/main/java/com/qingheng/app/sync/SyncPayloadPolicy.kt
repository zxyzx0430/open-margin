package com.qingheng.app.sync

import com.qingheng.app.data.tag.TagRef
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

    /**
     * `tag_refs` is optional in both directions. `null` means "old server/old
     * client": callers fall back to the name array. An empty list is explicit
     * and clears the set.
     *
     * `icon` is optional too: absent or empty means "this peer has no icon
     * information", so the receiving side keeps whatever it already stored.
     */
    fun parseTagRefs(record: JSONObject?): List<TagRef>? {
        if (record == null || !record.has("tag_refs") || record.isNull("tag_refs")) return null
        val array = record.optJSONArray("tag_refs") ?: return emptyList()
        val refs = mutableListOf<TagRef>()
        val seenNames = mutableSetOf<String>()
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            val name = obj.optString("name").trim()
            if (name.isEmpty() || !seenNames.add(name.lowercase())) continue
            refs += TagRef(
                key = obj.optString("key").trim().ifEmpty { name },
                name = name,
                icon = obj.optString("icon").trim(),
            )
        }
        return refs
    }

    fun tagRefsJson(refs: List<TagRef>): JSONArray = JSONArray().apply {
        refs.forEach { ref ->
            put(
                JSONObject().put("key", ref.key).put("name", ref.name).apply {
                    // Only sent when known: an empty icon must not overwrite a
                    // value another device already pushed.
                    if (ref.icon.isNotEmpty()) put("icon", ref.icon)
                },
            )
        }
    }

    /** Prevent a frozen retry from restoring catalog metadata learned to be stale. */
    internal fun retryCatalogGuard(original: JSONObject, current: JSONObject): JSONObject? {
        val previousParent = parseParent(original)
        val parentChanged = previousParent != RemoteParent.Absent && previousParent != parseParent(current)
        val currentTags = parseTagRefs(current).orEmpty().associateBy { it.key }
        val changedIcons = parseTagRefs(original).orEmpty().filter { ref ->
            ref.icon.isNotEmpty() && currentTags[ref.key]?.icon != ref.icon
        }.map { it.name }
        if (!parentChanged && changedIcons.isEmpty()) return null
        return JSONObject().put("parent", parentChanged).put("tag_icons", tagsJson(changedIcons))
    }

    /** Server display name for an unknown category; absent on an old server. */
    fun parseCategoryName(record: JSONObject?): String? {
        if (record == null || !record.has("category_name") || record.isNull("category_name")) {
            return null
        }
        return record.optString("category_name").trim().ifEmpty { null }
    }

    /** Optional hint that the key is a server built-in; absent means "custom". */
    fun parseCategoryBuiltin(record: JSONObject?): Boolean =
        record != null && record.optBoolean("category_builtin", false)

    fun sameTagRefs(localNames: List<String>, refs: List<TagRef>): Boolean =
        sameTags(localNames, refs.map { it.name })
}
