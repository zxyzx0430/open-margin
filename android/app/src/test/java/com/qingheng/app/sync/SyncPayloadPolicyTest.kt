package com.qingheng.app.sync

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wire compatibility rules for the v1.49.4 optional fields.
 *
 * These are the exact cases AC-16 depends on: an old client/server omits the
 * field and the newer side must preserve the existing value, while an explicit
 * empty value must clear it.
 */
class SyncPayloadPolicyTest {

    @Test
    fun `absent tags mean preserve and an explicit empty array means clear`() {
        assertNull("old server payloads have no tags field", SyncPayloadPolicy.parseTags(JSONObject()))
        assertNull(
            "an explicit JSON null is treated as absent",
            SyncPayloadPolicy.parseTags(JSONObject().put("tags", JSONObject.NULL)),
        )
        assertEquals(
            emptyList<String>(),
            SyncPayloadPolicy.parseTags(JSONObject().put("tags", JSONArray())),
        )
    }

    @Test
    fun `tags are read in order and blank entries are ignored`() {
        val record = JSONObject().put("tags", JSONArray().put("茶").put(" 咖啡 ").put(""))
        assertEquals(listOf("茶", "咖啡"), SyncPayloadPolicy.parseTags(record))
    }

    @Test
    fun `push tags always carry the current set including empty`() {
        val empty = SyncPayloadPolicy.tagsJson(emptyList())
        assertEquals(0, empty.length())
        val names = SyncPayloadPolicy.tagsJson(listOf("茶", "咖啡"))
        assertEquals("茶", names.getString(0))
        assertEquals("咖啡", names.getString(1))
    }

    @Test
    fun `parent field is omitted for unknown categories and explicit otherwise`() {
        val links = mapOf("FOOD" to null, "拿铁" to "咖啡")
        assertEquals(
            SyncPayloadPolicy.ParentField.Omit,
            SyncPayloadPolicy.parentField("某新分类", links),
        )
        assertEquals(
            SyncPayloadPolicy.ParentField.Value(null),
            SyncPayloadPolicy.parentField("FOOD", links),
        )
        assertEquals(
            SyncPayloadPolicy.ParentField.Value("咖啡"),
            SyncPayloadPolicy.parentField("拿铁", links),
        )
    }

    @Test
    fun `parent parsing distinguishes absent and explicit top level`() {
        assertTrue(
            SyncPayloadPolicy.parseParent(JSONObject()) is SyncPayloadPolicy.RemoteParent.Absent,
        )
        assertEquals(
            SyncPayloadPolicy.RemoteParent.Present(null),
            SyncPayloadPolicy.parseParent(JSONObject().put("category_parent_id", JSONObject.NULL)),
        )
        assertEquals(
            SyncPayloadPolicy.RemoteParent.Present("咖啡"),
            SyncPayloadPolicy.parseParent(JSONObject().put("category_parent_id", "咖啡")),
        )
    }

    @Test
    fun `same tag sets compare case insensitively`() {
        assertTrue(SyncPayloadPolicy.sameTags(listOf("Coffee", "茶"), listOf("茶", "coffee")))
        assertTrue(SyncPayloadPolicy.sameTags(emptyList(), emptyList()))
        assertTrue(!SyncPayloadPolicy.sameTags(listOf("Coffee"), emptyList()))
    }
}
