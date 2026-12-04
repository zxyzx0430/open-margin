package com.qingheng.app.ui.screen.diagnostics

import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import com.qingheng.app.data.local.entity.TransactionDiagnosticEventEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The export prints the failure geometry chain as an appended section. The
 * existing four sections keep their exact headers and fields; the new one only
 * appears when an event actually stored a dump, and its OCR text obeys the same
 * raw-text switch as rawText.
 */
class DiagnosticGeometryExportTest {

    private val now = 1_800_000_000_000L

    private val dump = """
        屏幕高 2400px | gapThreshold=200px | lines=4 groups=2 cards=0
        行:
          #0 "蜜雪冰城940988店" (100,700)-(900,740)
          #1 "¥4.00" (100,760)-(900,860)
          #2 "花呗" (100,880)-(900,920)
          #3 "付款成功" (100,1200)-(900,1240)
        分组:
          G0 = [#0 #1 #2] 内部最大间隔 20px
          G1 = [#3] 与上一组间隔 340px
        判定:
          G0: amounts=1 → classify_null:bill_page_marker_missing
          G1: amounts=0 → 无金额
    """.trimIndent()

    private fun meta() = DiagnosticExportContext(
        appVersion = "1.47 (56)",
        packageName = "com.qingheng.app.sync3",
        deviceInfo = "Xiaomi 14 / Android 15 (SDK 35)",
        healthItems = emptyList(),
        screenResolution = "1080x2400 px",
        screenDensity = "440 dpi (density=2.75)",
        ocrEngineSummary = "PaddleOCR V6 Tiny (models/v6, arm64) → ML Kit 兜底；最近一次识别 backend=paddle",
    )

    private fun event(geometryDump: String?) = TransactionDiagnosticEventEntity(
        eventId = "evt-geometry",
        attemptId = "attempt-geometry",
        transactionId = null,
        occurredAtMs = now,
        stage = TransactionDiagnostics.STAGE_PARSE,
        result = TransactionDiagnostics.RESULT_WARNING,
        details = "OCR did not identify transaction fields | reject=per_group lines=4 cards=0",
        outputSummary = "lines=4, cards=0",
        rawText = "蜜雪冰城940988店\n¥4.00\n花呗\n付款成功",
        geometryDump = geometryDump,
    )

    @Test
    fun `the export appends the geometry chain with every row and group`() {
        val report = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = listOf(event(dump)),
            includeRawText = true,
            exportedAtMs = now,
        )

        assertTrue(report.contains("---------- [5] 失败几何证据链 (1 条) ----------"))
        assertTrue(report.contains("attempt=attempt-geometry"))
        assertTrue(report.contains("屏幕高 2400px | gapThreshold=200px | lines=4 groups=2 cards=0"))
        assertTrue(report.contains("#1 \"¥4.00\" (100,760)-(900,860)"))
        assertTrue(report.contains("G0 = [#0 #1 #2]"))
        assertTrue(report.contains("G1 = [#3] 与上一组间隔 340px"))
        assertTrue(report.contains("classify_null:bill_page_marker_missing"))
        // The pre-existing sections are untouched.
        assertTrue(report.contains("[1/4] 环境与配置快照"))
        assertTrue(report.contains("[4/4] 完整诊断链路 (1 条 / 1 步)"))
    }

    @Test
    fun `the export keeps the geometry but hides row text when raw text is off`() {
        val report = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = listOf(event(dump)),
            includeRawText = false,
            exportedAtMs = now,
        )

        assertTrue(report.contains("失败几何证据链"))
        assertTrue(report.contains("原始文本已移除：行文本不进文件"))
        // Coordinates, grouping and verdicts survive; the OCR words do not.
        assertTrue(report.contains("(100,760)-(900,860)"))
        assertTrue(report.contains("G0 = [#0 #1 #2]"))
        assertFalse(report.contains("蜜雪冰城940988店"))
        assertTrue(report.contains("[已移除 "))
        assertFalse(report.contains("[已脱敏"))
    }

    @Test
    fun `no dump means no extra section`() {
        val report = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = listOf(event(null)),
            includeRawText = true,
            exportedAtMs = now,
        )

        assertFalse(report.contains("失败几何证据链"))
    }

    @Test
    fun `the environment snapshot reports screen size density and ocr engine`() {
        val report = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = emptyList(),
            includeRawText = false,
            exportedAtMs = now,
        )

        assertTrue(report.contains("屏幕分辨率: 1080x2400 px"))
        assertTrue(report.contains("显示密度: 440 dpi (density=2.75)"))
        assertTrue(report.contains("OCR 引擎: PaddleOCR V6 Tiny"))
        assertTrue(report.contains("最近一次识别 backend=paddle"))
    }
}
