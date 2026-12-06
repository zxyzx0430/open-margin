package com.qingheng.app.backup.webdav

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WebDavPrefsTest {

    @Test
    fun encryptFailureThrowsAndLeavesExistingConfigUntouched() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putString("preset", WebDavPreset.JIANGUOYUN.name)
            .putString("server_url", "https://dav.example.com/old/")
            .putString("username", "old-user")
            .putString("password_enc", "enc:terces-dlo")
            .putBoolean("auto_enabled", true)
            .putBoolean("wifi_only", true)
            .apply()
        val webDavPrefs = WebDavPrefs(prefs, FakeCipher(failEncrypt = true))
        val before = prefs.getAll().toMap()

        val failure = runCatching {
            webDavPrefs.saveConfig(
                preset = WebDavPreset.SYNOLOGY,
                serverUrl = "https://nas.example.com/new/",
                username = "new-user",
                password = "new-secret",
                autoEnabled = false,
                wifiOnly = false,
            )
        }.exceptionOrNull()

        assertTrue("expected WebDavSecretException, got $failure", failure is WebDavSecretException)
        assertEquals(before, prefs.getAll())
        val snap = webDavPrefs.read()
        assertEquals("old-user", snap.username)
        assertEquals("old-secret", snap.password)
        assertTrue(snap.autoEnabled)
    }

    @Test
    fun encryptFailureOnFirstSaveWritesNothing() {
        val prefs = InMemorySharedPreferences()
        val webDavPrefs = WebDavPrefs(prefs, FakeCipher(failEncrypt = true))

        try {
            webDavPrefs.saveConfig(
                preset = WebDavPreset.JIANGUOYUN,
                serverUrl = "https://dav.example.com/backup/",
                username = "user",
                password = "secret",
                autoEnabled = true,
                wifiOnly = false,
            )
            fail("expected WebDavSecretException")
        } catch (_: WebDavSecretException) {
            // expected
        }

        assertTrue("encryption failure must not persist anything", prefs.getAll().isEmpty())
    }

    @Test
    fun blankCiphertextFromCipherIsTreatedAsFailureAndNotPersisted() {
        val prefs = InMemorySharedPreferences()
        val webDavPrefs = WebDavPrefs(prefs, FakeCipher(blankEncrypt = true))

        try {
            webDavPrefs.saveConfig(
                preset = WebDavPreset.JIANGUOYUN,
                serverUrl = "https://dav.example.com/backup/",
                username = "user",
                password = "secret",
                autoEnabled = false,
                wifiOnly = false,
            )
            fail("a blank ciphertext must never be accepted as a saved password")
        } catch (_: WebDavSecretException) {
            // expected
        }

        assertTrue(prefs.getAll().isEmpty())
    }

    @Test
    fun successfulSaveEncryptsPasswordAndReadsItBack() {
        val prefs = InMemorySharedPreferences()
        val cipher = FakeCipher()
        val webDavPrefs = WebDavPrefs(prefs, cipher)

        webDavPrefs.saveConfig(
            preset = WebDavPreset.ALIST,
            serverUrl = " https://alist.example.com/dav/backup/ ",
            username = " user ",
            password = "secret",
            autoEnabled = true,
            wifiOnly = true,
        )

        assertEquals("enc:terces", prefs.getString("password_enc", null))
        val snap = webDavPrefs.read()
        assertEquals(WebDavPreset.ALIST, snap.preset)
        assertEquals("https://alist.example.com/dav/backup/", snap.serverUrl)
        assertEquals("user", snap.username)
        assertEquals("secret", snap.password)
        assertTrue(snap.autoEnabled)
        assertTrue(snap.wifiOnly)
        assertTrue(snap.isConfigured)
        assertFalse(snap.passwordDecryptFailed)
    }

    @Test
    fun nullPasswordKeepsExistingCiphertext() {
        val prefs = InMemorySharedPreferences()
        val webDavPrefs = WebDavPrefs(prefs, FakeCipher())
        webDavPrefs.saveConfig(
            preset = WebDavPreset.JIANGUOYUN,
            serverUrl = "https://dav.example.com/backup/",
            username = "user",
            password = "old-secret",
            autoEnabled = false,
            wifiOnly = false,
        )

        webDavPrefs.saveConfig(
            preset = WebDavPreset.JIANGUOYUN,
            serverUrl = "https://dav.example.com/backup/",
            username = "user",
            password = null,
            autoEnabled = true,
            wifiOnly = true,
        )

        assertEquals("enc:terces-dlo", prefs.getString("password_enc", null))
        assertEquals("old-secret", webDavPrefs.read().password)
        assertTrue(webDavPrefs.read().autoEnabled)
    }

    @Test
    fun emptyPasswordClearsStoredPassword() {
        val prefs = InMemorySharedPreferences()
        val webDavPrefs = WebDavPrefs(prefs, FakeCipher())
        webDavPrefs.saveConfig(
            preset = WebDavPreset.JIANGUOYUN,
            serverUrl = "https://dav.example.com/backup/",
            username = "user",
            password = "old-secret",
            autoEnabled = false,
            wifiOnly = false,
        )

        webDavPrefs.saveConfig(
            preset = WebDavPreset.JIANGUOYUN,
            serverUrl = "https://dav.example.com/backup/",
            username = "user",
            password = "",
            autoEnabled = false,
            wifiOnly = false,
        )

        assertEquals("", prefs.getString("password_enc", null))
        val snap = webDavPrefs.read()
        assertEquals("", snap.password)
        assertFalse(snap.isConfigured)
        assertFalse(snap.passwordDecryptFailed)
    }

    @Test
    fun decryptFailureIsFlaggedInsteadOfSilentlyLookingUnconfigured() {
        val prefs = InMemorySharedPreferences()
        prefs.edit()
            .putString("preset", WebDavPreset.JIANGUOYUN.name)
            .putString("server_url", "https://dav.example.com/backup/")
            .putString("username", "user")
            .putString("password_enc", "corrupted")
            .putBoolean("auto_enabled", true)
            .apply()
        val webDavPrefs = WebDavPrefs(prefs, FakeCipher(failDecrypt = true))

        val snap = webDavPrefs.read()

        assertEquals("", snap.password)
        assertTrue(snap.passwordDecryptFailed)
        assertFalse(snap.isConfigured)
        // 旧密文不能被读路径顺手清掉，否则只是密钥临时故障也会永久丢密码。
        assertEquals("corrupted", prefs.getString("password_enc", null))
    }

    @Test
    fun nullPasswordDoesNotInvokeEncryptorOrWriteCiphertext() {
        val prefs = InMemorySharedPreferences()
        val webDavPrefs = WebDavPrefs(prefs, FakeCipher(failEncrypt = true))

        // 没有密码要写时（用户只改了地址），加密器根本不该被调用。
        webDavPrefs.saveConfig(
            preset = WebDavPreset.CUSTOM,
            serverUrl = "https://dav.example.com/backup/",
            username = "user",
            password = null,
            autoEnabled = false,
            wifiOnly = false,
        )

        assertEquals("https://dav.example.com/backup/", prefs.getString("server_url", null))
        assertNull(prefs.getString("password_enc", null))
    }

    @Test
    fun autoBackupFailureBeforeFirstSuccessIsRecordedAndVisible() {
        val prefs = InMemorySharedPreferences()
        val webDavPrefs = WebDavPrefs(prefs, FakeCipher())

        webDavPrefs.recordBackupOutcome(timeMs = 0L, status = "自动备份失败：连接超时")

        val failed = webDavPrefs.read()
        assertEquals("失败不能推进上次成功时间", 0L, failed.lastBackupMs)
        assertTrue("首次成功前的失败必须留下失败标记", failed.lastBackupFailed)
        assertTrue("失败时间用于界面显示", failed.lastBackupFailureMs > 0L)
        assertEquals("自动备份失败：连接超时", failed.lastBackupStatus)

        webDavPrefs.recordBackupOutcome(
            timeMs = 1_700_000_000_000L,
            status = "备份成功（3 笔账单）",
            watermark = "3:1",
        )

        val recovered = webDavPrefs.read()
        assertFalse(recovered.lastBackupFailed)
        assertEquals(0L, recovered.lastBackupFailureMs)
        assertEquals(1_700_000_000_000L, recovered.lastBackupMs)
    }

    private class FakeCipher(
        private val failEncrypt: Boolean = false,
        private val failDecrypt: Boolean = false,
        private val blankEncrypt: Boolean = false,
    ) : WebDavPasswordCipher {
        override fun encrypt(plain: String): String {
            if (failEncrypt) throw WebDavSecretException("boom")
            if (blankEncrypt) return ""
            return "enc:" + plain.reversed()
        }

        override fun decrypt(encoded: String): String {
            if (failDecrypt) throw WebDavSecretException("boom")
            check(encoded.startsWith("enc:")) { "bad ciphertext" }
            return encoded.removePrefix("enc:").reversed()
        }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = REMOVE }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                pending.forEach { (key, value) ->
                    if (value === REMOVE) data.remove(key) else data[key] = value
                }
            }
        }

        private object REMOVE
    }
}
