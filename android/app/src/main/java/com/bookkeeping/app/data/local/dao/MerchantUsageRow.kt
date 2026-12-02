package com.bookkeeping.app.data.local.dao

/**
 * 商户历史用量的聚合行，由 [TransactionDao.merchantUsage] 直接映射。
 *
 * Room 按列名对属性名做映射，SQL 里的 `AS merchant` / `AS useCount` / `AS lastUsedMs`
 * 不能省，否则编译期报缺列。
 */
data class MerchantUsageRow(
    val merchant: String,
    val useCount: Int,
    val lastUsedMs: Long,
)
