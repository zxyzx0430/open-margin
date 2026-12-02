package com.bookkeeping.app.ui.screen.diagnostics

import com.bookkeeping.app.data.diagnostics.DiagnosticScreenshotStore
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * One zip with the txt plus the pictures, or nothing at all. A picture that
 * cannot be read is reported instead of being silently referenced by the txt.
 */
class DiagnosticArchiveTest {

    private lateinit var root: File
    private lateinit var zip: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("archive-test").toFile()
        zip = File(root, "清衡诊断日志-20261202-1802.zip")
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun storeShot(attemptId: String, bytes: ByteArray = ByteArray(32) { 1 }) {
        DiagnosticScreenshotStore.save(root, attemptId, bytes, 1_800_000_000_000L)
    }

    @Test
    fun `the archive holds the txt at the root and pictures under screenshots`() {
        storeShot("attempt-a")
        storeShot("attempt-b")

        val result = DiagnosticArchive.build(
            targetZip = zip,
            textFileName = "清衡诊断日志-20261202-1802.txt",
            text = "========== 清衡诊断排障包 ==========\n",
            filesDir = root,
            shotAttemptIds = listOf("attempt-a", "attempt-b"),
        )

        assertTrue(result.ok)
        ZipFile(zip).use { archive ->
            val names = archive.entries().toList().map { it.name }.sorted()
            assertEquals(
                listOf(
                    "screenshots/shot_attempt-a.jpg",
                    "screenshots/shot_attempt-b.jpg",
                    "清衡诊断日志-20261202-1802.txt",
                ),
                names,
            )
            val text = archive.getInputStream(archive.getEntry("清衡诊断日志-20261202-1802.txt"))
                .bufferedReader().readText()
            assertTrue(text.startsWith("========== 清衡诊断排障包 =========="))
            assertEquals(
                32,
                archive.getInputStream(archive.getEntry("screenshots/shot_attempt-a.jpg")).available(),
            )
        }
        assertTrue(result.missingShots.isEmpty())
    }

    @Test
    fun `a picture that vanished is reported and not referenced`() {
        storeShot("present")

        val result = DiagnosticArchive.build(
            targetZip = zip,
            textFileName = "log.txt",
            text = "x",
            filesDir = root,
            shotAttemptIds = listOf("present", "gone"),
        )

        assertTrue(result.ok)
        assertEquals(listOf("gone"), result.missingShots)
        ZipFile(zip).use { archive ->
            val names = archive.entries().toList().map { it.name }
            assertTrue(names.contains("screenshots/shot_present.jpg"))
            assertFalse(names.contains("screenshots/shot_gone.jpg"))
        }
    }

    @Test
    fun `no eligible picture still yields a valid single-entry zip`() {
        val result = DiagnosticArchive.build(
            targetZip = zip,
            textFileName = "log.txt",
            text = "hello",
            filesDir = root,
            shotAttemptIds = emptyList(),
        )

        assertTrue(result.ok)
        assertEquals(listOf("log.txt"), result.entries)
        ZipFile(zip).use { archive -> assertEquals(1, archive.size()) }
    }

    @Test
    fun `a blank text name falls back instead of writing an unnamed entry`() {
        val result = DiagnosticArchive.build(
            targetZip = zip,
            textFileName = "",
            text = "hello",
            filesDir = root,
            shotAttemptIds = emptyList(),
        )

        assertEquals(listOf(DiagnosticArchive.TEXT_ENTRY_NAME_FALLBACK), result.entries)
    }

    @Test
    fun `the archive is named after the txt so both belong to one export`() {
        assertEquals(
            "清衡诊断日志-20261202-1802.zip",
            DiagnosticArchive.archiveNameFor("清衡诊断日志-20261202-1802.txt"),
        )
        assertEquals("log.zip", DiagnosticArchive.archiveNameFor("log"))
        assertEquals("application/zip", DiagnosticArchive.mimeTypeFor("a.zip"))
        assertEquals("text/plain", DiagnosticArchive.mimeTypeFor("a.txt"))
    }

    @Test
    fun `a write failure returns no archive and leaves nothing behind`() {
        // A directory where the zip should be makes the write fail.
        zip.mkdirs()

        val result = DiagnosticArchive.build(
            targetZip = zip,
            textFileName = "log.txt",
            text = "x",
            filesDir = root,
            shotAttemptIds = emptyList(),
        )

        assertFalse(result.ok)
        assertNull(result.archive)
        assertTrue(result.error != null)
    }
}
