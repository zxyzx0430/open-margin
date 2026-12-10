package com.qingheng.app.sync

import com.qingheng.app.data.category.CategoryCatalogRow
import com.qingheng.app.data.category.CategoryPushAck
import com.qingheng.app.data.category.CategoryPushItem
import com.qingheng.app.data.tag.TagCatalogRow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON-shape helpers for the catalog snapshot and push protocol
 * (`docs/CATALOG_SYNC_PLAN.md` §4.3/§4.4). Kept out of the HTTP client so the
 * exact wire shape is unit-testable without Android or a server.
 */
internal object CatalogSyncProtocol {
    const val PROTOCOL = 1
    const val PAGE_LIMIT = 500
    const val MAX_ROWS_PER_ENTITY = 2000
    const val MAX_OPERATIONS_PER_PUSH = 100

    const val ENTITY_CATEGORY = "category"

    fun parseCategoryRow(obj: JSONObject?): CategoryCatalogRow? {
        if (obj == null) return null
        val key = obj.optString("key")
        if (key.isBlank()) return null
        return CategoryCatalogRow(
            key = key,
            name = obj.optString("name", key).trim().ifEmpty { key },
            iconKey = obj.optString("icon_key").trim().ifEmpty { null },
            colorArgb = if (obj.has("color_argb") && !obj.isNull("color_argb")) {
                obj.optLong("color_argb")
            } else {
                null
            },
            parentKey = obj.optString("parent_key").trim().ifEmpty { null },
            builtin = obj.optBoolean("builtin", false),
            hidden = obj.optBoolean("hidden", false),
            deletedAtMs = if (obj.has("deleted_at_ms") && !obj.isNull("deleted_at_ms")) {
                obj.optLong("deleted_at_ms").takeIf { it > 0L }
            } else {
                null
            },
            reassignTo = obj.optString("reassign_to").trim().ifEmpty { null },
            revision = obj.optLong("revision", 0L).coerceAtLeast(0L),
            createdBy = obj.optString("created_by").trim().ifEmpty { null },
        )
    }

    fun parseCategoryRows(array: JSONArray?): List<CategoryCatalogRow> {
        if (array == null) return emptyList()
        val rows = ArrayList<CategoryCatalogRow>(array.length())
        for (index in 0 until array.length()) {
            parseCategoryRow(array.optJSONObject(index))?.let { rows += it }
        }
        return rows
    }

    fun parseTagRow(obj: JSONObject?): TagCatalogRow? {
        if (obj == null) return null
        val key = obj.optString("key")
        if (key.isBlank()) return null
        return TagCatalogRow(
            key = key,
            name = obj.optString("name", key).trim().ifEmpty { key },
            colorArgb = if (obj.has("color_argb") && !obj.isNull("color_argb")) {
                obj.optLong("color_argb")
            } else {
                null
            },
            // Optional on the wire: an old server omits it, so an empty string
            // must not erase an icon the row already has locally.
            icon = obj.optString("icon").trim(),
            deletedAtMs = if (obj.has("deleted_at_ms") && !obj.isNull("deleted_at_ms")) {
                obj.optLong("deleted_at_ms").takeIf { it > 0L }
            } else {
                null
            },
            revision = obj.optLong("revision", 0L).coerceAtLeast(0L),
            createdBy = obj.optString("created_by").trim().ifEmpty { null },
        )
    }

    fun parseTagRows(array: JSONArray?): List<TagCatalogRow> {
        if (array == null) return emptyList()
        val rows = ArrayList<TagCatalogRow>(array.length())
        for (index in 0 until array.length()) {
            parseTagRow(array.optJSONObject(index))?.let { rows += it }
        }
        return rows
    }

    fun pushBody(items: List<CategoryPushItem>): JSONObject {
        require(items.size <= MAX_OPERATIONS_PER_PUSH) {
            "catalog push supports at most $MAX_OPERATIONS_PER_PUSH operations"
        }
        val operations = JSONArray()
        for (item in items) {
            operations.put(
                JSONObject().apply {
                    put("mutation_id", item.mutationId)
                    put("entity", ENTITY_CATEGORY)
                    put("key", item.key)
                    put("action", item.action)
                    put("base_revision", item.baseRevision)
                    put("base", item.base?.toJson() ?: JSONObject.NULL)
                    put(
                        "patch",
                        if (item.patch.present.isEmpty()) JSONObject.NULL else item.patch.toJson(),
                    )
                    put("create", item.create?.toJson() ?: JSONObject.NULL)
                    put("reassign_to", item.reassignTo ?: JSONObject.NULL)
                },
            )
        }
        return JSONObject()
            .put("protocol", PROTOCOL)
            .put("operations", operations)
    }

    fun parsePushAck(result: JSONObject): CategoryPushAck {
        val conflicts = mutableListOf<String>()
        result.optJSONArray("conflicts")?.let { array ->
            for (index in 0 until array.length()) {
                val field = array.optString(index).trim()
                if (field.isNotEmpty()) conflicts += field
            }
        }
        val blockedBy = mutableListOf<String>()
        result.optJSONArray("blocked_by")?.let { array ->
            for (index in 0 until array.length()) {
                val key = array.optString(index).trim()
                if (key.isNotEmpty()) blockedBy += key
            }
        }
        return CategoryPushAck(
            status = result.optString("status"),
            revision = result.optLong("revision", 0L).coerceAtLeast(0L),
            current = parseCategoryRow(result.optJSONObject("current")),
            conflicts = conflicts,
            blockedBy = blockedBy,
            reassignedTransactions = result.optJSONObject("reassigned")
                ?.optInt("transactions", 0)
                ?.coerceAtLeast(0) ?: 0,
        )
    }

    /** Recover a legacy operation whose response was lost before snapshots existed. */
    internal fun reconcilePushMismatch(result: JSONObject, sent: JSONObject): CategoryPushAck {
        val ack = parsePushAck(result)
        val current = result.optJSONObject("current") ?: return ack
        val intended = sent.optJSONObject("patch") ?: sent.optJSONObject("create") ?: return ack
        if (ack.current?.deletedAtMs != null) return ack
        val differences = intended.keys().asSequence().filter { field ->
            !current.has(field) || current.opt(field)?.toString() != intended.opt(field)?.toString()
        }.toList()
        return if (differences.isEmpty()) ack.copy(status = "replayed")
        else ack.copy(conflicts = differences)
    }

    /** A snapshot is only applicable when it comes from the paired server. */
    fun identityMatches(snapshotServerId: String?, storedServerId: String?): Boolean {
        if (snapshotServerId.isNullOrBlank()) return true
        if (storedServerId.isNullOrBlank()) return false
        return snapshotServerId == storedServerId
    }

    fun isUnsupportedStatus(code: Int): Boolean = code == 404 || code == 405 || code == 501

    /** 422 = field/hierarchy/reserved-name validation failure (plan §B.2). */
    fun isValidationStatus(code: Int): Boolean = code == 422
}
