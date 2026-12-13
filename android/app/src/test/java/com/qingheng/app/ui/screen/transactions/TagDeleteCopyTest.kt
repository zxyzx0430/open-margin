package com.qingheng.app.ui.screen.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 删除标签确认框正文：用量句子 + 单独一行设置入口提示。 */
class TagDeleteCopyTest {

    @Test
    fun bodyKeepsUsageCountAndAppendsSettingsHintOnItsOwnLine() {
        val lines = TagDeleteCopy.body(3).split("\n")
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].contains("3 笔账单"))
        assertEquals("也可以到 设置 › 标签管理 里删除。", lines[1])
    }

    @Test
    fun bodyUsesTheActualUsageCount() {
        assertTrue(TagDeleteCopy.body(0).startsWith("该标签被 0 笔账单使用"))
    }
}
