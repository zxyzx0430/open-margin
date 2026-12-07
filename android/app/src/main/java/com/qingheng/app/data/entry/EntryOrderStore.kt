package com.qingheng.app.data.entry

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

/**
 * Local-only display order for the category and tag tile rows on the entry
 * forms. Persistence lives in SharedPreferences and is intentionally not part
 * of sync: the same device sees the same order in "new bill" and "edit bill",
 * while another device may have a different order.
 *
 * Keys are stable identities, never display names: categories use
 * CategoryDefinition.id (catalog key or custom UUID) and tags use the Room row
 * id. A rename or icon change therefore never changes the position.
 */
class EntryOrderStore private constructor(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _categoryOrder = MutableStateFlow(read(CATEGORY_KEY))
    val categoryOrder: StateFlow<List<String>> = _categoryOrder.asStateFlow()

    private val _tagOrder = MutableStateFlow(read(TAG_KEY))
    val tagOrder: StateFlow<List<String>> = _tagOrder.asStateFlow()

    fun setCategoryOrder(ids: List<String>) {
        write(CATEGORY_KEY, ids)
        _categoryOrder.value = ids
    }

    fun setTagOrder(ids: List<String>) {
        write(TAG_KEY, ids)
        _tagOrder.value = ids
    }

    private fun read(key: String): List<String> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (index in 0 until array.length()) {
                    val id = array.optString(index, "")
                    if (id.isNotEmpty()) add(id)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun write(key: String, ids: List<String>) {
        val array = JSONArray()
        ids.forEach { id -> array.put(id) }
        prefs.edit().putString(key, array.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "entry_order"
        internal const val CATEGORY_KEY = "category_ids_v1"
        internal const val TAG_KEY = "tag_ids_v1"

        @Volatile
        private var instance: EntryOrderStore? = null

        fun get(context: Context): EntryOrderStore =
            instance ?: synchronized(this) {
                instance ?: EntryOrderStore(context).also { instance = it }
            }
    }
}
