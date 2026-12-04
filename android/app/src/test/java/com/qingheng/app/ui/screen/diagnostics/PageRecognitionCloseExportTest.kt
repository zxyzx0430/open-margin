package com.qingheng.app.ui.screen.diagnostics

import com.qingheng.app.data.diagnostics.ServiceHealthLog
import com.qingheng.app.data.diagnostics.ServiceSettingLabel
import com.qingheng.app.notification.accessibility.PageRecognitionStatusPolicy
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A close suppressed for notification purposes must still be in the exported
 * service trace, otherwise "no alert" and "no event at all" look identical.
 */
class PageRecognitionCloseExportTest {

    @Test
    fun `a user initiated close stays visible in the exported service trace`() {
        val now = 1_800_100_000_000L
        val entry = PageRecognitionStatusPolicy.closeLogEntry(
            label = ServiceSettingLabel.NO_LONGER_ENABLED,
            userInitiatedSuspected = true,
            nowMs = now,
        )

        val text = DiagnosticExportFormatter.format(
            meta = DiagnosticExportContext(
                appVersion = "test",
                packageName = "com.qingheng.app",
                deviceInfo = "test-device",
                healthItems = emptyList(),
                serviceHealthEntries = listOf(entry),
            ),
            eventsNewestFirst = emptyList(),
            includeRawText = false,
            exportedAtMs = now + 1_000L,
        )

        assertTrue(
            text.contains(
                "[${ServiceHealthLog.CHANNEL_ACCESSIBILITY}/${ServiceHealthLog.EVENT_PAGE_RECOGNITION_OFF}]",
            ),
        )
        assertTrue(text.contains(PageRecognitionStatusPolicy.CLOSE_LOG_SUMMARY))
        assertTrue(text.contains(ServiceSettingLabel.NO_LONGER_ENABLED))
        assertTrue(text.contains(ServiceHealthLog.DETAIL_USER_INITIATED_SUSPECTED))
    }
}
