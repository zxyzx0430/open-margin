package com.qingheng.app.ui.screen.diagnostics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The raw-text switch is enforced inside [DiagnosticExportFormatter], so every
 * path that turns stored events into text a user can copy, share or upload must
 * go through that one producer. Today there are five such paths (export to
 * clipboard, save to file, share, attach logs, and the drawer's own pre-flight)
 * and all five call `prepareExport`, which is the only main-source caller of
 * `formatWithReport`.
 *
 * The risk this pins is not in that list — it is the sixth path someone adds
 * later that builds text some other way and never consults the switch. A test
 * that inspects the output cannot catch that, because the new code has no test.
 * Reading the sources can.
 */
class DiagnosticExportChokePointTest {

    /** The file allowed to call the formatter: the one that owns the choke point. */
    private val pipelineFile = "DiagnosticExportPipeline.kt"

    @Test
    fun onlyThePipelineTurnsEventsIntoExportText() {
        // The scan must actually see the tree, or "no violations" would just mean
        // "no files". Pinning the known caller keeps the guard from going quiet.
        val pipeline = sourceRoot().resolve("ui/screen/diagnostics/$pipelineFile")
        assertTrue("cannot find $pipelineFile", pipeline.isFile)
        assertEquals(
            "the scan is not looking at real sources",
            1,
            formatterCalls.findAll(pipeline.readText()).count(),
        )

        val violations = sourceFiles()
            .filter { it.name != pipelineFile }
            .flatMap { file ->
                formatterCalls.findAll(file.readText()).map { "${file.name}:${it.value}" }
            }
            .toList()

        assertTrue(
            "Only $pipelineFile may call the formatter; other code must call prepareExport so the " +
                "raw-text switch is applied: $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun uiScreensReachThePipelineAndNothingElse() {
        // The two screens that offer export today. Named explicitly rather than
        // discovered, so deleting one is a visible test edit, not a silent gap.
        val screens = listOf(
            findSource("ui/screen/diagnostics/TransactionDiagnosticsScreen.kt"),
            findSource("ui/screen/settings/HelpFeedbackDrawer.kt"),
        )

        screens.forEach { file ->
            val text = file.readText()
            assertTrue(
                "${file.name} must prepare exports through prepareExport()",
                text.contains("prepareExport("),
            )
            assertTrue(
                "${file.name} must not reach the formatter directly",
                !formatterCalls.containsMatchIn(text),
            )
        }
    }

    // --- sources -----------------------------------------------------------

    /**
     * `format(` and `formatWithReport(` on the formatter, including the internal
     * `format` -> `formatWithReport` delegation grep would otherwise count. The
     * quality prefix keeps unrelated `format(` calls (dates, strings) out.
     */
    private val formatterCalls = Regex("""DiagnosticExportFormatter\s*\.\s*format""")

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
