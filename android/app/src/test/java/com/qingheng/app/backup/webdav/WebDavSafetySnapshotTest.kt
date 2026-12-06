package com.qingheng.app.backup.webdav

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C5: the UI promises a local safety backup before "overwrite settings".
 * A failed snapshot must abort the restore, not be swallowed and then overwrite
 * anyway.
 */
class WebDavSafetySnapshotTest {

    @Test
    fun overwriteRestoreIsAbortedWhenSafetySnapshotFails() = runBlocking {
        val root = Files.createTempDirectory("webdav-safety").toFile()
        // A regular file where the snapshot directory should be: mkdirs() fails.
        val blocked = File(root, "blocked").apply { writeText("not a directory") }
        var restoreRan = false

        val failure = runCatching {
            restoreWithSafetySnapshot(
                overwriteExistingConfigs = true,
                saveSafetySnapshot = {
                    saveSafetySnapshotOrThrow(
                        directory = File(blocked, "safety_backups"),
                        nowMs = 1L,
                        export = { stream -> stream.write(1) },
                    )
                },
                restore = {
                    restoreRan = true
                    42
                },
            )
        }.exceptionOrNull()

        assertTrue("expected WebDavException, got $failure", failure is WebDavException)
        assertEquals(SAFETY_SNAPSHOT_FAILED_MESSAGE, failure?.message)
        assertFalse("restore must not run after a failed safety snapshot", restoreRan)
    }

    @Test
    fun exportFailureThrowsAndRemovesThePartialFile() = runBlocking {
        val dir = Files.createTempDirectory("webdav-export").toFile()
        var partial: File? = null

        val failure = runCatching {
            saveSafetySnapshotOrThrow(directory = dir, nowMs = 7L) { stream ->
                partial = File(dir, "pre-restore-7.zip")
                stream.write(byteArrayOf(1, 2, 3))
                throw IllegalStateException("disk full")
            }
        }.exceptionOrNull()

        assertTrue(failure is WebDavException)
        assertEquals(SAFETY_SNAPSHOT_FAILED_MESSAGE, failure?.message)
        assertFalse("a half-written snapshot must not look usable", partial?.exists() == true)
    }

    @Test
    fun mergeRestoreDoesNotRequireASafetySnapshot() = runBlocking {
        var snapshotRan = false

        val result = restoreWithSafetySnapshot(
            overwriteExistingConfigs = false,
            saveSafetySnapshot = { snapshotRan = true },
            restore = { 7 },
        )

        assertEquals(7, result)
        assertFalse(snapshotRan)
    }
}
