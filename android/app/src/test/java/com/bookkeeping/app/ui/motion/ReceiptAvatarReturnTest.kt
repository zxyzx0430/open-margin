package com.bookkeeping.app.ui.motion

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptAvatarReturnTest {
    @Test fun progressMatchesSheetTravelAndReversesOnCancellation() {
        val expanded = 300f
        val sheet = 600f
        val outward = receiptDragFraction(570f, expanded, sheet)
        assertEquals(0.45f, outward, 0.0001f)
        assertEquals(0.15f, receiptDragFraction(390f, expanded, sheet), 0.0001f)
        assertEquals(0f, receiptDragFraction(expanded, expanded, sheet), 0f)
        assertEquals(1f, receiptDragFraction(930f, expanded, sheet), 0f)
        assertEquals(0f, receiptDragFraction(Float.NaN, expanded, sheet), 0f)
        assertEquals(0f, receiptDragFraction(570f, expanded, 0f), 0f)
    }

    @Test fun handoffReachesExactRowBeforeFading() {
        val hero = Rect(180f, 500f, 232f, 552f)
        val ledger = Rect(16f, 280f, 56f, 320f)
        assertEquals(hero, receiptAvatarPose(hero, ledger, 0f))
        val mid = receiptAvatarPose(hero, ledger, 0.435f)
        assertEquals(98f, mid.left, 0.01f)
        assertEquals(46f, mid.width, 0.01f)
        assertEquals(ledger, receiptAvatarPose(hero, ledger, 0.87f))
        assertEquals(1f, receiptAvatarOpacity(0.87f), 0f)
        assertEquals(0f, receiptAvatarOpacity(1f), 0.0001f)
    }

    @Test fun detachedOrHeavilyClippedRowsDoNotQualifyForHandoff() {
        assertTrue(receiptAvatarVisible(40f, 40f, 40f, 38f))
        assertFalse(receiptAvatarVisible(40f, 40f, 40f, 20f))
        assertFalse(receiptAvatarVisible(40f, 40f, 0f, 0f))
        assertFalse(receiptAvatarVisible(0f, 0f, 0f, 0f))
    }
}
