package com.kanglei.sana

import com.kanglei.sana.core.security.EncryptedMediaStorage
import com.kanglei.sana.core.security.KeystoreCryptoManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SecurityAndConfigTest {

    @Test
    fun chunkNonceDerivationIsUniquePerChunk() {
        val manager = KeystoreCryptoManager()
        val base = ByteArray(12) { it.toByte() }
        val n0 = manager.deriveChunkNonce(base, 0L)
        val n1 = manager.deriveChunkNonce(base, 1L)
        val n2 = manager.deriveChunkNonce(base, 2L)
        assertFalse(n0.contentEquals(n1))
        assertFalse(n1.contentEquals(n2))
        assertFalse(n0.contentEquals(n2))
    }

    @Test
    fun chunkAadBindsVideoIdAndChunkIndex() {
        val a = EncryptedMediaStorage.chunkAad("vid-1", 0L)
        val b = EncryptedMediaStorage.chunkAad("vid-1", 1L)
        val c = EncryptedMediaStorage.chunkAad("vid-2", 0L)
        assertNotEquals(String(a), String(b))
        assertNotEquals(String(a), String(c))
        assertEquals("vid-1|0", String(a))
    }

    @Test
    fun chunkEncryptionRoundTripWithJce() {
        val manager = KeystoreCryptoManager()
        val dek = manager.generateDataKey()
        val baseNonce = manager.generateBaseNonce()
        val plaintext = "KangleiSana AES-GCM offline chunk verification".toByteArray()
        val aad = EncryptedMediaStorage.chunkAad("test-video", 7L)

        val encrypted = manager.encryptChunk(dek, baseNonce, 7L, plaintext, 0, plaintext.size, aad)
        assertFalse(encrypted.contentEquals(plaintext))

        val decrypted = manager.decryptChunk(dek, baseNonce, 7L, encrypted, aad)
        assertEquals(String(plaintext), String(decrypted))
    }
}
