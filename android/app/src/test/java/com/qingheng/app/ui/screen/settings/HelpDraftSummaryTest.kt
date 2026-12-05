package com.qingheng.app.ui.screen.settings

import com.qingheng.app.ui.screen.diagnostics.DiagnosticExportContext
import com.qingheng.app.ui.screen.diagnostics.DiagnosticExportFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The drawer's summary line is derived, never stored: one draft, one sentence,
 * and the payload the send button builds from the same draft. These assertions
 * pin the exact wording the copy review approved.
 */
class HelpDraftSummaryTest {

    @Test
    fun `summary states exactly what the send button carries`() {
        assertEquals("只发送你写的文字和机型信息", helpSummaryLine(false, true))
        assertEquals("只发送你写的文字和机型信息", helpSummaryLine(false, false))
        assertEquals("发送：诊断日志 + 原始文本（未脱敏）", helpSummaryLine(true, true))
        assertEquals("发送：诊断日志（处理步骤与结论，含金额与商户名）", helpSummaryLine(true, false))
    }

    @Test
    fun `summary names the screenshots that will actually be sent`() {
        assertEquals(
            "发送：诊断日志（处理步骤与结论，含金额与商户名）\n附带 7 天内 3 张截图（约 1.05 MB）",
            helpSummaryLine(
                attachLogs = true,
                includeRawText = false,
                attachmentCount = 3,
                attachmentBytes = 1_100_000L,
                availableCount = 3,
            ),
        )
        // More exist than fit: say so instead of sending a smaller package silently.
        assertEquals(
            "发送：诊断日志（处理步骤与结论，含金额与商户名）\n附带 7 天内 2 张截图（约 0.50 MB）\n已按最近 2 张发送",
            helpSummaryLine(
                attachLogs = true,
                includeRawText = false,
                attachmentCount = 2,
                attachmentBytes = 524_288L,
                availableCount = 9,
            ),
        )
        // Everything removed by hand: the line must not claim screenshots.
        assertEquals(
            "发送：诊断日志（处理步骤与结论，含金额与商户名）\n本次不带截图",
            helpSummaryLine(
                attachLogs = true,
                includeRawText = false,
                attachmentCount = 0,
                attachmentBytes = 0L,
                availableCount = 4,
            ),
        )
    }

    @Test
    fun `summary never mentions screenshots when the diagnostic switch is off`() {
        assertEquals(
            "只发送你写的文字和机型信息",
            helpSummaryLine(
                attachLogs = false,
                includeRawText = false,
                attachmentCount = 4,
                attachmentBytes = 2_000_000L,
                availableCount = 4,
            ),
        )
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
        // The drawer renders the constant itself for feedback, so a mismatch
        // there would be a compile-time reference.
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
        assertTrue(offText.contains("包含内容: 处理步骤与结论摘要（不含原始文本；金额与商户仍保留）"))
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
