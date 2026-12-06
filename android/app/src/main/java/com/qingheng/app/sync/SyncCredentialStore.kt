package com.qingheng.app.sync

import android.content.Context
import android.content.SharedPreferences
import android.util.Log

/**
 * 同步设备密钥的唯一读写入口。
 *
 * 磁盘上只允许存在 `token_enc`（Keystore AES-GCM 密文）。旧版本的明文 `token`
 * 只在 [migrateLegacyPlaintext] 里被读一次，迁移成功后立即删除；任何读取路径都
 * 不得回退到明文。
 */
class SyncCredentialStore internal constructor(
    private val prefs: SharedPreferences,
    private val cipher: SyncTokenCipher,
    private val warn: (String, Throwable?) -> Unit = ::logCredentialWarning,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(
            TransactionSyncWorker.PREFS,
            Context.MODE_PRIVATE,
        ),
        AndroidKeystoreSyncTokenCipher(),
    )

    /**
     * 读取同步凭据。绝不返回明文兜底：
     * - 没有存过 -> [SyncCredentialState.Missing]
     * - 密文可用 -> [SyncCredentialState.Available]
     * - 迁移失败 / 密文解不开 -> [SyncCredentialState.NeedsReauth]
     */
    fun read(): SyncCredentialState {
        try {
            migrateLegacyPlaintext()
        } catch (failure: Exception) {
            // 迁移过程中的意外失败同样不能退回明文；留给用户重新登录。
            warn("Sync credential migration failed", failure)
            return SyncCredentialState.NeedsReauth(ENCRYPT_FAILED_MESSAGE)
        }
        val encoded = prefs.getString(KEY_TOKEN_ENC, "").orEmpty()
        if (encoded.isNotBlank()) {
            synchronized(cacheLock) {
                if (cachedEncoded == encoded && cachedToken != null) {
                    return SyncCredentialState.Available(cachedToken!!)
                }
            }
            val token = try {
                cipher.decrypt(encoded)
            } catch (_: Exception) {
                null
            }
            if (!token.isNullOrBlank()) {
                synchronized(cacheLock) {
                    cachedEncoded = encoded
                    cachedToken = token
                }
                return SyncCredentialState.Available(token)
            }
            // 密文存在但解不开：绝不能当成「未配置」，也不能回退明文。
            val migrationFailed = prefs.getBoolean(KEY_MIGRATION_FAILED, false)
            return SyncCredentialState.NeedsReauth(
                if (migrationFailed) ENCRYPT_FAILED_MESSAGE else DECRYPT_FAILED_MESSAGE,
            )
        }
        if (prefs.getBoolean(KEY_MIGRATION_FAILED, false)) {
            return SyncCredentialState.NeedsReauth(ENCRYPT_FAILED_MESSAGE)
        }
        return SyncCredentialState.Missing
    }

    /**
     * 升级首启迁移：把旧版明文 `token` 加密后写入 `token_enc`，并在同一次
     * commit 里删除明文。
     *
     * 加密失败时明文也不能留在磁盘上：删除明文并写入失败标记，让界面显示
     * 「需要重新认证」。绝不静默清空，也绝不继续使用明文。
     */
    fun migrateLegacyPlaintext() {
        if (!prefs.contains(KEY_TOKEN_LEGACY)) return
        synchronized(MIGRATION_LOCK) {
            if (!prefs.contains(KEY_TOKEN_LEGACY)) return
            val legacy = prefs.getString(KEY_TOKEN_LEGACY, null)
            val encrypted = prefs.getString(KEY_TOKEN_ENC, "").orEmpty()
            if (encrypted.isNotBlank()) {
                // 上一次迁移已经写成密文，通常只差删掉明文。但要先确认密文真能
                // 解开：密文损坏且明文还在时，用明文重新加密，避免把用户锁死。
                val readable = try {
                    cipher.decrypt(encrypted).isNotBlank()
                } catch (_: Exception) {
                    false
                }
                if (readable) {
                    prefs.edit()
                        .remove(KEY_TOKEN_LEGACY)
                        .remove(KEY_MIGRATION_FAILED)
                        .commitOrReport()
                    return
                }
                // 密文解不开：有明文就继续往下重新加密；没有明文则保留密文，
                // 交给 read() 报「需要重新认证」。
            }
            if (legacy.isNullOrBlank()) {
                prefs.edit().remove(KEY_TOKEN_LEGACY).commitOrReport()
                return
            }
            val encoded = try {
                encryptOrThrow(legacy)
            } catch (failure: Exception) {
                warn("Sync credential migration encryption failed", failure)
                // 明文绝不允许继续落盘；失败标记让设置页/状态面板可见。
                prefs.edit()
                    .remove(KEY_TOKEN_LEGACY)
                    .putBoolean(KEY_MIGRATION_FAILED, true)
                    .commitOrReport()
                return
            }
            val saved = prefs.edit()
                .putString(KEY_TOKEN_ENC, encoded)
                .remove(KEY_TOKEN_LEGACY)
                .remove(KEY_MIGRATION_FAILED)
                .commit()
            if (saved) {
                synchronized(cacheLock) {
                    cachedEncoded = encoded
                    cachedToken = legacy
                }
            } else {
                warn("Sync credential migration could not be persisted", null)
                // 第一次 commit 失败意味着密文没写进去、明文可能还在；补救时
                // 先删明文，宁可让用户重新登录，也不让明文继续落盘。
                prefs.edit()
                    .remove(KEY_TOKEN_LEGACY)
                    .putBoolean(KEY_MIGRATION_FAILED, true)
                    .commitOrReport()
            }
        }
    }

    /**
     * 把密钥加密后放进调用方的 editor，便于和 url/enabled 等同一次提交。
     *
     * @param token null 表示保持已存密文不动（例如解密失败时只想关闭自动同步）；
     *   空串表示用户主动清除密钥。
     * @throws SyncCredentialException 加密失败；此时 editor 未被修改。
     */
    fun writeToken(editor: SharedPreferences.Editor, token: String?) {
        if (token == null) return
        if (token.isBlank()) {
            invalidateCache()
            editor.remove(KEY_TOKEN_ENC)
                .remove(KEY_TOKEN_LEGACY)
                .remove(KEY_MIGRATION_FAILED)
            return
        }
        val encoded = encryptOrThrow(token)
        invalidateCache()
        editor.putString(KEY_TOKEN_ENC, encoded)
            .remove(KEY_TOKEN_LEGACY)
            .remove(KEY_MIGRATION_FAILED)
    }

    /** 单独替换密钥；空串表示清除。@throws SyncCredentialException 加密或写盘失败。 */
    fun save(token: String) {
        val editor = prefs.edit()
        writeToken(editor, token)
        if (!editor.commit()) {
            warn("Sync credential could not be persisted", null)
            throw SyncCredentialException(ENCRYPT_FAILED_MESSAGE)
        }
    }

    /** 清除密钥，供「重置连接」与用户主动退出同步使用。 */
    fun clear(editor: SharedPreferences.Editor) {
        invalidateCache()
        editor.remove(KEY_TOKEN_ENC)
            .remove(KEY_TOKEN_LEGACY)
            .remove(KEY_MIGRATION_FAILED)
    }

    private fun encryptOrThrow(plain: String): String {
        val encoded = try {
            cipher.encrypt(plain)
        } catch (failure: SyncCredentialException) {
            throw failure
        } catch (failure: Exception) {
            throw SyncCredentialException(ENCRYPT_FAILED_MESSAGE, failure)
        }
        if (encoded.isBlank()) throw SyncCredentialException(ENCRYPT_FAILED_MESSAGE)
        return encoded
    }

    private fun invalidateCache() {
        synchronized(cacheLock) {
            cachedEncoded = null
            cachedToken = null
        }
    }

    private fun SharedPreferences.Editor.commitOrReport(): Boolean {
        val written = commit()
        if (!written) warn("Sync credential state could not be persisted", null)
        return written
    }

    private val cacheLock = Any()
    private var cachedEncoded: String? = null
    private var cachedToken: String? = null

    companion object {
        const val ENCRYPT_FAILED_MESSAGE = "同步凭据无法安全保存，请重新登录同步"
        const val DECRYPT_FAILED_MESSAGE = "同步凭据无法解密，请重新登录同步"

        internal const val KEY_TOKEN_ENC = "token_enc"
        internal const val KEY_TOKEN_LEGACY = "token"
        internal const val KEY_MIGRATION_FAILED = "sync_credential_migration_failed"

        private val MIGRATION_LOCK = Any()
    }
}

/** JVM 单测用不到 Android Log；默认实现集中在这里，测试可注入空实现。 */
private fun logCredentialWarning(message: String, failure: Throwable?) {
    if (failure == null) {
        Log.w("SyncCredentialStore", message)
    } else {
        Log.w("SyncCredentialStore", message, failure)
    }
}

sealed interface SyncCredentialState {
    data object Missing : SyncCredentialState
    data class Available(val token: String) : SyncCredentialState

    /** 凭据存在但不可用：迁移失败或密文解不开。界面必须提示「需要重新认证」。 */
    data class NeedsReauth(val message: String) : SyncCredentialState
}
