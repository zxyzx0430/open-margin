package com.qingheng.app.data.category

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two-level category hierarchy: storage, guards and legacy JSON decoding. */
class CategoryHierarchyTest {

    private fun store(initialJson: String? = null): Pair<CategoryCatalogStore, () -> String?> {
        var stored: String? = initialJson
        val store = CategoryCatalogStore(
            loadRaw = { stored },
            saveRaw = { stored = it },
        )
        return store to { stored }
    }

    @Test
    fun `a child can be added under a custom or built-in top-level category`() {
        val (store, _) = store()
        store.addCustomCategory("咖啡", "cafe", 0xFF8C6D3F).getOrThrow()
        val child = store.addCustomCategory("拿铁", "cafe", 0xFF2F9E44, parentId = "咖啡").getOrThrow()

        assertEquals("咖啡", child.parentId)
        assertEquals(listOf("拿铁"), store.childrenOf("咖啡").map { it.id })
        assertEquals("咖啡", store.parentOf("拿铁")?.id)

        val builtInChild = store.addCustomCategory("午餐", "restaurant", 0xFFE8590C, parentId = "FOOD")
            .getOrThrow()
        assertEquals("FOOD", builtInChild.parentId)
        assertEquals(listOf("午餐"), store.childrenOf("FOOD").map { it.id })
    }

    @Test
    fun `three levels are rejected when adding, re-parenting or importing`() {
        val (store, _) = store()
        store.addCustomCategory("咖啡", "cafe", 0xFF8C6D3F).getOrThrow()
        store.addCustomCategory("拿铁", "cafe", 0xFF2F9E44, parentId = "咖啡").getOrThrow()

        assertTrue(
            "a child cannot itself be a parent",
            store.addCustomCategory("燕麦拿铁", "cafe", 0xFF2F9E44, parentId = "拿铁").isFailure,
        )
        assertTrue(
            "a category with children cannot become a child",
            store.setCategoryParent("咖啡", "FOOD").isFailure,
        )
        assertTrue(
            "a built-in cannot become a child",
            store.setCategoryParent("FOOD", "咖啡").isFailure,
        )
        assertTrue(store.setCategoryParent("拿铁", "拿铁").isFailure)

        val legacyGrandchild = """{"custom":[
            {"id":"咖啡","name":"咖啡","iconKey":"cafe","colorArgb":1},
            {"id":"拿铁","name":"拿铁","iconKey":"cafe","colorArgb":1,"parentId":"咖啡"},
            {"id":"燕麦拿铁","name":"燕麦拿铁","iconKey":"cafe","colorArgb":1,"parentId":"拿铁"}
        ],"deletedBuiltIns":[]}"""
        val (imported, _) = store()
        imported.importMerge(legacyGrandchild, overwrite = true)
        assertNull(
            "grandchildren are flattened instead of making the catalog unusable",
            imported.find("燕麦拿铁")?.parentId,
        )
        assertEquals("咖啡", imported.find("拿铁")?.parentId)
    }

    @Test
    fun `deleting a parent is refused until its children are moved or deleted`() {
        val (store, _) = store()
        store.addCustomCategory("咖啡", "cafe", 0xFF8C6D3F).getOrThrow()
        store.addCustomCategory("拿铁", "cafe", 0xFF2F9E44, parentId = "咖啡").getOrThrow()

        assertTrue(store.deleteCategory("咖啡").isFailure)
        assertTrue(store.activeCategories().any { it.id == "咖啡" })

        assertTrue(store.setCategoryParent("拿铁", null).isSuccess)
        assertTrue(store.deleteCategory("咖啡").isSuccess)
        assertFalse(store.activeCategories().any { it.id == "咖啡" })
    }

    @Test
    fun `renaming a parent keeps the stable key and the child's stored parent id`() {
        val (store, json) = store()
        store.addCustomCategory("咖啡", "cafe", 0xFF8C6D3F).getOrThrow()
        store.addCustomCategory("拿铁", "cafe", 0xFF2F9E44, parentId = "咖啡").getOrThrow()

        val renamed = store.updateCustomCategory("咖啡", "咖啡饮品", "cafe", 0xFF8C6D3F).getOrThrow()

        // The id is the catalog key and never changes: ledger rows, statistics
        // and budgets keep pointing at the same category.
        assertEquals("咖啡", renamed.id)
        assertEquals("咖啡饮品", renamed.name)
        assertEquals("咖啡", store.find("拿铁")?.parentId)
        assertEquals(listOf("拿铁"), store.childrenOf("咖啡").map { it.id })
        assertEquals(listOf("拿铁"), store.childrenOf("咖啡饮品").map { it.id })
        assertTrue(json()!!.contains("\"parentId\":\"咖啡\""))
    }

    @Test
    fun `export and import preserve hierarchy and old json without parentId stays top-level`() {
        val (source, _) = store()
        source.addCustomCategory("咖啡", "cafe", 0xFF8C6D3F).getOrThrow()
        source.addCustomCategory("拿铁", "cafe", 0xFF2F9E44, parentId = "咖啡").getOrThrow()

        val exported = source.exportJson()
        assertTrue(exported.contains("\"parentId\":\"咖啡\""))
        val (destination, _) = store()
        destination.importMerge(exported, overwrite = true)
        assertEquals("咖啡", destination.find("拿铁")?.parentId)
        assertEquals(listOf("拿铁"), destination.childrenOf("咖啡").map { it.id })

        val oldJson = """{"custom":[
            {"id":"数码","name":"数码","iconKey":"phone","colorArgb":1}
        ],"deletedBuiltIns":[]}"""
        val (old, _) = store()
        old.importMerge(oldJson, overwrite = true)
        assertEquals("数码", old.find("数码")?.id)
        assertNull(old.find("数码")?.parentId)
    }

    @Test
    fun `a parent learned from sync only touches an existing custom category`() {
        val (store, _) = store()
        store.addCustomCategory("咖啡", "cafe", 0xFF8C6D3F).getOrThrow()
        store.addCustomCategory("拿铁", "cafe", 0xFF2F9E44).getOrThrow()

        assertFalse("unknown categories are never invented from a transaction payload", store.applySyncedParent("未知", "咖啡"))
        assertFalse("built-ins stay top-level", store.applySyncedParent("FOOD", "咖啡"))
        assertTrue(store.applySyncedParent("拿铁", "咖啡"))
        assertEquals("咖啡", store.find("拿铁")?.parentId)
        assertTrue(store.applySyncedParent("拿铁", null))
        assertNull(store.find("拿铁")?.parentId)
    }

    @Test
    fun `local hierarchy edits notify the sync queue and sync-applied parents do not`() {
        val events = mutableListOf<Set<String>>()
        var stored: String? = null
        val store = CategoryCatalogStore(
            loadRaw = { stored },
            saveRaw = { stored = it },
            onHierarchyChanged = { events += it },
        )
        store.addCustomCategory("咖啡", "cafe", 0xFF8C6D3F).getOrThrow()
        assertTrue("a top-level category has no hierarchy to publish", events.isEmpty())

        store.addCustomCategory("拿铁", "cafe", 0xFF2F9E44, parentId = "咖啡").getOrThrow()
        assertEquals(listOf(setOf("拿铁")), events.toList())

        store.setCategoryParent("拿铁", null)
        assertEquals(setOf("拿铁"), events.last())

        assertTrue(store.applySyncedParent("拿铁", "咖啡"))
        assertEquals("a server-provided parent must not queue a local edit", 2, events.size)

        store.updateCustomCategory("咖啡", "咖啡饮品", "cafe", 0xFF8C6D3F).getOrThrow()
        assertEquals(
            "a rename only changes the display name; the parent key is unchanged",
            2,
            events.size,
        )

        val imported = """{"custom":[
            {"id":"交通","name":"交通","iconKey":"car","colorArgb":1},
            {"id":"地铁","name":"地铁","iconKey":"car","colorArgb":1,"parentId":"交通"}
        ],"deletedBuiltIns":[]}"""
        store.importMerge(imported, overwrite = true)
        assertEquals("only the imported category whose parent appeared is queued", setOf("地铁"), events.last())
    }

    @Test
    fun `parent links include built-ins and every active custom category`() {
        val (store, _) = store()
        store.addCustomCategory("咖啡", "cafe", 0xFF8C6D3F).getOrThrow()
        store.addCustomCategory("拿铁", "cafe", 0xFF2F9E44, parentId = "咖啡").getOrThrow()
        store.deleteCategory("FOOD")

        val links = store.allParentLinks()
        assertEquals("咖啡", links["拿铁"])
        assertNull(links["咖啡"])
        assertNull("built-ins can be parents and are always top-level", links["TRANSPORT"])
        assertFalse("deleted categories are not offered to sync", links.containsKey("FOOD"))
    }
}
