package com.qingheng.app.ui.screen.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The drawer's summary line is derived, never stored: one draft, one sentence,
 * and the payload the buttons build from the same draft. These assertions pin the
 * exact wording the copy review approved.
 */
class HelpDraftSummaryTest {

    @Test
    fun `summary states raw text state and the screenshot difference per action`() {
        assertEquals("含原始文本（未脱敏）；不含截图", helpSummaryLine(true, true))
        assertEquals("仅脱敏摘要（不含原始文本）；不含截图", helpSummaryLine(true, false))
        assertEquals("不附带诊断日志", helpSummaryLine(false, true))
        assertEquals("含原始文本（未脱敏）；含截图（如有）", helpSummaryLine(true, true, forShare = true))
        assertEquals("仅脱敏摘要（不含原始文本）；含截图（如有）", helpSummaryLine(true, false, forShare = true))
    }

    @Test
    fun `draft saver keeps every field in order`() {
        val draft = HelpDraft(
            description = "支付后出现两笔待确认",
            contact = "微信 test",
            attachLogs = false,
            includeRawText = false,
            exportAll = false,
        )
        // listSaver's restore side is a pure function and can be exercised
        // without a Compose runtime.
        val saved = helpDraftToSaveable(draft)
        assertEquals(
            listOf("支付后出现两笔待确认", "微信 test", false, false, false),
            saved,
        )
        assertEquals(draft, helpDraftFromSaveable(saved))
    }

    @Test
    fun `the policy sentence is character-identical in all four call sites`() {
        val line = RawTextPolicy.LINE
        assertTrue(RawTextPolicy.UPLOAD_POLICY_PARAGRAPH.contains(line))
        assertTrue(RawTextPolicy.ABOUT_PRIVACY_PARAGRAPH.contains(line))
        // The drawer renders the constant itself for both feedback and
        // diagnostics, so a mismatch there would be a compile-time reference.
        assertEquals(
            "原始文本（通知内容、短信、页面识别文字、语音转写，未脱敏）：默认包含，发送前可以关掉。",
            line,
        )
    }

    @Test
    fun `drawer defaults to the whole 7-day window`() {
        val defaults = HelpDraft()
        assertTrue(defaults.exportAll)
        assertTrue(defaults.attachLogs)
        assertTrue(defaults.includeRawText)
        assertEquals("", defaults.description)
    }
}
