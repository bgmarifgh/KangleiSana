package com.kanglei.sana.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.Log
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Memory- and network-disciplined thumbnail generator & cache for both images and videos.
 *
 * - Uses a shared Coil ImageLoader backed strictly by the clean mediaOkHttpClient (NO Bearer tokens).
 * - Video frame thumbnails use MediaMetadataRetriever with a signed URL to fetch only header/keyframe
 *   ranges (never downloads entire video files) and caches scaled JPEGs keyed by SHA-256(videoId).
 * - Bounds concurrent extractions with a Semaphore(3) so large catalogues stay smooth.
 */
class MediaThumbnailLoader(
    private val context: Context,
    mediaOkHttpClient: OkHttpClient
) {
    private val thumbDir: File = File(context.cacheDir, "kangleisana_video_thumbs").apply {
        if (!exists()) mkdirs()
    }
    private val extractionSemaphore = Semaphore(permits = 3)
    private val failedAttempts = ConcurrentHashMap<String, Long>()
    private val memoryBitmaps = ConcurrentHashMap<String, Bitmap>()

    val imageLoader: ImageLoader = ImageLoader.Builder(context)
        .okHttpClient(mediaOkHttpClient)
        .memoryCache {
            MemoryCache.Builder(context)
                .maxSizePercent(0.18)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(context.cacheDir, "kangleisana_image_cache"))
                .maxSizeBytes(64L * 1024L * 1024L)
                .build()
        }
        .crossfade(false)
        .respectCacheHeaders(false)
        .build()

    private fun cacheFileFor(videoId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(videoId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        return File(thumbDir, "$digest.jpg")
    }

    fun getCachedVideoFrameFile(videoId: String): File? {
        val file = cacheFileFor(videoId)
        return file.takeIf { it.exists() && it.length() > 0L }
    }

    suspend fun loadOrExtractVideoFrame(
        videoId: String,
        signedUrl: String,
        targetWidthPx: Int = 360
    ): File? = withContext(Dispatchers.IO) {
        if (signedUrl.isBlank() || signedUrl.startsWith("ksvault://")) return@withContext null

        val cached = cacheFileFor(videoId)
        if (cached.exists() && cached.length() > 0L) return@withContext cached

        val lastFail = failedAttempts[videoId]
        if (lastFail != null && System.currentTimeMillis() - lastFail < 5 * 60_000L) {
            return@withContext null
        }

        extractionSemaphore.withPermit {
            if (cached.exists() && cached.length() > 0L) return@withPermit cached
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(signedUrl, emptyMap())
                val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: run {
                        failedAttempts[videoId] = System.currentTimeMillis()
                        return@withPermit null
                    }
                val scaled = scaleDown(raw, targetWidthPx)
                if (scaled !== raw) raw.recycle()
                val tmp = File(thumbDir, "${cached.name}.tmp")
                FileOutputStream(tmp).use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 78, out)
                }
                scaled.recycle()
                if (tmp.exists() && tmp.length() > 0L) {
                    if (cached.exists()) cached.delete()
                    tmp.renameTo(cached)
                    failedAttempts.remove(videoId)
                    return@withPermit cached
                }
                tmp.delete()
                null
            } catch (t: Throwable) {
                failedAttempts[videoId] = System.currentTimeMillis()
                Log.w(
                    TAG,
                    "Video thumb extraction skipped videoId=$videoId err=${t.javaClass.simpleName} url=${PlaybackDiagnostics.sanitizeUrl(signedUrl)}"
                )
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    suspend fun decodeLocalThumbBitmap(file: File): Bitmap? = withContext(Dispatchers.IO) {
        memoryBitmaps[file.absolutePath]?.takeIf { !it.isRecycled }?.let { return@withContext it }
        val bmp = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        if (bmp != null) {
            if (memoryBitmaps.size > 80) memoryBitmaps.clear()
            memoryBitmaps[file.absolutePath] = bmp
        }
        bmp
    }

    private fun scaleDown(bitmap: Bitmap, maxWidth: Int): Bitmap {
        if (bitmap.width <= maxWidth || maxWidth <= 0) return bitmap
        val ratio = maxWidth.toFloat() / bitmap.width.toFloat()
        val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, maxWidth, height, true)
    }

    companion object {
        private const val TAG = "KangleiSanaThumb"
    }
}
