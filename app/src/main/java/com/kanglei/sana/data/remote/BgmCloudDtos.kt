package com.kanglei.sana.data.remote

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class LoginRequest(
    val identifier: String,
    val password: String
)

@JsonClass(generateAdapter = true)
data class SecretCodeRequest(
    val code: String
)

@JsonClass(generateAdapter = true)
data class RefreshRequest(
    val refreshToken: String
)

@JsonClass(generateAdapter = true)
data class AuthResponse(
    val sessionId: String,
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    val username: String,
    val role: String,
    val isActive: Boolean,
    val expiresAtEpochMs: Long
)

@JsonClass(generateAdapter = true)
data class SessionStatusResponse(
    val sessionId: String,
    val userId: String,
    val username: String,
    val role: String,
    val isActive: Boolean,
    val revoked: Boolean,
    val expiresAtEpochMs: Long,
    val controls: BackendControlsDto
)

@JsonClass(generateAdapter = true)
data class BackendControlsDto(
    val appAccessEnabled: Boolean = true,
    val streamingEnabled: Boolean = true,
    val offlineSaveEnabled: Boolean = true,
    val offlineSaveExpiryHours: Int = 72,
    val bannerAdsEnabled: Boolean = true,
    val rewardedAdsEnabled: Boolean = true,
    val requireRewardForOfflineSave: Boolean = false
)

@JsonClass(generateAdapter = true)
data class VideoItemDto(
    val id: String,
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
    val sha256: String? = null
)

@JsonClass(generateAdapter = true)
data class CatalogResponse(
    val totalVerified: Int,
    val totalUnavailable: Int,
    val page: Int,
    val pageSize: Int,
    val items: List<VideoItemDto>
)

@JsonClass(generateAdapter = true)
data class StreamUrlResponse(
    val videoId: String,
    val signedUrl: String,
    val storageProject: String,
    val expiresAtEpochMs: Long,
    val contentType: String? = null,
    val sizeBytes: Long? = null
)

@JsonClass(generateAdapter = true)
data class WatchedUpdateRequest(
    val progressMs: Long,
    val completed: Boolean
)

@JsonClass(generateAdapter = true)
data class WatchedEntryDto(
    val videoId: String,
    val title: String,
    val storageProject: String,
    val durationMs: Long,
    val progressMs: Long,
    val watchCount: Int,
    val lastWatchedAtEpochMs: Long
)

@JsonClass(generateAdapter = true)
data class OfflineAuthorizeRequest(
    val rewardVerificationToken: String? = null
)

@JsonClass(generateAdapter = true)
data class OfflineAuthorizeResponse(
    val videoId: String,
    val signedDownloadUrl: String,
    val expiresAtEpochMs: Long,
    val storageProject: String
)

@JsonClass(generateAdapter = true)
data class RewardVerifyRequest(
    val adUnitId: String,
    val completionToken: String
)

@JsonClass(generateAdapter = true)
data class RewardVerifyResponse(
    val verified: Boolean,
    val rewardVerificationToken: String?,
    val expiresAtEpochMs: Long
)

@JsonClass(generateAdapter = true)
data class AdminOverviewResponse(
    val totalVerified: Int,
    val totalUnavailable: Int,
    val bucketCounts: Map<String, Int>,
    val activeUsers: Int,
    val activeSessions: Int,
    val controls: BackendControlsDto
)

@JsonClass(generateAdapter = true)
data class AdminUserDto(
    val userId: String,
    val username: String,
    val role: String,
    val isActive: Boolean,
    val activeSessions: List<AdminSessionDto>
)

@JsonClass(generateAdapter = true)
data class AdminSessionDto(
    val sessionId: String,
    val createdAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val revoked: Boolean
)

@JsonClass(generateAdapter = true)
data class VisibilityUpdateRequest(
    val visible: Boolean
)

@JsonClass(generateAdapter = true)
data class UserStatusUpdateRequest(
    val isActive: Boolean
)
