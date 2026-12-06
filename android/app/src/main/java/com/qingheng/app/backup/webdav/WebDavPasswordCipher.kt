package com.qingheng.app.backup.webdav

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
 * WebDAV 密码加解密失败。
 *
 * 这条路径上没有降级选项：不写明文、不写空串。调用方必须把失败告诉用户，
 * 而不是把空密码当成「用户没填」。
 */
class WebDavSecretException(message: String, cause: Throwable? = null) : Exception(message, cause)

interface WebDavPasswordCipher {
    /** @throws WebDavSecretException 加密不可用时抛出，绝不返回空串。 */
    fun encrypt(plain: String): String

    /** @throws WebDavSecretException 密文损坏或密钥不可用时抛出。 */
    fun decrypt(encoded: String): String
}

/**
 * Android Keystore 实现。密钥不可导出，只用来保护 WebDAV 应用密码。
 */
class AndroidKeystorePasswordCipher : WebDavPasswordCipher {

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
        Base64.encodeToString(buf, Base64.NO_WRAP)
    } catch (failure: Exception) {
        throw WebDavSecretException(ENCRYPT_FAILED_MESSAGE, failure)
    }

    override fun decrypt(encoded: String): String = try {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        val buf = ByteBuffer.wrap(raw)
        val ivLen = buf.getInt()
        if (ivLen !in 12..32) throw WebDavSecretException(DECRYPT_FAILED_MESSAGE)
        val iv = ByteArray(ivLen)
        buf.get(iv)
        val ct = ByteArray(buf.remaining())
        buf.get(ct)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ct), StandardCharsets.UTF_8)
    } catch (failure: WebDavSecretException) {
        throw failure
    } catch (failure: Exception) {
        throw WebDavSecretException(DECRYPT_FAILED_MESSAGE, failure)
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
        const val ENCRYPT_FAILED_MESSAGE = "应用密码加密失败，配置未保存，请重试"
        const val DECRYPT_FAILED_MESSAGE = "已保存的应用密码无法解密，请重新输入应用密码"

        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "open_margin_webdav_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
