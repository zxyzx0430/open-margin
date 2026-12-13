package com.qingheng.app.ui.screen.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AutomationWizardJourneyTest {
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
