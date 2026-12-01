package com.bookkeeping.app.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The battery-optimization request is the only new way a user can exempt this app
 * from system battery saving. If an action string is mistyped the intent silently
 * fails to resolve on device, so assert them character by character rather than
 * through BatteryOptimizationPolicy's own accessors.
 */
class BatteryOptimizationPolicyTest {
    @Test
    fun missingWhenNotExempted() {
        assertTrue(BatteryOptimizationPolicy.isMissing(ignoringBatteryOptimizations = false))
    }

    @Test
    fun notMissingWhenExempted() {
        assertFalse(BatteryOptimizationPolicy.isMissing(ignoringBatteryOptimizations = true))
    }

    @Test
    fun dataUriCarriesPackageName() {
        assertEquals(
            "package:com.bookkeeping.app",
            BatteryOptimizationPolicy.dataUri("com.bookkeeping.app"),
        )
    }

    @Test
    fun requestActionIsTheSystemRequestDialog() {
        val expected = "android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"
        assertEquals(expected, BatteryOptimizationPolicy.requestIntentAction())
        assertEquals(expected, BatteryOptimizationPolicy.REQUEST_ACTION)
    }

    @Test
    fun fallbackActionIsTheBatteryOptimizationList() {
        val expected = "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"
        assertEquals(expected, BatteryOptimizationPolicy.fallbackIntentAction())
        assertEquals(expected, BatteryOptimizationPolicy.IGNORE_LIST_ACTION)
    }
}
