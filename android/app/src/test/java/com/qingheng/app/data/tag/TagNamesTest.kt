package com.qingheng.app.data.tag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagNamesTest {

    @Test
    fun `names are trimmed and inner whitespace is collapsed`() {
        assertEquals("咖啡", TagNames.normalizeName("  咖啡  "))
        assertEquals("冰 美式", TagNames.normalizeName("冰   美式"))
    }

    @Test
    fun `empty overlong and control character names are rejected`() {
        assertEquals("标签名称不能为空", failureOf { TagNames.normalizeName("   ") })
        assertEquals(
            "标签名称最多 ${TagNames.MAX_NAME_LENGTH} 个字",
            failureOf { TagNames.normalizeName("店".repeat(TagNames.MAX_NAME_LENGTH + 1)) },
        )
        assertEquals("标签名称包含非法字符", failureOf { TagNames.normalizeName("咖\u0001啡") })
    }

    @Test
    fun `deduplication is case insensitive and keeps the first spelling`() {
        assertEquals(
            listOf("Coffee", "茶"),
            TagNames.normalize(listOf(" Coffee ", "coffee", "茶", "COFFEE")),
        )
    }

    @Test
    fun `strict mode caps the number of tags per transaction`() {
        val names = (1..TagNames.MAX_TAGS_PER_TRANSACTION).map { "tag-$it" }
        assertEquals(names, TagNames.normalize(names))
        assertEquals(
            "一笔交易最多 ${TagNames.MAX_TAGS_PER_TRANSACTION} 个标签",
            failureOf { TagNames.normalize(names + "one-more") },
        )
        // Duplicates do not consume the budget.
        assertEquals(listOf("a", "b"), TagNames.normalize(listOf("a", "a", "b")))
    }

    @Test
    fun `lenient sync mode skips invalid names instead of failing the pull`() {
        val names = TagNames.normalize(
            listOf(" 有效 ", "店".repeat(30), "  ", "有效", "另一个"),
            strict = false,
        )
        assertEquals(listOf("有效", "另一个"), names)

        val many = (1..(TagNames.MAX_TAGS_PER_TRANSACTION + 5)).map { "t$it" }
        assertEquals(
            TagNames.MAX_TAGS_PER_TRANSACTION,
            TagNames.normalize(many, strict = false).size,
        )
    }

    @Test
    fun `tag comparison ignores case and order`() {
        assertTrue(TagNames.sameTags(listOf("Coffee", "茶"), listOf("茶", "coffee")))
        assertFalse(TagNames.sameTags(listOf("Coffee"), listOf("Coffee", "茶")))
    }

    private fun failureOf(block: () -> Unit): String? =
        try {
            block()
            null
        } catch (failure: IllegalArgumentException) {
            failure.message
        }
}
