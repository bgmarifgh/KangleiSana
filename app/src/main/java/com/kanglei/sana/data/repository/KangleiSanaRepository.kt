package com.kanglei.sana.data.repository

import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.core.security.EncryptedMediaStorage
import com.kanglei.sana.core.security.EncryptedPlaybackDescriptor
import com.kanglei.sana.core.security.SessionTokenStore
import com.kanglei.sana.core.security.StoredSession
import com.kanglei.sana.data.local.BackendControlsEntity
import com.kanglei.sana.data.local.CachedVideoEntity
import com.kanglei.sana.data.local.KangleiSanaDatabase
import com.kanglei.sana.data.local.SavedVideoEntity
import com.kanglei.sana.data.local.WatchedHistoryEntity
import com.kanglei.sana.data.remote.AdminOverviewResponse
import com.kanglei.sana.data.remote.AdminUserDto
import com.kanglei.sana.data.remote.AdminVersionPolicyResponse
import com.kanglei.sana.data.remote.AuthResponse
import com.kanglei.sana.data.remote.BackendControlsDto
import com.kanglei.sana.data.remote.BgmCloudApiService
import com.kanglei.sana.data.remote.BlockVersionRequest
import com.kanglei.sana.data.remote.CompleteAdRequest
import com.kanglei.sana.data.remote.CompleteAdResponse
import com.kanglei.sana.data.remote.CreateBatchRequest
import com.kanglei.sana.data.remote.EarnTicketRequest
import com.kanglei.sana.data.remote.EarnTicketResponse
import com.kanglei.sana.data.remote.LoginRequest
import com.kanglei.sana.data.remote.OfflineAuthorizeRequest
import com.kanglei.sana.data.remote.PublicConfigResponse
import com.kanglei.sana.data.remote.RedeemAvailableTicketsRequest
import com.kanglei.sana.data.remote.RedeemTicketRequest
import com.kanglei.sana.data.remote.RefreshRequest
import com.kanglei.sana.data.remote.RegisterRequest
import com.kanglei.sana.data.remote.RegisterResponse
import com.kanglei.sana.data.remote.RewardVerifyRequest
import com.kanglei.sana.data.remote.SecretCodeRequest
import com.kanglei.sana.data.remote.StreamingAnalyticsBatchRequest
import com.kanglei.sana.data.remote.StreamingAnalyticsEventDto
import com.kanglei.sana.data.remote.StreamingAnalyticsSummaryDto
import com.kanglei.sana.data.remote.TicketBatchDto
import com.kanglei.sana.data.remote.TicketSummaryDto
import com.kanglei.sana.data.remote.TicketsMeResponse
import com.kanglei.sana.data.remote.UpdateVersionPolicyRequest
import com.kanglei.sana.data.remote.UserStatusUpdateRequest
import com.kanglei.sana.data.remote.VersionCheckResponse
import com.kanglei.sana.data.remote.VisibilityUpdateRequest
import com.kanglei.sana.data.remote.WatchedUpdateRequest
import com.kanglei.sana.player.MediaKind
import com.kanglei.sana.player.MediaTypeDetector
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import retrofit2.HttpException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

enum class VideoStateFlag {
    STREAMING,
    WATCHED,
    SAVED,
    UNAVAILABLE
}

data class VideoModel(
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
    val isWatched: Boolean,
    val watchedProgressMs: Long,
    val isSaved: Boolean,
    val savedExpiresAtEpochMs: Long?
) {
    val aspectRatio: Float
        get() = if (width > 0 && height > 0) width.toFloat() / height.toFloat() else 9f / 16f

    val isLandscape: Boolean
        get() = width > height
}

data class StreamUrlTicket(
    val signedUrl: String,
    val expiresAtEpochMs: Long,
    val storageProject: String,
    val contentType: String? = null,
    val mediaKind: String? = null,
    val sizeBytes: Long? = null
) {
    fun isUsable(nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        if (signedUrl.isBlank()) return false
        // Refresh 60 seconds before backend presigned URL expiration
        return nowEpochMs < (expiresAtEpochMs - 60_000L)
    }
}

data class RedeemedTicketSession(
    val session: StoredSession,
    val serverTimeEpochMs: Long,
    val rewardMinutes: Int,
    val redeemedTicketId: String,
    val redeemedCount: Int = 1,
    val summary: TicketSummaryDto? = null,
    val issuedSecretKey: String? = null,
    val secretKeyIssuedNow: Boolean = false,
    val hasExistingSecretKey: Boolean = false
)

data class ApiDiagnostic(
    val method: String,
    val endpointPath: String,
    val httpStatus: Int? = null,
    val errorCode: String? = null
) {
    fun formatSafe(): String = buildString {
        append(method)
        append(' ')
        append(endpointPath)
        if (httpStatus != null) {
            append(" · HTTP ")
            append(httpStatus)
        }
        if (!errorCode.isNullOrBlank()) {
            append(" · ")
            append(errorCode)
        }
    }
}

data class VersionBlockInfo(
    val currentVersion: String?,
    val latestVersion: String,
    val minSupportedVersion: String,
    val updateMessage: String,
    val downloadUrl: String?,
    val reason: String? = null
)

sealed interface RepoResult<out T> {
    data class Success<T>(val data: T) : RepoResult<T>
    data class Failure(
        val message: String,
        val requiresReauth: Boolean = false,
        val unconfigured: Boolean = false,
        val diagnostic: ApiDiagnostic? = null,
        val versionBlock: VersionBlockInfo? = null
    ) : RepoResult<Nothing>
}

class KangleiSanaRepository(
    private val database: KangleiSanaDatabase,
    private val sessionStore: SessionTokenStore,
    private val encryptedStorage: EncryptedMediaStorage,
    private val apiService: BgmCloudApiService?,
    private val backendConfiguredOverride: Boolean? = null
) {
    private val catalogDao = database.catalogDao()
    private val watchedDao = database.watchedHistoryDao()
    private val savedDao = database.savedVideosDao()
    private val controlsDao = database.controlsDao()
    // In-memory cache keeping Room schema version = 1 intact while classifying extensionless objects accurately
    private val mediaMimeCache = ConcurrentHashMap<String, Pair<String?, String?>>()

    val isBackendConfigured: Boolean
        get() = backendConfiguredOverride ?: (apiService != null && BackendConfig.isBackendConfigured())

    fun getMediaKindFor(video: CachedVideoEntity): MediaKind {
        val meta = mediaMimeCache[video.id]
        return MediaTypeDetector.detectKind(
            objectKey = video.objectKey,
            contentType = meta?.first,
            serverMediaKind = meta?.second
        )
    }

    fun getCachedContentType(videoId: String): String? = mediaMimeCache[videoId]?.first

    fun observeCatalog(bucket: String? = null, query: String = ""): Flow<List<CachedVideoEntity>> =
        catalogDao.observeFiltered(bucket = bucket, query = query.trim())

    fun observeWatched(): Flow<List<WatchedHistoryEntity>> = watchedDao.observeAll()

    fun observeSaved(): Flow<List<SavedVideoEntity>> = savedDao.observeAll()

    fun observeControls(): Flow<BackendControlsEntity> = controlsDao.observe().map { entity ->
        entity ?: BackendControlsEntity(
            appAccessEnabled = true,
            streamingEnabled = true,
            offlineSaveEnabled = true,
            offlineSaveExpiryHours = 72,
            bannerAdsEnabled = true,
            rewardedAdsEnabled = true,
            requireRewardForOfflineSave = false,
            totalVerifiedArchive = 1879,
            totalUnavailableArchive = 1,
            syncedAtEpochMs = 0L
        )
    }

    suspend fun getSavedSession(): StoredSession? {
        val current = sessionStore.read() ?: return null
        if (current.isExpired || !current.isActive) {
            return null
        }
        return current
    }

    suspend fun login(identifier: String, password: String): RepoResult<StoredSession> {
        val api = apiService ?: return unconfiguredFailure()
        if (identifier.isBlank() || password.isBlank()) {
            return RepoResult.Failure("Username and password are required.")
        }
        return executeApiCall {
            val res = api.login(LoginRequest(identifier.trim(), password))
            persistAuth(res)
        }
    }

    suspend fun loginWithSecretCode(code: String): RepoResult<StoredSession> {
        val api = apiService ?: return unconfiguredFailure()
        if (code.isBlank()) {
            return RepoResult.Failure("Access code is required.")
        }
        return executeApiCall {
            val res = api.loginWithSecretCode(SecretCodeRequest(code.trim()))
            persistAuth(res)
        }
    }

    suspend fun validateSession(): RepoResult<StoredSession> {
        val api = apiService ?: return unconfiguredFailure()
        val existing = sessionStore.read()
            ?: return RepoResult.Failure("No active session.", requiresReauth = true)
        return executeApiCall {
            val status = try {
                api.getSessionStatus()
            } catch (e: HttpException) {
                if (e.code() == 401 && existing.refreshToken.isNotBlank()) {
                    val refreshed = api.refreshSession(RefreshRequest(existing.refreshToken))
                    persistAuth(refreshed)
                    api.getSessionStatus()
                } else {
                    throw e
                }
            }
            if (status.revoked || !status.isActive || !status.controls.appAccessEnabled) {
                sessionStore.clear()
                throw RevokedSessionException(
                    when {
                        status.revoked -> "Session revoked by administrator."
                        !status.isActive -> "Account deactivated."
                        else -> "Application access disabled by administrator."
                    }
                )
            }
            saveControlsLocally(status.controls)
            val updated = existing.copy(
                username = status.username,
                role = status.role,
                isActive = status.isActive,
                expiresAtEpochMs = status.expiresAtEpochMs,
                isTemporaryTicketSession = status.isTemporaryTicketSession
            )
            sessionStore.save(updated)
            updated
        }
    }

    suspend fun logout() {
        runCatching { apiService?.logout() }
        sessionStore.clear()
    }

    suspend fun refreshCatalog(
        query: String? = null,
        bucket: String? = null,
        page: Int = 1,
        pageSize: Int = 100
    ): RepoResult<Int> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall {
            val response = api.getCatalog(
                query = query?.takeIf { it.isNotBlank() },
                bucket = bucket?.takeIf { it.isNotBlank() },
                page = page,
                pageSize = pageSize
            )
            val now = System.currentTimeMillis()
            val entities = response.items.map { item ->
                if (!item.contentType.isNullOrBlank() || !item.mediaKind.isNullOrBlank()) {
                    mediaMimeCache[item.id] = item.contentType to item.mediaKind
                }
                CachedVideoEntity(
                    id = item.id,
                    title = item.title,
                    storageProject = item.storageProject,
                    bucketName = item.bucketName,
                    objectKey = item.objectKey,
                    durationMs = item.durationMs,
                    sizeBytes = item.sizeBytes,
                    width = item.width,
                    height = item.height,
                    visible = item.visible,
                    available = item.available,
                    sha256 = item.sha256,
                    updatedAtEpochMs = now
                )
            }
            if (page == 1 && query.isNullOrBlank() && bucket.isNullOrBlank()) {
                catalogDao.clear()
            }
            catalogDao.upsertAll(entities)

            val controls = api.getControls()
            saveControlsLocally(controls, response.totalVerified, response.totalUnavailable)
            entities.size
        }
    }

    suspend fun requestStreamTicket(videoId: String): RepoResult<StreamUrlTicket> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall {
            val res = api.requestStreamUrl(videoId)
            if (!res.contentType.isNullOrBlank() || !res.mediaKind.isNullOrBlank()) {
                mediaMimeCache[videoId] = res.contentType to res.mediaKind
            }
            StreamUrlTicket(
                signedUrl = res.signedUrl,
                expiresAtEpochMs = res.expiresAtEpochMs,
                storageProject = res.storageProject,
                contentType = res.contentType,
                mediaKind = res.mediaKind,
                sizeBytes = res.sizeBytes
            )
        }
    }

    suspend fun requestStreamUrl(videoId: String): RepoResult<String> {
        return when (val ticket = requestStreamTicket(videoId)) {
            is RepoResult.Success -> RepoResult.Success(ticket.data.signedUrl)
            is RepoResult.Failure -> ticket
        }
    }

    suspend fun getSavedVideoById(videoId: String): SavedVideoEntity? = savedDao.getById(videoId)

    /**
     * Marks a video as WATCHED strictly separately from SAVED offline downloads.
     */
    suspend fun recordWatched(
        video: CachedVideoEntity,
        progressMs: Long,
        completed: Boolean
    ) {
        val existing = watchedDao.getById(video.id)
        val entry = WatchedHistoryEntity(
            videoId = video.id,
            title = video.title,
            storageProject = video.storageProject,
            durationMs = video.durationMs,
            progressMs = maxOf(progressMs, existing?.progressMs ?: 0L),
            watchCount = (existing?.watchCount ?: 0) + if (existing == null || completed) 1 else 0,
            completed = completed || (existing?.completed == true),
            lastWatchedAtEpochMs = System.currentTimeMillis(),
            syncedToBackend = false
        )
        watchedDao.upsert(entry)

        val api = apiService ?: return
        runCatching {
            api.recordWatched(video.id, WatchedUpdateRequest(progressMs, completed))
            watchedDao.upsert(entry.copy(syncedToBackend = true))
        }
    }

    suspend fun clearWatchedHistory() {
        watchedDao.clearAll()
    }

    /**
     * EXPLICIT Save action only.
     * Authorizes offline save with backend, downloads stream, encrypts chunk-by-chunk with
     * AES-256-GCM + Android Keystore envelope key inside private app storage.
     */
    suspend fun saveVideoOffline(
        video: CachedVideoEntity,
        rewardVerificationToken: String? = null,
        onProgress: (Float) -> Unit
    ): RepoResult<SavedVideoEntity> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall {
            val auth = api.authorizeOfflineSave(
                videoId = video.id,
                request = OfflineAuthorizeRequest(rewardVerificationToken = rewardVerificationToken)
            )
            val result = encryptedStorage.downloadAndEncrypt(
                videoId = video.id,
                signedUrl = auth.signedDownloadUrl,
                onProgress = onProgress
            )
            val entity = SavedVideoEntity(
                videoId = video.id,
                title = video.title,
                storageProject = auth.storageProject,
                durationMs = video.durationMs,
                width = video.width,
                height = video.height,
                localFilePath = result.localFilePath,
                plaintextSizeBytes = result.plaintextSizeBytes,
                encryptedSizeBytes = result.encryptedSizeBytes,
                wrappedDekCipherBase64 = result.wrappedDekCipherBase64,
                wrappedDekIvBase64 = result.wrappedDekIvBase64,
                baseNonceBase64 = result.baseNonceBase64,
                sha256Hex = result.sha256Hex,
                savedAtEpochMs = System.currentTimeMillis(),
                expiresAtEpochMs = auth.expiresAtEpochMs
            )
            savedDao.upsert(entity)
            entity
        }
    }

    suspend fun deleteSavedVideo(videoId: String) {
        val existing = savedDao.getById(videoId) ?: return
        encryptedStorage.deleteEncryptedFile(existing.localFilePath)
        savedDao.deleteById(videoId)
    }

    suspend fun purgeExpiredOfflineVideos(): Int {
        val expired = savedDao.getExpired(System.currentTimeMillis())
        expired.forEach { entry ->
            encryptedStorage.deleteEncryptedFile(entry.localFilePath)
            savedDao.deleteById(entry.videoId)
        }
        return expired.size
    }

    fun getEncryptedDescriptorBlocking(videoId: String): EncryptedPlaybackDescriptor? {
        val entry = savedDao.getByIdBlocking(videoId) ?: return null
        return EncryptedPlaybackDescriptor(
            videoId = entry.videoId,
            localFilePath = entry.localFilePath,
            wrappedDekCipherBase64 = entry.wrappedDekCipherBase64,
            wrappedDekIvBase64 = entry.wrappedDekIvBase64,
            baseNonceBase64 = entry.baseNonceBase64,
            expiresAtEpochMs = entry.expiresAtEpochMs
        )
    }

    suspend fun verifyRewardedAd(adUnitId: String, completionToken: String): RepoResult<String> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall {
            val res = api.verifyReward(RewardVerifyRequest(adUnitId, completionToken))
            if (!res.verified || res.rewardVerificationToken.isNullOrBlank()) {
                throw IllegalStateException("Reward verification rejected by backend.")
            }
            res.rewardVerificationToken
        }
    }

    suspend fun fetchAdminOverview(): RepoResult<AdminOverviewResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall {
            val overview = api.getAdminOverview()
            saveControlsLocally(overview.controls, overview.totalVerified, overview.totalUnavailable)
            overview
        }
    }

    suspend fun updateAdminControls(controls: BackendControlsDto): RepoResult<BackendControlsDto> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall {
            val updated = api.updateControls(controls)
            saveControlsLocally(updated)
            updated
        }
    }

    suspend fun setVideoVisibility(videoId: String, visible: Boolean): RepoResult<Unit> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall {
            api.updateVideoVisibility(videoId, VisibilityUpdateRequest(visible))
            catalogDao.updateVisibility(videoId, visible)
        }
    }

    suspend fun fetchAdminUsers(): RepoResult<List<AdminUserDto>> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall { api.getAdminUsers() }
    }

    suspend fun setUserActive(userId: String, isActive: Boolean): RepoResult<AdminUserDto> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall { api.updateUserStatus(userId, UserStatusUpdateRequest(isActive)) }
    }

    suspend fun revokeSession(sessionId: String): RepoResult<Unit> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall { api.revokeSession(sessionId) }
    }

    suspend fun fetchPublicConfig(): RepoResult<PublicConfigResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall { api.getPublicConfig() }
    }

    suspend fun registerAccount(username: String, email: String, password: String): RepoResult<RegisterResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall {
            api.register(RegisterRequest(username.trim(), email.trim(), password))
        }
    }

    suspend fun createFreeAccessBatch(packageId: String, deviceId: String): RepoResult<TicketBatchDto> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall {
            api.createFreeAccessBatch(CreateBatchRequest(packageId = packageId, deviceId = deviceId))
        }
    }

    suspend fun completeFreeAccessAd(
        batchId: String,
        deviceId: String,
        adUnitId: String,
        completionToken: String
    ): RepoResult<CompleteAdResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall {
            api.completeFreeAccessAd(
                batchId = batchId,
                request = CompleteAdRequest(
                    deviceId = deviceId,
                    adUnitId = adUnitId,
                    completionToken = completionToken
                )
            )
        }
    }

    suspend fun earnFreeAccessTicket(
        deviceId: String,
        adUnitId: String,
        completionToken: String
    ): RepoResult<EarnTicketResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall(defaultMethod = "POST", defaultPath = "/v1/free-access/tickets/earn") {
            api.earnFreeAccessTicket(
                EarnTicketRequest(
                    deviceId = deviceId,
                    adUnitId = adUnitId,
                    completionToken = completionToken,
                    completed = true,
                    adState = "COMPLETED"
                )
            )
        }
    }

    suspend fun redeemAvailableTickets(
        deviceId: String,
        count: Int? = null
    ): RepoResult<RedeemedTicketSession> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall(defaultMethod = "POST", defaultPath = "/v1/free-access/tickets/redeem-available") {
            val res = api.redeemAvailableTickets(
                RedeemAvailableTicketsRequest(deviceId = deviceId, count = count)
            )
            val session = StoredSession(
                sessionId = res.sessionId,
                accessToken = res.accessToken,
                refreshToken = res.refreshToken,
                userId = res.userId,
                username = res.username,
                role = res.role,
                isActive = res.isActive,
                expiresAtEpochMs = res.expiresAtEpochMs,
                isTemporaryTicketSession = res.isTemporaryTicketSession,
                serverTimeEpochMs = res.serverTimeEpochMs
            )
            sessionStore.save(session)
            RedeemedTicketSession(
                session = session,
                serverTimeEpochMs = if (res.serverTimeEpochMs > 0L) res.serverTimeEpochMs else System.currentTimeMillis(),
                rewardMinutes = res.rewardMinutes,
                redeemedTicketId = res.redeemedTicketId,
                redeemedCount = res.redeemedCount,
                summary = res.summary,
                issuedSecretKey = res.issuedSecretKey,
                secretKeyIssuedNow = res.secretKeyIssuedNow,
                hasExistingSecretKey = res.hasExistingSecretKey
            )
        }
    }

    suspend fun redeemAccessTicket(ticketCode: String, deviceId: String): RepoResult<RedeemedTicketSession> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall(defaultMethod = "POST", defaultPath = "/v1/free-access/tickets/redeem") {
            val res = api.redeemFreeAccessTicket(
                RedeemTicketRequest(ticketCode = ticketCode.trim().uppercase(), deviceId = deviceId)
            )
            val session = StoredSession(
                sessionId = res.sessionId,
                accessToken = res.accessToken,
                refreshToken = res.refreshToken,
                userId = res.userId,
                username = res.username,
                role = res.role,
                isActive = res.isActive,
                expiresAtEpochMs = res.expiresAtEpochMs,
                isTemporaryTicketSession = res.isTemporaryTicketSession,
                serverTimeEpochMs = res.serverTimeEpochMs
            )
            sessionStore.save(session)
            RedeemedTicketSession(
                session = session,
                serverTimeEpochMs = if (res.serverTimeEpochMs > 0L) res.serverTimeEpochMs else System.currentTimeMillis(),
                rewardMinutes = res.rewardMinutes,
                redeemedTicketId = res.redeemedTicketId,
                issuedSecretKey = res.issuedSecretKey,
                secretKeyIssuedNow = res.secretKeyIssuedNow,
                hasExistingSecretKey = res.hasExistingSecretKey
            )
        }
    }

    suspend fun fetchMyTickets(deviceId: String): RepoResult<TicketsMeResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall(defaultMethod = "GET", defaultPath = "/v1/tickets/me") {
            api.getMyTickets(deviceId = deviceId)
        }
    }

    suspend fun checkAppVersion(): RepoResult<VersionCheckResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall(defaultMethod = "GET", defaultPath = "/v1/version/check") {
            api.checkVersion()
        }
    }

    suspend fun submitStreamingAnalytics(events: List<StreamingAnalyticsEventDto>): RepoResult<Int> {
        val api = apiService ?: return unconfiguredFailure()
        if (events.isEmpty()) return RepoResult.Success(0)
        return executeApiCall(defaultMethod = "POST", defaultPath = "/v1/analytics/streaming") {
            api.submitStreamingAnalytics(StreamingAnalyticsBatchRequest(events)).accepted
        }
    }

    suspend fun fetchAdminStreamingAnalytics(windowHours: Int = 24): RepoResult<StreamingAnalyticsSummaryDto> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall(defaultMethod = "GET", defaultPath = "/v1/admin/analytics/streaming") {
            api.getAdminStreamingAnalytics(windowHours = windowHours)
        }
    }

    suspend fun fetchAdminVersionPolicy(): RepoResult<AdminVersionPolicyResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall(defaultMethod = "GET", defaultPath = "/v1/admin/version-policy") {
            api.getAdminVersionPolicy()
        }
    }

    suspend fun updateAdminVersionPolicy(request: UpdateVersionPolicyRequest): RepoResult<AdminVersionPolicyResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall(defaultMethod = "PUT", defaultPath = "/v1/admin/version-policy") {
            api.updateAdminVersionPolicy(request)
        }
    }

    suspend fun blockAppVersion(version: String, reason: String? = null): RepoResult<AdminVersionPolicyResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall(defaultMethod = "POST", defaultPath = "/v1/admin/version-policy/blocked") {
            api.blockVersion(BlockVersionRequest(version = version.trim(), reason = reason?.trim()?.takeIf { it.isNotEmpty() }))
        }
    }

    suspend fun unblockAppVersion(version: String): RepoResult<AdminVersionPolicyResponse> {
        val api = apiService ?: return unconfiguredFailure()
        return executeApiCall(defaultMethod = "DELETE", defaultPath = "/v1/admin/version-policy/blocked/$version") {
            api.unblockVersion(version.trim())
        }
    }

    private suspend fun persistAuth(res: AuthResponse): StoredSession {
        val session = StoredSession(
            sessionId = res.sessionId,
            accessToken = res.accessToken,
            refreshToken = res.refreshToken,
            userId = res.userId,
            username = res.username,
            role = res.role,
            isActive = res.isActive,
            expiresAtEpochMs = res.expiresAtEpochMs,
            isTemporaryTicketSession = res.isTemporaryTicketSession,
            serverTimeEpochMs = res.serverTimeEpochMs
        )
        sessionStore.save(session)
        return session
    }

    private suspend fun saveControlsLocally(
        dto: BackendControlsDto,
        totalVerified: Int = 1879,
        totalUnavailable: Int = 1
    ) {
        controlsDao.upsert(
            BackendControlsEntity(
                appAccessEnabled = dto.appAccessEnabled,
                streamingEnabled = dto.streamingEnabled,
                offlineSaveEnabled = dto.offlineSaveEnabled,
                offlineSaveExpiryHours = dto.offlineSaveExpiryHours,
                bannerAdsEnabled = dto.bannerAdsEnabled,
                rewardedAdsEnabled = dto.rewardedAdsEnabled,
                requireRewardForOfflineSave = dto.requireRewardForOfflineSave,
                totalVerifiedArchive = totalVerified,
                totalUnavailableArchive = totalUnavailable,
                syncedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    private fun unconfiguredFailure(): RepoResult.Failure = RepoResult.Failure(
        message = "Service is currently unavailable. Please try again later.",
        unconfigured = true
    )

    private suspend fun <T> executeApiCall(
        defaultMethod: String = "REQUEST",
        defaultPath: String = "/",
        block: suspend () -> T
    ): RepoResult<T> {
        return try {
            RepoResult.Success(block())
        } catch (e: RevokedSessionException) {
            RepoResult.Failure(e.message ?: "Access revoked.", requiresReauth = true)
        } catch (e: HttpException) {
            val raw = runCatching { e.response()?.errorBody()?.string().orEmpty() }.getOrDefault("")
            val json = runCatching { JSONObject(raw) }.getOrNull()
            val backendMsg = json?.optString("error")?.takeIf { it.isNotBlank() }
            val errorCode = json?.optString("code")?.takeIf { it.isNotBlank() } ?: "HTTP_${e.code()}"
            val method = e.response()?.raw()?.request?.method ?: defaultMethod
            // Encoded path strictly excludes host, credentials, headers, and query strings
            val rawPath = e.response()?.raw()?.request?.url?.encodedPath
            val path = rawPath?.takeIf { it.isNotBlank() && (it != "/" || defaultPath == "/") } ?: defaultPath
            val diag = ApiDiagnostic(
                method = method,
                endpointPath = path,
                httpStatus = e.code(),
                errorCode = errorCode
            )
            when (e.code()) {
                401 -> {
                    sessionStore.clear()
                    RepoResult.Failure("Session expired or revoked.", requiresReauth = true, diagnostic = diag)
                }
                403 -> {
                    val friendly403 = when (errorCode) {
                        "FREE_ACCESS_EXPIRED" -> "Your temporary FREE access has expired. Watch rewarded ads to earn new tickets."
                        "ADMIN_REQUIRED" -> "Admin authorization required."
                        else -> backendMsg ?: "Access denied."
                    }
                    RepoResult.Failure(friendly403, diagnostic = diag)
                }
                404 -> RepoResult.Failure(backendMsg ?: "Requested item is unavailable.", diagnostic = diag)
                409 -> RepoResult.Failure(backendMsg ?: "Request could not be completed.", diagnostic = diag)
                410 -> RepoResult.Failure(backendMsg ?: "Requested ticket has expired.", diagnostic = diag)
                423 -> RepoResult.Failure(backendMsg ?: "Feature disabled by administrator.", diagnostic = diag)
                426 -> {
                    val block = VersionBlockInfo(
                        currentVersion = json?.optString("clientVersion")?.takeIf { it.isNotBlank() },
                        latestVersion = json?.optString("latestVersion")?.takeIf { it.isNotBlank() } ?: "1.0.0",
                        minSupportedVersion = json?.optString("minSupportedVersion")?.takeIf { it.isNotBlank() } ?: "1.0.0",
                        updateMessage = json?.optString("updateMessage")?.takeIf { it.isNotBlank() }
                            ?: backendMsg
                            ?: "A newer version of KangleiSana is required to continue.",
                        downloadUrl = json?.optString("downloadUrl")?.takeIf { it.startsWith("https://") },
                        reason = json?.optString("reason")?.takeIf { it.isNotBlank() }
                    )
                    RepoResult.Failure(
                        message = block.updateMessage,
                        diagnostic = diag,
                        versionBlock = block
                    )
                }
                else -> RepoResult.Failure(backendMsg ?: "Service temporarily unavailable. Please try again.", diagnostic = diag)
            }
        } catch (e: IOException) {
            RepoResult.Failure(
                message = "Unable to connect. Please check your internet connection and try again.",
                diagnostic = ApiDiagnostic(method = defaultMethod, endpointPath = defaultPath, errorCode = "NETWORK_ERROR")
            )
        } catch (t: Throwable) {
            RepoResult.Failure(
                message = t.message ?: "Unexpected error.",
                diagnostic = ApiDiagnostic(method = defaultMethod, endpointPath = defaultPath, errorCode = "CLIENT_ERROR")
            )
        }
    }

    private class RevokedSessionException(message: String) : Exception(message)
}
