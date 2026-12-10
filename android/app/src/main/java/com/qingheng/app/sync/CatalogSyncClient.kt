package com.qingheng.app.sync

import android.content.SharedPreferences
import com.qingheng.app.BuildConfig
import com.qingheng.app.data.budget.BudgetPreferences
import com.qingheng.app.data.category.CategoryCatalogRow
import com.qingheng.app.data.category.CategoryCatalogSnapshot
import com.qingheng.app.data.category.CategoryCatalogStore
import com.qingheng.app.data.category.CategoryTombstone
import com.qingheng.app.data.local.dao.TransactionDao
import com.qingheng.app.data.tag.TagCatalogRow
import com.qingheng.app.data.tag.TagRepository
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** Preference keys shared with the sync status panel. */
object CatalogSyncStatus {
    const val STATUS = "catalog_sync_status"
    const val NOTICE = "catalog_sync_notice"
    const val PENDING = "catalog_sync_pending"
    const val MS = "catalog_sync_ms"
    const val UNSUPPORTED_FOR = "catalog_unsupported_for"

    const val OK = "ok"
    const val RETRY = "retry"
    const val UNSUPPORTED = "unsupported"
    const val CONFLICT = "conflict"
    const val PENDING_STATUS = "pending"
}

/**
 * Catalog pull/push on top of the existing `/api/v2/sync/` transport.
 *
 * Failure isolation is deliberate: every method returns a status instead of
 * throwing, and the caller runs transaction sync regardless. Nothing here
 * writes transaction money/time fields; the only Room writes are category-key
 * remaps required by a server tombstone (silent) or by an old server that has
 * no catalog endpoint (dirty, so the new key reaches that server).
 */
internal class CatalogSyncClient(
    private val store: CategoryCatalogStore,
    private val tags: TagRepository,
    private val transactionDao: TransactionDao,
    private val budget: BudgetPreferences?,
    private val prefs: SharedPreferences,
    private val request: (String, String, JSONObject?) -> Pair<Int, JSONObject>?,
) {
    suspend fun pull(): String {
        val serverId = prefs.getString("sync_server_id", null)
        if (prefs.getString(CatalogSyncStatus.UNSUPPORTED_FOR, null) == capabilityKey(serverId)) {
            return writeStatus(CatalogSyncStatus.UNSUPPORTED, unsupportedNotice)
        }

        val categoryRows = mutableListOf<CategoryCatalogRow>()
        val tagRows = mutableListOf<TagCatalogRow>()
        var categoryAfter: String? = null
        var tagAfter: String? = null
        var categoryHasMore = true
        var tagHasMore = true
        // Cursors are independent. Once one entity is complete its cursor is
        // gone, and the next page would start that entity from page one again;
        // mark it done so those repeated rows are ignored instead of applied.
        var categoryDone = false
        var tagDone = false
        var headRevision = 0L
        var pages = 0
        while ((categoryHasMore || tagHasMore) && pages < MAX_PAGES) {
            val response = request("GET", snapshotPath(categoryAfter, tagAfter), null)
                ?: return writeStatus(
                CatalogSyncStatus.RETRY,
                "分类目录拉取失败：网络异常，将自动重试",
            )
            if (CatalogSyncProtocol.isUnsupportedStatus(response.first)) {
                return markUnsupported()
            }
            if (response.first != 200) {
                return writeStatus(
                    CatalogSyncStatus.RETRY,
                    "分类目录拉取失败（HTTP ${response.first}），将自动重试",
                )
            }
            val doc = response.second
            val documentServerId = doc.optString("server_id").trim().ifEmpty { null }
            if (!CatalogSyncProtocol.identityMatches(documentServerId, serverId)) {
                return writeStatus(
                    CatalogSyncStatus.RETRY,
                    "服务器账本身份已变化，分类目录未应用",
                )
            }
            headRevision = maxOf(headRevision, doc.optLong("catalog_revision", 0L))
            val categoryPage = CatalogSyncProtocol.parseCategoryRows(doc.optJSONArray("categories"))
            val tagPage = CatalogSyncProtocol.parseTagRows(doc.optJSONArray("tags"))
            if (!categoryDone) categoryRows += categoryPage
            if (!tagDone) tagRows += tagPage
            if (categoryRows.size > CatalogSyncProtocol.MAX_ROWS_PER_ENTITY ||
                tagRows.size > CatalogSyncProtocol.MAX_ROWS_PER_ENTITY
            ) {
                return writeStatus(
                    CatalogSyncStatus.RETRY,
                    "分类目录超过客户端上限，未应用",
                )
            }

            categoryHasMore = doc.optBoolean("categories_has_more", false)
            tagHasMore = doc.optBoolean("tags_has_more", false)
            if (categoryHasMore) {
                val next = categoryPage.lastOrNull()?.key ?: return writeStatus(
                    CatalogSyncStatus.RETRY,
                    "分类目录分页异常，将自动重试",
                )
                categoryAfter = next
            } else {
                categoryDone = true
            }
            if (tagHasMore) {
                val next = tagPage.lastOrNull()?.key ?: return writeStatus(
                    CatalogSyncStatus.RETRY,
                    "标签目录分页异常，将自动重试",
                )
                tagAfter = next
            } else {
                tagDone = true
            }
            pages++
        }
        if (categoryHasMore || tagHasMore) {
            return writeStatus(CatalogSyncStatus.RETRY, "分类目录分页过多，将自动重试")
        }

        val applied = store.applyCatalogSnapshot(
            CategoryCatalogSnapshot(
                serverId = serverId,
                headRevision = headRevision,
                rows = categoryRows,
            ),
        )
        if (!applied.saved) {
            return writeStatus(CatalogSyncStatus.RETRY, "分类目录保存失败，将重试")
        }
        if (applied.identityMismatch) {
            return writeStatus(CatalogSyncStatus.RETRY, "服务器账本身份已变化，分类目录未应用")
        }
        applyTombstones(applied.tombstones + store.confirmedTombstoneMappings(), dirty = false)

        val tagApplied = tags.applyCatalog(tagRows)
        val notice = buildList {
            addAll(applied.warnings)
            if (tagApplied.adopted > 0 || tagApplied.updated > 0) {
                add("标签目录已更新：新增 ${tagApplied.adopted}，更新 ${tagApplied.updated}")
            }
        }.joinToString("；").ifBlank { null }
        return writeStatus(CatalogSyncStatus.OK, notice)
    }

    suspend fun push(): String {
        val serverId = prefs.getString("sync_server_id", null)
        if (prefs.getString(CatalogSyncStatus.UNSUPPORTED_FOR, null) == capabilityKey(serverId)) {
            return writeStatus(CatalogSyncStatus.UNSUPPORTED, unsupportedNotice)
        }
        val items = store.pendingPushItems()
        val snapshots = SyncOperationSnapshots(prefs, "catalog", serverId.orEmpty())
        snapshots.keepOnly(items.mapTo(mutableSetOf()) { it.mutationId })
        if (items.isEmpty()) {
            applyTombstones(store.confirmedTombstoneMappings(), dirty = false)
            return writeStatus(CatalogSyncStatus.OK, null)
        }

        var anyConflict = false
        var blockedNotice: String? = null
        val notices = mutableListOf<String>()
        var offset = 0
        while (offset < items.size) {
            val end = minOf(items.size, offset + CatalogSyncProtocol.MAX_OPERATIONS_PER_PUSH)
            val batch = items.subList(offset, end)
            val body = CatalogSyncProtocol.pushBody(batch)
            val operations = snapshots.freeze(body.getJSONArray("operations"))
                ?: return writeStatus(CatalogSyncStatus.RETRY, "分类目录保存失败，将重试")
            val response = request(
                "POST",
                "catalog/push",
                body.put("operations", operations),
            ) ?: return writeStatus(
                CatalogSyncStatus.RETRY,
                "分类目录推送失败：网络异常，将自动重试",
            )
            if (CatalogSyncProtocol.isUnsupportedStatus(response.first)) {
                return markUnsupported()
            }
            if (CatalogSyncProtocol.isValidationStatus(response.first)) {
                // The server rejected one operation as invalid (name/hierarchy/
                // reserved-name). Later batches would hit the same wall, so
                // stop and surface it: the pending change stays for the user
                // to fix, instead of being silently retried forever.
                return writeStatus(
                    CatalogSyncStatus.CONFLICT,
                    "分类同步被服务器拒绝：名称或层级不符合规则，请检查待同步的分类",
                )
            }
            val failed = response.second.optJSONObject("failed").takeIf { response.first == 409 }
            val attempted = when (response.first) {
                200 -> batch
                409 -> {
                    val failure = batch.indexOfFirst {
                        failed != null && failed.optString("status") == "conflict" &&
                            failed.optString("mutation_id") == it.mutationId &&
                            failed.optString("key") == it.key
                    }
                    if (failure < 0) return writeStatus(
                        CatalogSyncStatus.CONFLICT,
                        "分类同步请求与服务器记录冲突，请重试",
                    )
                    batch.take(failure + 1)
                }
                else -> return writeStatus(
                    CatalogSyncStatus.RETRY,
                    "分类目录推送失败（HTTP ${response.first}），将自动重试",
                )
            }
            val results = response.second.optJSONArray("results") ?: JSONArray()
            val byMutation = mutableMapOf<String, JSONObject>()
            for (index in 0 until results.length()) {
                val result = results.optJSONObject(index) ?: continue
                byMutation[result.optString("mutation_id")] = result
            }
            if (failed != null) byMutation[failed.optString("mutation_id")] = failed
            for ((index, item) in attempted.withIndex()) {
                val result = byMutation[item.mutationId] ?: return writeStatus(
                    CatalogSyncStatus.RETRY,
                    "服务器未确认分类操作「${item.key}」，将自动重试",
                )
                val ack = if (result === failed) {
                    CatalogSyncProtocol.reconcilePushMismatch(result, operations.getJSONObject(index))
                } else {
                    CatalogSyncProtocol.parsePushAck(result)
                }
                if (ack.status == "conflict") anyConflict = true
                val ackResult = store.acknowledgeCatalogPush(item.key, item.mutationId, ack)
                if (!ackResult.saved) {
                    return writeStatus(CatalogSyncStatus.RETRY, "分类目录保存失败，将重试")
                }
                if (ackResult.blocked) {
                    blockedNotice = ackResult.notice
                } else if (ackResult.notice != null) {
                    notices += ackResult.notice
                }
            }
            applyTombstones(store.confirmedTombstoneMappings(), dirty = false)
            snapshots.keepOnly(store.pendingPushItems().mapTo(mutableSetOf()) { it.mutationId })
            offset += attempted.size
        }

        val pending = store.pendingCount()
        val notice = buildList {
            addAll(notices)
            blockedNotice?.let { add(it) }
        }.distinct().joinToString("；").ifBlank { null }
        return when {
            pending == 0 && anyConflict -> writeStatus(CatalogSyncStatus.CONFLICT, notice)
            pending == 0 -> writeStatus(CatalogSyncStatus.OK, notice)
            blockedNotice != null -> writeStatus(CatalogSyncStatus.PENDING_STATUS, notice)
            anyConflict -> writeStatus(CatalogSyncStatus.CONFLICT, notice)
            else -> writeStatus(
                CatalogSyncStatus.PENDING_STATUS,
                notice ?: "有 $pending 个分类修改等待同步",
            )
        }
    }

    /**
     * Applies category-key remaps to Room and budgets.
     *
     * [dirty] is only true for an old server without a catalog endpoint: that
     * server derives categories from transaction payloads, so the new key has
     * to be uploaded. A server-confirmed tombstone already moved its rows;
     * marking them dirty would echo the same change back as a new mutation.
     */
    private suspend fun applyTombstones(mappings: List<CategoryTombstone>, dirty: Boolean) {
        if (mappings.isEmpty()) return
        val now = System.currentTimeMillis()
        for (mapping in mappings) {
            if (mapping.key == mapping.reassignTo) continue
            if (dirty) {
                transactionDao.reassignCategoryAndMarkDirty(
                    sourceCategory = mapping.key,
                    targetCategory = mapping.reassignTo,
                    nowMs = now,
                )
            } else {
                transactionDao.reassignCategorySilently(
                    sourceCategory = mapping.key,
                    targetCategory = mapping.reassignTo,
                )
            }
            budget?.renameCategory(mapping.key, mapping.reassignTo)
        }
    }

    private suspend fun markUnsupported(): String {
        val serverId = prefs.getString("sync_server_id", null)
        val mappings = store.markCatalogUnsupported(serverId)
        if (store.meta().supported != false) {
            return writeStatus(CatalogSyncStatus.RETRY, "分类目录不可用，且本地状态保存失败")
        }
        applyTombstones(mappings, dirty = true)
        prefs.edit()
            .putString(CatalogSyncStatus.UNSUPPORTED_FOR, capabilityKey(serverId))
            .apply()
        return writeStatus(CatalogSyncStatus.UNSUPPORTED, unsupportedNotice)
    }

    private fun writeStatus(status: String, notice: String?): String {
        val edit = prefs.edit()
            .putString(CatalogSyncStatus.STATUS, status)
            .putInt(CatalogSyncStatus.PENDING, store.pendingCount())
            .putLong(CatalogSyncStatus.MS, System.currentTimeMillis())
        if (notice.isNullOrBlank()) {
            edit.remove(CatalogSyncStatus.NOTICE)
        } else {
            edit.putString(CatalogSyncStatus.NOTICE, notice)
        }
        edit.apply()
        return status
    }

    private fun snapshotPath(categoryAfter: String?, tagAfter: String?): String = buildString {
        append("catalog?category_limit=").append(CatalogSyncProtocol.PAGE_LIMIT)
        append("&tag_limit=").append(CatalogSyncProtocol.PAGE_LIMIT)
        categoryAfter?.let {
            append("&category_after=").append(URLEncoder.encode(it, "UTF-8"))
        }
        tagAfter?.let {
            append("&tag_after=").append(URLEncoder.encode(it, "UTF-8"))
        }
    }

    /**
     * Cache the "this server has no catalog" answer per server identity and
     * app version: a server upgrade or app upgrade retries once, instead of a
     * 404 on every sync forever.
     */
    private fun capabilityKey(serverId: String?): String =
        "${serverId.orEmpty()}:${BuildConfig.VERSION_CODE}"

    private companion object {
        const val MAX_PAGES = 12
        const val unsupportedNotice =
            "当前服务器不支持分类目录同步；分类修改仅保存在本机"
    }
}
