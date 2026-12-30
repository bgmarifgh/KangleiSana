package com.kanglei.sana.core.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class WrappedKey(
    val ciphertextBase64: String,
    val ivBase64: String
)

/**
 * Envelope encryption backed by the Android Keystore master AES-256-GCM key.
 * Master key stays non-exportable inside AndroidKeyStore (hardware-backed where supported).
 * Per-file Data Encryption Keys (DEKs) are wrapped by the master key so chunked offline
 * video encryption can use unique derived nonces per chunk with random-access seeking.
 */
open class KeystoreCryptoManager(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) {
    private val secureRandom = SecureRandom()

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    fun generateDataKey(): ByteArray {
        val dek = ByteArray(32)
        secureRandom.nextBytes(dek)
        return dek
    }

    fun generateBaseNonce(): ByteArray {
        val nonce = ByteArray(GCM_IV_LENGTH)
        secureRandom.nextBytes(nonce)
        return nonce
    }

    open fun wrapKey(rawDek: ByteArray, associatedData: ByteArray? = null): WrappedKey {
        val masterKey = getOrCreateMasterKey()
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        if (associatedData != null) cipher.updateAAD(associatedData)
        val encrypted = cipher.doFinal(rawDek)
        return WrappedKey(
            ciphertextBase64 = Base64.encodeToString(encrypted, Base64.NO_WRAP),
            ivBase64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        )
    }

    open fun unwrapKey(wrapped: WrappedKey, associatedData: ByteArray? = null): ByteArray {
        val masterKey = getOrCreateMasterKey()
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        val iv = Base64.decode(wrapped.ivBase64, Base64.NO_WRAP)
        val ciphertext = Base64.decode(wrapped.ciphertextBase64, Base64.NO_WRAP)
        cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        if (associatedData != null) cipher.updateAAD(associatedData)
        return cipher.doFinal(ciphertext)
    }

    fun encryptSmallPayload(plaintext: ByteArray, aad: ByteArray? = null): WrappedKey {
        return wrapKey(plaintext, aad)
    }

    fun decryptSmallPayload(wrapped: WrappedKey, aad: ByteArray? = null): ByteArray {
        return unwrapKey(wrapped, aad)
    }

    fun encryptChunk(
        dek: ByteArray,
        baseNonce: ByteArray,
        chunkIndex: Long,
        plaintext: ByteArray,
        offset: Int,
        length: Int,
        aad: ByteArray
    ): ByteArray {
        val nonce = deriveChunkNonce(baseNonce, chunkIndex)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        val keySpec = SecretKeySpec(dek, KeyProperties.KEY_ALGORITHM_AES)
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext, offset, length)
    }

    fun decryptChunk(
        dek: ByteArray,
        baseNonce: ByteArray,
        chunkIndex: Long,
        ciphertext: ByteArray,
        aad: ByteArray
    ): ByteArray {
        val nonce = deriveChunkNonce(baseNonce, chunkIndex)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        val keySpec = SecretKeySpec(dek, KeyProperties.KEY_ALGORITHM_AES)
        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    fun deriveChunkNonce(baseNonce: ByteArray, chunkIndex: Long): ByteArray {
        require(baseNonce.size == GCM_IV_LENGTH) { "Base nonce must be 12 bytes" }
        val out = baseNonce.copyOf()
        for (i in 0 until 8) {
            val byteVal = ((chunkIndex ushr (i * 8)) and 0xFFL).toInt()
            val pos = GCM_IV_LENGTH - 1 - i
            out[pos] = (out[pos].toInt() xor byteVal).toByte()
        }
        return out
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "kangleisana_master_aes256_v1"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_IV_LENGTH = 12
        const val GCM_TAG_BITS = 128
        const val GCM_TAG_BYTES = 16
    }
}
