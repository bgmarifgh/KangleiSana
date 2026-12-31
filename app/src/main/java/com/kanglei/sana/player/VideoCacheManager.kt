package com.kanglei.sana.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.kanglei.sana.core.config.HomePreferencesStore
import java.io.File

/**
 * Manages smart LRU caching of recently streamed video segments (strictly separate from
 * thumbnail/image caches and strictly bypassing AES-256-GCM `ksvault://` offline files).
 *
 * Uses a stable custom cache key (`vid:<videoId>`) so replays hit the local cache even after
 * a presigned S3 URL is refreshed with a new signature query string.
 */
@OptIn(UnstableApi::class)
class VideoCacheManager(
    context: Context,
    initialLimitMb: Int = HomePreferencesStore.DEFAULT_VIDEO_CACHE_LIMIT_MB
) {
    private val cacheDir = File(context.cacheDir, CACHE_DIR_NAME).apply {
        if (!exists()) mkdirs()
    }
    private val databaseProvider = StandaloneDatabaseProvider(context.applicationContext)

    @Volatile
    private var maxBytes: Long = HomePreferencesStore.sanitizeCacheLimitMb(initialLimitMb) * BYTES_PER_MB

    @Volatile
    private var simpleCache: SimpleCache? = null

    private val lock = Any()

    fun getOrCreateCache(): SimpleCache = synchronized(lock) {
        simpleCache ?: SimpleCache(
            cacheDir,
            LeastRecentlyUsedCacheEvictor(maxBytes),
            databaseProvider
        ).also { simpleCache = it }
    }

    /**
     * Wraps the upstream OkHttpDataSource.Factory with a read-through segment cache.
     * Never pre-downloads entire videos; only caches byte ranges actually fetched during playback.
     */
    fun wrapDataSourceFactory(upstreamFactory: DataSource.Factory): DataSource.Factory {
        return CacheDataSource.Factory()
            .setCache(getOrCreateCache())
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheKeyFactory { dataSpec ->
                dataSpec.key?.takeIf { it.isNotBlank() }
                    ?: dataSpec.uri.buildUpon().clearQuery().fragment(null).build().toString()
            }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun getCacheLimitMb(): Int = (maxBytes / BYTES_PER_MB).toInt()

    fun setCacheLimitMb(limitMb: Int) {
        val safeMb = HomePreferencesStore.sanitizeCacheLimitMb(limitMb)
        val newLimitBytes = safeMb * BYTES_PER_MB
        synchronized(lock) {
            if (newLimitBytes == maxBytes) return
            maxBytes = newLimitBytes
            // Trim immediately by releasing only if we need a fresh evictor size;
            // active players using FLAG_IGNORE_CACHE_ON_ERROR recover gracefully.
            runCatching {
                simpleCache?.release()
            }
            simpleCache = null
            enforceDiskLimit(cacheDir, newLimitBytes)
        }
    }

    fun getCacheUsageBytes(): Long = synchronized(lock) {
        runCatching { simpleCache?.cacheSpace ?: directorySizeBytes(cacheDir) }
            .getOrDefault(directorySizeBytes(cacheDir))
    }

    fun clearCache() {
        synchronized(lock) {
            runCatching { simpleCache?.release() }
            simpleCache = null
            runCatching {
                cacheDir.listFiles()?.forEach { it.deleteRecursively() }
            }
            if (!cacheDir.exists()) cacheDir.mkdirs()
        }
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }

    private fun enforceDiskLimit(dir: File, limitBytes: Long) {
        if (!dir.exists()) return
        val files = dir.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".uid") }
            .sortedBy { it.lastModified() }
            .toList()
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= limitBytes) break
            val len = file.length()
            if (file.delete()) {
                total -= len
            }
        }
    }

    companion object {
        const val CACHE_DIR_NAME = "kangleisana_video_segments"
        private const val BYTES_PER_MB = 1024L * 1024L

        fun stableCacheKeyFor(videoId: String): String = "vid:${videoId.trim()}"
    }
}
