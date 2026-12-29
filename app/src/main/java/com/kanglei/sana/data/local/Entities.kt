package com.kanglei.sana.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "catalog_cache")
data class CachedVideoEntity(
    @PrimaryKey val id: String,
    val title: String,
    val storageProject: String,
    val bucketName: String,
    val objectKey: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val visible: Boolean,
    val available: Boolean,
    val sha256: String?,
    val updatedAtEpochMs: Long
)

/**
 * Tracks WATCHED state strictly separately from SAVED offline downloads.
 * Streaming a video inserts/updates this table ONLY and NEVER writes video bytes to disk.
 */
@Entity(tableName = "watched_history")
data class WatchedHistoryEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val storageProject: String,
    val durationMs: Long,
    val progressMs: Long,
    val watchCount: Int,
    val completed: Boolean,
    val lastWatchedAtEpochMs: Long,
    val syncedToBackend: Boolean
)

/**
 * Tracks SAVED encrypted offline copies strictly created by an explicit Save action.
 */
@Entity(tableName = "saved_videos")
data class SavedVideoEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val storageProject: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val localFilePath: String,
    val plaintextSizeBytes: Long,
    val encryptedSizeBytes: Long,
    val wrappedDekCipherBase64: String,
    val wrappedDekIvBase64: String,
    val baseNonceBase64: String,
    val sha256Hex: String,
    val savedAtEpochMs: Long,
    val expiresAtEpochMs: Long
) {
    val isExpired: Boolean
        get() = expiresAtEpochMs in 1..System.currentTimeMillis()
}

@Entity(tableName = "backend_controls")
data class BackendControlsEntity(
    @PrimaryKey val id: Int = 1,
    val appAccessEnabled: Boolean,
    val streamingEnabled: Boolean,
    val offlineSaveEnabled: Boolean,
    val offlineSaveExpiryHours: Int,
    val bannerAdsEnabled: Boolean,
    val rewardedAdsEnabled: Boolean,
    val requireRewardForOfflineSave: Boolean,
    val totalVerifiedArchive: Int,
    val totalUnavailableArchive: Int,
    val syncedAtEpochMs: Long
)
