package com.qingheng.app.ui.screen.settings

import com.qingheng.app.ui.screen.diagnostics.DiagnosticExportContext
import com.qingheng.app.ui.screen.diagnostics.DiagnosticExportFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals("不含原始文本（只发处理步骤与结论）；不含截图", helpSummaryLine(true, false))
        assertEquals("不附带诊断日志", helpSummaryLine(false, true))
        assertEquals("含原始文本（未脱敏）；含截图（如有）", helpSummaryLine(true, true, forShare = true))
        assertEquals("不含原始文本（只发处理步骤与结论）；含截图（如有）", helpSummaryLine(true, false, forShare = true))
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
    fun `the export head reuses the same content constant as the drawer`() {
        val meta = DiagnosticExportContext(
            appVersion = "1.48.9 (70)",
            packageName = "com.qingheng.app",
            deviceInfo = "Test / Android 15",
            healthItems = emptyList(),
        )
        val onText = DiagnosticExportFormatter.format(
            meta = meta,
            eventsNewestFirst = emptyList(),
            includeRawText = true,
            exportedAtMs = 1_800_000_000_000L,
        )
        // One source: a hardcoded copy in the formatter goes red here.
        assertTrue(
            "export must carry RawTextPolicy.SWITCH_SUBTITLE verbatim",
            onText.contains("包含内容: ${RawTextPolicy.SWITCH_SUBTITLE}"),
        )

        val offText = DiagnosticExportFormatter.format(
            meta = meta,
            eventsNewestFirst = emptyList(),
            includeRawText = false,
            exportedAtMs = 1_800_000_000_000L,
        )
        assertTrue(offText.contains("包含内容: 处理步骤与结论摘要（不含原始文本）"))
        // Off state describes removal, never redaction.
        assertFalse(offText.contains("脱敏"))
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
