package com.kanglei.sana

import android.app.Activity
import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kanglei.sana.ads.AdRewardOutcome
import com.kanglei.sana.ads.UnityAdsManager
import com.kanglei.sana.core.config.DeviceIdStore
import com.kanglei.sana.core.security.EncryptedMediaStorage
import com.kanglei.sana.core.security.KeystoreCryptoManager
import com.kanglei.sana.core.security.SavedPlaybackState
import com.kanglei.sana.core.security.SecurePlaybackStateStore
import com.kanglei.sana.core.security.SessionTokenStore
import com.kanglei.sana.core.security.StoredSession
import com.kanglei.sana.core.security.WrappedKey
import com.kanglei.sana.data.local.KangleiSanaDatabase
import com.kanglei.sana.data.local.SavedVideoEntity
import com.kanglei.sana.data.remote.AdminOverviewResponse
import com.kanglei.sana.data.remote.AdminUserDto
import com.kanglei.sana.data.remote.AuthResponse
import com.kanglei.sana.data.remote.BackendControlsDto
import com.kanglei.sana.data.remote.BgmCloudApiService
import com.kanglei.sana.data.remote.CatalogResponse
import com.kanglei.sana.data.remote.LoginRequest
import com.kanglei.sana.data.remote.OfflineAuthorizeRequest
import com.kanglei.sana.data.remote.OfflineAuthorizeResponse
import com.kanglei.sana.data.remote.RefreshRequest
import com.kanglei.sana.data.remote.RewardVerifyRequest
import com.kanglei.sana.data.remote.RewardVerifyResponse
import com.kanglei.sana.data.remote.SecretCodeRequest
import com.kanglei.sana.data.remote.SessionStatusResponse
import com.kanglei.sana.data.remote.StreamUrlResponse
import com.kanglei.sana.data.remote.UserStatusUpdateRequest
import com.kanglei.sana.data.remote.VideoItemDto
import com.kanglei.sana.data.remote.VisibilityUpdateRequest
import com.kanglei.sana.data.remote.WatchedEntryDto
import com.kanglei.sana.data.remote.WatchedUpdateRequest
import com.kanglei.sana.data.repository.KangleiSanaRepository
import com.kanglei.sana.ui.AppRoute
import com.kanglei.sana.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Response
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MandatoryReauthAndRestoreTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: KangleiSanaDatabase
    private lateinit var crypto: JceTestCryptoManager
    private lateinit var sessionStore: SessionTokenStore
    private lateinit var playbackStore: SecurePlaybackStateStore
    private lateinit var encryptedStorage: EncryptedMediaStorage
    private lateinit var adsManager: UnityAdsManager
    private lateinit var fakeApi: FakeBgmCloudApi
    private lateinit var repo: KangleiSanaRepository

    private class JceTestCryptoManager : KeystoreCryptoManager("test_reauth_alias") {
        private val masterKey = SecretKeySpec(ByteArray(32) { (it + 31).toByte() }, "AES")

        override fun wrapKey(rawDek: ByteArray, associatedData: ByteArray?): WrappedKey {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            if (associatedData != null) cipher.updateAAD(associatedData)
            val encrypted = cipher.doFinal(rawDek)
            return WrappedKey(
                Base64.getEncoder().encodeToString(encrypted),
                Base64.getEncoder().encodeToString(cipher.iv)
            )
        }

        override fun unwrapKey(wrapped: WrappedKey, associatedData: ByteArray?): ByteArray {
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            val iv = Base64.getDecoder().decode(wrapped.ivBase64)
            val ct = Base64.getDecoder().decode(wrapped.ciphertextBase64)
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            if (associatedData != null) cipher.updateAAD(associatedData)
            return cipher.doFinal(ct)
        }
    }

    private class FakeBgmCloudApi : BgmCloudApiService {
        var failNextStreamWith401 = false
        var catalogVideos: List<VideoItemDto> = listOf(
            VideoItemDto(
                id = "vid-10",
                title = "Target Archive Video",
                storageProject = "bgmCloud-02",
                bucketName = "telegram-archive",
                objectKey = "archive/10.mp4",
                durationMs = 600_000L,
                sizeBytes = 5_000_000L,
                width = 1080,
                height = 1920,
                visible = true,
                available = true,
                sha256 = null
            )
        )

        var nextSecretAuthResponse: AuthResponse? = null
        var nextSecretAuthHttpErrorCode: Int? = null
        var nextSecretAuthErrorJson: String = "{\"error\":\"Invalid secret access code.\"}"

        private fun okAuth() = AuthResponse(
            sessionId = "sess-ok",
            accessToken = "token-ok",
            refreshToken = "refresh-ok",
            userId = "user-1",
            username = "viewer",
            role = "USER",
            isActive = true,
            expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L
        )

        override suspend fun login(request: LoginRequest): AuthResponse = okAuth()
        override suspend fun loginWithSecretCode(request: SecretCodeRequest): AuthResponse {
            nextSecretAuthHttpErrorCode?.let { code ->
                nextSecretAuthHttpErrorCode = null
                throw HttpException(
                    Response.error<AuthResponse>(
                        code,
                        nextSecretAuthErrorJson.toResponseBody("application/json".toMediaType())
                    )
                )
            }
            return nextSecretAuthResponse?.also { nextSecretAuthResponse = null } ?: okAuth()
        }
        override suspend fun refreshSession(request: RefreshRequest): AuthResponse = okAuth()
        override suspend fun logout() = Unit

        override suspend fun getSessionStatus(): SessionStatusResponse = SessionStatusResponse(
            sessionId = "sess-ok",
            userId = "user-1",
            username = "viewer",
            role = "USER",
            isActive = true,
            revoked = false,
            expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L,
            controls = defaultControls()
        )

        override suspend fun getControls(): BackendControlsDto = defaultControls()

        override suspend fun getCatalog(query: String?, bucket: String?, page: Int, pageSize: Int): CatalogResponse {
            val filtered = catalogVideos.filter { v ->
                (bucket.isNullOrBlank() || v.storageProject == bucket) &&
                    (query.isNullOrBlank() || v.title.contains(query, ignoreCase = true))
            }
            return CatalogResponse(
                items = filtered,
                totalVerified = filtered.count { it.available },
                totalUnavailable = filtered.count { !it.available },
                page = page,
                pageSize = pageSize
            )
        }

        override suspend fun requestStreamUrl(videoId: String): StreamUrlResponse {
            if (failNextStreamWith401) {
                failNextStreamWith401 = false
                throw HttpException(
                    Response.error<StreamUrlResponse>(
                        401,
                        "{\"error\":\"expired\"}".toResponseBody("application/json".toMediaType())
                    )
                )
            }
            return StreamUrlResponse(
                videoId = videoId,
                signedUrl = "https://storage.test/bgmCloud-02/telegram-archive/10.mp4?X-Amz-Signature=ok",
                storageProject = "bgmCloud-02",
                expiresAtEpochMs = System.currentTimeMillis() + 600_000L,
                contentType = "video/mp4",
                sizeBytes = 5_000_000L
            )
        }

        override suspend fun recordWatched(videoId: String, request: WatchedUpdateRequest) = Unit
        override suspend fun getWatchedHistory(): List<WatchedEntryDto> = emptyList()
        override suspend fun authorizeOfflineSave(videoId: String, request: OfflineAuthorizeRequest): OfflineAuthorizeResponse =
            throw UnsupportedOperationException()
        override suspend fun verifyReward(request: RewardVerifyRequest): RewardVerifyResponse =
            throw UnsupportedOperationException()
        override suspend fun getAdminOverview(): AdminOverviewResponse = throw UnsupportedOperationException()
        override suspend fun updateControls(controls: BackendControlsDto): BackendControlsDto = controls
        override suspend fun updateVideoVisibility(videoId: String, request: VisibilityUpdateRequest): VideoItemDto =
            throw UnsupportedOperationException()
        override suspend fun getAdminUsers(): List<AdminUserDto> = emptyList()
        override suspend fun updateUserStatus(userId: String, request: UserStatusUpdateRequest): AdminUserDto =
            throw UnsupportedOperationException()
        override suspend fun revokeSession(sessionId: String) = Unit

        override suspend fun getPublicConfig(): com.kanglei.sana.data.remote.PublicConfigResponse =
            com.kanglei.sana.data.remote.PublicConfigResponse()

        override suspend fun register(
            request: com.kanglei.sana.data.remote.RegisterRequest
        ): com.kanglei.sana.data.remote.RegisterResponse = throw UnsupportedOperationException()

        override suspend fun createFreeAccessBatch(
            request: com.kanglei.sana.data.remote.CreateBatchRequest
        ): com.kanglei.sana.data.remote.TicketBatchDto = throw UnsupportedOperationException()

        override suspend fun completeFreeAccessAd(
            batchId: String,
            request: com.kanglei.sana.data.remote.CompleteAdRequest
        ): com.kanglei.sana.data.remote.CompleteAdResponse = throw UnsupportedOperationException()

        override suspend fun redeemFreeAccessTicket(
            request: com.kanglei.sana.data.remote.RedeemTicketRequest
        ): com.kanglei.sana.data.remote.RedeemTicketResponse = throw UnsupportedOperationException()

        override suspend fun getMyTickets(deviceId: String): com.kanglei.sana.data.remote.TicketsMeResponse =
            com.kanglei.sana.data.remote.TicketsMeResponse()

        var nextEarnHttpErrorCode: Int? = null
        var nextEarnErrorJson: String = "{\"error\":\"Endpoint not found\",\"code\":\"ENDPOINT_NOT_FOUND\"}"
        var earnAvailableCount: Int = 0

        override suspend fun earnFreeAccessTicket(
            request: com.kanglei.sana.data.remote.EarnTicketRequest
        ): com.kanglei.sana.data.remote.EarnTicketResponse {
            nextEarnHttpErrorCode?.let { code ->
                nextEarnHttpErrorCode = null
                throw HttpException(
                    Response.error<com.kanglei.sana.data.remote.EarnTicketResponse>(
                        code,
                        nextEarnErrorJson.toResponseBody("application/json".toMediaType())
                    )
                )
            }
            earnAvailableCount += 1
            val summary = com.kanglei.sana.data.remote.TicketSummaryDto(
                total = earnAvailableCount,
                available = earnAvailableCount,
                availableMinutes = earnAvailableCount * 5
            )
            return com.kanglei.sana.data.remote.EarnTicketResponse(
                availableTickets = earnAvailableCount,
                issuedTicket = com.kanglei.sana.data.remote.IssuedTicketDto(
                    id = "tix-$earnAvailableCount",
                    ticketCode = "KS-TEST-000$earnAvailableCount",
                    ticketCodeMasked = "KS-****-000$earnAvailableCount",
                    packageId = "PACK_1",
                    rewardMinutes = 5,
                    status = "AVAILABLE",
                    issuedAtEpochMs = System.currentTimeMillis(),
                    expiresAtEpochMs = System.currentTimeMillis() + 86_400_000L
                ),
                summary = summary,
                tickets = emptyList(),
                verifiedVia = "CALLBACK_PROOF",
                serverTimeEpochMs = System.currentTimeMillis()
            )
        }

        var redeemCallCount = 0

        override suspend fun redeemAvailableTickets(
            request: com.kanglei.sana.data.remote.RedeemAvailableTicketsRequest
        ): com.kanglei.sana.data.remote.RedeemAvailableTicketsResponse {
            redeemCallCount += 1
            val now = System.currentTimeMillis()
            val firstTime = redeemCallCount == 1
            val remainingTickets = (earnAvailableCount - 1).coerceAtLeast(0)
            earnAvailableCount = remainingTickets
            return com.kanglei.sana.data.remote.RedeemAvailableTicketsResponse(
                sessionId = "free-sess-$redeemCallCount",
                accessToken = "free-tok-$redeemCallCount",
                refreshToken = "free-ref-$redeemCallCount",
                userId = "guest-user-1",
                username = "guest_abc",
                role = "USER",
                isActive = true,
                expiresAtEpochMs = now + 60_000L * redeemCallCount,
                serverTimeEpochMs = now,
                isTemporaryTicketSession = true,
                redeemedTicketId = "tix-$redeemCallCount",
                redeemedTicketIds = listOf("tix-$redeemCallCount"),
                redeemedCount = 1,
                rewardMinutes = 5,
                summary = com.kanglei.sana.data.remote.TicketSummaryDto(
                    total = remainingTickets,
                    available = remainingTickets,
                    availableMinutes = remainingTickets * 5
                ),
                issuedSecretKey = if (firstTime) "KSK-ABCD-EFGH-IJKL-MNOP-QRST" else null,
                secretKeyIssuedNow = firstTime,
                hasExistingSecretKey = true
            )
        }

        override suspend fun checkVersion(): com.kanglei.sana.data.remote.VersionCheckResponse =
            com.kanglei.sana.data.remote.VersionCheckResponse(allowed = true, blocked = false)

        override suspend fun submitStreamingAnalytics(
            request: com.kanglei.sana.data.remote.StreamingAnalyticsBatchRequest
        ): com.kanglei.sana.data.remote.StreamingAnalyticsIngestResponse =
            com.kanglei.sana.data.remote.StreamingAnalyticsIngestResponse(accepted = request.events.size)

        override suspend fun getAdminStreamingAnalytics(
            windowHours: Int
        ): com.kanglei.sana.data.remote.StreamingAnalyticsSummaryDto =
            com.kanglei.sana.data.remote.StreamingAnalyticsSummaryDto(windowHours = windowHours)

        override suspend fun getAdminVersionPolicy(): com.kanglei.sana.data.remote.AdminVersionPolicyResponse =
            com.kanglei.sana.data.remote.AdminVersionPolicyResponse(
                policy = com.kanglei.sana.data.remote.VersionPolicyDto()
            )

        override suspend fun updateAdminVersionPolicy(
            request: com.kanglei.sana.data.remote.UpdateVersionPolicyRequest
        ): com.kanglei.sana.data.remote.AdminVersionPolicyResponse =
            com.kanglei.sana.data.remote.AdminVersionPolicyResponse(
                policy = com.kanglei.sana.data.remote.VersionPolicyDto(
                    enabled = request.enabled,
                    latestVersion = request.latestVersion,
                    minSupportedVersion = request.minSupportedVersion,
                    updateMessage = request.updateMessage,
                    downloadUrl = request.downloadUrl
                )
            )

        override suspend fun blockVersion(
            request: com.kanglei.sana.data.remote.BlockVersionRequest
        ): com.kanglei.sana.data.remote.AdminVersionPolicyResponse =
            com.kanglei.sana.data.remote.AdminVersionPolicyResponse(
                policy = com.kanglei.sana.data.remote.VersionPolicyDto(),
                blockedVersions = listOf(
                    com.kanglei.sana.data.remote.BlockedVersionDto(
                        version = request.version,
                        reason = request.reason
                    )
                )
            )

        override suspend fun unblockVersion(
            version: String
        ): com.kanglei.sana.data.remote.AdminVersionPolicyResponse =
            com.kanglei.sana.data.remote.AdminVersionPolicyResponse(
                policy = com.kanglei.sana.data.remote.VersionPolicyDto()
            )

        private fun defaultControls() = BackendControlsDto(
            appAccessEnabled = true,
            streamingEnabled = true,
            offlineSaveEnabled = true,
            offlineSaveExpiryHours = 72,
            bannerAdsEnabled = true,
            rewardedAdsEnabled = true,
            requireRewardForOfflineSave = false
        )
    }

    private fun awaitUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("Timed out waiting for async state condition after ${timeoutMs}ms", condition())
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, KangleiSanaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        crypto = JceTestCryptoManager()
        sessionStore = SessionTokenStore(context, crypto)
        playbackStore = SecurePlaybackStateStore(context, crypto)
        encryptedStorage = EncryptedMediaStorage(context, crypto, OkHttpClient())
        adsManager = UnityAdsManager(context)
        fakeApi = FakeBgmCloudApi()
        repo = KangleiSanaRepository(db, sessionStore, encryptedStorage, fakeApi)
        runBlocking {
            sessionStore.clear()
            playbackStore.clear()
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            sessionStore.clear()
            playbackStore.clear()
        }
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun savedPlaybackStateRoundTripsJsonWithoutCredentials() {
        val original = SavedPlaybackState(
            videoId = "vid-10",
            videoTitle = "Target Archive Video",
            storageProject = "bgmCloud-02",
            isOfflineEncrypted = false,
            positionMs = 332_000L,
            wasPlaying = true,
            previousRoute = "FEED",
            routeStack = listOf("HOME", "FEED"),
            feedStartIndex = 0,
            catalogBucket = "bgmCloud-02",
            catalogSearchQuery = "Target",
            catalogScrollIndex = 7,
            catalogScrollOffsetPx = 42,
            shuffleMode = true,
            savedAtEpochMs = 1_700_000_000_000L
        )
        val json = SecurePlaybackStateStore.encodeToJson(original)
        assertFalse(json.contains("token", ignoreCase = true))
        assertFalse(json.contains("password", ignoreCase = true))
        assertFalse(json.contains("secret", ignoreCase = true))
        assertEquals(original, SecurePlaybackStateStore.decodeFromJson(json))
    }

    @Test
    fun freshLaunchRequiresLoginEvenWhenStoredTokenExists() = runBlocking {
        sessionStore.save(
            StoredSession(
                sessionId = "saved-sess",
                accessToken = "saved-token",
                refreshToken = "saved-refresh",
                userId = "user-1",
                username = "viewer",
                role = "USER",
                isActive = true,
                expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L
            )
        )
        val vm = MainViewModel(repo, adsManager, playbackStore)
        awaitUntil { vm.uiState.value.bootChecked }

        assertTrue(vm.uiState.value.bootChecked)
        assertNull("App must NEVER auto-login on fresh launch", vm.uiState.value.session)
        assertNull(vm.uiState.value.activePlayer)
    }

    @Test
    fun homeLockAndReauthRestoresExactTimestampAndPlayingFlag() = runBlocking {
        val vm = MainViewModel(repo, adsManager, playbackStore)
        awaitUntil { vm.uiState.value.bootChecked }

        val adminAuth = AuthResponse(
            sessionId = "sess-admin",
            accessToken = "token-admin",
            refreshToken = "refresh-admin",
            userId = "admin-1",
            username = "admin",
            role = "ADMIN",
            isActive = true,
            expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L
        )
        fakeApi.nextSecretAuthResponse = adminAuth
        vm.loginWithSecretCode("SECRET-CODE")
        awaitUntil { vm.uiState.value.session != null && !vm.uiState.value.catalogLoading }

        vm.setBucketFilter("bgmCloud-02")
        vm.setSearchQuery("Target")
        vm.updateCatalogScrollPosition(index = 4, offsetPx = 128)
        vm.toggleShuffle()
        vm.openFeedAt(0)
        vm.updateLivePlaybackSnapshot(
            videoId = "vid-10",
            title = "Target Archive Video",
            storageProject = "bgmCloud-02",
            isOfflineEncrypted = false,
            positionMs = 332_000L, // 05:32
            wasPlaying = true,
            forcePersist = true
        )
        awaitUntil {
            runBlocking { playbackStore.read()?.positionMs == 332_000L }
        }

        // Press Home / switch app -> immediate lock
        vm.lockForReauthentication(reason = null)
        assertNull(vm.uiState.value.session)
        assertNull(vm.uiState.value.activePlayer)
        assertNull(vm.uiState.value.pendingFeedRestore)
        assertTrue(vm.uiState.value.streamUrlCache.isEmpty())
        awaitUntil {
            runBlocking { sessionStore.read() == null }
        }

        // Re-authenticate as ADMIN -> restores exact video, timestamp, playing=true, filters & scroll
        fakeApi.nextSecretAuthResponse = adminAuth.copy(expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L)
        vm.loginWithSecretCode("SECRET-CODE")
        awaitUntil {
            vm.uiState.value.session != null && vm.uiState.value.pendingFeedRestore != null
        }

        val restored = vm.uiState.value
        assertEquals(AppRoute.FEED, restored.currentRoute)
        assertEquals("bgmCloud-02", restored.selectedBucket)
        assertEquals("Target", restored.searchQuery)
        assertEquals(4, restored.catalogScrollIndex)
        assertEquals(128, restored.catalogScrollOffsetPx)
        assertTrue(restored.shuffleMode)
        val target = restored.pendingFeedRestore
        assertNotNull(target)
        assertEquals("vid-10", target?.videoId)
        assertEquals(332_000L, target?.positionMs)
        assertTrue(target?.wasPlaying == true)
    }

    @Test
    fun pausedVideoStaysPausedAfterReauthAndProcessRestart() = runBlocking {
        val pausedSnapshot = SavedPlaybackState(
            videoId = "vid-10",
            videoTitle = "Target Archive Video",
            storageProject = "bgmCloud-02",
            isOfflineEncrypted = false,
            positionMs = 125_000L,
            wasPlaying = false,
            previousRoute = "FEED",
            routeStack = listOf("HOME", "FEED"),
            feedStartIndex = 0
        )
        playbackStore.save(pausedSnapshot)

        // Simulate process death by constructing a brand-new MainViewModel instance
        val restartedVm = MainViewModel(repo, adsManager, playbackStore)
        awaitUntil { restartedVm.uiState.value.bootChecked }
        assertNull(restartedVm.uiState.value.session)

        restartedVm.loginWithSecretCode("SECRET-CODE")
        awaitUntil {
            restartedVm.uiState.value.session != null && restartedVm.uiState.value.pendingFeedRestore != null
        }

        val target = restartedVm.uiState.value.pendingFeedRestore
        assertNotNull(target)
        assertEquals("vid-10", target?.videoId)
        assertEquals(125_000L, target?.positionMs)
        assertFalse("Paused video must remain paused after restore", target?.wasPlaying ?: true)
    }

    @Test
    fun expiredSession401LocksAppWithoutClearingWatchedHistory() = runBlocking {
        val vm = MainViewModel(repo, adsManager, playbackStore)
        awaitUntil { vm.uiState.value.bootChecked }
        vm.loginWithSecretCode("SECRET-CODE")
        awaitUntil {
            vm.uiState.value.session != null && runBlocking { repo.observeCatalog().first().isNotEmpty() }
        }

        val videoEntity = repo.observeCatalog().first().first()
        vm.markWatched(videoEntity, progressMs = 45_000L, completed = false)
        awaitUntil {
            runBlocking { repo.observeWatched().first().isNotEmpty() }
        }

        fakeApi.failNextStreamWith401 = true
        val ticket = vm.resolveStreamTicket("vid-10", forceRefresh = true)
        assertNull(ticket)
        assertNull(vm.uiState.value.session)
        assertEquals("Session expired or revoked.", vm.uiState.value.authError)

        val historyAfterLock = repo.observeWatched().first()
        assertEquals(1, historyAfterLock.size)
        assertEquals("vid-10", historyAfterLock.first().videoId)
    }

    @Test
    fun deletedVideoRestoresGracefullyToHomeWithBanner() = runBlocking {
        playbackStore.save(
            SavedPlaybackState(
                videoId = "deleted-vid-99",
                videoTitle = "Removed Clip",
                storageProject = "bgmCloud-01",
                isOfflineEncrypted = false,
                positionMs = 99_000L,
                wasPlaying = true,
                previousRoute = "FEED",
                routeStack = listOf("HOME", "FEED")
            )
        )
        val vm = MainViewModel(repo, adsManager, playbackStore)
        awaitUntil { vm.uiState.value.bootChecked }

        vm.loginWithSecretCode("SECRET-CODE")
        awaitUntil {
            vm.uiState.value.session != null && vm.uiState.value.statusBanner != null
        }

        assertEquals(AppRoute.HOME, vm.uiState.value.currentRoute)
        assertNull(vm.uiState.value.pendingFeedRestore)
        assertEquals("Previously watched video is unavailable.", vm.uiState.value.statusBanner)
    }

    @Test
    fun deletedOfflineVideoRestoresGracefullyWithBanner() = runBlocking {
        playbackStore.save(
            SavedPlaybackState(
                videoId = "missing-offline-vid",
                videoTitle = "Deleted Offline Clip",
                storageProject = "bgmCloud-01",
                isOfflineEncrypted = true,
                positionMs = 50_000L,
                wasPlaying = true,
                previousRoute = "SAVED",
                routeStack = listOf("HOME", "SAVED")
            )
        )
        val vm = MainViewModel(repo, adsManager, playbackStore)
        awaitUntil { vm.uiState.value.bootChecked }

        vm.loginWithSecretCode("SECRET-CODE")
        awaitUntil {
            vm.uiState.value.session != null && vm.uiState.value.statusBanner != null
        }

        assertNull(vm.uiState.value.activePlayer)
        assertEquals("Previously watched offline video is no longer available.", vm.uiState.value.statusBanner)
    }

    @Test
    fun existingOfflineVideoRestoresIntoOverlayWithExactPositionAndPlayState() = runBlocking {
        val validOffline = SavedVideoEntity(
            videoId = "offline-vid-1",
            title = "Vault Clip",
            storageProject = "bgmCloud-04",
            durationMs = 300_000L,
            width = 1080,
            height = 1920,
            localFilePath = "/tmp/fake.enc",
            plaintextSizeBytes = 1024L,
            encryptedSizeBytes = 1040L,
            wrappedDekCipherBase64 = "abc",
            wrappedDekIvBase64 = "def",
            baseNonceBase64 = "ghi",
            sha256Hex = "000",
            savedAtEpochMs = System.currentTimeMillis(),
            expiresAtEpochMs = System.currentTimeMillis() + 86_400_000L
        )
        db.savedVideosDao().upsert(validOffline)

        playbackStore.save(
            SavedPlaybackState(
                videoId = "offline-vid-1",
                videoTitle = "Vault Clip",
                storageProject = "bgmCloud-04",
                isOfflineEncrypted = true,
                positionMs = 88_000L,
                wasPlaying = false,
                previousRoute = "SAVED",
                routeStack = listOf("HOME", "SAVED")
            )
        )

        val vm = MainViewModel(repo, adsManager, playbackStore)
        awaitUntil { vm.uiState.value.bootChecked }

        vm.loginWithSecretCode("SECRET-CODE")
        awaitUntil {
            vm.uiState.value.session != null && vm.uiState.value.activePlayer != null
        }

        val active = vm.uiState.value.activePlayer
        assertNotNull(active)
        assertEquals("offline-vid-1", active?.videoId)
        assertTrue(active?.isOfflineEncrypted == true)
        assertEquals(88_000L, active?.initialPositionMs)
        assertFalse(active?.initialPlayWhenReady ?: true)
    }

    @Test
    fun watchFreeAccessAdHidesSdkInitAndHttpErrorsFromFreeUiWhileRecordingDiagnostics() = runBlocking {
        val deviceIdStore = DeviceIdStore(context)
        val configuredRepo = KangleiSanaRepository(
            database = db,
            sessionStore = sessionStore,
            encryptedStorage = encryptedStorage,
            apiService = fakeApi,
            backendConfiguredOverride = true
        )
        val vm = MainViewModel(configuredRepo, adsManager, playbackStore, deviceIdStore = deviceIdStore)
        awaitUntil { vm.uiState.value.bootChecked }

        // 1. Unconfigured/unavailable Unity ads shows simple non-technical message & restores button
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        vm.watchFreeAccessAd(activity)
        awaitUntil { !vm.uiState.value.freeAccessLoading && vm.uiState.value.freeAccessError != null }
        val adErr = vm.uiState.value.freeAccessError.orEmpty()
        assertEquals(UnityAdsManager.GENERIC_AD_UNAVAILABLE_MESSAGE, adErr)
        assertNull(vm.uiState.value.freeAccessDiagnostic)
        assertFalse(adErr.contains("UNITY", ignoreCase = true))
        assertFalse(adErr.contains("SDK", ignoreCase = true))
        assertFalse(adErr.contains("NO_FILL", ignoreCase = true))

        // 2. HTTP 404 from /earn is hidden from FREE UI but recorded in SystemScreen diagnostics
        fakeApi.nextEarnHttpErrorCode = 404
        vm.handleFreeAccessAdOutcome(AdRewardOutcome.VerifiedCompletion("Rewarded_Android", "tok-404"))
        awaitUntil { !vm.uiState.value.freeAccessLoading && vm.uiState.value.freeAccessError != null }
        val earnErr = vm.uiState.value.freeAccessError.orEmpty()
        assertFalse(earnErr.contains("404"))
        assertFalse(earnErr.contains("POST"))
        assertFalse(earnErr.contains("/v1/"))
        assertNull(vm.uiState.value.freeAccessDiagnostic)
        assertEquals("/v1/free-access/tickets/earn", adsManager.diagnostics.value.lastTicketEndpoint)
        assertEquals(404, adsManager.diagnostics.value.lastTicketHttpStatus)
        assertEquals("ENDPOINT_NOT_FOUND", adsManager.diagnostics.value.lastTicketResponse)

        // 3. HTTP 409 DUPLICATE_REWARD_CALLBACK increments duplicate rejection counter safely
        fakeApi.nextEarnHttpErrorCode = 409
        fakeApi.nextEarnErrorJson = "{\"error\":\"Duplicate callback\",\"code\":\"DUPLICATE_REWARD_CALLBACK\"}"
        vm.handleFreeAccessAdOutcome(AdRewardOutcome.VerifiedCompletion("Rewarded_Android", "tok-dup"))
        awaitUntil { !vm.uiState.value.freeAccessLoading && vm.uiState.value.freeAccessError != null }
        assertEquals(409, adsManager.diagnostics.value.lastTicketHttpStatus)
        assertEquals(1, adsManager.diagnostics.value.duplicateCallbackRejectedCount)

        // 4. HTTP 200 issues 1 ticket and updates Saved Tickets count
        vm.handleFreeAccessAdOutcome(AdRewardOutcome.VerifiedCompletion("Rewarded_Android", "tok-ok-1"))
        awaitUntil { !vm.uiState.value.freeAccessLoading && vm.uiState.value.ticketSummary.available == 1 }
        assertNull(vm.uiState.value.freeAccessError)
        assertEquals(200, adsManager.diagnostics.value.lastTicketHttpStatus)
        assertEquals("1 ticket earned (5 minutes). Saved Tickets: 1", vm.uiState.value.freeAccessStatus)
    }

    @Test
    fun freeRedemptionIssuesSecretKeyOnceAndSecretKeyRestoresExactRemainingTime() = runBlocking {
        val deviceIdStore = DeviceIdStore(context)
        val configuredRepo = KangleiSanaRepository(
            database = db,
            sessionStore = sessionStore,
            encryptedStorage = encryptedStorage,
            apiService = fakeApi,
            backendConfiguredOverride = true
        )
        val vm = MainViewModel(configuredRepo, adsManager, playbackStore, deviceIdStore = deviceIdStore)
        awaitUntil { vm.uiState.value.bootChecked }

        // First redemption -> backend returns Secret Key once
        vm.redeemAvailableTickets()
        awaitUntil { vm.uiState.value.session != null }
        assertEquals("KSK-ABCD-EFGH-IJKL-MNOP-QRST", vm.uiState.value.newlyIssuedSecretKey)
        assertTrue(vm.uiState.value.isTemporarySession)

        // Dismiss once user saves key
        vm.dismissNewlyIssuedSecretKey()
        assertNull(vm.uiState.value.newlyIssuedSecretKey)

        // Non-admin user cannot open ADMIN route or set bucket filter
        vm.navigateTo(AppRoute.ADMIN)
        assertEquals(AppRoute.HOME, vm.uiState.value.currentRoute)
        vm.setBucketFilter("bgmCloud-02")
        assertNull(vm.uiState.value.selectedBucket)

        // Second redemption -> existing key preserved, not re-issued
        vm.redeemAvailableTickets()
        awaitUntil { fakeApi.redeemCallCount == 2 && !vm.uiState.value.freeAccessLoading }
        assertNull(vm.uiState.value.newlyIssuedSecretKey)

        // Sign out / restart -> login with FREE Secret Key restores exact remaining countdown
        vm.lockForReauthentication(null)
        assertNull(vm.uiState.value.session)
        assertFalse(vm.uiState.value.isTemporarySession)

        val now = System.currentTimeMillis()
        fakeApi.nextSecretAuthResponse = AuthResponse(
            sessionId = "restored-free-sess",
            accessToken = "restored-free-tok",
            refreshToken = "restored-free-ref",
            userId = "guest-user-1",
            username = "guest_abc",
            role = "USER",
            isActive = true,
            expiresAtEpochMs = now + 45_000L,
            serverTimeEpochMs = now,
            isTemporaryTicketSession = true
        )
        vm.loginWithSecretCode("KSK-ABCD-EFGH-IJKL-MNOP-QRST")
        awaitUntil { vm.uiState.value.session != null }
        assertTrue(vm.uiState.value.isTemporarySession)
        assertTrue(vm.uiState.value.canCreateAccount)
        assertTrue(vm.uiState.value.tempAccessRemainingMs in 40_000L..45_000L)

        // Expired FREE Secret Key (403 FREE_ACCESS_EXPIRED) rejects login with clean message
        vm.lockForReauthentication(null)
        fakeApi.nextSecretAuthHttpErrorCode = 403
        fakeApi.nextSecretAuthErrorJson = "{\"error\":\"FREE access expired\",\"code\":\"FREE_ACCESS_EXPIRED\"}"
        vm.loginWithSecretCode("KSK-ABCD-EFGH-IJKL-MNOP-QRST")
        awaitUntil { !vm.uiState.value.authLoading && vm.uiState.value.authError != null }
        assertNull(vm.uiState.value.session)
        assertEquals(
            "Your temporary FREE access has expired. Watch rewarded ads to earn new tickets.",
            vm.uiState.value.authError
        )
    }
}
