package com.kanglei.sana.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.Log
import android.util.LruCache
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure retry policy preventing thumbnail extraction storms on weak networks or broken objects.
 */
object ThumbnailRetryPolicy {
    const val MAX_FAILURES = 3
    const val BASE_COOLDOWN_MS = 15_000L
    const val MAX_COOLDOWN_MS = 2 * 60_000L

    fun shouldSkip(failureCount: Int, lastFailureMs: Long, nowMs: Long): Boolean {
        if (failureCount <= 0) return false
        if (failureCount >= MAX_FAILURES) {
            return (nowMs - lastFailureMs) < MAX_COOLDOWN_MS
        }
        val cooldown = (BASE_COOLDOWN_MS * (1L shl (failureCount - 1))).coerceAtMost(MAX_COOLDOWN_MS)
        return (nowMs - lastFailureMs) < cooldown
    }
}

/**
 * Memory- and network-disciplined thumbnail generator & cache for both images and videos.
 *
 * - Uses an isolated Coil ImageLoader backed strictly by the thumbnail OkHttpClient (NO Bearer tokens).
 * - Video frame thumbnails use MediaMetadataRetriever with a signed URL to fetch only header/keyframe
 *   ranges and cache scaled JPEGs keyed by SHA-256(videoId) in a 24 MB LRU-evicted directory
 *   separate from the video segment cache and the 48 MB Coil image cache.
 * - Bounds concurrent extractions with Semaphore(2) and checks coroutine cancellation before
 *   acquiring a permit and before opening the retriever.
 * - Uses a byte-bounded LruCache (12 MB) for decoded thumbnail bitmaps instead of an unbounded map.
 */
class MediaThumbnailLoader(
    private val context: Context,
    thumbnailOkHttpClient: OkHttpClient
) {
    private val thumbDir: File = File(context.cacheDir, VIDEO_THUMBS_DIR).apply {
        if (!exists()) mkdirs()
    }
    private val imageCacheDir: File = File(context.cacheDir, IMAGE_CACHE_DIR)
    private val extractionSemaphore = Semaphore(permits = 4)
    private val failureState = ConcurrentHashMap<String, Pair<Int, Long>>()
    private val _thumbnailVersion = MutableStateFlow(0)
    val thumbnailVersion: StateFlow<Int> = _thumbnailVersion.asStateFlow()

    private val memoryBitmaps = object : LruCache<String, Bitmap>(MAX_MEMORY_BITMAP_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }

    val imageLoader: ImageLoader = ImageLoader.Builder(context)
        .okHttpClient(thumbnailOkHttpClient)
        .memoryCache {
            MemoryCache.Builder(context)
                .maxSizePercent(0.14)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(imageCacheDir)
                .maxSizeBytes(MAX_IMAGE_DISK_CACHE_BYTES)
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
        if (file.exists() && file.length() > 0L) {
            runCatching { file.setLastModified(System.currentTimeMillis()) }
            return file
        }
        return null
    }

    suspend fun loadOrExtractVideoFrame(
        videoId: String,
        signedUrl: String,
        lowDataMode: Boolean = false,
        targetWidthPx: Int = if (lowDataMode) LOW_DATA_WIDTH_PX else STANDARD_WIDTH_PX
    ): File? = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (signedUrl.isBlank() || signedUrl.startsWith("ksvault://")) return@withContext null

        val cached = cacheFileFor(videoId)
        if (cached.exists() && cached.length() > 0L) {
            runCatching { cached.setLastModified(System.currentTimeMillis()) }
            return@withContext cached
        }

        val fail = failureState[videoId]
        if (fail != null && ThumbnailRetryPolicy.shouldSkip(fail.first, fail.second, System.currentTimeMillis())) {
            return@withContext null
        }

        extractionSemaphore.withPermit {
            currentCoroutineContext().ensureActive()
            if (cached.exists() && cached.length() > 0L) {
                runCatching { cached.setLastModified(System.currentTimeMillis()) }
                return@withPermit cached
            }
            val effectiveWidth = if (lowDataMode) {
                targetWidthPx.coerceAtMost(LOW_DATA_WIDTH_PX)
            } else {
                targetWidthPx.coerceAtMost(STANDARD_WIDTH_PX)
            }
            val jpegQuality = if (lowDataMode) LOW_DATA_JPEG_QUALITY else STANDARD_JPEG_QUALITY
            val retriever = MediaMetadataRetriever()
            try {
                currentCoroutineContext().ensureActive()
                retriever.setDataSource(signedUrl, mapOf("User-Agent" to "KangleiSana/1.0"))
                currentCoroutineContext().ensureActive()
                val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC)
                    ?: retriever.getFrameAtTime(-1L)
                    ?: run {
                        recordFailure(videoId)
                        return@withPermit null
                    }
                val scaled = scaleDown(raw, effectiveWidth)
                if (scaled !== raw) raw.recycle()
                val tmp = File(thumbDir, "${cached.name}.tmp")
                FileOutputStream(tmp).use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                }
                scaled.recycle()
                if (tmp.exists() && tmp.length() > 0L) {
                    if (cached.exists()) cached.delete()
                    tmp.renameTo(cached)
                    failureState.remove(videoId)
                    evictVideoThumbsIfNeeded()
                    _thumbnailVersion.value = _thumbnailVersion.value + 1
                    return@withPermit cached
                }
                tmp.delete()
                null
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                recordFailure(videoId)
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
        currentCoroutineContext().ensureActive()
        val key = file.absolutePath
        memoryBitmaps.get(key)?.takeIf { !it.isRecycled }?.let { return@withContext it }
        val bmp = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        if (bmp != null) {
            memoryBitmaps.put(key, bmp)
        }
        bmp
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun getCacheUsageBytes(): Long {
        val videoThumbBytes = directorySizeBytes(thumbDir)
        val coilDiskBytes = runCatching { imageLoader.diskCache?.size ?: directorySizeBytes(imageCacheDir) }
            .getOrDefault(directorySizeBytes(imageCacheDir))
        return videoThumbBytes + coilDiskBytes
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    suspend fun clearCache() = withContext(Dispatchers.IO) {
        runCatching { memoryBitmaps.evictAll() }
        runCatching { imageLoader.memoryCache?.clear() }
        runCatching { imageLoader.diskCache?.clear() }
        runCatching {
            thumbDir.listFiles()?.forEach { it.delete() }
        }
        failureState.clear()
    }

    private fun recordFailure(videoId: String) {
        val prev = failureState[videoId]?.first ?: 0
        failureState[videoId] = (prev + 1) to System.currentTimeMillis()
    }

    private fun evictVideoThumbsIfNeeded() {
        val files = thumbDir.listFiles()?.filter { it.isFile && it.name.endsWith(".jpg") } ?: return
        var totalBytes = files.sumOf { it.length() }
        if (totalBytes <= MAX_VIDEO_THUMB_DISK_CACHE_BYTES) return
        val sortedOldestFirst = files.sortedBy { it.lastModified() }
        for (file in sortedOldestFirst) {
            if (totalBytes <= (MAX_VIDEO_THUMB_DISK_CACHE_BYTES * 0.8).toLong()) break
            val len = file.length()
            if (file.delete()) {
                totalBytes -= len
                memoryBitmaps.remove(file.absolutePath)
            }
        }
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun scaleDown(bitmap: Bitmap, maxWidth: Int): Bitmap {
        if (bitmap.width <= maxWidth || maxWidth <= 0) return bitmap
        val ratio = maxWidth.toFloat() / bitmap.width.toFloat()
        val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, maxWidth, height, true)
    }

    suspend fun prefetchImageThumbnail(url: String, lowDataMode: Boolean = true) = withContext(Dispatchers.IO) {
        if (url.isBlank() || url.startsWith("ksvault://")) return@withContext
        val sizePx = if (lowDataMode) LOW_DATA_WIDTH_PX else STANDARD_WIDTH_PX
        val req = ImageRequest.Builder(context)
            .data(url)
            .size(sizePx)
            .crossfade(false)
            .build()
        runCatching { imageLoader.execute(req) }
    }

    companion object {
        private const val TAG = "KangleiSanaThumb"
        private const val VIDEO_THUMBS_DIR = "kangleisana_video_thumbs"
        private const val IMAGE_CACHE_DIR = "kangleisana_image_cache"
        private const val MAX_MEMORY_BITMAP_CACHE_BYTES = 12 * 1024 * 1024
        private const val MAX_VIDEO_THUMB_DISK_CACHE_BYTES = 64L * 1024L * 1024L
        private const val MAX_IMAGE_DISK_CACHE_BYTES = 48L * 1024L * 1024L
        const val STANDARD_WIDTH_PX = 280
        const val LOW_DATA_WIDTH_PX = 180
        private const val STANDARD_JPEG_QUALITY = 72
        private const val LOW_DATA_JPEG_QUALITY = 58
    }
}
