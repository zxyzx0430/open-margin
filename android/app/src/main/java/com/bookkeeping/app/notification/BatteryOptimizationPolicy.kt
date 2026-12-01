package com.bookkeeping.app.notification

/**
 * Pure strings and predicates for the battery-optimization allowlist request.
 *
 * Deliberately free of `android.*` imports so it can be unit-tested on the JVM.
 * The real Context / PowerManager / Intent calls live in the callers
 * ([com.bookkeeping.app.ui.components.AutomationStatus] and the settings screen);
 * this object only owns the intent actions and the "is it missing" rule so the
 * values live in exactly one place.
 */
object BatteryOptimizationPolicy {
    /**
     * System dialog that asks the user to exempt this app from battery
     * optimizations. Requires android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
     * and the `package:<name>` data URI; only fired from an explicit user tap.
     */
    const val REQUEST_ACTION: String = "android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"

    /**
     * Plain "Battery optimization" list in system settings. Works without the
     * permission above; the user has to find this app in the list themselves.
     */
    const val IGNORE_LIST_ACTION: String = "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"

    /** Not exempted from battery optimization → worth showing the request entry. */
    fun isMissing(ignoringBatteryOptimizations: Boolean): Boolean = !ignoringBatteryOptimizations

    fun requestIntentAction(): String = REQUEST_ACTION

    fun fallbackIntentAction(): String = IGNORE_LIST_ACTION

    fun dataUri(packageName: String): String = "package:$packageName"
}
