package com.bookkeeping.app.data.merchant

import java.util.Locale

/**
 * 一条历史商户的使用记录：账本里真实记过的名字、出现次数、最后一次出现的时间。
 *
 * 纯数据，不含 Android / Room 依赖，方便用 JVM 单测覆盖排序规则。
 */
data class MerchantHistoryItem(
    val merchant: String,
    /** 该商户在账本里出现的次数，用于排序与展示。 */
    val useCount: Int,
    /** 该商户最近一次使用时间，用于排序。 */
    val lastUsedMs: Long,
)

/**
 * 输入框下方那条联想候选：可能来自用户自己的账本，也可能只是内置品牌目录里的名字。
 *
 * [fromHistory] 是给 UI 区分「你自己记过的」与「内置品牌」用的；[useCount] 只在
 * [fromHistory] 为 true 时有意义（内置品牌恒为 0）。
 */
data class MergedSuggestion(
    val name: String,
    val fromHistory: Boolean,
    val useCount: Int = 0,
)

/**
 * 商户联想的合并策略（纯 Kotlin，无 Android / 数据库依赖）。
 *
 * 数据源是「历史交易 + 内置品牌目录」：用户真实记过的商户排前面（前缀命中优先、
 * 同档按使用次数），内置品牌只用来补足历史里没有的名字。
 */
object MerchantHistorySuggest {

    /**
     * 按 query 过滤历史商户：前缀匹配排前，包含匹配排后；同档位内 useCount 降序。
     *
     * 与内置品牌目录的 `suggestMerchants` 不同，**完全同名也照样返回**：用户已经输完整
     * 名字时，点一下这条仍然有价值——它会带出该商户常用的分类。
     */
    fun filter(
        items: List<MerchantHistoryItem>,
        query: String,
        limit: Int = 5,
    ): List<MerchantHistoryItem> {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty() || limit <= 0) return emptyList()
        return items.asSequence()
            .filter { it.merchant.isNotBlank() }
            .mapNotNull { item ->
                val name = item.merchant.lowercase(Locale.ROOT)
                val tier = when {
                    name.startsWith(needle) -> 0
                    name.contains(needle) -> 1
                    else -> null
                }
                tier?.let { it to item }
            }
            .sortedWith(
                compareBy<Pair<Int, MerchantHistoryItem>> { it.first }
                    .thenByDescending { it.second.useCount }
                    .thenByDescending { it.second.lastUsedMs }
                    .thenBy { it.second.merchant },
            )
            .map { it.second }
            .distinctBy { it.merchant.lowercase(Locale.ROOT) }
            .take(limit)
            .toList()
    }

    /**
     * 把历史结果与内置品牌名合并去重：历史优先（保持传入顺序），同名的内置项直接丢弃，
     * 只从内置里补足到 [limit]。
     */
    fun merge(
        history: List<MerchantHistoryItem>,
        builtIn: List<String>,
        limit: Int = 5,
    ): List<MergedSuggestion> {
        if (limit <= 0) return emptyList()
        val merged = LinkedHashMap<String, MergedSuggestion>()
        for (item in history) {
            val name = item.merchant.trim()
            if (name.isEmpty()) continue
            val key = name.lowercase(Locale.ROOT)
            if (merged.containsKey(key)) continue
            merged[key] = MergedSuggestion(name = name, fromHistory = true, useCount = item.useCount)
            if (merged.size >= limit) return merged.values.toList()
        }
        for (raw in builtIn) {
            val name = raw.trim()
            if (name.isEmpty()) continue
            val key = name.lowercase(Locale.ROOT)
            if (merged.containsKey(key)) continue
            merged[key] = MergedSuggestion(name = name, fromHistory = false)
            if (merged.size >= limit) break
        }
        return merged.values.toList()
    }
}
