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
    val expiresAtEpochMs: Long,
    val serverTimeEpochMs: Long = 0L,
    val isTemporaryTicketSession: Boolean = false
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
    val controls: BackendControlsDto,
    val isTemporaryTicketSession: Boolean = false,
    val registrationUnlocked: Boolean = false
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
    val storageProject: String = "",
    val bucketName: String = "",
    val objectKey: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val visible: Boolean,
    val available: Boolean,
    val sha256: String? = null,
    val contentType: String? = null,
    val mediaKind: String? = null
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
    val storageProject: String = "",
    val expiresAtEpochMs: Long,
    val contentType: String? = null,
    val mediaKind: String? = null,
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
    val storageProject: String = "",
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
    val storageProject: String = ""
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
data class StorageProjectStatusDto(
    val project: String,
    val bucket: String = "",
    val configured: Boolean = false,
    val region: String = ""
)

@JsonClass(generateAdapter = true)
data class AdminOverviewResponse(
    val totalVerified: Int,
    val totalUnavailable: Int,
    val bucketCounts: Map<String, Int>,
    val activeUsers: Int,
    val activeSessions: Int,
    val controls: BackendControlsDto,
    val storage: List<StorageProjectStatusDto> = emptyList()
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

@JsonClass(generateAdapter = true)
data class FreeAccessPackageDto(
    val id: String,
    val requiredAds: Int,
    val rewardMinutes: Int,
    val label: String
)

@JsonClass(generateAdapter = true)
data class PublicConfigResponse(
    val ownerContactAvailable: Boolean = false,
    val ownerContactDestination: String? = null,
    val unityS2sVerificationEnabled: Boolean = false,
    val serverTimeEpochMs: Long = 0L,
    val freeAccessPackages: List<FreeAccessPackageDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class RegisterRequest(
    val username: String,
    val email: String,
    val password: String
)

@JsonClass(generateAdapter = true)
data class RegisterResponse(
    val registered: Boolean,
    val pendingApproval: Boolean,
    val userId: String,
    val username: String,
    val message: String,
    val isActive: Boolean = false,
    val sessionExpiresAtEpochMs: Long = 0L,
    val remainingAccessMs: Long = 0L,
    val serverTimeEpochMs: Long = 0L,
    val isTemporaryTicketSession: Boolean = true,
    val redeemedTicketId: String? = null
)

@JsonClass(generateAdapter = true)
data class CreateBatchRequest(
    val packageId: String,
    val deviceId: String
)

@JsonClass(generateAdapter = true)
data class TicketBatchDto(
    val batchId: String,
    val packageId: String,
    val requiredAds: Int,
    val completedAds: Int,
    val rewardMinutes: Int,
    val status: String,
    val serverTimeEpochMs: Long = 0L
)

@JsonClass(generateAdapter = true)
data class CompleteAdRequest(
    val deviceId: String,
    val adUnitId: String,
    val completionToken: String,
    val hmacSignature: String? = null
)

@JsonClass(generateAdapter = true)
data class IssuedTicketDto(
    val id: String,
    val ticketCode: String,
    val ticketCodeMasked: String,
    val packageId: String,
    val rewardMinutes: Int,
    val status: String,
    val issuedAtEpochMs: Long,
    val expiresAtEpochMs: Long
)

@JsonClass(generateAdapter = true)
data class CompleteAdResponse(
    val batch: TicketBatchDto,
    val issuedTicket: IssuedTicketDto? = null,
    val verifiedVia: String = "CALLBACK_PROOF",
    val serverTimeEpochMs: Long = 0L
)

@JsonClass(generateAdapter = true)
data class RedeemTicketRequest(
    val ticketCode: String,
    val deviceId: String
)

@JsonClass(generateAdapter = true)
data class RedeemTicketResponse(
    val sessionId: String,
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    val username: String,
    val role: String,
    val isActive: Boolean,
    val expiresAtEpochMs: Long,
    val serverTimeEpochMs: Long = 0L,
    val isTemporaryTicketSession: Boolean = true,
    val redeemedTicketId: String,
    val rewardMinutes: Int,
    val issuedSecretKey: String? = null,
    val secretKeyIssuedNow: Boolean = false,
    val hasExistingSecretKey: Boolean = false
)

@JsonClass(generateAdapter = true)
data class TicketSummaryDto(
    val total: Int = 0,
    val available: Int = 0,
    val availableMinutes: Int = 0,
    val redeemed: Int = 0,
    val expired: Int = 0
)

@JsonClass(generateAdapter = true)
data class TicketRecordDto(
    val id: String,
    val ticketCodeMasked: String,
    val packageId: String,
    val rewardMinutes: Int,
    val status: String,
    val issuedAtEpochMs: Long,
    val redeemedAtEpochMs: Long? = null,
    val expiresAtEpochMs: Long
)

@JsonClass(generateAdapter = true)
data class TicketsMeResponse(
    val summary: TicketSummaryDto = TicketSummaryDto(),
    val tickets: List<TicketRecordDto> = emptyList(),
    val serverTimeEpochMs: Long = 0L
)

@JsonClass(generateAdapter = true)
data class EarnTicketRequest(
    val deviceId: String,
    val adUnitId: String,
    val completionToken: String,
    val completed: Boolean = true,
    val adState: String = "COMPLETED",
    val hmacSignature: String? = null
)

@JsonClass(generateAdapter = true)
data class EarnTicketResponse(
    val availableTickets: Int? = null,
    val issuedTicket: IssuedTicketDto,
    val summary: TicketSummaryDto = TicketSummaryDto(),
    val tickets: List<TicketRecordDto> = emptyList(),
    val verifiedVia: String = "CALLBACK_PROOF",
    val serverTimeEpochMs: Long = 0L
)

@JsonClass(generateAdapter = true)
data class RedeemAvailableTicketsRequest(
    val deviceId: String,
    val count: Int? = null
)

@JsonClass(generateAdapter = true)
data class RedeemAvailableTicketsResponse(
    val sessionId: String,
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    val username: String,
    val role: String,
    val isActive: Boolean,
    val expiresAtEpochMs: Long,
    val serverTimeEpochMs: Long = 0L,
    val isTemporaryTicketSession: Boolean = true,
    val redeemedTicketId: String,
    val redeemedTicketIds: List<String> = emptyList(),
    val redeemedCount: Int = 1,
    val rewardMinutes: Int,
    val summary: TicketSummaryDto = TicketSummaryDto(),
    val issuedSecretKey: String? = null,
    val secretKeyIssuedNow: Boolean = false,
    val hasExistingSecretKey: Boolean = false
)

@JsonClass(generateAdapter = true)
data class VersionCheckResponse(
    val versionControlEnabled: Boolean = false,
    val clientVersion: String? = null,
    val allowed: Boolean = true,
    val blocked: Boolean = false,
    val reason: String? = null,
    val latestVersion: String = "1.0.0",
    val minSupportedVersion: String = "1.0.0",
    val updateMessage: String = "A newer version of KangleiSana is required to continue.",
    val downloadUrl: String? = null,
    val serverTimeEpochMs: Long = 0L
)

@JsonClass(generateAdapter = true)
data class VersionPolicyDto(
    val enabled: Boolean = false,
    val latestVersion: String = "1.0.0",
    val minSupportedVersion: String = "1.0.0",
    val updateMessage: String = "A newer version of KangleiSana is required to continue.",
    val downloadUrl: String? = null,
    val updatedAtEpochMs: Long = 0L,
    val updatedBy: String? = null
)

@JsonClass(generateAdapter = true)
data class BlockedVersionDto(
    val version: String,
    val reason: String? = null,
    val blockedAtEpochMs: Long = 0L,
    val blockedBy: String? = null
)

@JsonClass(generateAdapter = true)
data class VersionDistributionDto(
    val appVersion: String,
    val userCount: Int,
    val sessionCount: Int
)

@JsonClass(generateAdapter = true)
data class AdminVersionPolicyResponse(
    val policy: VersionPolicyDto,
    val blockedVersions: List<BlockedVersionDto> = emptyList(),
    val versionDistribution: List<VersionDistributionDto> = emptyList(),
    val serverTimeEpochMs: Long = 0L
)

@JsonClass(generateAdapter = true)
data class UpdateVersionPolicyRequest(
    val enabled: Boolean,
    val latestVersion: String,
    val minSupportedVersion: String,
    val updateMessage: String,
    val downloadUrl: String? = null
)

@JsonClass(generateAdapter = true)
data class BlockVersionRequest(
    val version: String,
    val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class StreamingAnalyticsEventDto(
    val eventType: String,
    val startupMs: Long? = null,
    val rebufferCount: Int? = null,
    val rebufferDurationMs: Long? = null,
    val errorCategory: String? = null,
    val lowDataMode: Boolean = false,
    val storageProject: String? = null,
    val networkType: String? = null,
    val occurredAtEpochMs: Long = 0L
)

@JsonClass(generateAdapter = true)
data class StreamingAnalyticsBatchRequest(
    val events: List<StreamingAnalyticsEventDto>
)

@JsonClass(generateAdapter = true)
data class StreamingAnalyticsIngestResponse(
    val accepted: Int = 0
)

@JsonClass(generateAdapter = true)
data class StreamingErrorCountDto(
    val category: String,
    val count: Int
)

@JsonClass(generateAdapter = true)
data class StreamingAnalyticsSummaryDto(
    val windowHours: Int = 24,
    val totalEvents: Int = 0,
    val startupCount: Int = 0,
    val avgStartupMs: Long = 0L,
    val bufferingEvents: Int = 0,
    val totalRebufferDurationMs: Long = 0L,
    val errorEvents: Int = 0,
    val urlRefreshEvents: Int = 0,
    val recoveryEvents: Int = 0,
    val lowDataModeSharePct: Int = 0,
    val topErrors: List<StreamingErrorCountDto> = emptyList()
)
