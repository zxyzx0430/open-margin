package com.qingheng.app.data.category

import android.content.Context
import android.content.SharedPreferences
import com.qingheng.app.data.local.entity.TransactionCategory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.UUID

data class CategoryDefinition(
    val id: String,
    val name: String,
    val iconKey: String,
    val colorArgb: Long,
    val isBuiltIn: Boolean,
    val isLocked: Boolean = false,
    val isDeleted: Boolean = false,
    /**
     * Parent category id, or null for a top-level category. Only custom
     * categories may be children; hierarchy is capped at two levels.
     */
    val parentId: String? = null,
    /** Last server revision this device has applied (0 = never confirmed). */
    val serverRevision: Long = 0L,
    /** Custom-category tombstone. Built-ins express deletion through [isDeleted]. */
    val deletedAtMs: Long? = null,
    /** Server hint for diagnostics; never used as identity. */
    val createdBy: String? = null,
    /** Local changes that still have to reach the server. */
    val pending: CategoryPendingChange? = null,
    /**
     * A catalog row this device learned from the server but does not know as a
     * built-in/enum (for example a newer server's `SUBSCRIPTION`). It is
     * usable for bookkeeping but must not be renamed or deleted from the
     * category manager.
     */
    val isPlaceholder: Boolean = false,
    /** Where a confirmed tombstone's transactions were reassigned. */
    val deletedReassignTo: String? = null,
)

data class CategoryIconPreset(
    val key: String,
    val label: String,
)

/** Wire field names shared by the catalog JSON and the sync payload. */
object CategorySyncFields {
    const val NAME = "name"
    const val ICON_KEY = "icon_key"
    const val COLOR_ARGB = "color_argb"
    const val PARENT_KEY = "parent_key"
    const val HIDDEN = "hidden"

    val ALL: Set<String> = setOf(NAME, ICON_KEY, COLOR_ARGB, PARENT_KEY, HIDDEN)
}

/**
 * A set of catalog fields with explicit presence. Presence matters because a
 * null `parent_key` is a real value ("top level"), while an absent field means
 * "this side did not change it".
 */
data class CategoryRemoteFields(
    val present: Set<String> = emptySet(),
    val name: String? = null,
    val iconKey: String? = null,
    val colorArgb: Long? = null,
    val parentId: String? = null,
    val hidden: Boolean? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        if (CategorySyncFields.NAME in present) put(CategorySyncFields.NAME, name ?: JSONObject.NULL)
        if (CategorySyncFields.ICON_KEY in present) put(CategorySyncFields.ICON_KEY, iconKey ?: JSONObject.NULL)
        if (CategorySyncFields.COLOR_ARGB in present) {
            if (colorArgb == null) put(CategorySyncFields.COLOR_ARGB, JSONObject.NULL)
            else put(CategorySyncFields.COLOR_ARGB, colorArgb)
        }
        if (CategorySyncFields.PARENT_KEY in present) {
            put(CategorySyncFields.PARENT_KEY, parentId ?: JSONObject.NULL)
        }
        if (CategorySyncFields.HIDDEN in present) put(CategorySyncFields.HIDDEN, hidden ?: false)
    }

    companion object {
        fun fromJson(source: JSONObject?): CategoryRemoteFields? {
            if (source == null) return null
            val present = linkedSetOf<String>()
            for (field in CategorySyncFields.ALL) if (source.has(field)) present += field
            if (present.isEmpty()) return null
            return CategoryRemoteFields(
                present = present,
                name = if (CategorySyncFields.NAME in present && !source.isNull(CategorySyncFields.NAME)) {
                    source.optString(CategorySyncFields.NAME)
                } else {
                    null
                },
                iconKey = if (CategorySyncFields.ICON_KEY in present && !source.isNull(CategorySyncFields.ICON_KEY)) {
                    source.optString(CategorySyncFields.ICON_KEY)
                } else {
                    null
                },
                colorArgb = if (CategorySyncFields.COLOR_ARGB in present && !source.isNull(CategorySyncFields.COLOR_ARGB)) {
                    source.optLong(CategorySyncFields.COLOR_ARGB)
                } else {
                    null
                },
                parentId = if (CategorySyncFields.PARENT_KEY in present && !source.isNull(CategorySyncFields.PARENT_KEY)) {
                    source.optString(CategorySyncFields.PARENT_KEY).trim().ifEmpty { null }
                } else {
                    null
                },
                hidden = if (CategorySyncFields.HIDDEN in present) {
                    source.optBoolean(CategorySyncFields.HIDDEN)
                } else {
                    null
                },
            )
        }
    }
}

data class CategoryPendingChange(
    val mutationId: String,
    val action: String = ACTION_UPSERT,
    val baseRevision: Long = 0L,
    /** Fields as the server last showed them, used for three-way merge. */
    val base: CategoryRemoteFields? = null,
    /** Fields this device changed since [base]. */
    val patched: Set<String> = emptySet(),
    /** Delete only: where the server should move this category's rows. */
    val reassignTo: String? = null,
) {
    companion object {
        const val ACTION_UPSERT = "upsert"
        const val ACTION_DELETE = "delete"
    }
}

/** One category row from `GET /api/v2/sync/catalog`. */
data class CategoryCatalogRow(
    val key: String,
    val name: String,
    val iconKey: String? = null,
    val colorArgb: Long? = null,
    val parentKey: String? = null,
    val builtin: Boolean = false,
    val hidden: Boolean = false,
    val deletedAtMs: Long? = null,
    val reassignTo: String? = null,
    val revision: Long = 0L,
    val createdBy: String? = null,
)

data class CategoryTombstone(
    val key: String,
    val reassignTo: String,
)

data class CategoryCatalogSnapshot(
    val serverId: String?,
    val headRevision: Long,
    val rows: List<CategoryCatalogRow>,
)

data class CategoryCatalogApplyResult(
    val saved: Boolean = false,
    val adopted: Int = 0,
    val updated: Int = 0,
    val ignored: Int = 0,
    val tombstones: List<CategoryTombstone> = emptyList(),
    val identityMismatch: Boolean = false,
    val staleSnapshot: Boolean = false,
    val warnings: List<String> = emptyList(),
)

/** One pending operation ready to be serialized for `catalog/push`. */
data class CategoryPushItem(
    val key: String,
    val action: String,
    val mutationId: String,
    val baseRevision: Long,
    val base: CategoryRemoteFields? = null,
    val create: CategoryRemoteFields? = null,
    val patch: CategoryRemoteFields = CategoryRemoteFields(),
    val reassignTo: String? = null,
)

data class CategoryPushAck(
    val status: String,
    val revision: Long,
    val current: CategoryCatalogRow? = null,
    val conflicts: List<String> = emptyList(),
    val blockedBy: List<String> = emptyList(),
    /** Delete acks: ledger rows the server itself reassigned. */
    val reassignedTransactions: Int = 0,
)

data class CategoryAckResult(
    val saved: Boolean = false,
    val stale: Boolean = false,
    val blocked: Boolean = false,
    val notice: String? = null,
)

data class CategoryCatalogMeta(
    val serverId: String? = null,
    val headRevision: Long = 0L,
    val supported: Boolean? = null,
    val reconcilerVersion: Int = 0,
    val lastReportJson: String? = null,
)

/**
 * Result of planning the startup reconciler. [nextState] is only written when
 * the caller has successfully applied [renames] to Room.
 */
internal data class CategoryReconcilePlan(
    val nextState: PersistedState,
    val alreadyDone: Boolean = false,
    /** Transaction category strings the caller must rewrite in Room. */
    val renames: Map<String, String> = emptyMap(),
    /** Of [renames], how many came from the proven built-in label table. */
    val normalized: Int = 0,
    /** Of [renames], how many finished an interrupted tombstone remap. */
    val remapped: Int = 0,
    val adopted: Int = 0,
    val ambiguous: Int = 0,
    val duplicates: List<List<String>> = emptyList(),
)

object CategoryPresets {
    val ICONS: List<CategoryIconPreset> = listOf(
        CategoryIconPreset("restaurant", "餐饮"),
        CategoryIconPreset("cafe", "饮品"),
        CategoryIconPreset("subway", "交通"),
        CategoryIconPreset("car", "出行"),
        CategoryIconPreset("flight", "旅行"),
        CategoryIconPreset("shopping", "购物"),
        CategoryIconPreset("esports", "娱乐"),
        CategoryIconPreset("home", "住房"),
        CategoryIconPreset("bolt", "水电"),
        CategoryIconPreset("medical", "医疗"),
        CategoryIconPreset("school", "教育"),
        CategoryIconPreset("subscription", "订阅"),
        CategoryIconPreset("fitness", "运动"),
        CategoryIconPreset("pets", "宠物"),
        CategoryIconPreset("phone", "数码"),
        CategoryIconPreset("payments", "工资"),
        CategoryIconPreset("star", "奖金"),
        CategoryIconPreset("savings", "理财"),
        CategoryIconPreset("health", "保险"),
        CategoryIconPreset("gift", "红包"),
        CategoryIconPreset("more", "其他"),
    )

    val COLORS: List<Long> = listOf(
        0xFFE8590C,
        0xFF74B816,
        0xFFFAB005,
        0xFF2F9E44,
        0xFF0CA678,
        0xFF1098AD,
        0xFF1C7ED6,
        0xFF4263EB,
        0xFF7048E8,
        0xFFAE3EC9,
        0xFFE64980,
        0xFFF03E3E,
        0xFF8C6D3F,
    )

    fun builtInIconKey(category: TransactionCategory): String = when (category) {
        TransactionCategory.FOOD -> "restaurant"
        TransactionCategory.TRANSPORT -> "subway"
        TransactionCategory.SHOPPING -> "shopping"
        TransactionCategory.ENTERTAINMENT -> "esports"
        TransactionCategory.HOUSING -> "home"
        TransactionCategory.UTILITIES -> "bolt"
        TransactionCategory.HEALTH -> "medical"
        TransactionCategory.EDUCATION -> "school"
        TransactionCategory.SUBSCRIPTION -> "subscription"
        TransactionCategory.SALARY -> "payments"
        TransactionCategory.BONUS -> "star"
        TransactionCategory.INVESTMENT -> "savings"
        TransactionCategory.INSURANCE -> "health"
        TransactionCategory.GIFT -> "gift"
        TransactionCategory.TRANSFER -> "swap"
        TransactionCategory.OTHER -> "more"
    }

    fun builtInColorArgb(category: TransactionCategory): Long = when (category) {
        TransactionCategory.FOOD -> 0xFFE8590C
        TransactionCategory.EDUCATION -> 0xFF74B816
        TransactionCategory.SUBSCRIPTION -> 0xFF862E9C
        TransactionCategory.BONUS -> 0xFFFAB005
        TransactionCategory.SALARY -> 0xFF2F9E44
        TransactionCategory.UTILITIES -> 0xFF0CA678
        TransactionCategory.INVESTMENT -> 0xFF1098AD
        TransactionCategory.TRANSPORT -> 0xFF1C7ED6
        TransactionCategory.INSURANCE -> 0xFF4263EB
        TransactionCategory.HOUSING -> 0xFF7048E8
        TransactionCategory.SHOPPING -> 0xFFAE3EC9
        TransactionCategory.ENTERTAINMENT -> 0xFFE64980
        TransactionCategory.GIFT -> 0xFFF03E3E
        TransactionCategory.HEALTH -> 0xFF8C6D3F
        TransactionCategory.TRANSFER -> 0xFF343A40
        TransactionCategory.OTHER -> 0xFF868E96
    }
}

internal data class BuiltinSyncState(
    val serverRevision: Long = 0L,
    val pending: CategoryPendingChange? = null,
)

internal data class CatalogMetaState(
    val serverId: String? = null,
    val headRevision: Long = 0L,
    val supported: Boolean? = null,
    val reconcilerVersion: Int = 0,
    val lastReportJson: String? = null,
)

internal data class PersistedState(
    val custom: List<CategoryDefinition> = emptyList(),
    val deletedBuiltIns: Set<String> = emptySet(),
    val builtIns: Map<String, BuiltinSyncState> = emptyMap(),
    val catalog: CatalogMetaState = CatalogMetaState(),
)

/**
 * Pure JVM-testable store for built-in + custom categories.
 *
 * Identity model (v1.50+): a custom category's [CategoryDefinition.id] is the
 * normalized name it was created with and never changes. Renaming only
 * changes [CategoryDefinition.name]; ledger rows keep storing the key, so
 * statistics, budgets and historical rows keep pointing at the same identity.
 * Deletion is a tombstone plus a pending server operation, not a local
 * transaction rewrite.
 */
class CategoryCatalogStore(
    private val loadRaw: () -> String? = { null },
    /**
     * Persist one complete catalog document. Production must use
     * `SharedPreferences.commit()` and throw when it returns false; the store
     * keeps the previous in-memory state in that case.
     */
    private val saveRaw: (String) -> Unit = {},
    /**
     * Notifies the sync queue that these categories' hierarchy changed
     * locally. Sync-applied parents never call this: the server is already
     * the source of that value and marking rows dirty would echo it back.
     */
    private val onHierarchyChanged: (Set<String>) -> Unit = {},
    /** Previous known-good document, used only when the primary one is corrupt. */
    private val loadBackupRaw: () -> String? = { null },
) {
    private val lock = Any()
    private val _categories = MutableStateFlow(buildAll(loadState()))
    val categories: StateFlow<List<CategoryDefinition>> = _categories.asStateFlow()

    fun activeCategories(): List<CategoryDefinition> =
        _categories.value.filter { !it.isDeleted }

    fun deletedBuiltInCategories(): List<CategoryDefinition> =
        _categories.value.filter { it.isBuiltIn && it.isDeleted }

    /** Exact key first, then a legacy name match. */
    fun find(categoryKey: String): CategoryDefinition? =
        _categories.value.firstOrNull { it.id == categoryKey }
            ?: _categories.value.firstOrNull { it.name == categoryKey }

    fun displayName(categoryKey: String): String {
        find(categoryKey)?.let { return it.name }
        return TransactionCategory.entries.firstOrNull { it.name == categoryKey }?.displayName
            ?: categoryKey
    }

    /** Direct children of [categoryKey]; empty for an unknown/deleted category. */
    fun childrenOf(categoryKey: String): List<CategoryDefinition> {
        val target = find(categoryKey)?.takeIf { !it.isDeleted } ?: return emptyList()
        return activeCategories().filter { it.parentId == target.id }
    }

    fun parentOf(categoryKey: String): CategoryDefinition? {
        val target = find(categoryKey) ?: return null
        val parentId = target.parentId ?: return null
        return _categories.value.firstOrNull { it.id == parentId && !it.isDeleted }
    }

    /**
     * Snapshot for the sync payload: every active category mapped to its
     * parent (null = top level). Built-ins are included so a child can point
     * at one; unknown categories are absent, which keeps an older payload from
     * clearing a parent the local catalog never knew about.
     */
    fun allParentLinks(): Map<String, String?> = synchronized(lock) {
        _categories.value
            .filterNot { it.isDeleted }
            .associate { it.id to it.parentId }
    }

    fun addCustomCategory(
        rawName: String,
        iconKey: String,
        colorArgb: Long,
        parentId: String? = null,
    ): Result<CategoryDefinition> = synchronized(lock) {
        val name = normalizeCategoryName(rawName)
        if (name.isEmpty()) return Result.failure(IllegalArgumentException("分类名称不能为空"))
        if (name.length > MAX_NAME_LENGTH) {
            return Result.failure(IllegalArgumentException("分类名称最多 $MAX_NAME_LENGTH 个字"))
        }
        if (isReservedName(name)) {
            return Result.failure(IllegalArgumentException("这个名称是系统分类保留名称"))
        }
        val state = loadState()
        val current = buildAll(state)
        if (current.any {
                !it.isDeleted && (it.id == name || sameFold(it.name, name))
            }
        ) {
            return Result.failure(IllegalArgumentException("已存在同名分类"))
        }
        val resolvedParent = if (parentId == null) {
            null
        } else {
            resolveParent(current, parentId)
                ?: return Result.failure(IllegalArgumentException("父分类不存在或层级超过两级"))
        }
        val created = CategoryDefinition(
            id = name,
            name = name,
            iconKey = iconKey,
            colorArgb = colorArgb,
            isBuiltIn = false,
            isLocked = false,
            isDeleted = false,
            parentId = resolvedParent?.id,
            serverRevision = 0L,
            createdBy = "local",
            pending = CategoryPendingChange(
                mutationId = UUID.randomUUID().toString(),
                action = CategoryPendingChange.ACTION_UPSERT,
                baseRevision = 0L,
                base = null,
                // A create owns every field locally. Keeping the same set here
                // means a concurrent server row (same key) becomes a normal
                // three-way patch instead of a silently empty one.
                patched = CategorySyncFields.ALL,
            ),
        )
        val next = state.copy(custom = state.custom.filterNot { it.id == name } + created)
        if (!persist(next)) return Result.failure(saveFailure())
        if (resolvedParent != null) onHierarchyChanged(setOf(created.id))
        Result.success(created)
    }

    /**
     * Re-parents a custom category. `parentId = null` promotes it back to the
     * top level; a category that already has children cannot become a child,
     * and a built-in category always stays top-level.
     */
    fun setCategoryParent(id: String, parentId: String?): Result<CategoryDefinition> =
        synchronized(lock) {
            val state = loadState()
            val target = state.custom.firstOrNull { it.id == id }
                ?: return Result.failure(IllegalArgumentException("仅支持调整自定义分类的层级"))
            if (target.pending?.action == CategoryPendingChange.ACTION_DELETE) {
                return Result.failure(IllegalArgumentException("分类正在等待删除"))
            }
            val current = buildAll(state)
            if (parentId != null) {
                if (parentId == id) {
                    return Result.failure(IllegalArgumentException("分类不能成为自己的父分类"))
                }
                val parent = resolveParent(current, parentId)
                    ?: return Result.failure(IllegalArgumentException("父分类不存在或层级超过两级"))
                if (current.any { !it.isDeleted && it.id != id && it.parentId == id }) {
                    return Result.failure(IllegalArgumentException("该分类下已有子分类，不能再设为子分类"))
                }
                if (target.parentId == parent.id) return Result.success(target)
                val updated = target.copy(
                    parentId = parent.id,
                    pending = mergePending(target, setOf(CategorySyncFields.PARENT_KEY)),
                )
                if (!persist(state.copy(custom = state.custom.map { if (it.id == id) updated else it }))) {
                    return Result.failure(saveFailure())
                }
                onHierarchyChanged(setOf(id))
                return Result.success(updated)
            }
            if (target.parentId == null) return Result.success(target)
            val updated = target.copy(
                parentId = null,
                pending = mergePending(target, setOf(CategorySyncFields.PARENT_KEY)),
            )
            if (!persist(state.copy(custom = state.custom.map { if (it.id == id) updated else it }))) {
                return Result.failure(saveFailure())
            }
            onHierarchyChanged(setOf(id))
            Result.success(updated)
        }

    /**
     * Applies a parent learned from a pulled record. Only existing custom
     * categories are touched; an unknown category is left alone rather than
     * invented from a transaction payload. A locally patched parent always
     * wins over this older legacy field.
     */
    fun applySyncedParent(categoryKey: String, parentId: String?): Boolean = synchronized(lock) {
        val state = loadState()
        val target = state.custom.firstOrNull { it.id == categoryKey || it.name == categoryKey }
            ?: return false
        // A pending create owns every field trivially; only an edit authored
        // against a known server revision is a deliberate local parent change
        // that the legacy per-transaction field must not overwrite.
        val pending = target.pending
        if (pending != null && pending.baseRevision > 0L &&
            CategorySyncFields.PARENT_KEY in pending.patched
        ) {
            return false
        }
        if (target.parentId == parentId) return false
        if (parentId != null) {
            if (parentId == target.id) return false
            val current = buildAll(state)
            val parent = resolveParent(current, parentId) ?: return false
            if (current.any { !it.isDeleted && it.id != target.id && it.parentId == target.id }) {
                return false
            }
            if (parent.id == target.parentId) return false
            val updated = target.copy(parentId = parent.id)
            if (!persist(state.copy(custom = state.custom.map { if (it.id == target.id) updated else it }))) {
                return false
            }
            return true
        }
        val updated = target.copy(parentId = null)
        if (!persist(state.copy(custom = state.custom.map { if (it.id == target.id) updated else it }))) {
            return false
        }
        true
    }

    /**
     * Adopts a category key seen in a transaction payload but absent from the
     * local catalog (plan §4.5). Used when the catalog snapshot is
     * unavailable or does not know the key yet, so the transaction is still
     * readable and usable for new bookkeeping. The row is marked as a
     * placeholder: the manager must not let the user treat a possible server
     * built-in as a custom category before a snapshot confirms it.
     *
     * Returns true when a new definition was stored.
     */
    fun adoptFromTransaction(
        key: String,
        name: String?,
        builtin: Boolean = false,
    ): Boolean = synchronized(lock) {
        if (key.isBlank()) return false
        val state = loadState()
        val current = buildAll(state)
        if (current.any { it.id == key }) return false
        val display = normalizeCategoryName(name ?: key).ifEmpty { key }
        // Never invent a second definition for a name an active custom
        // category already displays; that would create a duplicate identity.
        if (state.custom.any { !it.isDeleted && sameFold(it.name, display) }) return false
        val created = CategoryDefinition(
            id = key,
            name = display,
            iconKey = "more",
            colorArgb = CategoryPresets.builtInColorArgb(TransactionCategory.OTHER),
            isBuiltIn = false,
            isLocked = false,
            isDeleted = false,
            serverRevision = 0L,
            createdBy = if (builtin) "builtin" else "transaction",
            isPlaceholder = true,
        )
        persist(state.copy(custom = state.custom + created))
    }

    /**
     * Resolves a parent reference (id or name) to an active top-level
     * category, or null when it does not exist / is itself a child.
     */
    private fun resolveParent(
        all: List<CategoryDefinition>,
        parentRef: String?,
    ): CategoryDefinition? {
        if (parentRef == null) return null
        val parent = all.firstOrNull {
            !it.isDeleted && (it.id == parentRef || it.name == parentRef)
        } ?: return null
        return parent.takeIf { it.parentId == null }
    }

    /**
     * Renames/restyles a custom category. The id (key) never changes: only
     * [CategoryDefinition.name] moves, so ledger rows, statistics and budgets
     * keep pointing at the same identity.
     */
    fun updateCustomCategory(
        id: String,
        rawNewName: String,
        iconKey: String,
        colorArgb: Long,
    ): Result<CategoryDefinition> = synchronized(lock) {
        val newName = normalizeCategoryName(rawNewName)
        if (newName.isEmpty()) return Result.failure(IllegalArgumentException("分类名称不能为空"))
        if (newName.length > MAX_NAME_LENGTH) {
            return Result.failure(IllegalArgumentException("分类名称最多 $MAX_NAME_LENGTH 个字"))
        }
        if (newName != normalizeCategoryName(id) && isReservedName(newName)) {
            return Result.failure(IllegalArgumentException("这个名称是系统分类保留名称"))
        }
        val state = loadState()
        val existing = state.custom.firstOrNull { it.id == id }
            ?: return Result.failure(IllegalArgumentException("仅支持修改自定义分类"))
        if (existing.isPlaceholder) {
            return Result.failure(IllegalArgumentException("服务器内置分类不能在这里改名"))
        }
        if (existing.pending?.action == CategoryPendingChange.ACTION_DELETE) {
            return Result.failure(IllegalArgumentException("分类正在等待删除"))
        }
        val current = buildAll(state)
        if (current.any {
                !it.isDeleted && it.id != id &&
                    (it.id == newName || sameFold(it.name, newName))
            }
        ) {
            return Result.failure(IllegalArgumentException("已存在同名分类"))
        }
        val changed = buildSet {
            if (existing.name != newName) add(CategorySyncFields.NAME)
            if (existing.iconKey != iconKey) add(CategorySyncFields.ICON_KEY)
            if (existing.colorArgb != colorArgb) add(CategorySyncFields.COLOR_ARGB)
        }
        if (changed.isEmpty()) return Result.success(existing)
        val updated = existing.copy(
            name = newName,
            iconKey = iconKey,
            colorArgb = colorArgb,
            pending = mergePending(existing, changed),
        )
        val next = state.copy(
            custom = state.custom.map { if (it.id == id) updated else it },
        )
        if (!persist(next)) return Result.failure(saveFailure())
        Result.success(updated)
    }

    /**
     * Deletes a category.
     *
     * [localOnly] keeps the pre-catalog behaviour (remove the definition, the
     * caller already moved the ledger rows). With catalog sync enabled the
     * caller passes `false`: a custom category becomes a pending delete while
     * staying visible until the server confirms it, so a `blocked` response
     * does not hide a category that still has children on another device.
     */
    fun deleteCategory(
        id: String,
        reassignTo: String? = TransactionCategory.OTHER.name,
        localOnly: Boolean = true,
    ): Result<Unit> = synchronized(lock) {
        val state = loadState()
        val current = buildAll(state)
        val target = current.firstOrNull { it.id == id }
            ?: return Result.failure(IllegalArgumentException("分类不存在"))
        if (target.isLocked) {
            return Result.failure(IllegalArgumentException("系统保底分类不可删除"))
        }
        if (target.isDeleted) return Result.success(Unit)
        if (current.any { !it.isDeleted && it.parentId == target.id }) {
            return Result.failure(IllegalArgumentException("请先删除或移动子分类"))
        }
        if (target.isBuiltIn) {
            val pending = if (localOnly) null else CategoryPendingChange(
                mutationId = UUID.randomUUID().toString(),
                action = CategoryPendingChange.ACTION_UPSERT,
                baseRevision = state.builtIns[target.id]?.serverRevision ?: 0L,
                base = CategoryRemoteFields(
                    present = setOf(CategorySyncFields.HIDDEN),
                    hidden = target.isDeleted,
                ),
                patched = setOf(CategorySyncFields.HIDDEN),
            )
            val builtIns = if (pending == null) {
                state.builtIns
            } else {
                state.builtIns + (target.id to BuiltinSyncState(
                    serverRevision = state.builtIns[target.id]?.serverRevision ?: 0L,
                    pending = pending,
                ))
            }
            val next = state.copy(
                deletedBuiltIns = state.deletedBuiltIns + target.id,
                builtIns = builtIns,
            )
            if (!persist(next)) return Result.failure(saveFailure())
            return Result.success(Unit)
        }
        if (target.isPlaceholder) {
            return Result.failure(IllegalArgumentException("服务器内置分类不能删除"))
        }
        if (localOnly) {
            val next = state.copy(custom = state.custom.filterNot { it.id == target.id })
            if (!persist(next)) return Result.failure(saveFailure())
            return Result.success(Unit)
        }
        val resolvedReassign = resolveReassignTarget(current, target.id, reassignTo)
            ?: return Result.failure(IllegalArgumentException("请选择有效的接收分类"))
        if (target.pending?.action == CategoryPendingChange.ACTION_DELETE) {
            return Result.success(Unit)
        }
        val pending = CategoryPendingChange(
            mutationId = UUID.randomUUID().toString(),
            action = CategoryPendingChange.ACTION_DELETE,
            baseRevision = target.serverRevision,
            base = target.remoteFields(CategorySyncFields.ALL),
            patched = emptySet(),
            reassignTo = resolvedReassign,
        )
        val updated = target.copy(pending = pending, deletedReassignTo = resolvedReassign)
        val next = state.copy(custom = state.custom.map { if (it.id == id) updated else it })
        if (!persist(next)) return Result.failure(saveFailure())
        Result.success(Unit)
    }

    fun restoreBuiltIn(id: String): Boolean = synchronized(lock) {
        val state = loadState()
        if (id !in state.deletedBuiltIns) return false
        if (id == TransactionCategory.OTHER.name || id == TransactionCategory.TRANSFER.name) {
            return false
        }
        val previous = state.builtIns[id]
        val pending = CategoryPendingChange(
            mutationId = UUID.randomUUID().toString(),
            action = CategoryPendingChange.ACTION_UPSERT,
            baseRevision = previous?.serverRevision ?: 0L,
            base = CategoryRemoteFields(
                present = setOf(CategorySyncFields.HIDDEN),
                hidden = true,
            ),
            patched = setOf(CategorySyncFields.HIDDEN),
        )
        val next = state.copy(
            deletedBuiltIns = state.deletedBuiltIns - id,
            builtIns = state.builtIns + (id to BuiltinSyncState(
                serverRevision = previous?.serverRevision ?: 0L,
                pending = pending,
            )),
        )
        persist(next)
    }

    fun exportJson(): String = synchronized(lock) {
        encodeState(loadState(), includePending = false)
    }

    fun importMerge(rawJson: String, overwrite: Boolean): Int = synchronized(lock) {
        val incoming = decodeState(rawJson)
        val current = loadState()
        val incomingCustom = incoming.custom.map { it.copy(pending = null) }
        val mergedCustom = if (overwrite) {
            incomingCustom
        } else {
            val map = linkedMapOf<String, CategoryDefinition>()
            current.custom.forEach { map[it.id] = it }
            incomingCustom.forEach { map.putIfAbsent(it.id, it) }
            map.values.toList()
        }
        val mergedDeleted = if (overwrite) {
            sanitizeDeletedBuiltIns(incoming.deletedBuiltIns)
        } else {
            current.deletedBuiltIns
        }
        val beforeParents = current.custom.associate { it.id to it.parentId }
        val changed = mergedCustom
            .filter { beforeParents[it.id] != it.parentId }
            .map { it.id }
            .toSet()
        // A backup is not a sync peer: keep the local server identity/head and
        // never import a pending mutation from an old archive.
        val next = current.copy(custom = mergedCustom, deletedBuiltIns = mergedDeleted)
        if (!persist(next)) return 0
        if (changed.isNotEmpty()) onHierarchyChanged(changed)
        incomingCustom.size
    }

    // ---------------------------------------------------------------------
    // Catalog snapshot / push support
    // ---------------------------------------------------------------------

    fun meta(): CategoryCatalogMeta = synchronized(lock) {
        val catalog = loadState().catalog
        CategoryCatalogMeta(
            serverId = catalog.serverId,
            headRevision = catalog.headRevision,
            supported = catalog.supported,
            reconcilerVersion = catalog.reconcilerVersion,
            lastReportJson = catalog.lastReportJson,
        )
    }

    /**
     * Merges a complete server snapshot. Rules are field-explicit: pending
     * local patches survive active server rows, while a server tombstone is
     * final and drops the pending patch. Nothing is written unless the whole
     * document can be encoded and committed once.
     */
    fun applyCatalogSnapshot(snapshot: CategoryCatalogSnapshot): CategoryCatalogApplyResult =
        synchronized(lock) {
            val state = loadState()
            val storedServerId = state.catalog.serverId
            if (!snapshot.serverId.isNullOrBlank() && !storedServerId.isNullOrBlank() &&
                snapshot.serverId != storedServerId
            ) {
                return CategoryCatalogApplyResult(
                    saved = true,
                    ignored = snapshot.rows.size,
                    identityMismatch = true,
                    warnings = listOf("服务器账本身份已变化"),
                )
            }
            if (snapshot.headRevision > 0L && snapshot.headRevision < state.catalog.headRevision) {
                return CategoryCatalogApplyResult(
                    saved = true,
                    ignored = snapshot.rows.size,
                    staleSnapshot = true,
                )
            }

            val builtinKeys = TransactionCategory.entries.map { it.name }.toSet()
            val custom = state.custom.toMutableList()
            val deleted = state.deletedBuiltIns.toMutableSet()
            val builtIns = state.builtIns.toMutableMap()
            val tombstones = mutableListOf<CategoryTombstone>()
            val warnings = mutableListOf<String>()
            var adopted = 0
            var updated = 0
            var ignored = 0

            for (row in snapshot.rows) {
                // Key identity is exact: a historical key with inner double
                // spaces stays valid and must not be normalized into a new row.
                val key = row.key
                if (key.isBlank()) {
                    ignored++
                    continue
                }
                if (key in builtinKeys) {
                    val prior = builtIns[key]
                    val pending = prior?.pending
                    val serverHidden = row.hidden &&
                        key != TransactionCategory.OTHER.name &&
                        key != TransactionCategory.TRANSFER.name
                    if (pending != null) {
                        // Never advance base_revision for an already-based
                        // patch: the server's fast path applies a patch
                        // unchanged when base_revision == current_revision,
                        // which would silently overwrite a concurrent edit
                        // from another device. A patch authored before this
                        // device ever saw the catalog (base 0) has no baseline
                        // to protect, so the first snapshot becomes it.
                        val rebase = pending.baseRevision == 0L && row.revision > 0L
                        val nextBase = if (rebase) {
                            CategoryRemoteFields(
                                present = setOf(CategorySyncFields.HIDDEN),
                                hidden = serverHidden,
                            )
                        } else if (row.revision > pending.baseRevision) {
                            CategoryRemoteFields(
                                present = setOf(CategorySyncFields.HIDDEN),
                                hidden = serverHidden,
                            )
                        } else {
                            pending.base
                        }
                        builtIns[key] = BuiltinSyncState(
                            serverRevision = if (rebase) row.revision else prior?.serverRevision ?: 0L,
                            pending = pending.copy(
                                baseRevision = if (rebase) row.revision else pending.baseRevision,
                                base = nextBase,
                            ),
                        )
                        ignored++
                    } else if (row.revision > (prior?.serverRevision ?: 0L)) {
                        if (serverHidden) deleted += key else deleted -= key
                        builtIns[key] = BuiltinSyncState(serverRevision = row.revision)
                        updated++
                    } else {
                        ignored++
                    }
                    continue
                }

                val index = custom.indexOfFirst { it.id == key }
                if (row.builtin) {
                    // A built-in this build does not know (SUBSCRIPTION on a
                    // newer server). Keep it as a read-only placeholder; never
                    // let the manager rename it into a custom category.
                    if (index < 0) {
                        if (row.deletedAtMs == null) {
                            custom += placeholderFromRow(row, builtin = true)
                            adopted++
                        } else {
                            ignored++
                        }
                    } else {
                        val local = custom[index]
                        val merged = mergePlaceholder(local, row)
                        custom[index] = merged
                        if (merged != local) updated++ else ignored++
                    }
                    continue
                }
                if (index < 0) {
                    if (row.deletedAtMs == null) {
                        custom += definitionFromRow(row)
                        adopted++
                    } else {
                        ignored++
                    }
                    continue
                }
                val local = custom[index]
                val pending = local.pending
                if (pending != null) {
                    if (row.deletedAtMs != null) {
                        // A tombstone is terminal: the server already moved
                        // this category's rows, so a pending local edit (or
                        // delete) is dropped and the caller remaps Room.
                        val mapping = tombstoneFor(key, row)
                        tombstones += mapping
                        custom[index] = local.copy(
                            isDeleted = true,
                            deletedAtMs = row.deletedAtMs,
                            deletedReassignTo = mapping.reassignTo,
                            serverRevision = row.revision,
                            pending = null,
                        )
                        updated++
                    } else {
                        custom[index] = local.copy(
                            pending = pending.copy(
                                // Keep base_revision at the baseline the patch
                                // was authored against; only refresh the
                                // unpatched fields of `base`. Advancing it here
                                // would let the server skip the three-way merge
                                // and overwrite the other device's change.
                                base = refreshPendingBase(pending, row),
                            ),
                        )
                        ignored++
                    }
                    continue
                }
                if (row.revision > local.serverRevision) {
                    custom[index] = if (row.deletedAtMs != null) {
                        val mapping = tombstoneFor(key, row)
                        tombstones += mapping
                        local.copy(
                            isDeleted = true,
                            deletedAtMs = row.deletedAtMs,
                            deletedReassignTo = mapping.reassignTo,
                            serverRevision = row.revision,
                            pending = null,
                        )
                    } else {
                        definitionFromRow(row, local)
                    }
                    updated++
                } else {
                    ignored++
                }
            }

            // A complete snapshot must include every row this device has
            // already applied (tombstones included). A missing one suggests a
            // server database rollback: keep it and tell the user instead of
            // deleting or re-creating it.
            val snapshotKeys = snapshot.rows.map { it.key }.toSet()
            custom
                .filter {
                    !it.isPlaceholder && it.pending == null &&
                        it.serverRevision > 0L && it.id !in snapshotKeys
                }
                .forEach { warnings += "服务器快照缺少已同步分类「${it.id}」" }

            val next = state.copy(
                custom = custom,
                deletedBuiltIns = sanitizeDeletedBuiltIns(deleted),
                builtIns = builtIns,
                catalog = state.catalog.copy(
                    serverId = snapshot.serverId?.takeIf { it.isNotBlank() } ?: storedServerId,
                    headRevision = maxOf(state.catalog.headRevision, snapshot.headRevision),
                    supported = true,
                ),
            )
            if (!persist(next)) {
                return CategoryCatalogApplyResult(saved = false, warnings = listOf(saveFailure().message.orEmpty()))
            }
            CategoryCatalogApplyResult(
                saved = true,
                adopted = adopted,
                updated = updated,
                ignored = ignored,
                tombstones = tombstones,
                warnings = warnings,
            )
        }

    /** Pending local operations, ordered deterministically for stable batching. */
    fun pendingPushItems(): List<CategoryPushItem> = synchronized(lock) {
        val state = loadState()
        val items = mutableListOf<CategoryPushItem>()
        for (definition in state.custom) {
            val pending = definition.pending ?: continue
            when {
                pending.action == CategoryPendingChange.ACTION_DELETE -> items += CategoryPushItem(
                    key = definition.id,
                    action = CategoryPendingChange.ACTION_DELETE,
                    mutationId = pending.mutationId,
                    baseRevision = pending.baseRevision,
                    reassignTo = pending.reassignTo ?: TransactionCategory.OTHER.name,
                )
                pending.baseRevision == 0L && definition.serverRevision == 0L -> items += CategoryPushItem(
                    key = definition.id,
                    action = CategoryPendingChange.ACTION_UPSERT,
                    mutationId = pending.mutationId,
                    baseRevision = 0L,
                    create = definition.remoteFields(CategorySyncFields.ALL),
                )
                else -> {
                    val patch = definition.remoteFields(pending.patched)
                    if (patch.present.isEmpty()) continue
                    items += CategoryPushItem(
                        key = definition.id,
                        action = CategoryPendingChange.ACTION_UPSERT,
                        mutationId = pending.mutationId,
                        baseRevision = pending.baseRevision,
                        base = pending.base,
                        patch = patch,
                    )
                }
            }
        }
        for ((key, sync) in state.builtIns) {
            val pending = sync.pending ?: continue
            // Without a snapshot we do not know the server's current revision;
            // sending base_revision=0 would look like a create and be refused.
            if (sync.serverRevision <= 0L) continue
            items += CategoryPushItem(
                key = key,
                action = CategoryPendingChange.ACTION_UPSERT,
                mutationId = pending.mutationId,
                // Never max() with serverRevision: that would turn a stale
                // patch into the server's fast path and bypass the merge.
                baseRevision = pending.baseRevision,
                base = pending.base,
                patch = CategoryRemoteFields(
                    present = setOf(CategorySyncFields.HIDDEN),
                    hidden = key in state.deletedBuiltIns,
                ),
            )
        }
        items.sortedBy { it.key }
    }

    fun pendingCount(): Int = pendingPushItems().size

    /**
     * Confirms one push result. The mutation id guard makes a stale response
     * harmless: if the user edited again while the batch was in flight, the
     * newer pending patch stays intact.
     */
    fun acknowledgeCatalogPush(
        key: String,
        mutationId: String,
        ack: CategoryPushAck,
        nowMs: Long = System.currentTimeMillis(),
    ): CategoryAckResult = synchronized(lock) {
        val state = loadState()
        val customIndex = state.custom.indexOfFirst {
            it.id == key && it.pending?.mutationId == mutationId
        }
        val builtinPending = state.builtIns[key]?.takeIf { it.pending?.mutationId == mutationId }
        if (customIndex < 0 && builtinPending == null) {
            return CategoryAckResult(saved = true, stale = true)
        }
        if (ack.status == "blocked") {
            return CategoryAckResult(
                saved = true,
                blocked = true,
                notice = buildString {
                    append("「").append(key).append("」的删除被活动子分类挡住")
                    if (ack.blockedBy.isNotEmpty()) append("：").append(ack.blockedBy.joinToString("、"))
                },
            )
        }
        val accepted = ack.status in setOf("applied", "exists", "conflict", "deleted", "replayed")
        if (!accepted) {
            return CategoryAckResult(saved = true, notice = "服务器返回未知结果：${ack.status}")
        }

        if (builtinPending != null) {
            val nextDeleted = state.deletedBuiltIns.toMutableSet()
            val current = ack.current
            if (current != null && key != TransactionCategory.OTHER.name &&
                key != TransactionCategory.TRANSFER.name
            ) {
                if (current.hidden) nextDeleted += key else nextDeleted -= key
            }
            val next = state.copy(
                deletedBuiltIns = nextDeleted,
                builtIns = state.builtIns + (key to BuiltinSyncState(
                    serverRevision = maxOf(builtinPending.serverRevision, ack.revision),
                    pending = null,
                )),
            )
            if (!persist(next)) return CategoryAckResult(saved = false)
            return CategoryAckResult(
                saved = true,
                notice = buildNotice(key, ack),
            )
        }

        val local = state.custom[customIndex]
        val pending = local.pending
        val current = ack.current
        val nextDefinition = if (current != null) {
            val applied = when {
                current.builtin && current.deletedAtMs == null -> placeholderFromRow(current, builtin = true)
                else -> definitionFromRow(current, local)
            }
            applied.copy(serverRevision = maxOf(applied.serverRevision, ack.revision))
        } else {
            // `deleted` is terminal even for an upsert: the category no longer
            // exists on the server, so keeping it active would make new local
            // rows point at an identity the server rejects.
            val deletedByServer = ack.status == "deleted"
            if (pending != null &&
                (pending.action == CategoryPendingChange.ACTION_DELETE || deletedByServer)
            ) {
                local.copy(
                    isDeleted = true,
                    deletedAtMs = local.deletedAtMs ?: nowMs,
                    deletedReassignTo = local.deletedReassignTo
                        ?: pending.reassignTo
                        ?: TransactionCategory.OTHER.name,
                    serverRevision = ack.revision,
                    pending = null,
                )
            } else {
                local.copy(serverRevision = ack.revision, pending = null)
            }
        }
        val next = state.copy(
            custom = state.custom.mapIndexed { index, item ->
                if (index == customIndex) nextDefinition else item
            },
        )
        if (!persist(next)) return CategoryAckResult(saved = false)
        CategoryAckResult(saved = true, notice = buildNotice(key, ack))
    }

    /**
     * Confirmed tombstones whose local ledger rows still need reassigning.
     * Idempotent on purpose: applying it twice updates zero rows the second
     * time, so a crash between the catalog commit and the ledger remap cannot
     * strand rows on a deleted key.
     */
    fun confirmedTombstoneMappings(): List<CategoryTombstone> = synchronized(lock) {
        loadState().custom
            .filter { it.deletedAtMs != null && it.pending == null }
            .map {
                CategoryTombstone(
                    key = it.id,
                    reassignTo = it.deletedReassignTo
                        ?.takeIf { target -> target.isNotBlank() && target != it.id }
                        ?: TransactionCategory.OTHER.name,
                )
            }
    }

    /**
     * Old server (404/405/501): catalog sync is off. Local pending operations
     * cannot be uploaded, so a pending delete is completed locally instead of
     * leaving ledger rows pointing at an invisible key. Returns the mappings
     * the caller must apply to Room.
     */
    fun markCatalogUnsupported(
        serverId: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): List<CategoryTombstone> = synchronized(lock) {
        val state = loadState()
        val mappings = mutableListOf<CategoryTombstone>()
        val custom = state.custom.map { definition ->
            val pending = definition.pending
            when {
                pending == null -> definition
                pending.action == CategoryPendingChange.ACTION_DELETE -> {
                    // Complete the delete locally, but keep a tombstone: if the
                    // process dies before Room is remapped, the next startup
                    // finds the tombstone and retries the remap instead of
                    // resurrecting the category from a stray ledger string.
                    val target = definition.deletedReassignTo
                        ?: pending.reassignTo
                        ?: TransactionCategory.OTHER.name
                    mappings += CategoryTombstone(key = definition.id, reassignTo = target)
                    definition.copy(
                        isDeleted = true,
                        deletedAtMs = definition.deletedAtMs ?: nowMs,
                        deletedReassignTo = target,
                        pending = null,
                    )
                }
                else -> definition.copy(pending = null)
            }
        }
        val builtIns = state.builtIns.mapValues { (_, sync) ->
            if (sync.pending == null) sync else sync.copy(pending = null)
        }
        val next = state.copy(
            custom = custom,
            builtIns = builtIns,
            catalog = state.catalog.copy(
                serverId = serverId?.takeIf { it.isNotBlank() } ?: state.catalog.serverId,
                supported = false,
            ),
        )
        if (!persist(next)) return emptyList()
        mappings
    }

    // ---------------------------------------------------------------------
    // Startup reconciler (plan §7.3)
    // ---------------------------------------------------------------------

    internal fun planReconcile(
        transactionCategories: Collection<String>,
        version: Int,
    ): CategoryReconcilePlan = synchronized(lock) {
        val state = loadState()
        if (state.catalog.reconcilerVersion >= version) {
            return CategoryReconcilePlan(nextState = state, alreadyDone = true)
        }
        val builtinKeys = TransactionCategory.entries.map { it.name }.toSet()
        val custom = state.custom.toMutableList()
        val activeCustom = custom.filter { !it.isDeleted }
        val activeIds = activeCustom.map { it.id }.toSet()
        val activeFolds = activeCustom.map { foldName(it.name) }.toSet()
        val tombstones = custom
            .filter { it.deletedAtMs != null }
            .associate {
                it.id to (
                    it.deletedReassignTo
                        ?.takeIf { target -> target.isNotBlank() && target != it.id }
                        ?: TransactionCategory.OTHER.name
                    )
            }
        val renames = linkedMapOf<String, String>()
        var normalized = 0
        var remapped = 0
        var adopted = 0
        var ambiguous = 0

        for (raw in transactionCategories) {
            // The category column is the identity. Historical ids are legal
            // keys even when they do not satisfy today's name rules (inner
            // double spaces, for example), so adoption keeps the exact stored
            // string; trimming would create a definition existing rows cannot
            // resolve.
            if (raw.isBlank() || raw in builtinKeys) continue
            val key = raw
            // A confirmed tombstone that still has ledger rows means the
            // previous remap was interrupted. Finish it instead of adopting
            // the deleted key as a brand-new category.
            val tombstoneTarget = tombstones[key]
            if (tombstoneTarget != null) {
                renames[key] = tombstoneTarget
                remapped++
                continue
            }
            if (key in activeIds) continue
            val label = normalizeCategoryName(key)
            val hasNamedCustom = activeFolds.contains(foldName(label))
            val target = BUILTIN_LABEL_TARGETS[label]
            if (target != null && target in builtinKeys) {
                if (hasNamedCustom) {
                    // A custom category owns this display name; rewriting the
                    // rows to the built-in key would steal them silently.
                    ambiguous++
                    continue
                }
                renames[key] = target
                normalized++
                continue
            }
            if (hasNamedCustom) {
                // The string is a custom category's display name but not its
                // immutable key (an old-app rename). Report, never auto-merge.
                ambiguous++
                continue
            }
            custom += CategoryDefinition(
                id = key,
                name = key,
                iconKey = "more",
                colorArgb = CategoryPresets.builtInColorArgb(TransactionCategory.OTHER),
                isBuiltIn = false,
                isLocked = false,
                isDeleted = false,
                serverRevision = 0L,
                createdBy = "migration",
            )
            adopted++
        }

        val duplicates = custom
            .filterNot { it.isDeleted }
            .groupBy { foldName(it.name) }
            .filterValues { it.size > 1 }
            .values
            .map { group -> group.map { it.id }.sorted() }
            .sortedBy { it.firstOrNull().orEmpty() }

        val normalizedCustom = custom.map { definition ->
            definition.copy(
                serverRevision = definition.serverRevision.coerceAtLeast(0L),
                createdBy = definition.createdBy?.takeIf { it.isNotBlank() } ?: "local",
            )
        }
        val next = state.copy(
            custom = normalizedCustom,
            deletedBuiltIns = sanitizeDeletedBuiltIns(state.deletedBuiltIns),
            catalog = state.catalog.copy(reconcilerVersion = version),
        )
        CategoryReconcilePlan(
            nextState = next,
            renames = renames,
            normalized = normalized,
            remapped = remapped,
            adopted = adopted,
            ambiguous = ambiguous,
            duplicates = duplicates,
        )
    }

    /** Persists a planned reconcile result plus its report in one commit. */
    internal fun commitReconcile(plan: CategoryReconcilePlan, reportJson: String?): Boolean =
        synchronized(lock) {
            if (plan.alreadyDone) return true
            val next = plan.nextState.copy(
                catalog = plan.nextState.catalog.copy(lastReportJson = reportJson),
            )
            persist(next)
        }

    // ---------------------------------------------------------------------
    // Persistence
    // ---------------------------------------------------------------------

    private fun persist(state: PersistedState): Boolean {
        val safe = state.copy(
            custom = sanitizeHierarchy(state.custom),
            deletedBuiltIns = sanitizeDeletedBuiltIns(state.deletedBuiltIns),
        )
        return try {
            saveRaw(encodeState(safe, includePending = true))
            _categories.value = buildAll(safe)
            true
        } catch (_: Exception) {
            // SharedPreferences.commit() failed: keep the old in-memory state
            // and the previous catalog_json_backup. The caller reports a
            // retryable failure; nothing observes a half-applied catalog.
            false
        }
    }

    private fun loadState(): PersistedState {
        val raw = loadRaw()?.trim().orEmpty()
        if (raw.isEmpty()) return PersistedState()
        val decoded = runCatching { decodeState(raw) }.getOrNull()
            ?: runCatching { decodeState(loadBackupRaw()?.trim().orEmpty()) }.getOrNull()
            ?: PersistedState()
        return decoded.copy(
            custom = sanitizeHierarchy(decoded.custom),
            deletedBuiltIns = sanitizeDeletedBuiltIns(decoded.deletedBuiltIns),
        )
    }

    /**
     * Repairs hierarchy links that an older/foreign catalog export could not
     * have validated: unknown parents, self-parents, grandchildren and
     * tombstoned parents are dropped to top level instead of making the
     * category unusable.
     */
    private fun sanitizeHierarchy(
        custom: List<CategoryDefinition>,
    ): List<CategoryDefinition> {
        val known = custom.map { it.id }.toSet() + TransactionCategory.entries.map { it.name }
        var current = custom.map { item ->
            val parentId = item.parentId
            if (parentId != null && (parentId == item.id || parentId !in known)) {
                item.copy(parentId = null)
            } else {
                item
            }
        }
        // Two passes are enough for a two-level model: first remove links to
        // unknown/self parents, then remove links whose parent is itself a
        // child or a deleted tombstone.
        repeat(2) {
            val byId = current.associateBy { it.id }
            current = current.map { item ->
                val parentId = item.parentId ?: return@map item
                // `null` here means a built-in parent (valid, top level); the
                // known-set pass above already rejected unknown ids.
                val parent = byId[parentId] ?: return@map item
                if (parent.isDeleted || parent.parentId != null) {
                    item.copy(parentId = null)
                } else {
                    item
                }
            }
        }
        return current
    }

    private fun buildAll(state: PersistedState): List<CategoryDefinition> {
        val builtIns = TransactionCategory.entries.map { cat ->
            val locked = cat == TransactionCategory.OTHER || cat == TransactionCategory.TRANSFER
            val sync = state.builtIns[cat.name]
            CategoryDefinition(
                id = cat.name,
                name = cat.displayName,
                iconKey = CategoryPresets.builtInIconKey(cat),
                colorArgb = CategoryPresets.builtInColorArgb(cat),
                isBuiltIn = true,
                isLocked = locked,
                isDeleted = !locked && cat.name in state.deletedBuiltIns,
                serverRevision = sync?.serverRevision ?: 0L,
                createdBy = "builtin",
                pending = sync?.pending,
            )
        }
        return builtIns + state.custom
    }

    private fun encodeState(state: PersistedState, includePending: Boolean): String {
        val root = JSONObject()
        root.put("version", 2)
        val customArr = JSONArray()
        state.custom.forEach { item ->
            customArr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("name", item.name)
                    put("iconKey", item.iconKey)
                    put("colorArgb", item.colorArgb)
                    item.parentId?.let { put("parentId", it) }
                    put("serverRevision", item.serverRevision)
                    item.deletedAtMs?.let { put("deletedAtMs", it) }
                    item.createdBy?.let { put("createdBy", it) }
                    item.deletedReassignTo?.let { put("reassignTo", it) }
                    if (item.isPlaceholder) put("placeholder", true)
                    if (includePending) item.pending?.let { put("pending", encodePending(it)) }
                },
            )
        }
        val deletedArr = JSONArray()
        state.deletedBuiltIns.sorted().forEach { deletedArr.put(it) }
        root.put("custom", customArr)
        root.put("deletedBuiltIns", deletedArr)
        if (state.builtIns.isNotEmpty()) {
            val builtInObj = JSONObject()
            state.builtIns.forEach { (key, sync) ->
                builtInObj.put(
                    key,
                    JSONObject().apply {
                        put("serverRevision", sync.serverRevision)
                        if (includePending) sync.pending?.let { put("pending", encodePending(it)) }
                    },
                )
            }
            root.put("builtIns", builtInObj)
        }
        root.put(
            "catalog",
            JSONObject().apply {
                state.catalog.serverId?.let { put("serverId", it) }
                put("headRevision", state.catalog.headRevision)
                state.catalog.supported?.let { put("supported", it) }
                put("reconcilerVersion", state.catalog.reconcilerVersion)
                state.catalog.lastReportJson?.let { put("lastReport", it) }
            },
        )
        return root.toString()
    }

    private fun encodePending(pending: CategoryPendingChange): JSONObject = JSONObject().apply {
        put("mutationId", pending.mutationId)
        put("action", pending.action)
        put("baseRevision", pending.baseRevision)
        pending.base?.let { put("base", it.toJson()) }
        val patched = JSONArray()
        pending.patched.sorted().forEach { patched.put(it) }
        put("patched", patched)
        pending.reassignTo?.let { put("reassignTo", it) }
    }

    private fun decodeState(raw: String): PersistedState {
        if (raw.isBlank()) return PersistedState()
        val root = JSONObject(raw)
        val customArr = root.optJSONArray("custom") ?: JSONArray()
        val custom = buildList {
            for (i in 0 until customArr.length()) {
                val obj = customArr.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                if (name.isEmpty()) continue
                val deletedAtMs = if (obj.has("deletedAtMs") && !obj.isNull("deletedAtMs")) {
                    obj.optLong("deletedAtMs").takeIf { it > 0L }
                } else {
                    null
                }
                add(
                    CategoryDefinition(
                        id = obj.optString("id").trim().ifEmpty { name },
                        name = name,
                        iconKey = obj.optString("iconKey").ifBlank { "more" },
                        colorArgb = obj.optLong("colorArgb", 0xFF24705C),
                        isBuiltIn = false,
                        isLocked = false,
                        isDeleted = deletedAtMs != null,
                        // Older exports have no parentId; `optString` then
                        // returns empty and the category stays top-level.
                        parentId = obj.optString("parentId").trim().ifEmpty { null },
                        serverRevision = obj.optLong("serverRevision", 0L).coerceAtLeast(0L),
                        deletedAtMs = deletedAtMs,
                        createdBy = obj.optString("createdBy").trim().ifEmpty { null },
                        pending = decodePending(obj.optJSONObject("pending")),
                        isPlaceholder = obj.optBoolean("placeholder", false),
                        deletedReassignTo = obj.optString("reassignTo").trim().ifEmpty { null },
                    ),
                )
            }
        }
        val deletedArr = root.optJSONArray("deletedBuiltIns") ?: JSONArray()
        val deleted = buildSet {
            for (i in 0 until deletedArr.length()) {
                val id = deletedArr.optString(i).trim()
                if (id.isNotEmpty()) add(id)
            }
        }
        val builtIns = mutableMapOf<String, BuiltinSyncState>()
        root.optJSONObject("builtIns")?.let { obj ->
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (TransactionCategory.entries.none { it.name == key }) continue
                val value = obj.optJSONObject(key) ?: continue
                builtIns[key] = BuiltinSyncState(
                    serverRevision = value.optLong("serverRevision", 0L).coerceAtLeast(0L),
                    pending = decodePending(value.optJSONObject("pending")),
                )
            }
        }
        val catalogObj = root.optJSONObject("catalog")
        val catalog = CatalogMetaState(
            serverId = catalogObj?.optString("serverId")?.trim()?.ifEmpty { null },
            headRevision = catalogObj?.optLong("headRevision", 0L)?.coerceAtLeast(0L) ?: 0L,
            supported = catalogObj?.let {
                if (it.has("supported") && !it.isNull("supported")) it.optBoolean("supported") else null
            },
            reconcilerVersion = catalogObj?.optInt("reconcilerVersion", 0) ?: 0,
            lastReportJson = catalogObj?.optString("lastReport")?.trim()?.ifEmpty { null },
        )
        return PersistedState(
            custom = custom,
            deletedBuiltIns = deleted,
            builtIns = builtIns,
            catalog = catalog,
        )
    }

    private fun decodePending(obj: JSONObject?): CategoryPendingChange? {
        if (obj == null) return null
        val mutationId = obj.optString("mutationId").trim()
        if (mutationId.isEmpty()) return null
        val action = if (obj.optString("action") == CategoryPendingChange.ACTION_DELETE) {
            CategoryPendingChange.ACTION_DELETE
        } else {
            CategoryPendingChange.ACTION_UPSERT
        }
        val patched = mutableSetOf<String>()
        obj.optJSONArray("patched")?.let { array ->
            for (i in 0 until array.length()) {
                val field = array.optString(i)
                if (field in CategorySyncFields.ALL) patched += field
            }
        }
        return CategoryPendingChange(
            mutationId = mutationId,
            action = action,
            baseRevision = obj.optLong("baseRevision", 0L).coerceAtLeast(0L),
            base = CategoryRemoteFields.fromJson(obj.optJSONObject("base")),
            patched = patched,
            reassignTo = obj.optString("reassignTo").trim().ifEmpty { null },
        )
    }

    // ---------------------------------------------------------------------
    // Small pure helpers
    // ---------------------------------------------------------------------

    private fun CategoryDefinition.remoteFields(fields: Set<String>): CategoryRemoteFields =
        CategoryRemoteFields(
            present = fields,
            name = if (CategorySyncFields.NAME in fields) name else null,
            iconKey = if (CategorySyncFields.ICON_KEY in fields) iconKey else null,
            colorArgb = if (CategorySyncFields.COLOR_ARGB in fields) colorArgb else null,
            parentId = if (CategorySyncFields.PARENT_KEY in fields) parentId else null,
            hidden = if (CategorySyncFields.HIDDEN in fields) isDeleted else null,
        )

    private fun CategoryCatalogRow.remoteFields(): CategoryRemoteFields =
        CategoryRemoteFields(
            present = CategorySyncFields.ALL,
            name = name,
            iconKey = iconKey,
            colorArgb = colorArgb,
            parentId = parentKey,
            hidden = deletedAtMs != null || hidden,
        )

    private fun mergePending(
        definition: CategoryDefinition,
        fields: Set<String>,
    ): CategoryPendingChange {
        val existing = definition.pending
        if (existing != null && existing.action != CategoryPendingChange.ACTION_DELETE) {
            // Extending an in-flight change keeps its baseline revision (a
            // rebase would hide the conflict from the server) and only adds
            // base values for the newly touched fields. It gets a NEW mutation
            // id: the previous id may already be on the wire, and its ack must
            // not clear the edit the user just made.
            val newMutationId = UUID.randomUUID().toString()
            val base = existing.base ?: return existing.copy(
                mutationId = newMutationId,
                patched = existing.patched + fields,
            )
            val local = definition.remoteFields(CategorySyncFields.ALL)
            return existing.copy(
                mutationId = newMutationId,
                patched = existing.patched + fields,
                base = CategoryRemoteFields(
                    present = base.present + fields,
                    name = if (CategorySyncFields.NAME in fields) local.name else base.name,
                    iconKey = if (CategorySyncFields.ICON_KEY in fields) local.iconKey else base.iconKey,
                    colorArgb = if (CategorySyncFields.COLOR_ARGB in fields) {
                        local.colorArgb
                    } else {
                        base.colorArgb
                    },
                    parentId = if (CategorySyncFields.PARENT_KEY in fields) local.parentId else base.parentId,
                    hidden = if (CategorySyncFields.HIDDEN in fields) local.hidden else base.hidden,
                ),
            )
        }
        return CategoryPendingChange(
            mutationId = UUID.randomUUID().toString(),
            action = CategoryPendingChange.ACTION_UPSERT,
            baseRevision = definition.serverRevision,
            base = definition.remoteFields(CategorySyncFields.ALL),
            patched = fields,
        )
    }

    /**
     * Refreshes the parts of `pending.base` the local patch does not cover.
     * The baseline revision itself never moves here: the server must still see
     * the revision the patch was authored against so its three-way merge can
     * detect a same-field conflict and let the server value win.
     */
    private fun refreshPendingBase(
        pending: CategoryPendingChange,
        row: CategoryCatalogRow,
    ): CategoryRemoteFields? {
        val base = pending.base ?: return null
        if (row.revision < pending.baseRevision) return base
        val server = row.remoteFields()
        fun keep(field: String): Boolean = field in pending.patched
        return CategoryRemoteFields(
            present = base.present + (CategorySyncFields.ALL - pending.patched),
            name = if (keep(CategorySyncFields.NAME)) base.name else server.name,
            iconKey = if (keep(CategorySyncFields.ICON_KEY)) base.iconKey else server.iconKey,
            colorArgb = if (keep(CategorySyncFields.COLOR_ARGB)) base.colorArgb else server.colorArgb,
            parentId = if (keep(CategorySyncFields.PARENT_KEY)) base.parentId else server.parentId,
            hidden = if (keep(CategorySyncFields.HIDDEN)) base.hidden else server.hidden,
        )
    }

    /** One non-blocking sentence for the sync status page / category sheet. */
    private fun buildNotice(key: String, ack: CategoryPushAck): String? = when (ack.status) {
        "exists" -> "分类「$key」已存在，已采用服务器版本"
        "conflict" -> {
            val fields = if (ack.conflicts.isEmpty()) "修改" else ack.conflicts.joinToString("、")
            val serverName = ack.current?.name?.takeIf { it.isNotBlank() }
            if (serverName != null) {
                "分类「$key」的$fields 未应用：服务器当前为「$serverName」"
            } else {
                "分类「$key」的$fields 未应用：已采用服务器值"
            }
        }
        "deleted" -> "分类「$key」已在服务器删除"
        "applied" -> if (ack.reassignedTransactions > 0) {
            "分类「$key」已删除，服务器迁移了 ${ack.reassignedTransactions} 笔账单"
        } else {
            null
        }
        else -> null
    }

    private fun definitionFromRow(
        row: CategoryCatalogRow,
        local: CategoryDefinition? = null,
    ): CategoryDefinition = CategoryDefinition(
        id = row.key.ifEmpty { local?.id ?: row.name },
        name = row.name.trim().ifEmpty { local?.name ?: row.key },
        iconKey = row.iconKey?.takeIf { it.isNotBlank() } ?: local?.iconKey ?: "more",
        colorArgb = row.colorArgb ?: local?.colorArgb
            ?: CategoryPresets.builtInColorArgb(TransactionCategory.OTHER),
        isBuiltIn = false,
        isLocked = false,
        isDeleted = row.deletedAtMs != null,
        parentId = row.parentKey,
        serverRevision = row.revision.coerceAtLeast(0L),
        deletedAtMs = row.deletedAtMs,
        createdBy = row.createdBy?.takeIf { it.isNotBlank() } ?: local?.createdBy,
        pending = null,
        // A normal custom row confirms the key: an adopted-from-transaction
        // placeholder becomes a regular, editable custom category.
        isPlaceholder = false,
        deletedReassignTo = row.reassignTo,
    )

    private fun placeholderFromRow(
        row: CategoryCatalogRow,
        builtin: Boolean,
    ): CategoryDefinition = definitionFromRow(row).copy(
        isBuiltIn = false,
        isPlaceholder = true,
        createdBy = row.createdBy?.takeIf { it.isNotBlank() }
            ?: if (builtin) "builtin" else "unknown",
    )

    private fun mergePlaceholder(
        local: CategoryDefinition,
        row: CategoryCatalogRow,
    ): CategoryDefinition {
        if (row.revision <= local.serverRevision) return local
        if (row.builtin && row.deletedAtMs == null) {
            return definitionFromRow(row, local).copy(isPlaceholder = true)
        }
        if (row.deletedAtMs != null) {
            return local.copy(
                isDeleted = true,
                deletedAtMs = row.deletedAtMs,
                deletedReassignTo = row.reassignTo,
                serverRevision = row.revision,
                pending = null,
            )
        }
        return definitionFromRow(row, local)
    }

    private fun tombstoneFor(key: String, row: CategoryCatalogRow): CategoryTombstone =
        CategoryTombstone(
            key = key,
            reassignTo = row.reassignTo
                ?.takeIf { it.isNotBlank() && it != key }
                ?: TransactionCategory.OTHER.name,
        )

    private fun resolveReassignTarget(
        all: List<CategoryDefinition>,
        sourceId: String,
        reassignTo: String?,
    ): String? {
        val requested = reassignTo?.trim()?.ifEmpty { null } ?: TransactionCategory.OTHER.name
        if (requested == sourceId) return null
        return all.firstOrNull { !it.isDeleted && it.id == requested }?.id
    }

    private fun sanitizeDeletedBuiltIns(input: Set<String>): Set<String> = input
        .filterNot {
            it == TransactionCategory.OTHER.name || it == TransactionCategory.TRANSFER.name
        }
        .filter { key -> TransactionCategory.entries.any { it.name == key } }
        .toSet()

    private fun saveFailure(): IllegalArgumentException =
        IllegalArgumentException("分类目录保存失败，将重试")

    private companion object {
        const val MAX_NAME_LENGTH = 20
        val ZERO_WIDTH = Regex("[\\u200B\\u200C\\u200D\\uFEFF]")
        val WHITESPACE = Regex("\\s+")

        fun normalizeCategoryName(raw: String): String {
            val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
            val cleaned = nfc.replace(ZERO_WIDTH, "")
            return cleaned.trim().split(WHITESPACE).joinToString(" ")
        }

        fun foldName(raw: String): String =
            Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase()

        fun sameFold(left: String, right: String): Boolean = foldName(left) == foldName(right)

        val reservedNames: Set<String> = TransactionCategory.entries
            .flatMap { listOf(it.name, it.displayName) }
            .map { foldName(it) }
            .toSet()

        fun isReservedName(name: String): Boolean = foldName(name) in reservedNames

        /**
         * Plan §7.4: only exact, proven built-in display labels are
         * normalized, and only when no active custom category already owns
         * that name. SUBSCRIPTION is intentionally absent until the enum
         * exists on Android (phase 4).
         */
        val BUILTIN_LABEL_TARGETS: Map<String, String> = mapOf(
            "餐饮" to "FOOD",
            "交通" to "TRANSPORT",
            "购物" to "SHOPPING",
            "娱乐" to "ENTERTAINMENT",
            "住房" to "HOUSING",
            "水电" to "UTILITIES",
            "水电通信" to "UTILITIES",
            "医疗" to "HEALTH",
            "教育" to "EDUCATION",
            "学习" to "EDUCATION",
            "工资" to "SALARY",
            "奖金" to "BONUS",
            "理财" to "INVESTMENT",
            "保险" to "INSURANCE",
            "红包" to "GIFT",
            "转账" to "TRANSFER",
            "其他" to "OTHER",
            "其它" to "OTHER",
        )
    }
}

object CategoryCatalog {
    private const val PREFS_NAME = "category_catalog"
    private const val KEY_JSON = "catalog_json"
    private const val KEY_BACKUP = "catalog_json_backup"

    @Volatile
    private var store: CategoryCatalogStore? = null

    /**
     * Installed by the application: turns a local hierarchy edit into queued
     * ledger rows. Kept as a callback so this catalog stays a pure JVM store
     * and sync-applied parents can bypass it.
     */
    @Volatile
    var onHierarchyChanged: ((Set<String>) -> Unit)? = null

    fun get(context: Context): CategoryCatalogStore {
        store?.let { return it }
        return synchronized(this) {
            store ?: createStore(context.applicationContext).also { store = it }
        }
    }

    private fun createStore(appContext: Context): CategoryCatalogStore {
        val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return CategoryCatalogStore(
            loadRaw = { prefs.getString(KEY_JSON, null) },
            // Single atomic commit: the previous good document is preserved as
            // catalog_json_backup, and a failed commit throws so the store can
            // keep its in-memory state instead of moving ahead of the disk.
            saveRaw = { json ->
                val editor = prefs.edit().putString(KEY_JSON, json)
                val previous = prefs.getString(KEY_JSON, null)
                if (!previous.isNullOrBlank()) editor.putString(KEY_BACKUP, previous)
                if (!editor.commit()) throw IllegalStateException("分类目录保存失败，将重试")
            },
            onHierarchyChanged = { keys -> CategoryCatalog.onHierarchyChanged?.invoke(keys) },
            loadBackupRaw = { prefs.getString(KEY_BACKUP, null) },
        )
    }

    fun peek(): CategoryCatalogStore? = store
}
