package com.kanglei.sana.core.security

import android.net.Uri
import android.util.Base64
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import kotlin.math.min

data class EncryptedPlaybackDescriptor(
    val videoId: String,
    val localFilePath: String,
    val wrappedDekCipherBase64: String,
    val wrappedDekIvBase64: String,
    val baseNonceBase64: String,
    val expiresAtEpochMs: Long
)

/**
 * Media3 ExoPlayer DataSource that decrypts AES-256-GCM chunks strictly in memory
 * with random-access seek support and backend-controlled expiry enforcement.
 */
@UnstableApi
class EncryptedChunkDataSource(
    private val cryptoManager: KeystoreCryptoManager,
    private val descriptorProvider: (videoId: String) -> EncryptedPlaybackDescriptor?
) : BaseDataSource(/* isNetwork = */ false) {

    private var raf: RandomAccessFile? = null
    private var uri: Uri? = null
    private var videoId: String? = null
    private var dek: ByteArray? = null
    private var baseNonce: ByteArray? = null
    private var chunkSize: Int = EncryptedMediaStorage.DEFAULT_CHUNK_SIZE
    private var plaintextLength: Long = 0L
    private var currentPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var cachedChunkIndex: Long = -1L
    private var cachedChunkPlaintext: ByteArray? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        val id = dataSpec.uri.host ?: throw IOException("Missing encrypted video identifier")
        videoId = id

        val desc = descriptorProvider(id)
            ?: throw IOException("Encrypted offline entry not found")

        if (desc.expiresAtEpochMs in 1..System.currentTimeMillis()) {
            throw IOException("Offline access expired. Re-authorize while online.")
        }

        val file = RandomAccessFile(desc.localFilePath, "r")
        raf = file

        val magic = ByteArray(4)
        file.readFully(magic)
        if (!magic.contentEquals(EncryptedMediaStorage.MAGIC_BYTES)) {
            throw IOException("Corrupt encrypted video header")
        }
        val version = file.readUnsignedByte()
        if (version != EncryptedMediaStorage.FORMAT_VERSION) {
            throw IOException("Unsupported encrypted vault format v$version")
        }
        chunkSize = file.readInt()
        plaintextLength = file.readLong()
        baseNonce = ByteArray(KeystoreCryptoManager.GCM_IV_LENGTH).also { file.readFully(it) }
        dek = cryptoManager.unwrapKey(
            WrappedKey(desc.wrappedDekCipherBase64, desc.wrappedDekIvBase64),
            id.toByteArray(StandardCharsets.UTF_8)
        )

        if (dataSpec.position > plaintextLength) {
            throw IOException("Seek position out of bounds")
        }
        currentPosition = dataSpec.position
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            min(dataSpec.length, plaintextLength - currentPosition)
        } else {
            plaintextLength - currentPosition
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val targetChunkIndex = currentPosition / chunkSize.toLong()
        val chunkOffset = (currentPosition % chunkSize.toLong()).toInt()
        val chunkPlain = loadChunk(targetChunkIndex)

        val availableInChunk = chunkPlain.size - chunkOffset
        if (availableInChunk <= 0) return C.RESULT_END_OF_INPUT

        val toCopy = min(min(length.toLong(), bytesRemaining), availableInChunk.toLong()).toInt()
        System.arraycopy(chunkPlain, chunkOffset, buffer, offset, toCopy)
        currentPosition += toCopy
        bytesRemaining -= toCopy
        bytesTransferred(toCopy)
        return toCopy
    }

    private fun loadChunk(targetIndex: Long): ByteArray {
        if (targetIndex == cachedChunkIndex && cachedChunkPlaintext != null) {
            return cachedChunkPlaintext!!
        }
        val file = raf ?: throw IOException("Encrypted file closed")
        val key = dek ?: throw IOException("Decryption key unavailable")
        val nonce = baseNonce ?: throw IOException("Nonce unavailable")
        val id = videoId ?: throw IOException("Missing video id")

        val fullEncryptedChunkRecord = 4L + chunkSize.toLong() + KeystoreCryptoManager.GCM_TAG_BYTES.toLong()
        val fileOffset = EncryptedMediaStorage.HEADER_LENGTH + targetIndex * fullEncryptedChunkRecord
        file.seek(fileOffset)
        val cipherLen = file.readInt()
        val ciphertext = ByteArray(cipherLen)
        file.readFully(ciphertext)

        val plaintext = cryptoManager.decryptChunk(
            dek = key,
            baseNonce = nonce,
            chunkIndex = targetIndex,
            ciphertext = ciphertext,
            aad = EncryptedMediaStorage.chunkAad(id, targetIndex)
        )
        cachedChunkIndex = targetIndex
        cachedChunkPlaintext = plaintext
        return plaintext
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        cachedChunkPlaintext?.fill(0)
        cachedChunkPlaintext = null
        cachedChunkIndex = -1L
        dek?.fill(0)
        dek = null
        baseNonce = null
        try {
            raf?.close()
        } finally {
            raf = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    class Factory(
        private val cryptoManager: KeystoreCryptoManager,
        private val descriptorProvider: (videoId: String) -> EncryptedPlaybackDescriptor?
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            EncryptedChunkDataSource(cryptoManager, descriptorProvider)
    }

    companion object {
        const val SCHEME = "ksvault"
        fun buildUri(videoId: String): Uri = Uri.parse("$SCHEME://$videoId")
    }
}
