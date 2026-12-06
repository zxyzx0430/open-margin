package com.qingheng.app.capture.screenshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** C5: a dropped review/storage notification must not read as a normal post. */
class ScreenshotReviewNotifyOutcomeTest {

    @Test
    fun closedNotificationPermissionIsNotSuccess() {
        val outcome = screenshotReviewNotifyOutcome(
            candidatesEmpty = false,
            notificationsEnabled = false,
            postSucceeded = false,
        )

        assertEquals(ScreenshotReviewNotifyOutcome.NOTIFICATIONS_DISABLED, outcome)
        assertNotEquals(ScreenshotReviewNotifyOutcome.POSTED, outcome)
    }

    @Test
    fun failedPostIsReportedSeparatelyFromDisabledPermission() {
        assertEquals(
            ScreenshotReviewNotifyOutcome.POST_FAILED,
            screenshotReviewNotifyOutcome(
                candidatesEmpty = false,
                notificationsEnabled = true,
                postSucceeded = false,
            ),
        )
    }

    @Test
    fun postedOnlyWhenTheSystemAcceptedTheNotification() {
        assertEquals(
            ScreenshotReviewNotifyOutcome.POSTED,
            screenshotReviewNotifyOutcome(
                candidatesEmpty = false,
                notificationsEnabled = true,
                postSucceeded = true,
            ),
        )
    }

    @Test
    fun emptyCandidateListNeedsNoStatus() {
        assertEquals(
            ScreenshotReviewNotifyOutcome.NOTHING_TO_POST,
            screenshotReviewNotifyOutcome(
                candidatesEmpty = true,
                notificationsEnabled = true,
                postSucceeded = true,
            ),
        )
    }
}
