package com.qingheng.app.ui.screen.diagnostics

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA caught the diagnostics screen and the export disagreeing after the log was
 * cleared: the screen used the entries-only summary (clearedAtMs defaults to 0)
 * while the export used the prefs-aware one. The same stored data must produce
 * the same answer on both surfaces.
 *
 * The output-level test alone cannot pin the call site, so this one reads the
 * sources: both surfaces must call the prefs-aware function, and nothing else
 * in main may call the entries-only one directly.
 */
class DisconnectSummaryWiringTest {

    @Test
    fun bothSurfacesCallThePrefsAwareSummary() {
        listOf(
            "ui/screen/diagnostics/TransactionDiagnosticsScreen.kt",
            "ui/screen/diagnostics/DiagnosticExportFormatter.kt",
        ).forEach { relative ->
            val text = findSource(relative).readText()
            assertTrue(
                "$relative must call ServiceHealthLog.disconnectSummaryLast24h() so a cleared " +
                    "log reads the same as the export",
                text.contains("ServiceHealthLog.disconnectSummaryLast24h("),
            )
            assertFalse(
                "$relative must not call the entries-only summarizeDisconnectsLast24h()",
                text.contains("summarizeDisconnectsLast24h("),
            )
        }
    }

    @Test
    fun noOtherMainSourceCallsTheEntriesOnlySummary() {
        // The scan must actually see the tree, or "no violations" would just
        // mean "no files".
        assertTrue(
            "the scan is not looking at real sources",
            findSource("ui/screen/diagnostics/TransactionDiagnosticsScreen.kt").isFile,
        )

        val offenders = sourceFiles()
            .filter { it.name != "ServiceHealthLog.kt" }
            .filter { "summarizeDisconnectsLast24h(" in it.readText() }
            .map { it.name }
            .toList()

        assertTrue(
            "Only ServiceHealthLog.kt may call the entries-only summary: $offenders",
            offenders.isEmpty(),
        )
    }

    private fun sourceFiles(): Sequence<File> = sourceRoot()
        .walkTopDown()
        .filter { it.isFile && it.extension == "kt" }

    private fun findSource(relative: String): File =
        sourceRoot().resolve(relative).also {
            assertTrue("missing source ${it.path}", it.isFile)
        }

    private fun sourceRoot(): File {
        val direct = listOf(
            File("src/main/java/com/qingheng/app"),
            File("app/src/main/java/com/qingheng/app"),
            File("android/app/src/main/java/com/qingheng/app"),
        )
        direct.firstOrNull { it.isDirectory }?.let { return it }
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            val candidate = File(dir, "android/app/src/main/java/com/qingheng/app")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile ?: break
        }
        throw AssertionError("cannot locate android/app/src/main/java/com/qingheng/app")
    }
}
