package com.qingheng.app.notification.accessibility

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.google.android.accessibility.selecttospeak.SelectToSpeakService
import com.qingheng.app.data.diagnostics.ServiceHealthEntry
import com.qingheng.app.data.diagnostics.ServiceHealthLog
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

    /**
     * Records that the app is about to open the system accessibility settings.
     * Only the time is stored: a settings visit does not mean the user flipped
     * the switch, so it must not suppress anything on its own.
     */
    fun markSettingsOpened(context: Context, nowMs: Long = System.currentTimeMillis()) {
        prefs(context).edit()
            .putLong(PageRecognitionStatusPolicy.KEY_SETTINGS_OPENED_AT, nowMs)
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
            val reading = read(context)
            val outcome = PageRecognitionStatusPolicy.decide(
                persisted = PageRecognitionStatusPolicy.read(prefs),
                reading = reading,
                nowMs = nowMs,
            )
            PageRecognitionStatusPolicy.write(prefs, outcome.persisted)
            // Every observed close is logged, including one attributed to the
            // user; the flag keeps it distinguishable from a system removal.
            if (outcome.event == PageRecognitionStatusEvent.TURNED_OFF) {
                val entry = PageRecognitionStatusPolicy.closeLogEntry(
                    label = reading.label,
                    userInitiatedSuspected = outcome.userInitiatedSuspected,
                    nowMs = nowMs,
                )
                ServiceHealthLog.record(
                    context = context,
                    channel = entry.channel,
                    event = entry.event,
                    summary = entry.summary,
                    detail = entry.detail,
                    nowMs = entry.occurredAtMs,
                )
            }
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
    const val KEY_SETTINGS_OPENED_AT = "settings_opened_at"
    const val KEY_OFF_NOTIFIED = "off_notified"
    const val KEY_LAST_UPDATE_TIME = "last_update_time"

    /**
     * How long after the app opens the system accessibility settings a close is
     * still attributed to the user.
     *
     * The monitor only sees the resulting setting value, not the tap that
     * caused it. A short window misreports the user's own immediate toggle as a
     * system removal (a false alert); a long window silently swallows a genuine
     * system removal that happens to follow a mere visit to the settings
     * screen. 30 minutes covers the usual "open settings, find the service,
     * switch it off" detour without muting the rest of the day.
     */
    const val USER_INITIATED_WINDOW_MS = 30L * 60L * 1_000L

    /** Summary of the close event written to [ServiceHealthLog]. */
    const val CLOSE_LOG_SUMMARY = "页面识别已关闭"

    data class Persisted(
        val lastState: AccessibilityConnectionState?,
        val lastOffAtMs: Long,
        val lastOffLabel: String,
        val settingsOpenedAtMs: Long,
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
        /** The close happened soon after the app opened the system settings. */
        val userInitiatedSuspected: Boolean,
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
            settingsOpenedAtMs = prefs.getLong(KEY_SETTINGS_OPENED_AT, 0L),
            offNotified = prefs.getBoolean(KEY_OFF_NOTIFIED, false),
            lastUpdateTime = prefs.getLong(KEY_LAST_UPDATE_TIME, 0L),
        )
    }

    fun write(prefs: SharedPreferences, persisted: Persisted) {
        prefs.edit()
            .putString(KEY_STATE, persisted.lastState?.name)
            .putLong(KEY_LAST_OFF_AT, persisted.lastOffAtMs)
            .putString(KEY_LAST_OFF_LABEL, persisted.lastOffLabel)
            .putLong(KEY_SETTINGS_OPENED_AT, persisted.settingsOpenedAtMs)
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

    /**
     * The close record written to [ServiceHealthLog]: the label that read
     * proved the component was gone, plus the user-initiated suspicion as a
     * separate detail so it never masquerades as a fourth label.
     */
    fun closeLogEntry(
        label: String,
        userInitiatedSuspected: Boolean,
        nowMs: Long,
    ): ServiceHealthEntry = ServiceHealthEntry(
        occurredAtMs = nowMs,
        channel = ServiceHealthLog.CHANNEL_ACCESSIBILITY,
        event = ServiceHealthLog.EVENT_PAGE_RECOGNITION_OFF,
        summary = CLOSE_LOG_SUMMARY,
        detail = if (userInitiatedSuspected) {
            "$label · ${ServiceHealthLog.DETAIL_USER_INITIATED_SUSPECTED}"
        } else {
            label
        },
    )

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
                userInitiatedSuspected = false,
            )
        val firstObservation = persisted.lastState == null
        val turnedOff = persisted.lastState == AccessibilityConnectionState.CONNECTED &&
            current == AccessibilityConnectionState.PERMISSION_OFF
        val turnedOn = persisted.lastState == AccessibilityConnectionState.PERMISSION_OFF &&
            current == AccessibilityConnectionState.CONNECTED

        var lastOffAtMs = persisted.lastOffAtMs
        var lastOffLabel = persisted.lastOffLabel
        var settingsOpenedAtMs = persisted.settingsOpenedAtMs
        var offNotified = persisted.offNotified
        var userInitiatedSuspected = false

        if (turnedOff) {
            lastOffAtMs = nowMs
            lastOffLabel = reading.label
            val sinceSettingsOpened = nowMs - persisted.settingsOpenedAtMs
            userInitiatedSuspected = persisted.settingsOpenedAtMs > 0L &&
                sinceSettingsOpened in 0L..USER_INITIATED_WINDOW_MS
            // A switch the user flipped in system settings must not alert, but
            // it is still a close event the settings card and the log record.
            // Only the notification is suppressed; the close itself is written.
            if (userInitiatedSuspected) offNotified = true
            // Single use: the mark must not mute the rest of the day.
            settingsOpenedAtMs = 0L
        }
        if (turnedOn) {
            settingsOpenedAtMs = 0L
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
        val transitionAlert = turnedOff && !userInitiatedSuspected && !persisted.offNotified
        val shouldNotify = (updateChanged && off) || transitionAlert
        // The startup prompt is broader than the worker alert: a process that was
        // force-stopped never saw the transition, so any un-alerted off state
        // (including a first observation) is worth one prompt. An app update is
        // its own reason to prompt once, even if this off episode was already
        // alerted before the update.
        val shouldPrompt = (updateChanged && off) || (off && !userInitiatedSuspected && !offNotified)

        return Outcome(
            persisted = Persisted(
                lastState = current,
                lastOffAtMs = lastOffAtMs,
                lastOffLabel = lastOffLabel,
                settingsOpenedAtMs = settingsOpenedAtMs,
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
            userInitiatedSuspected = userInitiatedSuspected,
        )
    }
}
