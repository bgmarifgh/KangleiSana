package com.kanglei.sana.core.security

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class EncryptedSaveResult(
    val localFilePath: String,
    val plaintextSizeBytes: Long,
    val encryptedSizeBytes: Long,
    val chunkSizeBytes: Int,
    val wrappedDekCipherBase64: String,
    val wrappedDekIvBase64: String,
    val baseNonceBase64: String,
    val sha256Hex: String
)

/**
 * Private AES-256-GCM chunked offline storage engine.
 * Files live strictly in internal app storage (context.filesDir/encrypted_vault).
 * Plaintext video bytes NEVER touch disk at any point during download or playback.
 */
class EncryptedMediaStorage(
    private val context: Context,
    private val cryptoManager: KeystoreCryptoManager,
    private val okHttpClient: OkHttpClient
) {
    private val vaultDir: File
        get() = File(context.filesDir, VAULT_DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun safeFileNameFor(videoId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(videoId.toByteArray(StandardCharsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "$hex.ksbin"
    }

    fun resolveVaultFile(videoId: String): File {
        val target = File(vaultDir, safeFileNameFor(videoId)).canonicalFile
        val root = vaultDir.canonicalFile
        require(target.path.startsWith(root.path + File.separator)) {
            "Invalid encrypted storage path"
        }
        return target
    }

    suspend fun downloadAndEncrypt(
        videoId: String,
        signedUrl: String,
        onProgress: (Float) -> Unit
    ): EncryptedSaveResult = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(signedUrl).get().build()
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Download failed with HTTP ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("Empty video response")
            val contentLength = body.contentLength()
            encryptFromStream(videoId, body.byteStream(), contentLength, onProgress)
        }
    }

    internal fun encryptFromStream(
        videoId: String,
        inputStream: InputStream,
        expectedBytes: Long,
        onProgress: (Float) -> Unit = {}
    ): EncryptedSaveResult {
        val destFile = resolveVaultFile(videoId)
        val tempFile = File(vaultDir, "${destFile.name}.part")
        if (tempFile.exists()) tempFile.delete()

        val dek = cryptoManager.generateDataKey()
        val baseNonce = cryptoManager.generateBaseNonce()
        val sha256 = MessageDigest.getInstance("SHA-256")
        var totalPlaintext = 0L
        var chunkIndex = 0L

        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { out ->
                // Header: magic (4) + version (1) + chunkSize (4) + plaintextSize (8 placeholder) + baseNonce (12)
                out.write(MAGIC_BYTES)
                out.writeByte(FORMAT_VERSION)
                out.writeInt(DEFAULT_CHUNK_SIZE)
                out.writeLong(0L)
                out.write(baseNonce)

                val buffer = ByteArray(DEFAULT_CHUNK_SIZE)
                while (true) {
                    val read = readFullChunk(inputStream, buffer)
                    if (read <= 0) break
                    sha256.update(buffer, 0, read)
                    val aad = chunkAad(videoId, chunkIndex)
                    val ciphertext = cryptoManager.encryptChunk(
                        dek = dek,
                        baseNonce = baseNonce,
                        chunkIndex = chunkIndex,
                        plaintext = buffer,
                        offset = 0,
                        length = read,
                        aad = aad
                    )
                    out.writeInt(ciphertext.size)
                    out.write(ciphertext)
                    totalPlaintext += read
                    chunkIndex += 1
                    if (expectedBytes > 0) {
                        onProgress((totalPlaintext.toFloat() / expectedBytes.toFloat()).coerceIn(0f, 1f))
                    }
                }
                out.flush()
            }

            // Patch plaintextSize at exact header offset (4 + 1 + 4 = 9)
            java.io.RandomAccessFile(tempFile, "rw").use { raf ->
                raf.seek(HEADER_SIZE_OFFSET)
                raf.writeLong(totalPlaintext)
            }

            if (destFile.exists()) destFile.delete()
            if (!tempFile.renameTo(destFile)) {
                tempFile.copyTo(destFile, overwrite = true)
                tempFile.delete()
            }

            val wrapped = cryptoManager.wrapKey(dek, videoId.toByteArray(StandardCharsets.UTF_8))
            val hexDigest = sha256.digest().joinToString("") { "%02x".format(it) }
            onProgress(1f)

            return EncryptedSaveResult(
                localFilePath = destFile.absolutePath,
                plaintextSizeBytes = totalPlaintext,
                encryptedSizeBytes = destFile.length(),
                chunkSizeBytes = DEFAULT_CHUNK_SIZE,
                wrappedDekCipherBase64 = wrapped.ciphertextBase64,
                wrappedDekIvBase64 = wrapped.ivBase64,
                baseNonceBase64 = Base64.encodeToString(baseNonce, Base64.NO_WRAP),
                sha256Hex = hexDigest
            )
        } catch (t: Throwable) {
            if (tempFile.exists()) tempFile.delete()
            throw t
        } finally {
            dek.fill(0)
        }
    }

    fun deleteEncryptedFile(localFilePath: String): Boolean {
        val file = File(localFilePath).canonicalFile
        val root = vaultDir.canonicalFile
        if (!file.path.startsWith(root.path + File.separator)) return false
        return if (file.exists()) file.delete() else true
    }

    fun totalVaultBytes(): Long {
        if (!vaultDir.exists()) return 0L
        return vaultDir.listFiles()?.filter { it.isFile && it.name.endsWith(".ksbin") }
            ?.sumOf { it.length() } ?: 0L
    }

    private fun readFullChunk(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read == -1) break
            total += read
        }
        return total
    }

    companion object {
        const val VAULT_DIR_NAME = "encrypted_vault"
        val MAGIC_BYTES = byteArrayOf('K'.code.toByte(), 'S'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte())
        const val FORMAT_VERSION = 1
        const val DEFAULT_CHUNK_SIZE = 256 * 1024 // 256 KB
        const val HEADER_SIZE_OFFSET = 9L // 4 (magic) + 1 (version) + 4 (chunkSize)
        const val HEADER_LENGTH = 29L // 4 + 1 + 4 + 8 + 12

        fun chunkAad(videoId: String, chunkIndex: Long): ByteArray {
            return "$videoId|$chunkIndex".toByteArray(StandardCharsets.UTF_8)
        }
    }
}
