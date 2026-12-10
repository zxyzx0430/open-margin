package com.qingheng.app.sync

import com.qingheng.app.data.category.CategoryPushItem
import com.qingheng.app.data.category.CategoryRemoteFields
import com.qingheng.app.data.category.CategorySyncFields
import com.qingheng.app.testutil.InMemorySharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SyncOperationSnapshotsTest {
    @Test
    fun `transaction retry stays unchanged after a tag changes and worker restarts`() {
        val prefs = InMemorySharedPreferences()
        fun request(icon: String) = JSONArray().put(JSONObject("""
            {"mutation_id":"transaction-1","event_id":"event-123",
             "record":{"category_parent_id":"Food","tag_refs":[
                {"key":"trip","name":"Trip","icon":"$icon"},
                {"key":"work","name":"Work","icon":"briefcase"}]}}
        """.trimIndent()))
        val before = SyncOperationSnapshots(prefs, "transactions", "ledger-1")
        val sent = before.freeze(request("plane"))!!

        val restarted = SyncOperationSnapshots(prefs, "transactions", "ledger-1")
        restarted.keepOnly(setOf("transaction-1"))
        val refreshed = request("train")
        val current = refreshed.getJSONObject(0).getJSONObject("record")
        current.put("category_parent_id", JSONObject.NULL)
        assertEquals(sent.toString(), restarted.freeze(refreshed).toString())
        val original = sent.getJSONObject(0).getJSONObject("record")
        val guard = SyncPayloadPolicy.retryCatalogGuard(original, current)!!
        assertEquals(true, guard.getBoolean("parent"))
        assertEquals("[\"Trip\"]", guard.getJSONArray("tag_icons").toString())
        assertNull(SyncPayloadPolicy.retryCatalogGuard(original, original))
        restarted.forget("transaction-1")
        assertNull(restarted.read("transaction-1"))
    }

    @Test
    fun `catalog retry keeps original base after a pull but a new mutation uses new base`() {
        val prefs = InMemorySharedPreferences()
        val old = CategoryPushItem(
            key = "tea", mutationId = "rename-tea", action = "upsert", baseRevision = 1,
            base = CategoryRemoteFields(present = setOf(CategorySyncFields.ICON_KEY), iconKey = "tea"),
            patch = CategoryRemoteFields(present = setOf(CategorySyncFields.NAME), name = "Green Tea"),
        )
        fun request(item: CategoryPushItem) =
            CatalogSyncProtocol.pushBody(listOf(item)).getJSONArray("operations")
        val refreshed = old.copy(base = old.base!!.copy(iconKey = "coffee"))
        val sent = SyncOperationSnapshots(prefs, "catalog", "ledger-1").freeze(request(old))!!
        val restarted = SyncOperationSnapshots(prefs, "catalog", "ledger-1")
        assertEquals(sent.toString(), restarted.freeze(request(refreshed)).toString())

        val newlyEdited = refreshed.copy(mutationId = "rename-again")
        restarted.keepOnly(setOf(newlyEdited.mutationId))
        assertNull(restarted.read(old.mutationId))
        assertEquals("coffee", restarted.freeze(request(newlyEdited))!!
            .getJSONObject(0).getJSONObject("base").getString("icon_key"))
    }

    @Test
    fun `failed storage cannot produce a payload and another ledger never reuses it`() {
        val prefs = InMemorySharedPreferences(failCommit = true)
        val first = SyncOperationSnapshots(prefs, "transactions", "ledger-1")
        val operation = JSONObject().put("mutation_id", "transaction-1")
        assertNull(first.freeze(JSONArray().put(operation)))
        prefs.failCommit = false
        first.freeze(JSONArray().put(operation))!!

        val second = SyncOperationSnapshots(prefs, "transactions", "ledger-2")
        second.keepOnly(setOf("transaction-1"))
        assertNull(second.read("transaction-1"))
        assertNull(first.read("transaction-1"))
    }
}
