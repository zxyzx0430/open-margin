package com.qingheng.app.notification.accessibility

import com.qingheng.app.data.diagnostics.ServiceSettingLabel
import com.qingheng.app.ui.components.AutomationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageRecognitionStatusMonitorTest {

    private val now = 1_800_100_000_000L

    private val component =
        "com.qingheng.app/com.google.android.accessibility.selecttospeak.SelectToSpeakService"

    private fun persisted(
        state: AccessibilityConnectionState? = AccessibilityConnectionState.CONNECTED,
        lastOffAtMs: Long = 0L,
        lastOffLabel: String = "",
        offNotified: Boolean = false,
        lastUpdateTime: Long = 100L,
    ) = PageRecognitionStatusPolicy.Persisted(
        lastState = state,
        lastOffAtMs = lastOffAtMs,
        lastOffLabel = lastOffLabel,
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
    fun `a never enabled service is not a loss on first or later startup`() {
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
        assertFalse(outcome.shouldPrompt)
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
        assertFalse(next.shouldPrompt)
        val upgraded = PageRecognitionStatusPolicy.decide(
            persisted = next.persisted,
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED, lastUpdateTime = 600L),
            nowMs = now + 2_000L,
        )
        assertFalse(upgraded.shouldPrompt)
        assertFalse(upgraded.shouldNotify)
        assertEquals(PageRecognitionStatusEvent.NONE, upgraded.event)
        assertEquals(600L, upgraded.persisted.lastUpdateTime)
    }

    @Test
    fun `an unposted worker alert is still actionable on next launch`() {
        val off = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED)
        val worker = PageRecognitionStatusPolicy.decide(persisted(), off, now)
        val restart = PageRecognitionStatusPolicy.decide(worker.persisted, off, now + 1_000L)
        assertEquals(PageRecognitionStatusEvent.NONE, restart.event)
        assertFalse(restart.shouldNotify)
        assertTrue(restart.shouldPrompt)
        val seen = PageRecognitionStatusPolicy.decide(
            restart.persisted.copy(offNotified = true), off, now + 2_000L,
        )
        assertFalse(seen.shouldPrompt)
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
        // the first real observation, not a false permission-loss alert.
        assertEquals(AccessibilityConnectionState.PERMISSION_OFF, second.persisted.lastState)
        assertFalse(second.shouldNotify)
        assertFalse(second.shouldPrompt)
    }

    @Test
    fun `a readable read answers directly`() {
        assertEquals(
            PageRecognitionState.ENABLED,
            PageRecognitionStatusPolicy.resolveState(ServiceSettingLabel.STILL_ENABLED),
        )
        assertEquals(
            PageRecognitionState.DISABLED,
            PageRecognitionStatusPolicy.resolveState(ServiceSettingLabel.NO_LONGER_ENABLED),
        )
    }

    @Test
    fun `a failed read neither overwrites the last state nor resolves to it`() {
        val histories = listOf(
            persisted(state = AccessibilityConnectionState.CONNECTED),
            persisted(
                state = AccessibilityConnectionState.PERMISSION_OFF,
                lastOffAtMs = now - 60_000L,
                lastOffLabel = ServiceSettingLabel.NO_LONGER_ENABLED,
                offNotified = true,
            ),
            persisted(state = null, lastUpdateTime = 0L),
        )

        histories.forEach { before ->
            val outcome = PageRecognitionStatusPolicy.decide(
                persisted = before,
                reading = reading(label = ServiceSettingLabel.UNREADABLE),
                nowMs = now,
            )

            // The observation survives a read that saw nothing: lastState,
            // the close time and the alerted marker must not be overwritten.
            assertEquals(
                "lastState must survive a failed read: history=${before.lastState}",
                before.lastState,
                outcome.persisted.lastState,
            )
            assertEquals(before.lastOffAtMs, outcome.persisted.lastOffAtMs)
            assertEquals(before.offNotified, outcome.persisted.offNotified)
            assertFalse(outcome.shouldNotify)
            assertFalse(outcome.shouldPrompt)

            // The last observation is no longer used for display: an
            // unreadable read is UNKNOWN whether history says connected, off,
            // or nothing at all.
            assertEquals(
                "unreadable with history=${before.lastState}",
                PageRecognitionState.UNKNOWN,
                PageRecognitionStatusPolicy.resolveState(ServiceSettingLabel.UNREADABLE),
            )
        }
    }

    @Test
    fun `a null settings value is a disabled reading but not evidence of a loss`() {
        val label = PageRecognitionStatusMonitor.readStateFrom({ null }, component)

        assertEquals(ServiceSettingLabel.NO_LONGER_ENABLED, label)
        val state = PageRecognitionStatusPolicy.resolveState(label)
        assertEquals(PageRecognitionState.DISABLED, state)
        assertTrue(AutomationStatus.pageRecognitionMissing(state))
        assertEquals("未开启", AutomationStatus.pageRecognitionStatusText(state) { it })

        // The setup card remains accurate, but there is no prior grant to recover.
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(state = null, lastUpdateTime = 0L),
            reading = reading(label = label, lastUpdateTime = 0L),
            nowMs = now,
        )
        assertFalse(outcome.shouldPrompt)
    }

    @Test
    fun `an empty settings value is a disabled reading but not evidence of a loss`() {
        val label = PageRecognitionStatusMonitor.readStateFrom({ "" }, component)

        assertEquals(ServiceSettingLabel.NO_LONGER_ENABLED, label)
        val state = PageRecognitionStatusPolicy.resolveState(label)
        assertEquals(PageRecognitionState.DISABLED, state)
        assertTrue(AutomationStatus.pageRecognitionMissing(state))
        assertEquals("未开启", AutomationStatus.pageRecognitionStatusText(state) { it })

        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(state = null, lastUpdateTime = 0L),
            reading = reading(label = label, lastUpdateTime = 0L),
            nowMs = now,
        )
        assertFalse(outcome.shouldPrompt)
    }

    @Test
    fun `a throwing settings read is unreadable and resolves to checking`() {
        val label = PageRecognitionStatusMonitor.readStateFrom(
            read = { throw SecurityException("settings provider unavailable") },
            expectedComponent = component,
        )

        assertEquals(ServiceSettingLabel.UNREADABLE, label)
        val state = PageRecognitionStatusPolicy.resolveState(label)
        assertEquals(PageRecognitionState.UNKNOWN, state)
        assertFalse(AutomationStatus.pageRecognitionMissing(state))
        assertEquals("正在确认", AutomationStatus.pageRecognitionStatusText(state) { it })

        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(state = null, lastUpdateTime = 0L),
            reading = reading(label = label, lastUpdateTime = 0L),
            nowMs = now,
        )
        assertFalse(outcome.shouldNotify)
        assertFalse(outcome.shouldPrompt)
    }

    @Test
    fun `an unparsable expected component is unreadable`() {
        assertEquals(
            ServiceSettingLabel.UNREADABLE,
            ServiceSettingLabel.fromEnabledList(component, "not-a-component"),
        )
        assertEquals(
            ServiceSettingLabel.UNREADABLE,
            PageRecognitionStatusMonitor.readStateFrom({ component }, "not-a-component"),
        )
    }

    @Test
    fun `turned off with no prior alert notifies`() {
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(offNotified = false),
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.TURNED_OFF, outcome.event)
        assertTrue(outcome.shouldNotify)
        assertTrue(outcome.shouldPrompt)
    }

    @Test
    fun `turned off after an alert does not notify again`() {
        val outcome = PageRecognitionStatusPolicy.decide(
            persisted = persisted(offNotified = true),
            reading = reading(label = ServiceSettingLabel.NO_LONGER_ENABLED),
            nowMs = now,
        )

        assertEquals(PageRecognitionStatusEvent.TURNED_OFF, outcome.event)
        assertFalse(outcome.shouldNotify)
        assertFalse(outcome.shouldPrompt)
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
