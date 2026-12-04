package com.qingheng.app.notification.accessibility

import com.qingheng.app.data.diagnostics.ServiceSettingLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageRecognitionStatusMonitorTest {

    private val now = 1_800_100_000_000L

    private fun persisted(
        state: AccessibilityConnectionState? = AccessibilityConnectionState.CONNECTED,
        lastOffAtMs: Long = 0L,
        lastOffLabel: String = "",
        userInitiatedOff: Boolean = false,
        offNotified: Boolean = false,
        lastUpdateTime: Long = 100L,
    ) = PageRecognitionStatusPolicy.Persisted(
        lastState = state,
        lastOffAtMs = lastOffAtMs,
        lastOffLabel = lastOffLabel,
        userInitiatedOff = userInitiatedOff,
        offNotified = offNotified,
        lastUpdateTime = lastUpdateTime,
    )

    private fun reading(
        enabled: Boolean,
        label: String = if (enabled) {
            ServiceSettingLabel.STILL_ENABLED
        } else {
            ServiceSettingLabel.NO_LONGER_ENABLED
        },
        lastUpdateTime: Long = 100L,
    ) = PageRecognitionStatusPolicy.Reading(
        enabled = enabled,
        label = label,
        lastUpdateTime = lastUpdateTime,
    )

    @Test
    fun `a first observation while off never notifies but prompts at startup`() {
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(state = null, lastUpdateTime = 0L),
            reading = reading(enabled = false, lastUpdateTime = 500L),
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
            reading = reading(enabled = false, lastUpdateTime = 500L),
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
            reading = reading(enabled = false),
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
            reading = reading(enabled = false),
            nowMs = now,
        )
        assertTrue(transition.shouldNotify)
        assertTrue(transition.shouldPrompt)

        val alerted = transition.persisted.copy(offNotified = true)
        val afterAlert = PageRecognitionStatusPolicy.decide(
            persisted = alerted,
            reading = reading(enabled = false),
            nowMs = now + 1_000L,
        )
        assertFalse(afterAlert.shouldNotify)
        assertFalse(afterAlert.shouldPrompt)
    }

    @Test
    fun `an unreadable read is recorded as a close with the unreadable label`() {
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(),
            reading = reading(enabled = false, label = ServiceSettingLabel.UNREADABLE),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.TURNED_OFF, outcome.event)
        assertEquals(ServiceSettingLabel.UNREADABLE, outcome.persisted.lastOffLabel)
    }

    @Test
    fun `a user initiated close is recorded but does not alert`() {
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(userInitiatedOff = true),
            reading = reading(enabled = false),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.TURNED_OFF, outcome.event)
        assertFalse(outcome.shouldNotify)
        assertFalse(outcome.shouldPrompt)
        assertEquals(now, outcome.persisted.lastOffAtMs)
        assertTrue(outcome.persisted.offNotified)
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
            reading = reading(enabled = false),
            nowMs = now,
        )
        assertFalse(repeat.shouldNotify)
        assertFalse(repeat.shouldPrompt)

        val backOn = PageRecognitionStatusPolicy.decide(
            persisted = repeat.persisted,
            reading = reading(enabled = true),
            nowMs = now,
        )
        assertFalse(backOn.persisted.offNotified)
        assertFalse(backOn.persisted.userInitiatedOff)
        // The historical close stays visible on the settings card.
        assertEquals(now - 60_000L, backOn.persisted.lastOffAtMs)

        val offAgain = PageRecognitionStatusPolicy.decide(
            persisted = backOn.persisted,
            reading = reading(enabled = false),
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
            reading = reading(enabled = false, lastUpdateTime = 200L),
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
            reading = reading(enabled = false, lastUpdateTime = 200L),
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
            reading = reading(enabled = true, lastUpdateTime = 200L),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.NONE, outcome.event)
        assertFalse(outcome.shouldNotify)
        assertEquals(200L, outcome.persisted.lastUpdateTime)
    }
}
