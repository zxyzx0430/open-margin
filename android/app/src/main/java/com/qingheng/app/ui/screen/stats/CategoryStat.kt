package com.qingheng.app.ui.screen.stats

/**
 * Aggregated amount for one category bucket.
 *
 * [categoryKey] is the catalog id (a built-in enum name such as `FOOD`, or a
 * custom category's name). It is deliberately a string instead of
 * `TransactionCategory`: custom categories are first-class keys in the ledger,
 * and the stats page must aggregate them without inventing a second identity.
 * At the default level this key is always a top-level category; the donut's
 * child drill-down reuses the same shape with child keys.
 */
data class CategoryStat(
    val categoryKey: String,
    val totalCents: Long,  // 该分类的总金额（"分"为单位）
    val count: Int,        // 笔数
    val percentage: Float, // 占该层总数的比例 [0..1]
)
