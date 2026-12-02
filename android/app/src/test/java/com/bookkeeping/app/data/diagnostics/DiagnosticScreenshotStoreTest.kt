package com.bookkeeping.app.data.diagnostics

import com.bookkeeping.app.data.local.entity.TransactionDiagnosticEventEntity
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The failure-screenshot store only touches java.io, so every retention rule is
 * pinned here: capture-only files, the 20-file cap, the 7-day window, deletion
 * of the oldest first, and the export's copy behaviour.
 */
class DiagnosticScreenshotStoreTest {

    private val day = 24L * 60L * 60L * 1_000L
    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("shots-test").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun jpeg(size: Int = 64) = ByteArray(size) { 0x42 }

    @Test
    fun `a saved picture is named after its attempt and readable back`() {
        val now = 1_800_000_000_000L
        val saved = DiagnosticScreenshotStore.save(root, "abc-123", jpeg(), now)

        assertNotNull(saved)
        assertEquals("shot_abc-123.jpg", saved!!.name)
        assertTrue(saved.isFile)
        assertEquals("shot_abc-123.jpg", DiagnosticScreenshotStore.fileName("abc-123"))
        assertNotNull(DiagnosticScreenshotStore.read(root, "abc-123"))
        assertEquals(setOf("abc-123"), DiagnosticScreenshotStore.attempts(root))
    }

    @Test
    fun `empty bytes are never written as a picture`() {
        val saved = DiagnosticScreenshotStore.save(root, "empty", ByteArray(0), 1_800_000_000_000L)

        assertNull(saved)
        assertTrue(DiagnosticScreenshotStore.attempts(root).isEmpty())
    }

    @Test
    fun `the file cap deletes the oldest pictures first`() {
        val now = 1_800_000_000_000L
        repeat(DiagnosticScreenshotStore.MAX_FILES) { index ->
            DiagnosticScreenshotStore.save(root, "a$index", jpeg(), now - (100L - index) * 1_000L)
        }
        assertEquals(DiagnosticScreenshotStore.MAX_FILES, DiagnosticScreenshotStore.attempts(root).size)

        // One more than the cap: exactly one file must go, and it must be the oldest.
        DiagnosticScreenshotStore.save(root, "newest", jpeg(), now)
        val left = DiagnosticScreenshotStore.attempts(root)

        assertEquals(DiagnosticScreenshotStore.MAX_FILES, left.size)
        assertFalse("the oldest picture must be the one evicted", left.contains("a0"))
        assertTrue(left.contains("newest"))
        assertTrue(left.contains("a1"))
    }

    @Test
    fun `pictures older than the seven day window are deleted`() {
        val now = 1_800_000_000_000L
        DiagnosticScreenshotStore.save(root, "fresh", jpeg(), now - day)
        DiagnosticScreenshotStore.save(root, "stale", jpeg(), now - 8 * day)

        val removed = DiagnosticScreenshotStore.prune(root, now)

        assertEquals(1, removed)
        assertEquals(setOf("fresh"), DiagnosticScreenshotStore.attempts(root))
    }

    @Test
    fun `a file exactly at the cutoff survives`() {
        val now = 1_800_000_000_000L
        DiagnosticScreenshotStore.save(root, "edge", jpeg(), now - DiagnosticScreenshotStore.RETENTION_MS)

        // Nothing is removed by this prune: the boundary is inclusive on purpose,
        // matching TransactionDiagnosticRetention.isExpired.
        DiagnosticScreenshotStore.prune(root, now)
        assertEquals(setOf("edge"), DiagnosticScreenshotStore.attempts(root))
    }

    @Test
    fun `files this object did not write are left alone`() {
        val dir = DiagnosticScreenshotStore.directory(root)
        val foreign = File(dir, "someone-elses.jpg").apply { writeBytes(jpeg()) }
        val notJpeg = File(dir, "shot_note.txt").apply { writeText("x") }

        DiagnosticScreenshotStore.prune(root, 1_800_000_000_000L)
        DiagnosticScreenshotStore.save(root, "mine", jpeg(), 1_800_000_000_000L)

        assertTrue(foreign.isFile)
        assertTrue(notJpeg.isFile)
        assertEquals(setOf("mine"), DiagnosticScreenshotStore.attempts(root))
    }

    @Test
    fun `copyInto produces one file per existing attempt and skips the missing`() {
        val now = 1_800_000_000_000L
        DiagnosticScreenshotStore.save(root, "has-one", jpeg(), now)
        val target = File(root, "export/screenshots")

        val copied = DiagnosticScreenshotStore.copyInto(root, listOf("has-one", "never-saved"), target)

        assertEquals(1, copied.size)
        assertEquals("shot_has-one.jpg", copied.single().name)
        assertTrue(copied.single().isFile)
        assertFalse(File(target, "shot_never-saved.jpg").exists())
    }

    @Test
    fun `describe reports the live count without inventing one`() {
        val now = 1_800_000_000_000L
        assertTrue(DiagnosticScreenshotStore.describe(root, now).startsWith("0 张"))
        DiagnosticScreenshotStore.save(root, "one", jpeg(), now)
        assertTrue(DiagnosticScreenshotStore.describe(root, now).startsWith("1 张"))
    }

    // ------------------------------------------------------- eligibility policy

    private fun event(
        attemptId: String,
        stage: String = TransactionDiagnostics.STAGE_PARSE,
        result: String = TransactionDiagnostics.RESULT_WARNING,
        details: String = "",
        outputSummary: String? = null,
    ) = TransactionDiagnosticEventEntity(
        eventId = "$attemptId-$stage-$result",
        attemptId = attemptId,
        transactionId = null,
        occurredAtMs = 1_800_000_000_000L,
        stage = stage,
        result = result,
        details = details,
        outputSummary = outputSummary,
    )

    @Test
    fun `only zero-card and failed-capture attempts are eligible`() {
        val events = listOf(
            event(
                "zero-card",
                details = "OCR did not identify transaction fields | reject=per_group lines=4 cards=0",
                outputSummary = "lines=4, cards=0",
            ),
            event(
                "booked",
                stage = TransactionDiagnostics.STAGE_SAVE,
                result = TransactionDiagnostics.RESULT_SUCCESS,
                details = "Transaction row inserted",
                outputSummary = "已写入 #2289",
            ),
            event(
                "capture-failed",
                stage = TransactionDiagnostics.STAGE_CAPTURE,
                result = TransactionDiagnostics.RESULT_FAILURE,
                details = "Screenshot capture failed",
            ),
            event(
                "decode-failed",
                stage = TransactionDiagnostics.STAGE_CAPTURE,
                result = TransactionDiagnostics.RESULT_FAILURE,
                details = "Screenshot could not be decoded",
            ),
            event(
                "pending",
                stage = TransactionDiagnostics.STAGE_SAVE,
                result = TransactionDiagnostics.RESULT_SUCCESS,
                details = "OCR payment candidates held for individual review",
                outputSummary = "待确认 1 笔",
            ),
        )

        val eligible = DiagnosticScreenshotPolicy.eligible(events)

        assertEquals(setOf("zero-card", "capture-failed", "decode-failed"), eligible)
        assertFalse("a booked capture is never eligible", eligible.contains("booked"))
        assertFalse("a pending capture is not a failure page", eligible.contains("pending"))
    }

    @Test
    fun `a warning that is not about a page is not eligible`() {
        val events = listOf(
            event(
                "dedup",
                stage = TransactionDiagnostics.STAGE_DEDUP,
                details = "Recent identical page capture suppressed",
            ),
            event(
                "notification",
                details = "Notification did not parse as a completed bill",
            ),
        )

        assertTrue(DiagnosticScreenshotPolicy.eligible(events).isEmpty())
    }

    @Test
    fun `the same attempt is listed once even when several rows qualify`() {
        val events = listOf(
            event("chain", details = "Screenshot could not be decoded"),
            event(
                "chain",
                details = "OCR did not identify transaction fields | reject=per_group lines=4 cards=0",
                outputSummary = "lines=4, cards=0",
            ),
        )

        assertEquals(setOf("chain"), DiagnosticScreenshotPolicy.eligible(events))
    }
}
