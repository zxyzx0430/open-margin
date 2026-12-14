package com.qingheng.app.ui.screen.settings

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Test

class AutomationWizardJourneyTest {
    @Test
    fun notificationRequestNeverIncludesSmsAndOlderDevicesUseSettings() {
        for (sdk in listOf(24, 32, 33, 35)) {
            val permissions = permissionsForGuide(PermissionGuide.SYSTEM_NOTIFICATIONS, sdk)
            val expected = if (sdk >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
            assertEquals("sdk=$sdk", expected, permissions.toList())
        }
    }

    @Test
    fun onlyAnExplicitSmsActionAsksForBankTextAccess() {
        val sms = setOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
        for (guide in PermissionGuide.entries) {
            for (sdk in listOf(24, 35)) {
                val requested = permissionsForGuide(guide, sdk).toSet()
                if (guide == PermissionGuide.SMS) {
                    assertEquals(sms, requested)
                } else {
                    assertEquals(emptySet<String>(), requested.intersect(sms))
                }
            }
        }
    }

    @Test
    fun deferringRemindersDoesNotExitTheWizardOrMarkThemGranted() {
        assertEquals(AutomationWizardStep.NOTIFICATION_ACCESS, afterReminderStep(false, false))
        assertEquals(AutomationWizardStep.NOTIFICATION_ACCESS, afterReminderStep(false, true))
        assertEquals(AutomationWizardStep.PAGE_RECOGNITION, afterReminderStep(true, false))
        assertEquals(AutomationWizardStep.BACKGROUND_CONFIG, afterReminderStep(true, true))
        assertEquals(AutomationWizardStep.RUNTIME_PERMISSIONS, initialWizardStep(true, true, false, false))
        assertEquals(false, requiredPermissionsReady(true, true, false, false))
    }

    @Test
    fun fromFirstGrantNeverJumpsOverBackgroundOrWrapsAtFinish() {
        var displayed = initialWizardStep(false, false, false, true)
        AutomationWizardStep.entries.forEach { expected ->
            assertEquals(expected, displayed)
            displayed = nextWizardStep(displayed)
        }
        assertEquals(AutomationWizardStep.ROM_GUIDANCE, displayed)
    }

    @Test
    fun afterSkipOrRevocationResumeAtFirstGapAndAgreeWithOverview() {
        for (grants in 0..15) {
            val notifications = grants and 1 != 0
            val listener = grants and 2 != 0
            val recognition = grants and 4 != 0
            val batteryMissing = grants and 8 == 0
            val actual = initialWizardStep(listener, recognition, notifications, batteryMissing)
            val expected = when {
                !notifications -> AutomationWizardStep.RUNTIME_PERMISSIONS
                !listener -> AutomationWizardStep.NOTIFICATION_ACCESS
                !recognition -> AutomationWizardStep.PAGE_RECOGNITION
                batteryMissing -> AutomationWizardStep.BACKGROUND_CONFIG
                else -> AutomationWizardStep.ROM_GUIDANCE
            }
            assertEquals("grants=$grants", expected, actual)
            assertEquals(
                requiredPermissionsReady(listener, recognition, notifications, batteryMissing),
                actual == AutomationWizardStep.ROM_GUIDANCE,
            )
        }
    }
}
