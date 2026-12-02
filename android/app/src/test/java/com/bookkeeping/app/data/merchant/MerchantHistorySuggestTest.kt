package com.bookkeeping.app.data.merchant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MerchantHistorySuggestTest {

    private fun item(name: String, count: Int, lastUsed: Long = 0L) =
        MerchantHistoryItem(merchant = name, useCount = count, lastUsedMs = lastUsed)

    // ---------- filter ----------

    @Test
    fun `blank query returns nothing`() {
        val items = listOf(item("星巴克", 5), item("全家", 2))
        assertEquals(emptyList<MerchantHistoryItem>(), MerchantHistorySuggest.filter(items, ""))
        assertEquals(emptyList<MerchantHistoryItem>(), MerchantHistorySuggest.filter(items, "   "))
    }

    @Test
    fun `prefix matches rank before contains matches`() {
        val items = listOf(
            item("老王烧烤", 50), // 包含匹配，次数很高
            item("星巴克咖啡", 1), // 前缀匹配，次数很低
        )
        val result = MerchantHistorySuggest.filter(items, "星巴克")
        assertEquals(listOf("星巴克咖啡"), result.map { it.merchant })

        // 反向：查询词既当前缀又当子串时，前缀那一条必须排第一。
        val mixed = listOf(
            item("老星巴克店", 99),
            item("星巴克", 1),
        )
        assertEquals(
            listOf("星巴克", "老星巴克店"),
            MerchantHistorySuggest.filter(mixed, "星巴克").map { it.merchant },
        )
    }

    @Test
    fun `same tier sorts by use count descending`() {
        val items = listOf(
            item("咖啡角", 2),
            item("咖啡工坊", 9),
            item("咖啡", 5),
        )
        assertEquals(
            listOf("咖啡工坊", "咖啡", "咖啡角"),
            MerchantHistorySuggest.filter(items, "咖啡").map { it.merchant },
        )
    }

    @Test
    fun `use count ties break by recency then name`() {
        val items = listOf(
            item("超市B", 3, lastUsed = 100L),
            item("超市A", 3, lastUsed = 200L),
            item("超市C", 3, lastUsed = 200L),
        )
        assertEquals(
            listOf("超市A", "超市C", "超市B"),
            MerchantHistorySuggest.filter(items, "超市").map { it.merchant },
        )
    }

    @Test
    fun `matching ignores case`() {
        val items = listOf(item("Starbucks Reserve", 4))
        assertEquals(1, MerchantHistorySuggest.filter(items, "starbucks").size)
        assertEquals(1, MerchantHistorySuggest.filter(items, "STARBUCKS").size)
        assertEquals("Starbucks Reserve", MerchantHistorySuggest.filter(items, "sTaRbUcKs").single().merchant)
    }

    @Test
    fun `exact name is still returned so the category can be carried over`() {
        val items = listOf(item("星巴克", 7), item("星巴克臻选", 3))
        val result = MerchantHistorySuggest.filter(items, "星巴克")
        assertEquals(listOf("星巴克", "星巴克臻选"), result.map { it.merchant })
    }

    @Test
    fun `non matching query returns nothing and limit is respected`() {
        val items = listOf(item("麦当劳", 1), item("肯德基", 1), item("汉堡王", 1))
        assertEquals(emptyList<MerchantHistoryItem>(), MerchantHistorySuggest.filter(items, "星巴克"))
        val hits = listOf(item("面馆1", 1), item("面馆2", 3), item("面馆3", 2))
        assertEquals(listOf("面馆2", "面馆3"), MerchantHistorySuggest.filter(hits, "面馆", limit = 2).map { it.merchant })
    }

    @Test
    fun `limit zero returns nothing`() {
        val items = listOf(item("星巴克", 5))
        assertEquals(emptyList<MerchantHistoryItem>(), MerchantHistorySuggest.filter(items, "星巴克", limit = 0))
        assertEquals(emptyList<MergedSuggestion>(), MerchantHistorySuggest.merge(items, listOf("肯德基"), limit = 0))
    }

    @Test
    fun `duplicate history rows are collapsed keeping the best ranked one`() {
        val items = listOf(
            item("星巴克", 1, lastUsed = 10L),
            item("星巴克", 9, lastUsed = 20L),
        )
        val result = MerchantHistorySuggest.filter(items, "星巴克")
        assertEquals(1, result.size)
        assertEquals(9, result.single().useCount)
    }

    // ---------- merge ----------

    @Test
    fun `merge keeps history order first then fills with built-ins`() {
        val history = listOf(item("楼下小卖部", 12), item("星巴克", 4))
        val merged = MerchantHistorySuggest.merge(history, listOf("肯德基", "星巴克", "麦当劳"))
        assertEquals(listOf("楼下小卖部", "星巴克", "肯德基", "麦当劳"), merged.map { it.name })
        assertEquals(listOf(true, true, false, false), merged.map { it.fromHistory })
    }

    @Test
    fun `merge drops built-in names already present in history regardless of case`() {
        val history = listOf(item("Starbucks", 2))
        val merged = MerchantHistorySuggest.merge(history, listOf("starbucks", "麦当劳"))
        assertEquals(listOf("Starbucks", "麦当劳"), merged.map { it.name })
        assertFalse(merged.last().fromHistory)
        assertEquals(2, merged.first().useCount)
    }

    @Test
    fun `merge never exceeds the limit`() {
        val history = (1..10).map { item("历史$it", 10 - it) }
        val merged = MerchantHistorySuggest.merge(history, listOf("肯德基", "麦当劳"), limit = 5)
        assertEquals(5, merged.size)
        assertEquals(listOf("历史1", "历史2", "历史3", "历史4", "历史5"), merged.map { it.name })
        assertTrue(merged.all { it.fromHistory })
    }

    @Test
    fun `merge with empty history uses built-ins only`() {
        val merged = MerchantHistorySuggest.merge(emptyList(), listOf("肯德基", "麦当劳"), limit = 5)
        assertEquals(listOf("肯德基", "麦当劳"), merged.map { it.name })
        assertTrue(merged.none { it.fromHistory })
    }

    @Test
    fun `merge with empty built-ins uses history only`() {
        val merged = MerchantHistorySuggest.merge(listOf(item("楼下小卖部", 3)), emptyList(), limit = 5)
        assertEquals(listOf("楼下小卖部"), merged.map { it.name })
        assertTrue(merged.single().fromHistory)
    }

    @Test
    fun `merge skips blank names and history duplicates`() {
        val history = listOf(item("  ", 3), item("星巴克", 2), item("星巴克", 5))
        val merged = MerchantHistorySuggest.merge(history, listOf(" ", "肯德基"), limit = 5)
        assertEquals(listOf("星巴克", "肯德基"), merged.map { it.name })
    }

    @Test
    fun `built-ins stop filling once the limit is reached`() {
        val merged = MerchantHistorySuggest.merge(
            history = listOf(item("楼下小卖部", 12)),
            builtIn = listOf("肯德基", "麦当劳", "星巴克"),
            limit = 2,
        )
        assertEquals(listOf("楼下小卖部", "肯德基"), merged.map { it.name })
    }
}
