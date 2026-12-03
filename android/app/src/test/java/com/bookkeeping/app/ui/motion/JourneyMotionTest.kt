package com.bookkeeping.app.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JourneyMotionTest {
    @Test fun staysBetweenPreviousAndNextValueInBothDirections() {
        assertEquals(3_800L, journeyCentsAt(3_800L, 8_000L, 0f))
        assertEquals(5_900L, journeyCentsAt(3_800L, 8_000L, 0.5f))
        assertEquals(5_900L, journeyCentsAt(8_000L, 3_800L, 0.5f))
        assertEquals(3_800L, journeyCentsAt(8_000L, 3_800L, 1f))
    }

    @Test fun endpointsAreExactEvenWhenFloatCannotRepresentCents() {
        val large = 9_999_999_999_999_999L
        assertEquals(large, journeyCentsAt(large, large + 17, 0f))
        assertEquals(large + 17, journeyCentsAt(large, large + 17, 1f))
        assertTrue(journeyCentsAt(large, large + 17, 0.45f) in large..(large + 17))
    }
}
