package com.qingheng.app.data.category

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryCatalogStoreTest {

    private class Fixture(initial: String? = null) {
        var stored: String? = initial
        val store = CategoryCatalogStore(
            loadRaw = { stored },
            saveRaw = { stored = it },
        )
    }

    private fun confirmedStore(revision: Long = 4L): Fixture {
        val fixture = Fixture()
        val applied = fixture.store.applyCatalogSnapshot(
            CategoryCatalogSnapshot(
                serverId = "server-1",
                headRevision = revision,
                rows = listOf(
                    CategoryCatalogRow(
                        key = "咖啡",
                        name = "咖啡",
                        iconKey = "cafe",
                        colorArgb = 1L,
                        revision = revision,
                    ),
                ),
            ),
        )
        assertTrue(applied.saved)
        return fixture
    }

    @Test
    fun addRenameDeleteAndRestoreWorkAsExpected() {
        val fixture = Fixture()
        val store = fixture.store

        val added = store.addCustomCategory("宠物", "pets", 0xFFE8590C).getOrThrow()
        assertEquals("宠物", added.id)
        assertEquals("宠物", added.name)
        assertNotNull("a new category must have a pending create", added.pending)
        assertEquals("宠物", store.displayName("宠物"))
        assertTrue(store.activeCategories().any { it.id == "宠物" })

        val duplicate = store.addCustomCategory(" 宠物 ", "pets", 0xFFE8590C)
        assertTrue(duplicate.isFailure)

        // Renaming only changes the display name: the id (catalog key) stays
        // stable, so every ledger row and budget keeps pointing at the same
        // identity.
        val renamed = store.updateCustomCategory("宠物", "养猫", "pets", 0xFF2F9E44).getOrThrow()
        assertEquals("宠物", renamed.id)
        assertEquals("养猫", renamed.name)
        assertEquals("养猫", store.displayName("宠物"))
        assertEquals("宠物", store.find("养猫")?.id)
        assertTrue(store.activeCategories().any { it.id == "宠物" })

        assertTrue(store.deleteCategory("FOOD").isSuccess)
        assertFalse(store.activeCategories().any { it.id == "FOOD" })
        assertTrue(store.deletedBuiltInCategories().any { it.id == "FOOD" })
        assertTrue(store.restoreBuiltIn("FOOD"))
        assertTrue(store.activeCategories().any { it.id == "FOOD" })

        assertTrue(store.deleteCategory("OTHER").isFailure)
        assertTrue(store.deleteCategory("TRANSFER").isFailure)
    }

    @Test
    fun exportAndImportMergePreservesCustomCategories() {
        val src = Fixture()
        src.store.addCustomCategory("咖啡", "cafe", 0xFF8C6D3F).getOrThrow()
        val exported = src.store.exportJson()

        val dst = Fixture()
        dst.store.addCustomCategory("数码", "phone", 0xFF1C7ED6).getOrThrow()

        val imported = dst.store.importMerge(exported, overwrite = false)
        assertEquals(1, imported)
        assertTrue(dst.store.activeCategories().any { it.id == "咖啡" })
        assertTrue(dst.store.activeCategories().any { it.id == "数码" })
    }

    @Test
    fun renameKeepsTheStableKeyAndSendsAFieldPatch() {
        val fixture = confirmedStore()
        val store = fixture.store
        assertEquals(0, store.pendingCount())

        val renamed = store.updateCustomCategory("咖啡", "咖啡饮品", "cafe", 2L).getOrThrow()
        assertEquals("咖啡", renamed.id)
        assertEquals("咖啡饮品", renamed.name)
        assertEquals(4L, renamed.serverRevision)

        val item = store.pendingPushItems().single()
        assertEquals("咖啡", item.key)
        assertEquals(CategoryPendingChange.ACTION_UPSERT, item.action)
        assertEquals(4L, item.baseRevision)
        assertEquals(
            setOf(CategorySyncFields.NAME, CategorySyncFields.COLOR_ARGB),
            item.patch.present,
        )
        assertEquals("咖啡饮品", item.patch.name)
        assertEquals(2L, item.patch.colorArgb)
        assertEquals("咖啡", item.base?.name)
    }

    @Test
    fun snapshotRefreshesOnlyUnpatchedBaseFieldsAndNeverAdvancesBaseRevision() {
        val fixture = confirmedStore()
        val store = fixture.store
        store.updateCustomCategory("咖啡", "咖啡饮品", "cafe", 2L).getOrThrow()

        // Another device renamed the category and changed the icon. The local
        // pending patch covers only name/color, so the icon baseline refreshes
        // but the patch's base revision must stay at the revision it was
        // authored against: advancing it would let the server skip the
        // three-way merge and overwrite the concurrent name edit.
        val applied = store.applyCatalogSnapshot(
            CategoryCatalogSnapshot(
                serverId = "server-1",
                headRevision = 5,
                rows = listOf(
                    CategoryCatalogRow(
                        key = "咖啡",
                        name = "拿铁",
                        iconKey = "cafe-2",
                        colorArgb = 99L,
                        revision = 5,
                    ),
                ),
            ),
        )
        assertTrue(applied.saved)

        val local = store.find("咖啡")!!
        assertEquals("咖啡饮品", local.name)
        val pending = local.pending!!
        assertEquals(4L, pending.baseRevision)
        assertEquals("咖啡", pending.base?.name)
        assertEquals("cafe-2", pending.base?.iconKey)
        // Patched fields keep the baseline they were authored against; only
        // the untouched icon comes from the newer server row.
        assertEquals(1L, pending.base?.colorArgb)

        val item = store.pendingPushItems().single()
        assertEquals(4L, item.baseRevision)
        assertFalse(CategorySyncFields.ICON_KEY in item.patch.present)
        assertTrue(CategorySyncFields.NAME in item.patch.present)
    }

    @Test
    fun serverTombstoneWinsOverAPendingEditAndReportsTheRemap() {
        val fixture = confirmedStore()
        val store = fixture.store
        store.updateCustomCategory("咖啡", "咖啡饮品", "cafe", 2L).getOrThrow()

        val applied = store.applyCatalogSnapshot(
            CategoryCatalogSnapshot(
                serverId = "server-1",
                headRevision = 5,
                rows = listOf(
                    CategoryCatalogRow(
                        key = "咖啡",
                        name = "咖啡",
                        revision = 5,
                        deletedAtMs = 1_700_000_000_000L,
                        reassignTo = "FOOD",
                    ),
                ),
            ),
        )
        assertTrue(applied.saved)
        assertEquals(listOf(CategoryTombstone("咖啡", "FOOD")), applied.tombstones)
        assertEquals(0, store.pendingCount())

        val deleted = store.find("咖啡")!!
        assertTrue(deleted.isDeleted)
        assertNull(deleted.pending)
        assertEquals("FOOD", deleted.deletedReassignTo)
        assertEquals(listOf(CategoryTombstone("咖啡", "FOOD")), store.confirmedTombstoneMappings())
    }

    @Test
    fun catalogDeleteStaysVisibleUntilTheServerConfirms() {
        val fixture = confirmedStore()
        val store = fixture.store

        assertTrue(store.deleteCategory("咖啡", "FOOD", localOnly = false).isSuccess)
        val pendingDelete = store.find("咖啡")!!
        assertFalse("a pending delete is still visible", pendingDelete.isDeleted)
        assertEquals(CategoryPendingChange.ACTION_DELETE, pendingDelete.pending?.action)

        val item = store.pendingPushItems().single()
        assertEquals(CategoryPendingChange.ACTION_DELETE, item.action)
        assertEquals("FOOD", item.reassignTo)

        val ack = store.acknowledgeCatalogPush(
            key = "咖啡",
            mutationId = item.mutationId,
            ack = CategoryPushAck(status = "deleted", revision = 6),
        )
        assertTrue(ack.saved)
        val deleted = store.find("咖啡")!!
        assertTrue(deleted.isDeleted)
        assertNull(deleted.pending)
        assertEquals(6L, deleted.serverRevision)
        assertEquals(0, store.pendingCount())
        assertEquals(listOf(CategoryTombstone("咖啡", "FOOD")), store.confirmedTombstoneMappings())
    }

    @Test
    fun blockedDeleteKeepsThePendingOperationAndSurfacesTheChildren() {
        val fixture = confirmedStore()
        val store = fixture.store
        store.deleteCategory("咖啡", "FOOD", localOnly = false).getOrThrow()
        val item = store.pendingPushItems().single()

        val ack = store.acknowledgeCatalogPush(
            key = item.key,
            mutationId = item.mutationId,
            ack = CategoryPushAck(
                status = "blocked",
                revision = 5,
                blockedBy = listOf("拿铁"),
            ),
        )
        assertTrue(ack.saved)
        assertTrue(ack.blocked)
        assertTrue(ack.notice.orEmpty().contains("拿铁"))
        assertEquals(CategoryPendingChange.ACTION_DELETE, store.find("咖啡")?.pending?.action)
        assertEquals(1, store.pendingCount())
    }

    @Test
    fun commitFailureKeepsThePreviousInMemoryState() {
        val store = CategoryCatalogStore(
            loadRaw = { null },
            saveRaw = { throw IllegalStateException("disk full") },
        )

        val result = store.addCustomCategory("咖啡", "cafe", 1L)

        assertTrue(result.isFailure)
        assertFalse(store.activeCategories().any { it.id == "咖啡" })
    }

    @Test
    fun builtinHideWaitsForTheFirstSnapshotRevision() {
        val store = Fixture().store
        store.deleteCategory("FOOD", localOnly = false).getOrThrow()
        assertTrue(
            "without a server revision the patch would look like a create",
            store.pendingPushItems().isEmpty(),
        )

        store.applyCatalogSnapshot(
            CategoryCatalogSnapshot(
                serverId = "server-1",
                headRevision = 3,
                rows = listOf(
                    CategoryCatalogRow(
                        key = "FOOD",
                        name = "餐饮",
                        builtin = true,
                        hidden = false,
                        revision = 3,
                    ),
                ),
            ),
        )
        val item = store.pendingPushItems().single()
        assertEquals("FOOD", item.key)
        assertEquals(3L, item.baseRevision)
        assertEquals(true, item.patch.hidden)
        assertEquals(false, item.base?.hidden)

        store.acknowledgeCatalogPush(
            key = "FOOD",
            mutationId = item.mutationId,
            ack = CategoryPushAck(
                status = "applied",
                revision = 4,
                current = CategoryCatalogRow(
                    key = "FOOD",
                    name = "餐饮",
                    builtin = true,
                    hidden = true,
                    revision = 4,
                ),
            ),
        )
        assertTrue(store.find("FOOD")?.isDeleted == true)
        assertEquals(0, store.pendingCount())
    }

    @Test
    fun unknownServerBuiltinStaysAReadOnlyPlaceholder() {
        // SUBSCRIPTION is a known built-in on both sides now (16 keys); use a
        // key only a future server would know.
        val store = Fixture().store
        store.applyCatalogSnapshot(
            CategoryCatalogSnapshot(
                serverId = "server-1",
                headRevision = 2,
                rows = listOf(
                    CategoryCatalogRow(
                        key = "FUTURE_BUILTIN",
                        name = "未来分类",
                        builtin = true,
                        revision = 2,
                    ),
                ),
            ),
        )
        val placeholder = store.find("FUTURE_BUILTIN")!!
        assertTrue(placeholder.isPlaceholder)
        assertTrue(store.updateCustomCategory("FUTURE_BUILTIN", "改名", "more", 1L).isFailure)
        assertTrue(store.deleteCategory("FUTURE_BUILTIN").isFailure)
    }

    @Test
    fun unsupportedServerCompletesPendingDeletesAndClearsPendingCreates() {
        val fixture = confirmedStore()
        val store = fixture.store
        store.deleteCategory("咖啡", "FOOD", localOnly = false).getOrThrow()
        store.addCustomCategory("数码", "phone", 1L).getOrThrow()

        val mappings = store.markCatalogUnsupported("server-1")

        assertEquals(listOf(CategoryTombstone("咖啡", "FOOD")), mappings)
        assertEquals(false, store.meta().supported)
        val deleted = store.find("咖啡")!!
        assertTrue(deleted.isDeleted)
        assertNull(deleted.pending)
        assertEquals("pending upserts cannot be uploaded", 0, store.pendingCount())
        assertNotNull(store.find("数码"))
        assertNull(store.find("数码")?.pending)
        assertEquals(listOf(CategoryTombstone("咖啡", "FOOD")), store.confirmedTombstoneMappings())
    }

    @Test
    fun reconcileAdoptsRawKeysAndNormalizesOnlyProvenBuiltinLabels() {
        val fixture = Fixture()
        val store = fixture.store

        val plan = store.planReconcile(
            transactionCategories = listOf("宠物", "餐饮", "会员订阅", "咖啡"),
            version = 1,
        )
        assertEquals(mapOf("餐饮" to "FOOD", "会员订阅" to "SUBSCRIPTION"), plan.renames)
        assertEquals(2, plan.normalized)
        assertEquals(2, plan.adopted)
        assertTrue(store.commitReconcile(plan, reportJson = """{"version":1}"""))
        assertNotNull(store.find("宠物"))
        assertNotNull(store.find("咖啡"))
        assertTrue(
            "the builtin label is rewritten in Room, not adopted as a custom category",
            store.activeCategories().none { it.id == "餐饮" },
        )
        assertTrue(
            "the SUBSCRIPTION label is a built-in key, not a custom category",
            store.activeCategories().none { it.id == "会员订阅" },
        )
        assertEquals(1, store.meta().reconcilerVersion)
        assertEquals("""{"version":1}""", store.meta().lastReportJson)

        assertTrue(store.planReconcile(listOf("宠物"), version = 1).alreadyDone)
    }

    @Test
    fun reconcileFinishesAnInterruptedTombstoneRemap() {
        val fixture = confirmedStore()
        val store = fixture.store
        store.deleteCategory("咖啡", "FOOD", localOnly = false).getOrThrow()
        val item = store.pendingPushItems().single()
        store.acknowledgeCatalogPush(
            key = item.key,
            mutationId = item.mutationId,
            ack = CategoryPushAck(status = "deleted", revision = 5),
        )

        val plan = store.planReconcile(listOf("咖啡"), version = 1)

        assertEquals(mapOf("咖啡" to "FOOD"), plan.renames)
        assertEquals(1, plan.remapped)
        assertEquals(0, plan.adopted)
        assertTrue(store.commitReconcile(plan, reportJson = null))
    }

    @Test
    fun reconcileNeverStealsRowsFromACustomDisplayName() {
        val store = Fixture().store
        store.addCustomCategory("coffee", "cafe", 1L).getOrThrow()
        store.updateCustomCategory("coffee", "咖啡", "cafe", 1L).getOrThrow()

        val plan = store.planReconcile(listOf("咖啡"), version = 1)

        assertEquals(1, plan.ambiguous)
        assertEquals(0, plan.adopted)
        assertTrue(plan.renames.isEmpty())
    }

    @Test
    fun staleAckAfterASecondEditIsIgnored() {
        val fixture = confirmedStore()
        val store = fixture.store
        store.updateCustomCategory("咖啡", "咖啡饮品", "cafe", 2L).getOrThrow()
        val first = store.pendingPushItems().single()

        // A second local edit allocates a new mutation id while the earlier
        // payload may still be in flight; the response for that earlier
        // payload must not clear the newer pending change.
        store.updateCustomCategory("咖啡", "咖啡饮品", "cafe-2", 3L).getOrThrow()
        val ack = store.acknowledgeCatalogPush(
            key = first.key,
            mutationId = first.mutationId,
            ack = CategoryPushAck(status = "applied", revision = 5),
        )
        assertTrue(ack.saved)
        assertTrue(ack.stale)
        assertEquals(1, store.pendingCount())

        store.acknowledgeCatalogPush(
            key = "咖啡",
            mutationId = "some-other-mutation",
            ack = CategoryPushAck(status = "applied", revision = 6),
        )
        assertEquals(1, store.pendingCount())
    }
}
