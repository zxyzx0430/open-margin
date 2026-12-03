package com.qingheng.app.ui.screen.diagnostics

import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import com.qingheng.app.data.local.entity.TransactionDiagnosticEventEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the raw-text switch at the export boundary.
 *
 * A sentinel is planted in both payload fields the export knows about — the
 * captured `rawText` and the failed-page `geometryDump`. With the switch off the
 * finished text must not contain the sentinel anywhere, including the head block
 * and the geometry section; with the switch on it must appear in both. If a new
 * write point ever prints payload text without consulting includeRawText, this
 * test fails instead of shipping the text.
 */
class DiagnosticRawTextSentinelTest {

    private val sentinel = "SENTINEL_RAW_7F3A"
    private val now = 1_800_000_000_000L

    private fun event() = TransactionDiagnosticEventEntity(
        eventId = "evt-sentinel",
        attemptId = "attempt-sentinel",
        transactionId = null,
        occurredAtMs = now,
        stage = TransactionDiagnostics.STAGE_PARSE,
        result = TransactionDiagnostics.RESULT_WARNING,
        details = "OCR did not identify transaction fields | reject=per_group lines=2 cards=0",
        outputSummary = "lines=2, cards=0",
        rawText = "通知标题 $sentinel\n¥12.00",
        geometryDump = "屏幕高 2400px | lines=2 groups=1 cards=0\n行:\n  #0 \"$sentinel\" (100,700)-(900,740)",
    )

    private fun meta() = DiagnosticExportContext(
        appVersion = "1.48.9 (70)",
        packageName = "com.qingheng.app",
        deviceInfo = "Xiaomi 2210132C / Android 15 (SDK 35)",
        healthItems = emptyList(),
    )

    @Test
    fun `switch off removes the sentinel from raw text and geometry everywhere`() {
        val text = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = listOf(event()),
            includeRawText = false,
            exportedAtMs = now,
        )

        assertFalse("raw text leaked with the switch off", text.contains(sentinel))
        // The removal markers prove the rows exist and were dropped, and the
        // non-textual evidence a diagnosis needs survives.
        assertTrue(text.contains("原始文本: 未包含（不写入文件）"))
        assertTrue(text.contains("原始文本: 已移除（原文共 "))
        assertTrue(text.contains("原始文本已移除：行文本不进文件"))
        assertFalse("off state must never claim redaction", text.contains("脱敏"))
        assertTrue(text.contains("(100,700)-(900,740)"))
        assertTrue(text.contains("G0") || text.contains("groups=1"))
    }

    @Test
    fun `switch on keeps the sentinel in both payload fields`() {
        val text = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = listOf(event()),
            includeRawText = true,
            exportedAtMs = now,
        )

        assertTrue(text.contains("原始文本（未脱敏）: 通知标题 $sentinel"))
        assertTrue(text.contains("包含内容: 含通知内容、短信、页面识别文字、语音转写"))
        assertTrue(text.contains("#0 \"$sentinel\""))
        // Never the self-contradictory pair the copy review flagged: the on
        // state prints text, so no removal marker may appear.
        assertFalse(text.contains("[已移除"))
        assertFalse(text.contains("原始文本（未脱敏）: [已"))
    }
}
