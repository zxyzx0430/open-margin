package com.qingheng.app.notification.accessibility

import com.qingheng.app.data.diagnostics.ServiceHealthLog
import com.qingheng.app.data.diagnostics.ServiceSettingLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageRecognitionStatusMonitorTest {

    private val now = 1_800_100_000_000L

    private fun persisted(
        state: AccessibilityConnectionState? = AccessibilityConnectionState.CONNECTED,
        lastOffAtMs: Long = 0L,
        lastOffLabel: String = "",
        settingsOpenedAtMs: Long = 0L,
        offNotified: Boolean = false,
        lastUpdateTime: Long = 100L,
    ) = PageRecognitionStatusPolicy.Persisted(
        lastState = state,
        lastOffAtMs = lastOffAtMs,
        lastOffLabel = lastOffLabel,
        settingsOpenedAtMs = settingsOpenedAtMs,
        offNotified = offNotified,
        lastUpdateTime = lastUpdateTime,
    )

    private fun reading(
        label: String = ServiceSettingLabel.STILL_ENABLED,
        lastUpdateTime: Long = 100L,
    ) = PageRecognitionStatusPolicy.Reading(
        label = label,
        lastUpdateTime = lastUpdateTime,
    )

    @Test
    fun `a first observation while off never notifies but prompts at startup`() {
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(state = null, lastUpdateTime = 0L),
            reading = reading(
                label = ServiceSettingLabel.NO_LONGER_ENABLED,
                lastUpdateTime = 500L,
            ),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.NONE, outcome.event)
        assertFalse(outcome.shouldNotify)
        assertTrue(outcome.shouldPrompt)
        assertEquals(0L, outcome.persisted.lastOffAtMs)
        assertEquals(AccessibilityConnectionState.PERMISSION_OFF, outcome.persisted.lastState)
        // The first observation stores the watermark so the next check is not
        // mistaken for an app update.
        assertEquals(500L, outcome.persisted.lastUpdateTime)

        val next = PageRecognitionStatusPolicy.decide(
            persisted = outcome.persisted,
            reading = reading(
                label = ServiceSettingLabel.NO_LONGER_ENABLED,
                lastUpdateTime = 500L,
            ),
            nowMs = now + 1_000L,
        )
        assertEquals(PageRecognitionStatusEvent.NONE, next.event)
        assertFalse(next.shouldNotify)
        // Still un-alerted: the marker is set only when a surface actually shows it.
        assertTrue(next.shouldPrompt)
    }

    @Test
    fun `connected to off records the read label and alerts`() {
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(),
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.TURNED_OFF, outcome.event)
        assertTrue(outcome.shouldNotify)
        assertTrue(outcome.shouldPrompt)
        assertEquals(now, outcome.persisted.lastOffAtMs)
        assertEquals(ServiceSettingLabel.NO_LONGER_ENABLED, outcome.persisted.lastOffLabel)
        assertEquals(AccessibilityConnectionState.PERMISSION_OFF, outcome.persisted.lastState)
    }

    @Test
    fun `the worker alert and the startup prompt share one alerted marker`() {
        val transition = PageRecognitionStatusPolicy.decide(
            persisted = persisted(),
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now,
        )
        assertTrue(transition.shouldNotify)
        assertTrue(transition.shouldPrompt)

        val alerted = transition.persisted.copy(offNotified = true)
        val afterAlert = PageRecognitionStatusPolicy.decide(
            persisted = alerted,
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now + 1_000L,
        )
        assertFalse(afterAlert.shouldNotify)
        assertFalse(afterAlert.shouldPrompt)
    }

    @Test
    fun `an unreadable first observation does not prompt and writes nothing`() {
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(state = null, lastUpdateTime = 0L),
            reading = reading(label = ServiceSettingLabel.UNREADABLE, lastUpdateTime = 500L),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.NONE, outcome.event)
        assertFalse(outcome.shouldNotify)
        assertFalse(outcome.shouldPrompt)
        assertNull(outcome.persisted.lastState)
        assertEquals(0L, outcome.persisted.lastOffAtMs)
        assertEquals("", outcome.persisted.lastOffLabel)
        assertFalse(outcome.persisted.offNotified)
        // The update watermark is not consumed by a read that saw nothing.
        assertEquals(0L, outcome.persisted.lastUpdateTime)
    }

    @Test
    fun `a read failure leaves lastState, lastOffAt and offNotified unchanged`() {
        val before = persisted(
            state = AccessibilityConnectionState.CONNECTED,
            lastOffAtMs = now - 60_000L,
            lastOffLabel = ServiceSettingLabel.NO_LONGER_ENABLED,
            offNotified = true,
            lastUpdateTime = 100L,
        )
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = before,
            reading = reading(label = ServiceSettingLabel.UNREADABLE, lastUpdateTime = 200L),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.NONE, outcome.event)
        assertFalse(outcome.shouldNotify)
        assertFalse(outcome.shouldPrompt)
        // These three are the fallback baseline; a failed read must not touch
        // any of them, or the two display surfaces start disagreeing again.
        assertEquals(before.lastState, outcome.persisted.lastState)
        assertEquals(before.lastOffAtMs, outcome.persisted.lastOffAtMs)
        assertEquals(before.offNotified, outcome.persisted.offNotified)
        assertEquals(before.lastOffLabel, outcome.persisted.lastOffLabel)
        assertEquals(before.lastUpdateTime, outcome.persisted.lastUpdateTime)
    }

    @Test
    fun `a read failure between two good reads does not fake a transition`() {
        val connected = persisted(
            state = AccessibilityConnectionState.CONNECTED,
            offNotified = false,
        )
        val failed = PageRecognitionStatusPolicy.decide(
            persisted = connected,
            reading = reading(label = ServiceSettingLabel.UNREADABLE),
            nowMs = now,
        )
        val recovered = PageRecognitionStatusPolicy.decide(
            persisted = failed.persisted,
            reading = reading(label = ServiceSettingLabel.STILL_ENABLED),
            nowMs = now + 1_000L,
        )

        assertEquals(PageRecognitionStatusEvent.NONE, recovered.event)
        assertEquals(AccessibilityConnectionState.CONNECTED, recovered.persisted.lastState)
        assertFalse(recovered.shouldNotify)
        assertFalse(recovered.shouldPrompt)
        // A fake turnedOn would have cleared the markers; nothing was observed
        // in between, so they must survive.
        assertFalse(recovered.persisted.offNotified)
    }

    @Test
    fun `a good read after a first failure stores the state`() {
        val first = PageRecognitionStatusPolicy.decide(
            persisted = persisted(state = null, lastUpdateTime = 0L),
            reading = reading(label = ServiceSettingLabel.UNREADABLE),
            nowMs = now,
        )
        assertNull(first.persisted.lastState)

        val second = PageRecognitionStatusPolicy.decide(
            persisted = first.persisted,
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now + 1_000L,
        )
        // The failure must not leave a permanent gap: the next success writes
        // the first real observation and gets the startup prompt.
        assertEquals(AccessibilityConnectionState.PERMISSION_OFF, second.persisted.lastState)
        assertFalse(second.shouldNotify)
        assertTrue(second.shouldPrompt)
    }

    @Test
    fun `a failed read resolves to the last known state`() {
        assertTrue(
            PageRecognitionStatusPolicy.resolvedEnabled(
                ServiceSettingLabel.UNREADABLE,
                AccessibilityConnectionState.CONNECTED,
            )
        )
        assertFalse(
            PageRecognitionStatusPolicy.resolvedEnabled(
                ServiceSettingLabel.UNREADABLE,
                AccessibilityConnectionState.PERMISSION_OFF,
            )
        )
        // No observation has ever succeeded: do not raise a warning that the
        // user could never clear.
        assertTrue(PageRecognitionStatusPolicy.resolvedEnabled(ServiceSettingLabel.UNREADABLE, null))
        assertTrue(
            PageRecognitionStatusPolicy.resolvedEnabled(
                ServiceSettingLabel.STILL_ENABLED,
                AccessibilityConnectionState.PERMISSION_OFF,
            )
        )
        assertFalse(
            PageRecognitionStatusPolicy.resolvedEnabled(
                ServiceSettingLabel.NO_LONGER_ENABLED,
                AccessibilityConnectionState.CONNECTED,
            )
        )
    }

    @Test
    fun `a close inside the settings-opened window only suppresses the notification`() {
        val openedAt = now - 5 * 60_000L
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(settingsOpenedAtMs = openedAt),
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.TURNED_OFF, outcome.event)
        assertTrue(outcome.userInitiatedSuspected)
        assertFalse(outcome.shouldNotify)
        assertFalse(outcome.shouldPrompt)
        // The close itself is still recorded for the settings card and the log.
        assertEquals(now, outcome.persisted.lastOffAtMs)
        assertEquals(ServiceSettingLabel.NO_LONGER_ENABLED, outcome.persisted.lastOffLabel)
        assertTrue(outcome.persisted.offNotified)
        // The mark is consumed so it cannot mute a later real removal.
        assertEquals(0L, outcome.persisted.settingsOpenedAtMs)
    }

    @Test
    fun `a settings visit alone does not swallow a removal 31 minutes later`() {
        val openedAt = now - 31 * 60_000L
        // The user opened the accessibility settings and left without touching
        // the switch; a worker check during the visit saw it still enabled.
        val duringVisit = PageRecognitionStatusPolicy.decide(
            persisted = persisted(settingsOpenedAtMs = openedAt),
            reading = reading(label = ServiceSettingLabel.STILL_ENABLED),
            nowMs = openedAt + 5 * 60_000L,
        )
        assertEquals(AccessibilityConnectionState.CONNECTED, duringVisit.persisted.lastState)
        assertEquals(openedAt, duringVisit.persisted.settingsOpenedAtMs)

        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = duringVisit.persisted,
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.TURNED_OFF, outcome.event)
        assertFalse(outcome.userInitiatedSuspected)
        assertTrue(outcome.shouldNotify)
        assertTrue(outcome.shouldPrompt)
        assertFalse(outcome.persisted.offNotified)
        assertEquals(0L, outcome.persisted.settingsOpenedAtMs)
    }

    @Test
    fun `a close with no settings-opened mark alerts normally`() {
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(settingsOpenedAtMs = 0L),
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.TURNED_OFF, outcome.event)
        assertFalse(outcome.userInitiatedSuspected)
        assertTrue(outcome.shouldNotify)
        assertTrue(outcome.shouldPrompt)
    }

    @Test
    fun `a suppressed close is still logged with the label and the user initiated flag`() {
        val entry = PageRecognitionStatusPolicy.closeLogEntry(
            label = ServiceSettingLabel.NO_LONGER_ENABLED,
            userInitiatedSuspected = true,
            nowMs = now,
        )

        assertEquals(now, entry.occurredAtMs)
        assertEquals(ServiceHealthLog.CHANNEL_ACCESSIBILITY, entry.channel)
        assertEquals(ServiceHealthLog.EVENT_PAGE_RECOGNITION_OFF, entry.event)
        assertEquals(PageRecognitionStatusPolicy.CLOSE_LOG_SUMMARY, entry.summary)
        assertEquals(
            "${ServiceSettingLabel.NO_LONGER_ENABLED} · " +
                ServiceHealthLog.DETAIL_USER_INITIATED_SUSPECTED,
            entry.detail,
        )
    }

    @Test
    fun `an unattributed close carries the label without the user initiated flag`() {
        val entry = PageRecognitionStatusPolicy.closeLogEntry(
            label = ServiceSettingLabel.NO_LONGER_ENABLED,
            userInitiatedSuspected = false,
            nowMs = now,
        )

        assertEquals(ServiceSettingLabel.NO_LONGER_ENABLED, entry.detail)
        assertFalse(entry.detail!!.contains(ServiceHealthLog.DETAIL_USER_INITIATED_SUSPECTED))
    }

    @Test
    fun `a close alerts only once until the switch comes back on`() {
        val off = persisted(
            state = AccessibilityConnectionState.PERMISSION_OFF,
            lastOffAtMs = now - 60_000L,
            lastOffLabel = ServiceSettingLabel.NO_LONGER_ENABLED,
            offNotified = true,
        )
        val repeat = PageRecognitionStatusPolicy.decide(
            persisted = off,
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now,
        )
        assertFalse(repeat.shouldNotify)
        assertFalse(repeat.shouldPrompt)

        val backOn = PageRecognitionStatusPolicy.decide(
            persisted = repeat.persisted,
            reading = reading(),
            nowMs = now,
        )
        assertFalse(backOn.persisted.offNotified)
        assertEquals(0L, backOn.persisted.settingsOpenedAtMs)
        // The historical close stays visible on the settings card.
        assertEquals(now - 60_000L, backOn.persisted.lastOffAtMs)

        val offAgain = PageRecognitionStatusPolicy.decide(
            persisted = backOn.persisted,
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now + 1_000L,
        )
        assertEquals(PageRecognitionStatusEvent.TURNED_OFF, offAgain.event)
        assertTrue(offAgain.shouldNotify)
    }

    @Test
    fun `an app update while off alerts once with the update event`() {
        val beforeUpdate = persisted(
            state = AccessibilityConnectionState.PERMISSION_OFF,
            lastOffAtMs = now - 60_000L,
            lastOffLabel = ServiceSettingLabel.NO_LONGER_ENABLED,
            offNotified = true,
            lastUpdateTime = 100L,
        )
        val update = PageRecognitionStatusPolicy.decide(
            persisted = beforeUpdate,
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED, lastUpdateTime = 200L),
            nowMs = now,
        )
        assertEquals(PageRecognitionStatusEvent.UPDATED_AND_OFF, update.event)
        assertTrue(update.shouldNotify)
        // An update is a new reason to tell the user once, even though this off
        // episode was already alerted before the update.
        assertTrue(update.shouldPrompt)
        assertEquals(200L, update.persisted.lastUpdateTime)

        val repeat = PageRecognitionStatusPolicy.decide(
            persisted = update.persisted,
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED, lastUpdateTime = 200L),
            nowMs = now + 1_000L,
        )
        assertEquals(PageRecognitionStatusEvent.NONE, repeat.event)
        assertFalse(repeat.shouldNotify)
        assertFalse(repeat.shouldPrompt)
    }

    @Test
    fun `an app update while on only moves the watermark`() {
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(lastUpdateTime = 100L),
            reading = reading(lastUpdateTime = 200L),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.NONE, outcome.event)
        assertFalse(outcome.shouldNotify)
        assertEquals(200L, outcome.persisted.lastUpdateTime)
    }
}
