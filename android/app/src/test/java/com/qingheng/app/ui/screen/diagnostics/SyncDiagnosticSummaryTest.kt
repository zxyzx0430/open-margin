package com.qingheng.app.ui.screen.diagnostics

import com.qingheng.app.sync.SyncCredentialException
import com.qingheng.app.sync.SyncCredentialStore
import com.qingheng.app.sync.SyncTokenCipher
import com.qingheng.app.testutil.InMemorySharedPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 诊断导出只允许出现「凭据状态」这个枚举名，不允许出现 token 明文，
 * 也不允许出现 `token_enc` 的键名或密文本身。
 */
class SyncDiagnosticSummaryTest {

    private val secret = "device-token-0123456789abcdef"
    private val ciphertext = "v1:" + secret.reversed()

    @Test
    fun syncSummaryNeverContainsTokenMaterial() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putBoolean("enabled", true)
            .putString("url", "https://private.example.ts.net/finance")
            .putString("token", secret)
            .putString("token_enc", ciphertext)
            .putString("last_result", "同步异常")
            .apply()
        val store = store(prefs)

        val summary = syncSummaryLine(prefs, store)

        assertFalse("plaintext token leaked: $summary", summary.contains(secret))
        assertFalse(
            "token fragment leaked: $summary",
            summary.contains(secret.take(TOKEN_FRAGMENT_LENGTH)),
        )
        assertFalse("ciphertext leaked: $summary", summary.contains(ciphertext))
        assertFalse("credential key name leaked: $summary", summary.contains("token_enc"))
        assertTrue("credential state should stay diagnosable: $summary", summary.contains("credential=available"))
        assertFalse("migrated plaintext must be gone", prefs.contains("token"))
    }

    @Test
    fun undecryptableCredentialIsReportedAsReauthWithoutCiphertext() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putBoolean("enabled", true)
            .putString("url", "https://private.example.ts.net/finance")
            .putString("token_enc", ciphertext)
            .apply()
        val store = SyncCredentialStore(prefs, FailingDecryptCipher()) { _, _ -> }

        val summary = syncSummaryLine(prefs, store)

        assertTrue(summary.contains("credential=needs_reauth"))
        assertFalse(summary.contains(ciphertext))
        assertFalse(summary.contains(secret))
        assertFalse(summary.contains(secret.take(TOKEN_FRAGMENT_LENGTH)))
    }

    @Test
    fun fullDiagnosticExportCarriesTheSanitizedSummaryOnly() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putBoolean("enabled", true)
            .putString("url", "https://private.example.ts.net/finance")
            .putString("token_enc", ciphertext)
            .apply()
        val summary = syncSummaryLine(prefs, store(prefs))
        val meta = DiagnosticExportContext(
            appVersion = "1.49.5 (75)",
            packageName = "com.qingheng.app",
            deviceInfo = "Test device / Android 16 (SDK 36)",
            healthItems = emptyList(),
            syncSummary = summary,
        )

        val text = DiagnosticExportFormatter.format(
            meta = meta,
            eventsNewestFirst = emptyList(),
            includeRawText = true,
            exportedAtMs = 1_800_000_000_000L,
        )

        assertTrue("sync line missing from export", text.contains("双向同步状态:"))
        assertFalse("plaintext token leaked: $text", text.contains(secret))
        assertFalse(
            "token fragment leaked: $text",
            text.contains(secret.take(TOKEN_FRAGMENT_LENGTH)),
        )
        assertFalse("ciphertext leaked: $text", text.contains(ciphertext))
        assertFalse("credential key name leaked: $text", text.contains("token_enc"))
    }

    private fun store(prefs: InMemorySharedPreferences) =
        SyncCredentialStore(prefs, ReversingCipher()) { _, _ -> }

    private companion object {
        const val TOKEN_FRAGMENT_LENGTH = 12
    }

    private class ReversingCipher : SyncTokenCipher {
        override fun encrypt(plain: String): String = "v1:" + plain.reversed()
        override fun decrypt(encoded: String): String = encoded.removePrefix("v1:").reversed()
    }

    private class FailingDecryptCipher : SyncTokenCipher {
        override fun encrypt(plain: String): String = "v1:" + plain.reversed()
        override fun decrypt(encoded: String): String =
            throw SyncCredentialException("decrypt unavailable")
    }
}
