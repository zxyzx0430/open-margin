package com.qingheng.app.sync

import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机/模拟器证据：直接读 `shared_prefs/finance_sync.xml`，证明磁盘上没有明文 token。
 *
 * 只打印键名和密文前缀/长度，不打印 token 值或完整密文。
 */
@RunWith(AndroidJUnit4::class)
class SyncCredentialStoreDeviceTest {

    private lateinit var context: Context
    private lateinit var prefsName: String
    private var previousToken: String? = null
    private var previousTokenEnc: String? = null
    private var previousMigrationFailed = false

    private val secret = "device-token-device-test-0123456789"

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        prefsName = TransactionSyncWorker.PREFS
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        previousToken = prefs.getString("token", null)
        previousTokenEnc = prefs.getString("token_enc", null)
        previousMigrationFailed = prefs.getBoolean("sync_credential_migration_failed", false)
    }

    @After
    fun tearDown() {
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        prefs.edit().apply {
            if (previousToken == null) remove("token") else putString("token", previousToken)
            if (previousTokenEnc == null) remove("token_enc")
            else putString("token_enc", previousTokenEnc)
            putBoolean("sync_credential_migration_failed", previousMigrationFailed)
        }.commit()
    }

    @Test
    fun plaintextTokenIsMigratedAndThePreferencesFileHasNoSecret() {
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        prefs.edit()
            .putString("token", secret)
            .remove("token_enc")
            .remove("sync_credential_migration_failed")
            .commit()

        SyncCredentialStore(context).migrateLegacyPlaintext()

        assertFalse("legacy plaintext key must be gone", prefs.contains("token"))
        val encoded = prefs.getString("token_enc", null)
        assertTrue("ciphertext must be written", !encoded.isNullOrBlank())
        assertTrue("ciphertext must carry the v1 prefix", encoded!!.startsWith("v1:"))
        assertEquals(
            SyncCredentialState.Available(secret),
            SyncCredentialStore(context).read(),
        )

        val xml = readPreferencesXml()
        assertFalse("plaintext token leaked into XML", xml.contains(secret))
        assertFalse("plaintext token key leaked into XML", xml.contains(PLAIN_TOKEN_KEY))
        assertTrue("token_enc key missing from XML", xml.contains(ENCRYPTED_TOKEN_KEY))
        assertTrue(
            "token_enc must be ciphertext",
            xml.contains("""<string name="token_enc">v1:"""),
        )
        Log.i(
            TAG,
            "finance_sync.xml: has_plaintext_token=${xml.contains(PLAIN_TOKEN_KEY)} " +
                "token_enc_prefix=v1: token_enc_len=${encoded.length}",
        )
    }

    @Test
    fun savingANewTokenWritesOnlyCiphertext() {
        SyncCredentialStore(context).save(secret)

        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        assertFalse(prefs.contains("token"))
        assertEquals(
            SyncCredentialState.Available(secret),
            SyncCredentialStore(context).read(),
        )

        val xml = readPreferencesXml()
        assertFalse("plaintext token leaked into XML", xml.contains(secret))
        assertTrue(xml.contains(ENCRYPTED_TOKEN_KEY))
    }

    @Test
    fun corruptCiphertextReadsAsReauthAndKeepsTheBlob() {
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        prefs.edit()
            .remove("token")
            .putString("token_enc", "v1:bm90LWEtcmVhbC1jaXBoZXJ0ZXh0")
            .remove("sync_credential_migration_failed")
            .commit()

        val state = SyncCredentialStore(context).read()

        assertTrue("corrupt ciphertext must be NeedsReauth, got $state", state is SyncCredentialState.NeedsReauth)
        assertEquals(
            "undecryptable blob must be preserved",
            "v1:bm90LWEtcmVhbC1jaXBoZXJ0ZXh0",
            prefs.getString("token_enc", null),
        )
    }

    private fun readPreferencesXml(): String {
        val file = File(context.applicationContext.dataDir, "shared_prefs/$prefsName.xml")
        assertTrue("preferences XML not found at $file", file.isFile)
        return file.readText()
    }

    private companion object {
        const val TAG = "SyncCredentialDeviceTest"
        const val PLAIN_TOKEN_KEY = "name=\"token\""
        const val ENCRYPTED_TOKEN_KEY = "name=\"token_enc\""
    }
}
