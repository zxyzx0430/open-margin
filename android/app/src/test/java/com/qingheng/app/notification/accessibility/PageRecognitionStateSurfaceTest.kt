package com.qingheng.app.notification.accessibility

import com.qingheng.app.data.diagnostics.ServiceSettingLabel
import com.qingheng.app.ui.components.AutomationStatus
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA saw three surfaces disagree about page recognition: the settings card, the
 * diagnostics card and the export. They now share one tri-state resolution and
 * one renderer; UNKNOWN (could not read, never observed) must render as
 * "checking" everywhere and must never be shown as enabled.
 */
class PageRecognitionStateSurfaceTest {

    private val component =
        "com.qingheng.app/com.google.android.accessibility.selecttospeak.SelectToSpeakService"

    @Test
    fun eachStateHasExactlyOneRendering() {
        assertEquals("已开启", AutomationStatus.pageRecognitionStatusText(PageRecognitionState.ENABLED) { it })
        assertEquals("未开启", AutomationStatus.pageRecognitionStatusText(PageRecognitionState.DISABLED) { it })
        assertEquals("正在确认", AutomationStatus.pageRecognitionStatusText(PageRecognitionState.UNKNOWN) { it })
    }

    @Test
    fun aNullSettingsValueAddsTheMissingName() {
        val state = resolve(PageRecognitionStatusMonitor.readStateFrom({ null }, component))

        assertEquals(PageRecognitionState.DISABLED, state)
        assertEquals("页面识别服务", AutomationStatus.pageRecognitionMissingName(state))
    }

    @Test
    fun anEmptySettingsValueAddsTheMissingName() {
        val state = resolve(PageRecognitionStatusMonitor.readStateFrom({ "" }, component))

        assertEquals(PageRecognitionState.DISABLED, state)
        assertEquals("页面识别服务", AutomationStatus.pageRecognitionMissingName(state))
    }

    @Test
    fun aThrowingReadIsUnknownAndIsNotAMissingCapability() {
        val state = resolve(
            PageRecognitionStatusMonitor.readStateFrom(
                read = { throw IllegalStateException("provider unavailable") },
                expectedComponent = component,
            ),
        )

        assertEquals(PageRecognitionState.UNKNOWN, state)
        assertNull(AutomationStatus.pageRecognitionMissingName(state))
        assertEquals("正在确认", AutomationStatus.pageRecognitionStatusText(state) { it })
    }

    @Test
    fun aThrowingReadStillRendersCheckingWithAConnectedHistory() {
        // A prior successful observation is kept for the history card, but the
        // display no longer falls back to it: CONNECTED in the past does not
        // turn a failed read into "enabled".
        val history = PageRecognitionStatusPolicy.decide(
            persisted = PageRecognitionStatusPolicy.Persisted(
                lastState = AccessibilityConnectionState.CONNECTED,
                lastOffAtMs = 0L,
                lastOffLabel = "",
                offNotified = false,
                lastUpdateTime = 100L,
            ),
            reading = PageRecognitionStatusPolicy.Reading(
                label = ServiceSettingLabel.UNREADABLE,
                lastUpdateTime = 100L,
            ),
            nowMs = 1_800_100_000_000L,
        )
        assertEquals(AccessibilityConnectionState.CONNECTED, history.persisted.lastState)

        val state = resolve(
            PageRecognitionStatusMonitor.readStateFrom(
                read = { throw IllegalStateException("provider unavailable") },
                expectedComponent = component,
            ),
        )
        assertEquals(PageRecognitionState.UNKNOWN, state)
        assertEquals("正在确认", AutomationStatus.pageRecognitionStatusText(state) { it })
    }

    @Test
    fun theDisplayResolutionDoesNotConsultTheLastObservedState() {
        val status = findSource("ui/components/AutomationStatus.kt").readText()
        val resolver = status
            .substringAfter("fun pageRecognitionState(")
            .substringBefore("fun pageRecognitionMissing(")
        assertFalse(
            "pageRecognitionState must resolve from the current read only, not snapshot()",
            resolver.contains("snapshot("),
        )
        assertTrue(
            "pageRecognitionState must still resolve from readState()",
            resolver.contains("PageRecognitionStatusMonitor.readState(context)"),
        )
    }

    @Test
    fun everySurfaceUsesTheSameResolutionAndRenderer() {
        val settings = findSource("ui/screen/settings/SettingsScreen.kt").readText()
        assertTrue(
            "the settings card must resolve through AutomationStatus.pageRecognitionState()",
            settings.contains("AutomationStatus.pageRecognitionState(context)"),
        )
        assertTrue(
            "the settings card must render through the shared tri-state text",
            settings.contains("AutomationStatus.pageRecognitionStatusText("),
        )
        // UNKNOWN is not a reason to nag: only a confirmed DISABLED counts as
        // not ready, so the wizard skips the page-recognition step.
        assertTrue(
            "the wizard readiness must treat only DISABLED as not ready",
            settings.contains("pageRecognitionState != PageRecognitionState.DISABLED"),
        )
        assertTrue(
            "the wizard must start at page recognition only when it is not ready",
            settings.contains("!pageRecognitionReady -> AutomationWizardStep.PAGE_RECOGNITION"),
        )

        listOf(
            "ui/screen/diagnostics/TransactionDiagnosticsScreen.kt",
            "ui/screen/diagnostics/DiagnosticExportFormatter.kt",
        ).forEach { relative ->
            val text = findSource(relative).readText()
            assertTrue(
                "$relative must resolve through AutomationStatus.pageRecognitionState()",
                text.contains("AutomationStatus.pageRecognitionState("),
            )
            assertTrue(
                "$relative must render through the shared tri-state text",
                text.contains("AutomationStatus.pageRecognitionStatusText("),
            )
        }
    }

    @Test
    fun observeWritesNoServiceHealthRecord() {
        // One unbind, one disconnect record: the monitor's TURNED_OFF branch
        // must not add a second entry for the same close.
        val monitor = findSource("notification/accessibility/PageRecognitionStatusMonitor.kt").readText()
        assertFalse(
            "PageRecognitionStatusMonitor must not write to ServiceHealthLog",
            monitor.contains("ServiceHealthLog"),
        )
    }

    private fun resolve(label: String): PageRecognitionState =
        PageRecognitionStatusPolicy.resolveState(label)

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
