package com.qingheng.app.ui.screen.settings

import com.qingheng.app.i18n.EnglishUiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The FAQ deck is shipped as data, so its shape is pinned here: the deck's 30
 * items, their category split, unique ids, and English copy for all three
 * text fields. A missing translation would silently show Chinese in English.
 */
class HelpFaqDataTest {
    @Test
    fun `the deck ships thirty items with unique ids`() {
        assertEquals(30, HelpFaqData.items.size)
        assertEquals(30, HelpFaqData.items.map { it.id }.toSet().size)
    }

    @Test
    fun `the category split matches the feedback survey`() {
        val counts = HelpFaqData.items.groupingBy { it.category }.eachCount()
        assertEquals(mapOf("采集" to 14, "入账" to 9, "同步" to 4, "其他" to 3), counts)
    }

    @Test
    fun `the pinned top three all exist in the deck`() {
        val ids = HelpFaqData.items.map { it.id }.toSet()
        assertEquals(listOf("auto-capture-stopped", "background-killed", "missing-transaction"), HelpFaqData.top3)
        assertTrue(HelpFaqData.top3.all { it in ids })
        assertEquals(HelpFaqData.top3, HelpFaqData.orderedForDefault().take(3).map { it.id })
    }

    @Test
    fun `every question has an answer and English copy`() {
        HelpFaqData.items.forEach { item ->
            assertTrue("${item.id} needs a short answer", item.short.isNotBlank())
            assertTrue("${item.id} needs a full answer", item.full.isNotBlank())
            listOf(item.title, item.short, item.full).forEach { source ->
                assertTrue("${item.id} is missing English copy: $source", EnglishUiText.hasTranslation(source))
            }
        }
    }

    @Test
    fun `search finds an answer by a word only in its body`() {
        val hits = HelpFaqData.search("120 秒").map { it.id }
        assertEquals(listOf("duplicate-entry"), hits)
    }
}
