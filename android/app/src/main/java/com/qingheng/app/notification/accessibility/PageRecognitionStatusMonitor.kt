package com.qingheng.app.notification.accessibility

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.google.android.accessibility.selecttospeak.SelectToSpeakService
import com.qingheng.app.data.diagnostics.ServiceSettingLabel

internal enum class PageRecognitionStatusEvent { NONE, TURNED_OFF, UPDATED_AND_OFF }

/**
 * Page-recognition on/off changes, derived from `Settings.Secure` only.
 *
 * The settings card and the periodic/startup check read this same store, so the
 * card can never show a different history than the alert logic acted on. Only
 * observations are stored; nothing here claims who turned the service off.
 */
internal object PageRecognitionStatusMonitor {
    data class Snapshot(
        val state: AccessibilityConnectionState?,
        val lastOffAtMs: Long,
        val lastOffLabel: String,
    )

    data class Observation(
        val event: PageRecognitionStatusEvent,
        val shouldNotify: Boolean,
        val shouldPrompt: Boolean,
        val snapshot: Snapshot,
    )

    fun snapshot(context: Context): Snapshot =
        snapshotOf(PageRecognitionStatusPolicy.read(prefs(context)))

    /** Records that the user is about to change the switch themselves. */
    fun markUserInitiatedOff(context: Context) {
        prefs(context).edit()
            .putBoolean(PageRecognitionStatusPolicy.KEY_USER_INITIATED, true)
            .apply()
    }

    /** Call only after the alert actually reached the notification shade. */
    fun markAlerted(context: Context) {
        prefs(context).edit()
            .putBoolean(PageRecognitionStatusPolicy.KEY_OFF_NOTIFIED, true)
            .apply()
    }

    /**
     * One read of the accessibility setting plus the package update time, then
     * persists any transition. [nowMs] is the observation time, not necessarily
     * the moment the switch changed.
     */
    fun observe(context: Context, nowMs: Long = System.currentTimeMillis()): Observation =
        synchronized(this) {
            val prefs = prefs(context)
            val outcome = PageRecognitionStatusPolicy.decide(
                persisted = PageRecognitionStatusPolicy.read(prefs),
                reading = read(context),
                nowMs = nowMs,
            )
            PageRecognitionStatusPolicy.write(prefs, outcome.persisted)
            Observation(
                event = outcome.event,
                shouldNotify = outcome.shouldNotify,
                shouldPrompt = outcome.shouldPrompt,
                snapshot = snapshotOf(outcome.persisted),
            )
        }

    private fun read(context: Context): PageRecognitionStatusPolicy.Reading {
        val label = readState(context)
        val lastUpdateTime = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        return PageRecognitionStatusPolicy.Reading(
            label = label,
            lastUpdateTime = lastUpdateTime,
        )
    }

    /**
     * The only reader of the enabled-services setting. Both the monitor and the
     * live status surfaces use it, so they can never disagree about the raw read
     * or parse it with two different splitters.
     */
    fun readState(context: Context): String {
        val raw = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        }.getOrNull()
        return runCatching {
            ServiceSettingLabel.fromEnabledList(
                raw,
                ComponentName(context, SelectToSpeakService::class.java).flattenToString(),
            )
        }.getOrDefault(ServiceSettingLabel.UNREADABLE)
    }

    private fun snapshotOf(persisted: PageRecognitionStatusPolicy.Persisted): Snapshot =
        Snapshot(
            state = persisted.lastState,
            lastOffAtMs = persisted.lastOffAtMs,
            lastOffLabel = persisted.lastOffLabel,
        )

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PageRecognitionStatusPolicy.PREFS, Context.MODE_PRIVATE)
}

/**
 * Pure transition rules for [PageRecognitionStatusMonitor]. Kept free of Android
 * types so the alert rules can be unit-tested without a device.
 */
internal object PageRecognitionStatusPolicy {
    const val PREFS = "page_recognition_status"
    const val KEY_STATE = "state"
    const val KEY_LAST_OFF_AT = "last_off_at"
    const val KEY_LAST_OFF_LABEL = "last_off_label"
    const val KEY_USER_INITIATED = "user_initiated_off"
    const val KEY_OFF_NOTIFIED = "off_notified"
    const val KEY_LAST_UPDATE_TIME = "last_update_time"

    data class Persisted(
        val lastState: AccessibilityConnectionState?,
        val lastOffAtMs: Long,
        val lastOffLabel: String,
        val userInitiatedOff: Boolean,
        val offNotified: Boolean,
        val lastUpdateTime: Long,
    )

    data class Reading(
        val label: String,
        val lastUpdateTime: Long,
    )

    data class Outcome(
        val persisted: Persisted,
        val event: PageRecognitionStatusEvent,
        /** Worker path: a true->false transition or an update, not yet alerted. */
        val shouldNotify: Boolean,
        /** Startup path: any un-alerted off state, including a first observation. */
        val shouldPrompt: Boolean,
    )

    fun read(prefs: SharedPreferences): Persisted {
        val stateName = prefs.getString(KEY_STATE, null)
        val lastState = stateName?.let {
            runCatching { AccessibilityConnectionState.valueOf(it) }.getOrNull()
        }
        return Persisted(
            lastState = lastState,
            lastOffAtMs = prefs.getLong(KEY_LAST_OFF_AT, 0L),
            lastOffLabel = prefs.getString(KEY_LAST_OFF_LABEL, "").orEmpty(),
            userInitiatedOff = prefs.getBoolean(KEY_USER_INITIATED, false),
            offNotified = prefs.getBoolean(KEY_OFF_NOTIFIED, false),
            lastUpdateTime = prefs.getLong(KEY_LAST_UPDATE_TIME, 0L),
        )
    }

    fun write(prefs: SharedPreferences, persisted: Persisted) {
        prefs.edit()
            .putString(KEY_STATE, persisted.lastState?.name)
            .putLong(KEY_LAST_OFF_AT, persisted.lastOffAtMs)
            .putString(KEY_LAST_OFF_LABEL, persisted.lastOffLabel)
            .putBoolean(KEY_USER_INITIATED, persisted.userInitiatedOff)
            .putBoolean(KEY_OFF_NOTIFIED, persisted.offNotified)
            .putLong(KEY_LAST_UPDATE_TIME, persisted.lastUpdateTime)
            .apply()
    }

    /**
     * What one successful read saw, or null when the read could not tell us.
     * An unreadable list is not a state: it only means we did not observe.
     */
    fun observedState(label: String): AccessibilityConnectionState? = when (label) {
        ServiceSettingLabel.STILL_ENABLED -> AccessibilityConnectionState.CONNECTED
        ServiceSettingLabel.NO_LONGER_ENABLED -> AccessibilityConnectionState.PERMISSION_OFF
        else -> null
    }

    /**
     * Live enabled/disabled answer for display surfaces. A failed read falls
     * back to the last state actually observed; with no observation at all it
     * answers "enabled" so an unreadable setting cannot raise a warning the user
     * can never clear (the same direction as isIgnoringBatteryOptimizations,
     * but this is an unreadable read, not a confirmed off state).
     */
    fun resolvedEnabled(
        label: String,
        lastKnownState: AccessibilityConnectionState?,
    ): Boolean = when (observedState(label)) {
        AccessibilityConnectionState.CONNECTED -> true
        AccessibilityConnectionState.PERMISSION_OFF -> false
        else -> lastKnownState != AccessibilityConnectionState.PERMISSION_OFF
    }

    fun decide(
        persisted: Persisted,
        reading: Reading,
        nowMs: Long,
    ): Outcome {
        // A read that could not tell us anything observed nothing. Do not write
        // lastState, the close time/label or any marker: a failure must leave
        // the last real observation intact so the fallback keeps a baseline.
        val current = observedState(reading.label)
            ?: return Outcome(
                persisted = persisted,
                event = PageRecognitionStatusEvent.NONE,
                shouldNotify = false,
                shouldPrompt = false,
            )
        val firstObservation = persisted.lastState == null
        val turnedOff = persisted.lastState == AccessibilityConnectionState.CONNECTED &&
            current == AccessibilityConnectionState.PERMISSION_OFF
        val turnedOn = persisted.lastState == AccessibilityConnectionState.PERMISSION_OFF &&
            current == AccessibilityConnectionState.CONNECTED

        var lastOffAtMs = persisted.lastOffAtMs
        var lastOffLabel = persisted.lastOffLabel
        var userInitiatedOff = persisted.userInitiatedOff
        var offNotified = persisted.offNotified

        if (turnedOff) {
            lastOffAtMs = nowMs
            lastOffLabel = reading.label
            // A switch the user flipped in system settings must not alert, but
            // it is still a close event the settings card shows.
            offNotified = persisted.userInitiatedOff
        }
        if (turnedOn) {
            userInitiatedOff = false
            offNotified = false
        }

        // The first observation only records a watermark: a fresh install is not
        // an update, and must not alert for an off state it never saw change.
        val updateChanged = !firstObservation &&
            reading.lastUpdateTime > 0L &&
            reading.lastUpdateTime != persisted.lastUpdateTime
        val off = current == AccessibilityConnectionState.PERMISSION_OFF
        val event = when {
            updateChanged && off -> PageRecognitionStatusEvent.UPDATED_AND_OFF
            turnedOff -> PageRecognitionStatusEvent.TURNED_OFF
            else -> PageRecognitionStatusEvent.NONE
        }
        val transitionAlert = turnedOff && !persisted.userInitiatedOff && !persisted.offNotified
        val shouldNotify = (updateChanged && off) || transitionAlert
        // The startup prompt is broader than the worker alert: a process that was
        // force-stopped never saw the transition, so any un-alerted off state
        // (including a first observation) is worth one prompt. An app update is
        // its own reason to prompt once, even if this off episode was already
        // alerted before the update.
        val shouldPrompt = (updateChanged && off) || (off && !userInitiatedOff && !offNotified)

        return Outcome(
            persisted = Persisted(
                lastState = current,
                lastOffAtMs = lastOffAtMs,
                lastOffLabel = lastOffLabel,
                userInitiatedOff = userInitiatedOff,
                offNotified = offNotified,
                // The first observation only stores the watermark; without this,
                // a fresh install would look like an update on the second check.
                lastUpdateTime = when {
                    firstObservation && reading.lastUpdateTime > 0L -> reading.lastUpdateTime
                    updateChanged -> reading.lastUpdateTime
                    else -> persisted.lastUpdateTime
                },
            ),
            event = event,
            shouldNotify = shouldNotify,
            shouldPrompt = shouldPrompt,
        )
    }
}
