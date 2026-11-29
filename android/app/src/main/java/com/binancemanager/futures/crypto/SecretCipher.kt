package com.binancemanager.futures.crypto

import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

/** Authenticated encryption of small secrets. Output layout: 12-byte IV followed by ciphertext+tag. */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(blob: ByteArray): ByteArray
}

class DecryptionException(cause: Throwable?) : Exception("Không giải mã được dữ liệu đã lưu", cause)

/** AES-256-GCM over any [SecretKey] provider (Android Keystore in the app, a software key in tests). */
class AesGcmCipher(private val keyProvider: () -> SecretKey) : SecretCipher {
    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
        val iv = cipher.iv
        return iv + cipher.doFinal(plain)
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        if (blob.size <= IV_SIZE) throw DecryptionException(null)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_BITS, blob, 0, IV_SIZE))
            cipher.doFinal(blob, IV_SIZE, blob.size - IV_SIZE)
        } catch (e: Exception) {
            throw DecryptionException(e)
        }
    }

    companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128

        fun softwareKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}

/** Non-exportable AES-256 key living in the Android Keystore (hardware-backed when available). */
object KeystoreKeys {
    private const val PROVIDER = "AndroidKeyStore"

    /** Test hook: replaces the Keystore lookup (Robolectric has no AndroidKeyStore). */
    @Volatile
    internal var testKeyFactory: ((String) -> SecretKey)? = null

    fun cipher(alias: String): SecretCipher = AesGcmCipher { testKeyFactory?.invoke(alias) ?: getOrCreate(alias) }

    @Synchronized
    private fun getOrCreate(alias: String): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }
}
