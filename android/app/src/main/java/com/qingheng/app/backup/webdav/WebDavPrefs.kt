package com.qingheng.app.backup.webdav

import android.content.Context
import android.content.SharedPreferences

enum class WebDavPreset(
    val label: String,
    val defaultUrl: String,
    val passwordHint: String,
) {
    JIANGUOYUN(
        label = "坚果云",
        defaultUrl = "https://dav.jianguoyun.com/dav/清衡备份/",
        passwordHint = "请填写坚果云生成的第三方应用密码，不要填登录密码",
    ),
    SYNOLOGY(
        label = "群晖 NAS",
        defaultUrl = "https://your-nas:5006/清衡备份/",
        passwordHint = "请填写群晖账号密码或专用 WebDAV 账号密码",
    ),
    ALIST(
        label = "Alist",
        defaultUrl = "https://your-alist/dav/清衡备份/",
        passwordHint = "请填写 Alist 后台配置的 WebDAV 密码",
    ),
    CUSTOM(
        label = "自定义",
        defaultUrl = "https://",
        passwordHint = "请填写 WebDAV 授权密码",
    ),
}

data class WebDavSettingsSnapshot(
    val preset: WebDavPreset = WebDavPreset.JIANGUOYUN,
    val serverUrl: String = WebDavPreset.JIANGUOYUN.defaultUrl,
    val username: String = "",
    val password: String = "",
    val autoEnabled: Boolean = false,
    val wifiOnly: Boolean = false,
    val lastBackupMs: Long = 0L,
    val lastBackupStatus: String = "",
    val lastBackupWatermark: String = "",
    /**
     * 最近一次自动备份失败（含从未成功过的首次失败）。与 [lastBackupMs] 分开记：
     * 失败不能推进「上次成功时间」，但也不能因为还没有成功过就完全不显示。
     */
    val lastBackupFailed: Boolean = false,
    val lastBackupFailureMs: Long = 0L,
    /** 本地存有密文但解密失败（如换机恢复、系统重置、Keystore 密钥失效）。 */
    val passwordDecryptFailed: Boolean = false,
) {
    val isConfigured: Boolean
        get() = serverUrl.trim().startsWith("http") && username.isNotBlank() && password.isNotBlank()
}

class WebDavPrefs internal constructor(
    private val prefs: SharedPreferences,
    private val cipher: WebDavPasswordCipher,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        AndroidKeystorePasswordCipher(),
    )

    fun read(): WebDavSettingsSnapshot {
        val presetName = prefs.getString(KEY_PRESET, WebDavPreset.JIANGUOYUN.name)
        val preset = WebDavPreset.entries.firstOrNull { it.name == presetName } ?: WebDavPreset.JIANGUOYUN
        val encryptedPwd = prefs.getString(KEY_PASSWORD_ENC, "").orEmpty()
        var decryptFailed = false
        val password = if (encryptedPwd.isNotBlank()) {
            try {
                cipher.decrypt(encryptedPwd)
            } catch (_: Exception) {
                // 解密失败不能当成「用户没设密码」静默略过，快照里带上标记让界面提示重填。
                decryptFailed = true
                ""
            }
        } else {
            ""
        }
        return WebDavSettingsSnapshot(
            preset = preset,
            serverUrl = prefs.getString(KEY_URL, preset.defaultUrl).orEmpty(),
            username = prefs.getString(KEY_USERNAME, "").orEmpty(),
            password = password,
            autoEnabled = prefs.getBoolean(KEY_AUTO_ENABLED, false),
            wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, false),
            lastBackupMs = prefs.getLong(KEY_LAST_BACKUP_MS, 0L),
            lastBackupStatus = prefs.getString(KEY_LAST_STATUS, "").orEmpty(),
            lastBackupWatermark = prefs.getString(KEY_LAST_WATERMARK, "").orEmpty(),
            lastBackupFailed = prefs.getBoolean(KEY_LAST_BACKUP_FAILED, false),
            lastBackupFailureMs = prefs.getLong(KEY_LAST_BACKUP_FAILURE_MS, 0L),
            passwordDecryptFailed = decryptFailed,
        )
    }

    /**
     * @param password 明文密码；传 null 表示保持已存密文不动（解密失败的密文可能只是密钥临时
     *   不可用，不能因为界面里密码框为空就把它抹掉）。空串表示用户主动清空密码。
     * @throws WebDavSecretException 加密失败。此时不会写入任何字段，配置保持原状。
     */
    fun saveConfig(
        preset: WebDavPreset,
        serverUrl: String,
        username: String,
        password: String?,
        autoEnabled: Boolean,
        wifiOnly: Boolean,
    ) {
        // 先加密再写：失败时 edit() 尚未提交，配置保持原状，绝不落空串。
        val encrypted = password?.let { plain ->
            if (plain.isEmpty()) {
                ""
            } else {
                // 即使 cipher 实现违约返回空串，也不允许把空串当成「已保存的密码」。
                val encoded = cipher.encrypt(plain)
                if (encoded.isEmpty()) throw WebDavSecretException(ENCRYPT_FAILED_MESSAGE)
                encoded
            }
        }
        prefs.edit().apply {
            putString(KEY_PRESET, preset.name)
            putString(KEY_URL, serverUrl.trim())
            putString(KEY_USERNAME, username.trim())
            if (encrypted != null) putString(KEY_PASSWORD_ENC, encrypted)
            putBoolean(KEY_AUTO_ENABLED, autoEnabled)
            putBoolean(KEY_WIFI_ONLY, wifiOnly)
        }.apply()
    }

    /**
     * 记录一次备份尝试的结果。
     *
     * [timeMs] > 0 表示成功：推进上次成功时间并清掉失败标记；[timeMs] <= 0 表示
     * 失败：保留上次成功时间不动，但单独记下失败时间，让「从未成功过」的首次失败
     * 也能在界面显示。
     */
    fun recordBackupOutcome(timeMs: Long, status: String, watermark: String? = null) {
        prefs.edit().apply {
            if (timeMs > 0L) {
                putLong(KEY_LAST_BACKUP_MS, timeMs)
                putBoolean(KEY_LAST_BACKUP_FAILED, false)
                remove(KEY_LAST_BACKUP_FAILURE_MS)
            } else {
                putBoolean(KEY_LAST_BACKUP_FAILED, true)
                putLong(KEY_LAST_BACKUP_FAILURE_MS, System.currentTimeMillis())
            }
            putString(KEY_LAST_STATUS, status)
            if (watermark != null) putString(KEY_LAST_WATERMARK, watermark)
        }.apply()
    }

    companion object {
        private const val PREFS_NAME = "webdav_backup_prefs"
        private const val ENCRYPT_FAILED_MESSAGE = "应用密码加密失败，配置未保存，请重试"
        private const val KEY_PRESET = "preset"
        private const val KEY_URL = "server_url"
        private const val KEY_USERNAME = "username"
        private const val KEY_PASSWORD_ENC = "password_enc"
        private const val KEY_AUTO_ENABLED = "auto_enabled"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_LAST_BACKUP_MS = "last_backup_ms"
        private const val KEY_LAST_STATUS = "last_backup_status"
        private const val KEY_LAST_WATERMARK = "last_backup_watermark"
        private const val KEY_LAST_BACKUP_FAILED = "last_backup_failed"
        private const val KEY_LAST_BACKUP_FAILURE_MS = "last_backup_failure_ms"
    }
}
