package com.qingheng.app.sync

import com.qingheng.app.testutil.InMemorySharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 同步凭据存储的契约：
 * - 磁盘上只允许出现密文，明文 token 在迁移后必须消失；
 * - 加密/解密失败必须抛异常或返回 NeedsReauth，绝不返回空串兜底；
 * - 迁移失败要留下可见标记，不能静默变成「未配置」。
 */
class SyncCredentialStoreTest {

    private val secret = "device-token-0123456789abcdef"

    @Test
    fun legacyPlaintextIsMigratedAndRemoved() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("token", secret).apply()
        val store = store(prefs, FakeCipher())

        val state = store.read()

        assertEquals(SyncCredentialState.Available(secret), state)
        assertFalse("plaintext token must be deleted", prefs.contains("token"))
        assertEquals("v1:" + secret.reversed(), prefs.getString("token_enc", null))
        assertFalse(prefs.contains("sync_credential_migration_failed"))
        assertNoPlaintext(prefs, secret)
    }

    @Test
    fun migrationFailureDeletesPlaintextAndFlagsReauth() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("token", secret).apply()
        val store = store(prefs, FakeCipher(failEncrypt = true))

        val state = store.read()

        assertEquals(
            SyncCredentialState.NeedsReauth(SyncCredentialStore.ENCRYPT_FAILED_MESSAGE),
            state,
        )
        assertFalse("plaintext must not survive a failed migration", prefs.contains("token"))
        assertNull(prefs.getString("token_enc", null))
        assertTrue(prefs.getBoolean("sync_credential_migration_failed", false))
        assertNoPlaintext(prefs, secret)
    }

    @Test
    fun decryptFailureKeepsCiphertextAndIsNotTreatedAsMissing() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("token_enc", "v1:" + secret.reversed()).apply()
        val store = store(prefs, FakeCipher(failDecrypt = true))

        val state = store.read()

        assertEquals(
            SyncCredentialState.NeedsReauth(SyncCredentialStore.DECRYPT_FAILED_MESSAGE),
            state,
        )
        assertEquals(
            "undecryptable ciphertext must be kept for a later key recovery",
            "v1:" + secret.reversed(),
            prefs.getString("token_enc", null),
        )
        assertNoPlaintext(prefs, secret)
    }

    @Test
    fun missingCredentialIsNotReauth() {
        val prefs = InMemorySharedPreferences()
        val store = store(prefs, FakeCipher())

        assertEquals(SyncCredentialState.Missing, store.read())
        assertFalse(prefs.contains("sync_credential_migration_failed"))
    }

    @Test
    fun existingCiphertextWinsOverLeftoverPlaintext() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putString("token", "old-plaintext-token")
            .putString("token_enc", "v1:" + secret.reversed())
            .putBoolean("sync_credential_migration_failed", true)
            .apply()
        val store = store(prefs, FakeCipher())

        assertEquals(SyncCredentialState.Available(secret), store.read())
        assertFalse(prefs.contains("token"))
        assertFalse(prefs.contains("sync_credential_migration_failed"))
        assertNoPlaintext(prefs, "old-plaintext-token")
    }

    @Test
    fun corruptCiphertextWithLegacyPlaintextIsReEncryptedInsteadOfLockingOut() {
        val prefs = InMemorySharedPreferences()
        val corrupt = "v1:corrupted"
        prefs.edit()
            .putString("token", secret)
            .putString("token_enc", corrupt)
            .apply()
        val store = store(prefs, FakeCipher(undecryptable = setOf(corrupt)))

        val state = store.read()

        assertEquals(SyncCredentialState.Available(secret), state)
        assertFalse("plaintext must not survive migration", prefs.contains("token"))
        assertEquals("v1:" + secret.reversed(), prefs.getString("token_enc", null))
        assertNoPlaintext(prefs, secret)
    }

    @Test
    fun saveWritesOnlyCiphertextAndClearsLegacyState() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putString("token", "legacy-plaintext-token")
            .putBoolean("sync_credential_migration_failed", true)
            .apply()
        val store = store(prefs, FakeCipher())

        store.save(secret)

        assertEquals("v1:" + secret.reversed(), prefs.getString("token_enc", null))
        assertFalse(prefs.contains("token"))
        assertFalse(prefs.contains("sync_credential_migration_failed"))
        assertNoPlaintext(prefs, secret)
        assertEquals(SyncCredentialState.Available(secret), store.read())
    }

    @Test
    fun saveEncryptionFailureThrowsAndLeavesExistingCiphertext() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("token_enc", "v1:" + secret.reversed()).apply()
        val store = store(prefs, FakeCipher(failEncrypt = true))

        val failure = runCatching { store.save("new-device-token-9876543210") }.exceptionOrNull()

        assertTrue(failure is SyncCredentialException)
        assertEquals("v1:" + secret.reversed(), prefs.getString("token_enc", null))
        assertNoPlaintext(prefs, "new-device-token-9876543210")
    }

    @Test
    fun blankCiphertextIsRejectedInsteadOfPersisted() {
        val prefs = InMemorySharedPreferences()
        val store = store(prefs, FakeCipher(blankEncrypt = true))

        try {
            store.save(secret)
            fail("a blank ciphertext must never be accepted")
        } catch (_: SyncCredentialException) {
            // expected
        }

        assertFalse(prefs.contains("token_enc"))
        assertNoPlaintext(prefs, secret)
    }

    @Test
    fun nullTokenKeepsExistingCiphertextForDisableFlow() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("token_enc", "v1:" + secret.reversed()).apply()
        val store = store(prefs, FakeCipher())

        val editor = prefs.edit()
        store.writeToken(editor, null)
        editor.commit()

        assertEquals("v1:" + secret.reversed(), prefs.getString("token_enc", null))
    }

    @Test
    fun blankTokenClearsCredential() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putString("token_enc", "v1:" + secret.reversed())
            .putString("token", secret)
            .putBoolean("sync_credential_migration_failed", true)
            .apply()
        val store = store(prefs, FakeCipher())

        val editor = prefs.edit()
        store.writeToken(editor, "")
        editor.commit()

        assertFalse(prefs.contains("token_enc"))
        assertFalse(prefs.contains("token"))
        assertFalse(prefs.contains("sync_credential_migration_failed"))
    }

    @Test
    fun clearRemovesEveryCredentialKey() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putString("token_enc", "v1:abc")
            .putString("token", secret)
            .putBoolean("sync_credential_migration_failed", true)
            .apply()
        val store = store(prefs, FakeCipher())

        val editor = prefs.edit()
        store.clear(editor)
        editor.commit()

        assertTrue(prefs.getAll().isEmpty())
    }

    private fun store(
        prefs: InMemorySharedPreferences,
        cipher: SyncTokenCipher,
    ) = SyncCredentialStore(prefs, cipher) { _, _ -> }

    private fun assertNoPlaintext(prefs: InMemorySharedPreferences, plain: String) {
        val leaked = prefs.getAll().filterValues { it == plain }.keys
        assertTrue("plaintext token leaked under keys $leaked", leaked.isEmpty())
    }

    private class FakeCipher(
        private val failEncrypt: Boolean = false,
        private val failDecrypt: Boolean = false,
        private val blankEncrypt: Boolean = false,
        private val undecryptable: Set<String> = emptySet(),
    ) : SyncTokenCipher {
        override fun encrypt(plain: String): String {
            if (failEncrypt) throw SyncCredentialException("encrypt unavailable")
            if (blankEncrypt) return ""
            return "v1:" + plain.reversed()
        }

        override fun decrypt(encoded: String): String {
            if (failDecrypt || encoded in undecryptable) {
                throw SyncCredentialException("decrypt unavailable")
            }
            check(encoded.startsWith("v1:")) { "bad ciphertext" }
            return encoded.removePrefix("v1:").reversed()
        }
    }
}
