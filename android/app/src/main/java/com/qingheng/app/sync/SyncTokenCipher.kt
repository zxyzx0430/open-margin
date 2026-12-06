package com.qingheng.app.sync

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 同步凭据加解密失败。
 *
 * 这条路径上没有降级选项：不写明文、不写空串。调用方必须把失败告诉用户，
 * 而不是把空密钥当成「未配置」。
 */
class SyncCredentialException(message: String, cause: Throwable? = null) : Exception(message, cause)

interface SyncTokenCipher {
    /** @throws SyncCredentialException 加密不可用时抛出，绝不返回空串。 */
    fun encrypt(plain: String): String

    /** @throws SyncCredentialException 密文损坏或密钥不可用时抛出。 */
    fun decrypt(encoded: String): String
}

/**
 * Android Keystore 实现。与 WebDAV 密码各用一把不可导出的密钥：一边失效
 * 不会连带另一边，也避免把两个凭据的生命周期绑在一起。
 */
class AndroidKeystoreSyncTokenCipher : SyncTokenCipher {

    override fun encrypt(plain: String): String = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
        val buf = ByteBuffer.allocate(4 + iv.size + ct.size)
            .putInt(iv.size)
            .put(iv)
            .put(ct)
            .array()
        PREFIX + Base64.encodeToString(buf, Base64.NO_WRAP)
    } catch (failure: Exception) {
        throw SyncCredentialException(SyncCredentialStore.ENCRYPT_FAILED_MESSAGE, failure)
    }

    override fun decrypt(encoded: String): String = try {
        if (!encoded.startsWith(PREFIX)) {
            throw SyncCredentialException(SyncCredentialStore.DECRYPT_FAILED_MESSAGE)
        }
        val raw = Base64.decode(encoded.removePrefix(PREFIX), Base64.NO_WRAP)
        val buf = ByteBuffer.wrap(raw)
        val ivLen = buf.getInt()
        if (ivLen !in 12..32) {
            throw SyncCredentialException(SyncCredentialStore.DECRYPT_FAILED_MESSAGE)
        }
        val iv = ByteArray(ivLen)
        buf.get(iv)
        val ct = ByteArray(buf.remaining())
        buf.get(ct)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ct), StandardCharsets.UTF_8)
    } catch (failure: SyncCredentialException) {
        throw failure
    } catch (failure: Exception) {
        throw SyncCredentialException(SyncCredentialStore.DECRYPT_FAILED_MESSAGE, failure)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        keyGen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return keyGen.generateKey()
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "open_margin_sync_token_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        /** 只用来区分「本实现写出的密文」和误存的明文，不参与安全判断。 */
        internal const val PREFIX = "v1:"
    }
}
