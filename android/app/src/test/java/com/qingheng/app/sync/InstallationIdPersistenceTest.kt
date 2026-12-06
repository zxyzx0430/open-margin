package com.qingheng.app.sync

import com.qingheng.app.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * C5: a failed `commit()` of the generated installation id used to be ignored,
 * so every run looked like a new device. The worker now retries instead.
 */
class InstallationIdPersistenceTest {

    @Test
    fun unsavedInstallationIdIsReportedInsteadOfUsed() {
        val prefs = InMemorySharedPreferences(failCommit = true)

        assertNull(readOrCreateInstallationId(prefs) { "generated-id" })
        assertFalse(prefs.contains("installation_id"))
    }

    @Test
    fun storedInstallationIdIsReusedWithoutGeneratingANewOne() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("installation_id", "saved-id").apply()

        assertEquals("saved-id", readOrCreateInstallationId(prefs) { "must-not-be-used" })
    }

    @Test
    fun generatedInstallationIdIsPersistedBeforeUse() {
        val prefs = InMemorySharedPreferences()

        assertEquals("generated-id", readOrCreateInstallationId(prefs) { "generated-id" })
        assertEquals("generated-id", prefs.getString("installation_id", null))
    }
}
