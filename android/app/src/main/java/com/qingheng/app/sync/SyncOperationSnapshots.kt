package com.qingheng.app.sync

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Saves the exact operation before transmission so its mutation ID can be retried. */
internal class SyncOperationSnapshots(
    private val prefs: SharedPreferences,
    kind: String,
    serverId: String,
) {
    private val prefix = "sync_request:$kind:"
    private val ledgerPrefix = "$prefix$serverId:"

    fun read(key: String): JSONObject? =
        prefs.getString(ledgerPrefix + key, null)?.let(::JSONObject)

    fun freeze(
        operations: JSONArray,
        storageKey: (JSONObject) -> String = { it.getString("mutation_id") },
    ): JSONArray? {
        val edit = prefs.edit()
        val frozen = JSONArray()
        for (index in 0 until operations.length()) {
            val operation = operations.getJSONObject(index)
            val key = ledgerPrefix + storageKey(operation)
            val stored = prefs.getString(key, null) ?: operation.toString()
            edit.putString(key, stored)
            frozen.put(JSONObject(stored))
        }
        return frozen.takeIf { edit.commit() }
    }

    fun forget(mutationId: String?) {
        if (mutationId != null) prefs.edit().remove(ledgerPrefix + mutationId).apply()
    }

    fun keepOnly(activeMutationIds: Set<String>) {
        val obsolete = prefs.all.keys.filter { key ->
            key.startsWith(prefix) && (!key.startsWith(ledgerPrefix) ||
                key.removePrefix(ledgerPrefix).substringBefore('/') !in activeMutationIds)
        }
        if (obsolete.isEmpty()) return
        val edit = prefs.edit()
        obsolete.forEach { edit.remove(it) }
        edit.apply()
    }
}
