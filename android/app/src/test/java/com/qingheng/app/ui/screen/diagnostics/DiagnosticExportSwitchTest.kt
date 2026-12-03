package com.qingheng.app.ui.screen.diagnostics

import com.qingheng.app.data.diagnostics.DiagnosticScreenshotPolicy
import com.qingheng.app.data.diagnostics.DiagnosticScreenshotStore
import com.qingheng.app.data.diagnostics.TransactionDiagnostics
import com.qingheng.app.data.local.entity.TransactionDiagnosticEventEntity
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The two export switches decide what leaves the phone. These tests pin the
 * contract the dialog promises on screen:
 *
 * - screenshots off -> the txt is exactly what it was before, and the archive
 *   step is never reached, so no picture can leak;
 * - screenshots on  -> only attempts that really have a file are named in the
 *   txt manifest, so the txt and the zip can never disagree.
 */
class DiagnosticExportSwitchTest {

    private val now = 1_800_000_000_000L
    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("switch-test").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun failurePage(attemptId: String, at: Long = now) = listOf(
        TransactionDiagnosticEventEntity(
            eventId = "$attemptId-1",
            attemptId = attemptId,
            transactionId = null,
            occurredAtMs = at,
            stage = TransactionDiagnostics.STAGE_CAPTURE,
            result = TransactionDiagnostics.RESULT_STARTED,
            details = "OCR payment-page capture started",
        ),
        TransactionDiagnosticEventEntity(
            eventId = "$attemptId-2",
            attemptId = attemptId,
            transactionId = null,
            occurredAtMs = at + 1_800,
            stage = TransactionDiagnostics.STAGE_PARSE,
            result = TransactionDiagnostics.RESULT_WARNING,
            details = "OCR did not identify transaction fields | reject=per_group lines=4 cards=0",
            outputSummary = "lines=4, cards=0",
            rawText = "蜜雪冰城940988店\n¥4.00",
        ),
    )

    private fun meta() = DiagnosticExportContext(
        appVersion = "1.48.4 (65)",
        packageName = "com.qingheng.app",
        deviceInfo = "Xiaomi 2210132C / Android 16 (SDK 36)",
        healthItems = emptyList(),
    )

    @Test
    fun `the summary line names every switch state`() {
        // These four strings are the exact keys the English map carries, so a
        // change here must be mirrored in EnglishUiText.
        assertEquals(
            "本次导出将包含: 文本 ✓  坐标 ✓  截图 ✓（保存/分享为 zip）",
            exportSummaryLine(includeRawText = true, includeScreenshot = true),
        )
        assertEquals(
            "本次导出将包含: 文本 ✓  坐标 ✓  截图 ✗（纯 txt）",
            exportSummaryLine(includeRawText = true, includeScreenshot = false),
        )
        assertEquals(
            "本次导出将包含: 文本 ✗  坐标 ✓  截图 ✓（保存/分享为 zip）",
            exportSummaryLine(includeRawText = false, includeScreenshot = true),
        )
        assertEquals(
            "本次导出将包含: 文本 ✗  坐标 ✓  截图 ✗（纯 txt）",
            exportSummaryLine(includeRawText = false, includeScreenshot = false),
        )
    }

    @Test
    fun `screenshots off produces the same text as the plain txt export`() {
        val events = failurePage("a")
        val off = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = events.asReversed(),
            includeRawText = true,
            exportedAtMs = now,
            shotAttemptIds = emptySet(),
        )
        val plain = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = events.asReversed(),
            includeRawText = true,
            exportedAtMs = now,
        )

        assertEquals("switch off must not change a single byte", plain, off)
        assertFalse(off.contains("失败页面截图"))
        assertFalse(off.contains("shot_"))
        assertFalse(off.contains(".jpg"))
    }

    @Test
    fun `screenshots on names the attempt in the txt and adds it to the archive`() {
        DiagnosticScreenshotStore.save(root, "a", ByteArray(16) { 2 }, now)
        val events = failurePage("a")

        val eligible = DiagnosticScreenshotPolicy.eligible(events)
        val present = eligible.filter { DiagnosticScreenshotStore.read(root, it) != null }.toSet()
        assertEquals(setOf("a"), present)

        val text = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = events.asReversed(),
            includeRawText = true,
            exportedAtMs = now,
            shotAttemptIds = present,
        )
        assertTrue(text.contains("[6] 失败页面截图 (1 张)"))
        assertTrue(text.contains("shot_a.jpg"))
        // The head block points at the same file, so a reader can find it either way.
        assertTrue(text.contains("截图 shot_a.jpg"))

        val zip = File(root, "out.zip")
        val archive = DiagnosticArchive.build(zip, "log.txt", text, root, present)
        assertTrue(archive.ok)
        java.util.zip.ZipFile(zip).use { file ->
            assertTrue(file.getEntry("screenshots/shot_a.jpg") != null)
        }
    }

    @Test
    fun `an eligible attempt with no file is never named in the txt`() {
        // Eligible by the rows, but nothing was ever written to disk.
        val events = failurePage("never-saved")
        val eligible = DiagnosticScreenshotPolicy.eligible(events)
        assertEquals(setOf("never-saved"), eligible)
        val present = eligible.filter { DiagnosticScreenshotStore.read(root, it) != null }.toSet()
        assertTrue(present.isEmpty())

        val text = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = events.asReversed(),
            includeRawText = true,
            exportedAtMs = now,
            shotAttemptIds = present,
        )

        assertFalse(text.contains("失败页面截图"))
        assertFalse(text.contains("shot_never-saved"))
    }

    @Test
    fun `raw text off removes page text from the head block without touching the counts`() {
        val events = failurePage("a")
        val text = DiagnosticExportFormatter.format(
            meta = meta(),
            eventsNewestFirst = events.asReversed(),
            includeRawText = false,
            exportedAtMs = now,
        )

        // The incident header still names platform/amount because those are
        // summary fields, not raw page text.
        assertTrue(text.contains("捕获 1 次"))
        assertFalse(text.contains("蜜雪冰城940988店"))
        assertFalse(text.contains("原始文本（未脱敏）: 蜜雪冰城"))
        assertTrue(text.contains("原始文本: 未包含（不写入文件）"))
        assertTrue(text.contains("原始文本: 已移除（原文共 "))
        // The off state must not claim redaction anywhere.
        assertFalse(text.contains("脱敏"))
    }
}
