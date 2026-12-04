package com.qingheng.app.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceSettingLabelTest {

    private val accessibilityComponent =
        "com.qingheng.app/com.google.android.accessibility.selecttospeak.SelectToSpeakService"

    @Test
    fun `component still present reads as still enabled`() {
        assertEquals(
            ServiceSettingLabel.STILL_ENABLED,
            ServiceSettingLabel.fromEnabledList(
                "com.other/com.other.Service:$accessibilityComponent",
                accessibilityComponent,
            ),
        )
    }

    @Test
    fun `parsable list without the component reads as no longer enabled`() {
        assertEquals(
            ServiceSettingLabel.NO_LONGER_ENABLED,
            ServiceSettingLabel.fromEnabledList(
                "com.other/com.other.Service:com.other/com.other.OtherService",
                accessibilityComponent,
            ),
        )
    }

    @Test
    fun `null blank and unparsable values read as no longer enabled`() {
        // The platform leaves the row absent before any service was ever
        // enabled and writes "" when the last one is turned off. Both are
        // readings that our component is not listed, not read failures.
        listOf(null, "", "   ", "not-a-component", ":", ":::").forEach { raw ->
            assertEquals(
                "raw=$raw",
                ServiceSettingLabel.NO_LONGER_ENABLED,
                ServiceSettingLabel.fromEnabledList(raw, accessibilityComponent),
            )
        }
    }

    @Test
    fun `an unparsable expected component is unreadable`() {
        listOf("not-a-component", "", "/", "com.qingheng.app/").forEach { expected ->
            assertEquals(
                "expected=$expected",
                ServiceSettingLabel.UNREADABLE,
                ServiceSettingLabel.fromEnabledList(accessibilityComponent, expected),
            )
        }
    }

    @Test
    fun `relative class names are expanded before matching`() {
        assertEquals(
            ServiceSettingLabel.STILL_ENABLED,
            ServiceSettingLabel.fromEnabledList(
                "com.qingheng.app/.notification.PaymentNotificationListenerService",
                "com.qingheng.app/com.qingheng.app.notification.PaymentNotificationListenerService",
            ),
        )
    }

    @Test
    fun `unexplained count is derived from the labels and follows edits`() {
        val labels = listOf(
            ServiceSettingLabel.NO_LONGER_ENABLED,
            ServiceSettingLabel.STILL_ENABLED,
            ServiceSettingLabel.UNREADABLE,
            "",
        )
        // Total minus the reads that proved the component was gone.
        assertEquals(3, ServiceSettingLabel.unexplainedCount(labels))

        val edited = labels.toMutableList().also {
            it[1] = ServiceSettingLabel.NO_LONGER_ENABLED
        }
        assertEquals(2, ServiceSettingLabel.unexplainedCount(edited))
    }
}
