package com.bookkeeping.app.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureNotificationOpenContractTest {

    @Test
    fun requestCodesDifferForDifferentTransactionIds() {
        // 1 and 65,537 collide with the old 16-bit derivation.
        val ids = listOf(1L, 2L, 65_537L)
        val requestCodes = ids.map { CaptureNotificationOpenContract.requestCode(it) }

        assertEquals(ids.size, requestCodes.distinct().size)
    }

    @Test
    fun requestCodeIsStableForTheSameTransactionId() {
        val first = CaptureNotificationOpenContract.requestCode(123_456L)
        val second = CaptureNotificationOpenContract.requestCode(123_456L)

        assertEquals(first, second)
    }

    @Test
    fun transactionIdExtraKeyIsStable() {
        assertEquals(
            "com.bookkeeping.app.notification.extra.TRANSACTION_ID",
            CaptureNotificationOpenContract.EXTRA_TRANSACTION_ID,
        )
    }

    @Test
    fun transactionIdIsReadFromLongExtraOnlyWhenPresent() {
        val expectedId = 9_876_543_210L
        var getLongExtraCalled = false

        val actualId = CaptureNotificationOpenContract.transactionIdFromExtra(
            hasExtra = true,
            getLongExtra = {
                getLongExtraCalled = true
                expectedId
            },
        )

        assertTrue(getLongExtraCalled)
        assertEquals(expectedId, actualId)

        getLongExtraCalled = false
        val absentId = CaptureNotificationOpenContract.transactionIdFromExtra(
            hasExtra = false,
            getLongExtra = {
                getLongExtraCalled = true
                expectedId
            },
        )

        assertNull(absentId)
        assertFalse(getLongExtraCalled)
    }
}
