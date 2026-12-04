package com.qingheng.app.notification.accessibility

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settings-visit suppression layer was removed by product decision: a visit
 * to the accessibility settings page is not evidence the user flipped the
 * switch, so nothing is marked, no window is evaluated, and the close itself is
 * no longer written by the monitor. `onUnbind` remains the only writer of a
 * disconnect record.
 *
 * Half-removals are the failure mode this guards: a leftover constant or a
 * helper nobody calls reads as "still supported" to the next person. The names
 * are assembled from pieces so this file does not match its own scan.
 */
class PageRecognitionSuppressionRemovedTest {

    private val removedNames = listOf(
        "EVENT_PAGE_RECOGNITION" + "_OFF",
        "CLOSE_LOG" + "_SUMMARY",
        "closeLog" + "Entry",
        "DETAIL_USER_INITIATED" + "_SUSPECTED",
        "markSettings" + "Opened",
        "USER_INITIATED_WINDOW" + "_MS",
    )

    @Test
    fun theSuppressionLayerIsGoneRepoWide() {
        val files = textFiles()
        // The scan must actually see the tree, or "no violations" would just
        // mean "no files".
        assertTrue("the scan found too few files: ${files.size}", files.size > 50)
        assertTrue(
            "the scan is not looking at real sources",
            files.any { it.name == "PageRecognitionStatusMonitor.kt" },
        )

        val root = repoRoot()
        val offenders = files.flatMap { file ->
            val text = file.readText()
            removedNames
                .filter { text.contains(it) }
                .map { "${file.relativeTo(root).path}: $it" }
        }

        assertTrue(
            "Removed suppression names must not exist anywhere: $offenders",
            offenders.isEmpty(),
        )
    }

    private fun textFiles(): List<File> = repoRoot()
        .walkTopDown()
        .onEnter { dir ->
            dir.name !in setOf(
                ".git",
                ".gradle",
                ".idea",
                ".kotlin",
                ".venv",
                "__pycache__",
                "build",
                "dist",
                "node_modules",
                "out",
            )
        }
        .filter { it.isFile && it.extension.lowercase() in TEXT_EXTENSIONS }
        .toList()

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            if (File(dir, "android/app/src/main/java/com/qingheng/app").isDirectory) return dir
            dir = dir.parentFile
                ?: throw AssertionError("cannot locate the repository root from ${System.getProperty("user.dir")}")
        }
    }

    private companion object {
        val TEXT_EXTENSIONS = setOf(
            "kt", "kts", "java", "xml", "md", "py", "json", "yml", "yaml",
            "toml", "sh", "ps1", "txt", "properties", "pro", "gradle",
        )
    }
}
