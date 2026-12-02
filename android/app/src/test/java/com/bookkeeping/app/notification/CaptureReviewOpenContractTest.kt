package com.bookkeeping.app.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureReviewOpenContractTest {

    @Test
    fun candidateIdExtraKeyIsStable() {
        assertEquals(
            "com.bookkeeping.app.notification.extra.CANDIDATE_ID",
            CaptureReviewOpenContract.EXTRA_CANDIDATE_ID,
        )
    }

    @Test
    fun candidateIdIsReadOnlyWhenPresent() {
        val expected = "3f1c2a9e-1b7d-4c2a-9f3e-8d5b6a7c1e01"
        var getterCalled = false

        val actual = CaptureReviewOpenContract.candidateIdFromExtra(
            hasExtra = true,
            getStringExtra = {
                getterCalled = true
                expected
            },
        )

        assertTrue(getterCalled)
        assertEquals(expected, actual)

        getterCalled = false
        val absent = CaptureReviewOpenContract.candidateIdFromExtra(
            hasExtra = false,
            getStringExtra = {
                getterCalled = true
                expected
            },
        )

        assertNull(absent)
        assertFalse("absent extra must not be read", getterCalled)
    }

    @Test
    fun requestCodeIsStableForTheSameCandidateId() {
        val id = "9a8b7c6d-5e4f-4321-8765-0f1e2d3c4b5a"

        assertEquals(
            CaptureReviewOpenContract.requestCode(id),
            CaptureReviewOpenContract.requestCode(id),
        )
    }

    @Test
    fun requestCodesDifferForDifferentCandidateIds() {
        val ids = listOf(
            "3f1c2a9e-1b7d-4c2a-9f3e-8d5b6a7c1e01",
            "9a8b7c6d-5e4f-4321-8765-0f1e2d3c4b5a",
            "0d1e2f3a-4b5c-4d6e-8f90-1234567890ab",
        )
        val requestCodes = ids.map { CaptureReviewOpenContract.requestCode(it) }

        assertEquals(ids.size, requestCodes.distinct().size)
    }

    @Test
    fun requestCodeIsNeverNegative() {
        val ids = listOf(
            "",
            "a",
            // Known Int.MIN_VALUE hashCode: masking must strip the sign bit.
            "polygenelubricants",
            "3f1c2a9e-1b7d-4c2a-9f3e-8d5b6a7c1e01",
            "9a8b7c6d-5e4f-4321-8765-0f1e2d3c4b5a",
            "0d1e2f3a-4b5c-4d6e-8f90-1234567890ab",
        )

        assertTrue("fixture must include negative hashCodes", ids.any { it.hashCode() < 0 })
        ids.forEach { id ->
            val requestCode = CaptureReviewOpenContract.requestCode(id)
            assertTrue("requestCode for $id was $requestCode", requestCode >= 0)
        }
    }

    @Test
    fun reviewRequestCodesDoNotReuseTheFixedTransactionOpenCode() {
        // 2000 is the base code for transaction-open PendingIntents; a review
        // notification must never land on exactly that fixed code.
        val ids = listOf(
            "3f1c2a9e-1b7d-4c2a-9f3e-8d5b6a7c1e01",
            "9a8b7c6d-5e4f-4321-8765-0f1e2d3c4b5a",
            "0d1e2f3a-4b5c-4d6e-8f90-1234567890ab",
        )

        assertTrue(
            ids.none { CaptureReviewOpenContract.requestCode(it) == 2000 },
        )
    }
}
