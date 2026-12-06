package com.qingheng.app.notification

import com.qingheng.app.data.diagnostics.ServiceHealthLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** C5: reminder delivery failures must leave a checkable status entry. */
class SubscriptionReminderStatusTest {

    @Test
    fun closedNotificationPermissionLeavesAStatus() {
        val status = subscriptionReminderStatus(notificationsEnabled = false, failed = 0)

        assertNotNull(status)
        assertEquals(ServiceHealthLog.EVENT_SKIPPED, status!!.event)
        assertTrue(status.summary.contains("通知权限已关闭"))
    }

    @Test
    fun failedPostsAreReportedAsErrors() {
        val status = subscriptionReminderStatus(notificationsEnabled = true, failed = 2)

        assertNotNull(status)
        assertEquals(ServiceHealthLog.EVENT_ERROR, status!!.event)
        assertTrue("the count is part of the status", status.summary.contains("2"))
    }

    @Test
    fun fullyDeliveredRunWritesNoNoise() {
        assertNull(subscriptionReminderStatus(notificationsEnabled = true, failed = 0))
    }
}
