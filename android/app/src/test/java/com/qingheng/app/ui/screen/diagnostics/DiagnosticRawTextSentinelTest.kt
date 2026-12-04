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
        details = "OCR did not identify transaction fields | reject=per_group lines=2 cards=0 " +
            "bill_without_merchant(1)「$sentinel」",
        outputSummary = "lines=2, cards=0",
        rawText = "通知标题 $sentinel\n¥12.00",
        geometryDump = "屏幕高 2400px | lines=2 groups=1 cards=0\n行:\n  #0 \"$sentinel\" (100,700)-(900,740)",
    )

    /**
     * A row written before the writer stopped putting group text in `details`.
     *
     * The stored event still carries the page text; only the export can keep it
     * out of the file. This is the shape of the last seven days of data, so the
     * test must not depend on the writer having been fixed.
     */
    private fun storedEventWithTextInDetails() = event().copy(
        eventId = "evt-stored",
        rawText = null,
        geometryDump = null,
    )

    private fun meta() = DiagnosticExportContext(
        appVersion = "1.48.9 (70)",
        packageName = "com.qingheng.app",
        deviceInfo = "Xiaomi 2210132C / Android 15 (SDK 35)",
        healthItems = emptyList(),
    )

    @Test
    fun `the head highlights section obeys the switch too`() {
        // The head 「异常与待排查速览」 prints the same details as section [4]
        // through a separate print point. A real export showed the group text
        // there while the line above it said 未包含, so both points are pinned.
        // The head section only lists attempts that look worth attention: a
        // warning whose raw text carries a number qualifies. Keep the sentinel
        // in details alone so a leak can only have come from the head print point.
        val headEvent = event().copy(
            eventId = "evt-head",
            rawText = "¥12.00",
            geometryDump = null,
        )
        val text = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = listOf(headEvent),
            includeRawText = false,
            exportedAtMs = now,
        )

        val head = text.substringBefore("---------- [4/4]")
        assertTrue("head highlights section missing", head.contains("异常与待排查速览"))
        assertFalse("head highlights leaked page text", head.contains(sentinel))
        assertTrue(head.contains("「[已移除 "))
        assertTrue(text.contains("原始文本: 未包含（不写入文件）"))
    }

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
        // details is a third payload field; the writer no longer puts group text
        // there, but the export must still strip it for rows that already do.
        assertTrue(text.contains("「[已移除 "))
        assertTrue(text.contains("bill_without_merchant(1)"))
    }

    @Test
    fun `a stored row keeps its verdicts but not its page text`() {
        val text = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = listOf(storedEventWithTextInDetails()),
            includeRawText = false,
            exportedAtMs = now,
        )

        assertFalse("page text leaked from a stored details row", text.contains(sentinel))
        // The structured half of the same line survives, so the row still says
        // why the page produced no card.
        assertTrue(text.contains("bill_without_merchant(1)"))
        assertTrue(text.contains("reject=per_group"))
        assertTrue(text.contains("「[已移除 "))
    }

    @Test
    fun `nested brackets do not leave the tail of the page text behind`() {
        // A lazy [^」]* regex stops at the inner 」 and leaves 「转账」 in the
        // file; a greedy .* would eat the verdict that follows. Third-party
        // screenshots carry 「」 inside the row text often enough to matter.
        val nested = "reject=per_group lines=2 cards=0 " +
            "bill_without_merchant(1)「请「张三」转账 $sentinel」 ok(1)"
        val text = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = listOf(event().copy(details = nested, rawText = null, geometryDump = null)),
            includeRawText = false,
            exportedAtMs = now,
        )

        assertFalse("nested brackets leaked page text", text.contains(sentinel))
        assertFalse("nested brackets leaked an inner fragment", text.contains("张三"))
        assertFalse("nested brackets leaked the tail", text.contains("转账"))
        // Both verdicts survive: the one before the brackets and the one after.
        assertTrue(text.contains("bill_without_merchant(1)"))
        assertTrue(text.contains("ok(1)"))
    }

    /**
     * The positive counterpart to the sentinel tests: with the switch off, the
     * only 「」 left in the file are the removal markers the exporter writes.
     *
     * This pins *where* off-state text could come from. Today `details` is the
     * only stored field that can carry a bracketed group text, and `rawText` is
     * the only field that carries the page. If someone later starts writing
     * bracketed text into another field, this fails even though no sentinel was
     * planted there — the sentinel tests only cover fields they know about.
     */
    @Test
    fun `with the switch off every surviving bracket is a removal marker`() {
        val text = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = listOf(event(), storedEventWithTextInDetails()),
            includeRawText = false,
            exportedAtMs = now,
        )

        // Markers look like 「[已移除 12 字]」. Drop them, then nothing bracketed
        // may remain: a leftover bracket means page text reached the file.
        val removalMarkers = Regex("""「\[已移除 \d+ 字]」""")
        val withoutMarkers = text.replace(removalMarkers, "")
        assertTrue("no removal marker was written at all", text.contains("[已移除 "))
        assertFalse(
            "a bracket survived that is not a removal marker: " +
                withoutMarkers.substringAfter("「", "").take(40),
            withoutMarkers.contains("「") || withoutMarkers.contains("」"),
        )
        assertFalse(text.contains(sentinel))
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
        // Third field: with the switch on, details keeps the group text too.
        assertTrue(text.contains("「$sentinel」"))
        // Never the self-contradictory pair the copy review flagged: the on
        // state prints text, so no removal marker may appear.
        assertFalse(text.contains("[已移除"))
        assertFalse(text.contains("原始文本（未脱敏）: [已"))
    }
}
