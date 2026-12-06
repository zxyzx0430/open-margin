package com.qingheng.app.sync

import android.content.Context
import com.qingheng.app.data.category.CategoryCatalogStore
import com.qingheng.app.data.category.CategoryReconcilePlan
import com.qingheng.app.data.diagnostics.ServiceHealthLog
import com.qingheng.app.data.local.dao.TransactionDao
import org.json.JSONArray
import org.json.JSONObject

/**
 * One-shot, idempotent catalog reconciler (plan §7.3).
 *
 * Order matters:
 * 1. read every distinct active transaction category string;
 * 2. normalize only the proven built-in labels (§7.4) and finish interrupted
 *    tombstone remaps;
 * 3. adopt remaining unknown strings as custom placeholders;
 * 4. write the report and the version marker in the same prefs commit.
 *
 * Room is rewritten **before** the marker is written. A failure at any point
 * leaves the marker unwritten, so the next startup retries; every step is
 * naturally idempotent (the second run finds no rows carrying the old key).
 */
object CatalogReconciler {
    const val VERSION = 1
    const val EVENT = "catalog_reconcile"

    /** @return true when the migration is complete (including already done). */
    suspend fun run(
        context: Context,
        store: CategoryCatalogStore,
        dao: TransactionDao,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val plan = store.planReconcile(dao.distinctActiveCategories(), VERSION)
        if (plan.alreadyDone) return true
        for ((from, to) in plan.renames) {
            if (from == to) continue
            // Marks the row dirty: the built-in key must reach the server too.
            dao.reassignCategoryAndMarkDirty(
                sourceCategory = from,
                targetCategory = to,
                nowMs = nowMs,
            )
        }
        val report = reportJson(plan, nowMs)
        if (!store.commitReconcile(plan, report)) {
            ServiceHealthLog.record(
                context = context,
                channel = ServiceHealthLog.CHANNEL_APP,
                event = EVENT,
                summary = "分类目录迁移保存失败，下次启动重试",
                nowMs = nowMs,
            )
            return false
        }
        ServiceHealthLog.record(
            context = context,
            channel = ServiceHealthLog.CHANNEL_APP,
            event = EVENT,
            summary = "分类目录迁移完成：新增 ${plan.adopted}，归一化 " +
                "${plan.normalized + plan.remapped}，歧义 ${plan.ambiguous}",
            detail = report,
            nowMs = nowMs,
        )
        return true
    }

    internal fun reportJson(plan: CategoryReconcilePlan, nowMs: Long): String =
        JSONObject().apply {
            put("version", VERSION)
            put("adopted", plan.adopted)
            put("normalized", plan.normalized)
            put("remapped", plan.remapped)
            put("ambiguous", plan.ambiguous)
            put(
                "duplicates",
                JSONArray().apply {
                    plan.duplicates.forEach { group -> put(JSONArray(group)) }
                },
            )
            put("at_ms", nowMs)
        }.toString()
}
