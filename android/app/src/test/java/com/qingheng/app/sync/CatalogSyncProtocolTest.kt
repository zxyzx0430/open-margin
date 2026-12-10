package com.qingheng.app.sync

import com.qingheng.app.data.category.CategoryPushAck
import com.qingheng.app.data.category.CategoryPushItem
import com.qingheng.app.data.category.CategoryRemoteFields
import com.qingheng.app.data.category.CategorySyncFields
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exact wire shapes for `GET /api/v2/sync/catalog` and `catalog/push`
 * (plan §4.3/§4.4). These are pure JSON so a server change that renames a
 * field fails here before it reaches a device.
 */
class CatalogSyncProtocolTest {

    @Test
    fun `legacy mismatch confirms already applied fields or reports their differences`() {
        val sent = JSONObject("""{"patch":{"name":"Green tea","parent_key":null}}""")
        val receipt = JSONObject("""{"status":"conflict","revision":2,
            "current":{"key":"tea","name":"Green tea","icon_key":"coffee","parent_key":null}}""")
        assertEquals("replayed", CatalogSyncProtocol.reconcilePushMismatch(receipt, sent).status)

        receipt.getJSONObject("current").put("parent_key", "FOOD")
        val conflict = CatalogSyncProtocol.reconcilePushMismatch(receipt, sent)
        assertEquals("conflict", conflict.status)
        assertEquals(listOf("parent_key"), conflict.conflicts)
    }

    @Test
    fun `snapshot category rows keep every optional field`() {
        val row = CatalogSyncProtocol.parseCategoryRow(
            JSONObject(
                """{
                    "key":"咖啡",
                    "name":"咖啡豆",
                    "icon_key":"cafe",
                    "color_argb":123,
                    "parent_key":"FOOD",
                    "builtin":false,
                    "hidden":true,
                    "deleted_at_ms":99,
                    "reassign_to":"OTHER",
                    "revision":7,
                    "created_by":"android"
                }""",
            ),
        )!!
        assertEquals("咖啡", row.key)
        assertEquals("咖啡豆", row.name)
        assertEquals("cafe", row.iconKey)
        assertEquals(123L, row.colorArgb)
        assertEquals("FOOD", row.parentKey)
        assertFalse(row.builtin)
        assertTrue(row.hidden)
        assertEquals(99L, row.deletedAtMs)
        assertEquals("OTHER", row.reassignTo)
        assertEquals(7L, row.revision)
        assertEquals("android", row.createdBy)
    }

    @Test
    fun `snapshot parsing tolerates missing optionals and skips blank keys`() {
        val row = CatalogSyncProtocol.parseCategoryRow(
            JSONObject().put("key", "拿铁").put("deleted_at_ms", 0),
        )!!
        assertEquals("拿铁", row.name)
        assertNull(row.iconKey)
        assertNull(row.colorArgb)
        assertNull(row.parentKey)
        assertNull("zero is not a tombstone", row.deletedAtMs)
        assertFalse(row.builtin)
        assertNull(CatalogSyncProtocol.parseCategoryRow(JSONObject().put("key", " ")))
        assertEquals(
            1,
            CatalogSyncProtocol.parseCategoryRows(
                JSONArray()
                    .put(JSONObject().put("key", ""))
                    .put(JSONObject().put("key", "茶")),
            ).size,
        )
    }

    @Test
    fun `tag rows carry key name color icon revision and tombstone`() {
        val row = CatalogSyncProtocol.parseTagRow(
            JSONObject(
                """{"key":"coffee","name":"咖啡","color_argb":9,"icon":"cafe",
                    "deleted_at_ms":1234,"revision":3,"created_by":"server"}""",
            ),
        )!!
        assertEquals("coffee", row.key)
        assertEquals("咖啡", row.name)
        assertEquals(9L, row.colorArgb)
        assertEquals("cafe", row.icon)
        assertEquals(1234L, row.deletedAtMs)
        assertEquals(3L, row.revision)
        assertEquals("server", row.createdBy)
        assertEquals(
            "an old server without the icon field reads as empty, never as a crash",
            "",
            CatalogSyncProtocol.parseTagRow(JSONObject().put("key", "tea"))!!.icon,
        )
        assertNull(CatalogSyncProtocol.parseTagRow(JSONObject().put("key", "")))
    }

    @Test
    fun `push body carries explicit nulls and the three-way fields`() {
        val body = CatalogSyncProtocol.pushBody(
            listOf(
                CategoryPushItem(
                    key = "咖啡",
                    action = "delete",
                    mutationId = "m-delete",
                    baseRevision = 3,
                    reassignTo = "OTHER",
                ),
                CategoryPushItem(
                    key = "拿铁",
                    action = "upsert",
                    mutationId = "m-create",
                    baseRevision = 0,
                    create = CategoryRemoteFields(
                        present = CategorySyncFields.ALL,
                        name = "拿铁",
                        iconKey = "cafe",
                        colorArgb = 5,
                        parentId = null,
                        hidden = false,
                    ),
                ),
                CategoryPushItem(
                    key = "茶",
                    action = "upsert",
                    mutationId = "m-patch",
                    baseRevision = 4,
                    base = CategoryRemoteFields(
                        present = setOf(CategorySyncFields.NAME),
                        name = "茶",
                    ),
                    patch = CategoryRemoteFields(
                        present = setOf(CategorySyncFields.NAME),
                        name = "茶饮",
                    ),
                ),
            ),
        )

        assertEquals(1, body.getInt("protocol"))
        val operations = body.getJSONArray("operations")
        assertEquals(3, operations.length())

        val delete = operations.getJSONObject(0)
        assertEquals("m-delete", delete.getString("mutation_id"))
        assertEquals("category", delete.getString("entity"))
        assertEquals("咖啡", delete.getString("key"))
        assertEquals("delete", delete.getString("action"))
        assertEquals(3L, delete.getLong("base_revision"))
        assertTrue(delete.isNull("base"))
        assertTrue(delete.isNull("patch"))
        assertTrue(delete.isNull("create"))
        assertEquals("OTHER", delete.getString("reassign_to"))

        val create = operations.getJSONObject(1)
        assertEquals("m-create", create.getString("mutation_id"))
        assertTrue(create.isNull("base"))
        assertTrue(create.isNull("patch"))
        val createFields = create.getJSONObject("create")
        assertEquals("拿铁", createFields.getString("name"))
        assertEquals("cafe", createFields.getString("icon_key"))
        assertEquals(5L, createFields.getLong("color_argb"))
        assertTrue(createFields.isNull("parent_key"))
        assertFalse(createFields.getBoolean("hidden"))

        val patch = operations.getJSONObject(2)
        assertEquals("m-patch", patch.getString("mutation_id"))
        assertEquals(4L, patch.getLong("base_revision"))
        assertEquals("茶", patch.getJSONObject("base").getString("name"))
        assertEquals("茶饮", patch.getJSONObject("patch").getString("name"))
        assertTrue(patch.isNull("create"))
    }

    @Test
    fun `push acks expose status revision current and conflicts`() {
        val ack = CatalogSyncProtocol.parsePushAck(
            JSONObject(
                """{
                    "status":"conflict",
                    "revision":9,
                    "current":{"key":"咖啡","name":"拿铁","revision":9},
                    "conflicts":["name","color_argb"],
                    "blocked_by":["茶"]
                }""",
            ),
        )
        assertEquals("conflict", ack.status)
        assertEquals(9L, ack.revision)
        assertEquals("拿铁", ack.current?.name)
        assertEquals(listOf("name", "color_argb"), ack.conflicts)
        assertEquals(listOf("茶"), ack.blockedBy)
        assertEquals(0, ack.reassignedTransactions)
        assertEquals(
            CategoryPushAck(status = "deleted", revision = 2),
            CatalogSyncProtocol.parsePushAck(JSONObject().put("status", "deleted").put("revision", 2)),
        )
    }

    @Test
    fun `delete ack reports the rows the server reassigned`() {
        val ack = CatalogSyncProtocol.parsePushAck(
            JSONObject(
                """{"status":"applied","revision":7,
                    "reassigned":{"transactions":12,"splits":0,"rules":1}}""",
            ),
        )
        assertEquals(12, ack.reassignedTransactions)
        val malformed = CatalogSyncProtocol.parsePushAck(
            JSONObject().put("status", "applied").put("revision", 7).put("reassigned", "n/a"),
        )
        assertEquals(0, malformed.reassignedTransactions)
    }

    @Test
    fun `snapshot identity and unsupported endpoints are explicit`() {
        assertTrue(CatalogSyncProtocol.identityMatches(null, "server-1"))
        assertFalse(
            "a document without an identity cannot bind a paired server",
            CatalogSyncProtocol.identityMatches("server-1", null),
        )
        assertTrue(CatalogSyncProtocol.identityMatches("server-1", "server-1"))
        assertFalse(CatalogSyncProtocol.identityMatches("server-2", "server-1"))

        assertTrue(CatalogSyncProtocol.isUnsupportedStatus(404))
        assertTrue(CatalogSyncProtocol.isUnsupportedStatus(405))
        assertTrue(CatalogSyncProtocol.isUnsupportedStatus(501))
        assertFalse(CatalogSyncProtocol.isUnsupportedStatus(400))
        assertFalse(CatalogSyncProtocol.isUnsupportedStatus(500))
        assertTrue("422 is a validation failure, not a missing endpoint", CatalogSyncProtocol.isValidationStatus(422))
        assertFalse(CatalogSyncProtocol.isValidationStatus(404))
    }
}
