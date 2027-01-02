package com.kanglei.sana

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import com.kanglei.sana.ads.UnityAdsManager
import com.kanglei.sana.core.config.HomePreferencesStore
import com.kanglei.sana.core.security.EncryptedMediaStorage
import com.kanglei.sana.core.security.KeystoreCryptoManager
import com.kanglei.sana.core.security.SessionTokenStore
import com.kanglei.sana.core.security.StoredSession
import androidx.room.Room
import com.kanglei.sana.core.security.WrappedKey
import com.kanglei.sana.data.local.KangleiSanaDatabase
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import com.kanglei.sana.data.remote.AdminOverviewResponse
import com.kanglei.sana.data.remote.AdminUserDto
import com.kanglei.sana.data.remote.AdminVersionPolicyResponse
import com.kanglei.sana.data.remote.AuthResponse
import com.kanglei.sana.data.remote.BackendControlsDto
import com.kanglei.sana.data.remote.BgmCloudApiService
import com.kanglei.sana.data.remote.BlockVersionRequest
import com.kanglei.sana.data.remote.CatalogResponse
import com.kanglei.sana.data.remote.CompleteAdRequest
import com.kanglei.sana.data.remote.CompleteAdResponse
import com.kanglei.sana.data.remote.CreateBatchRequest
import com.kanglei.sana.data.remote.EarnTicketRequest
import com.kanglei.sana.data.remote.EarnTicketResponse
import com.kanglei.sana.data.remote.LoginRequest
import com.kanglei.sana.data.remote.OfflineAuthorizeRequest
import com.kanglei.sana.data.remote.OfflineAuthorizeResponse
import com.kanglei.sana.data.remote.PublicConfigResponse
import com.kanglei.sana.data.remote.RedeemAvailableTicketsRequest
import com.kanglei.sana.data.remote.RedeemAvailableTicketsResponse
import com.kanglei.sana.data.remote.RedeemTicketRequest
import com.kanglei.sana.data.remote.RedeemTicketResponse
import com.kanglei.sana.data.remote.RefreshRequest
import com.kanglei.sana.data.remote.RegisterRequest
import com.kanglei.sana.data.remote.RegisterResponse
import com.kanglei.sana.data.remote.RewardVerifyRequest
import com.kanglei.sana.data.remote.RewardVerifyResponse
import com.kanglei.sana.data.remote.SecretCodeRequest
import com.kanglei.sana.data.remote.SessionStatusResponse
import com.kanglei.sana.data.remote.StreamUrlResponse
import com.kanglei.sana.data.remote.StreamingAnalyticsBatchRequest
import com.kanglei.sana.data.remote.StreamingAnalyticsIngestResponse
import com.kanglei.sana.data.remote.StreamingAnalyticsSummaryDto
import com.kanglei.sana.data.remote.TicketBatchDto
import com.kanglei.sana.data.remote.TicketsMeResponse
import com.kanglei.sana.data.remote.UpdateVersionPolicyRequest
import com.kanglei.sana.data.remote.UserStatusUpdateRequest
import com.kanglei.sana.data.remote.VersionCheckResponse
import com.kanglei.sana.data.remote.VersionPolicyDto
import com.kanglei.sana.data.remote.VisibilityUpdateRequest
import com.kanglei.sana.data.remote.WatchedEntryDto
import com.kanglei.sana.data.remote.WatchedUpdateRequest
import com.kanglei.sana.data.repository.KangleiSanaRepository
import com.kanglei.sana.player.PlayerBufferProfile
import com.kanglei.sana.player.RetryBackoffPolicy
import com.kanglei.sana.player.ThumbnailRetryPolicy
import com.kanglei.sana.player.VideoCacheManager
import com.kanglei.sana.ui.MainViewModel
import com.kanglei.sana.ui.screens.PlayerControlsPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StreamingAndVersionPolicyTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context

    private fun awaitUntil(timeoutMs: Long = 5_000L, failureMsg: () -> String = { "Timed out waiting for condition" }, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue(failureMsg(), condition())
    }

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext<Application>()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun retryBackoffPolicyCapsDelayAndAttempts() {
        assertFalse(RetryBackoffPolicy.canRetry(0))
        assertTrue(RetryBackoffPolicy.canRetry(1))
        assertTrue(RetryBackoffPolicy.canRetry(RetryBackoffPolicy.DEFAULT_MAX_RETRIES))
        assertFalse(RetryBackoffPolicy.canRetry(RetryBackoffPolicy.DEFAULT_MAX_RETRIES + 1))

        val d0 = RetryBackoffPolicy.nextDelayMs(0)
        val d1 = RetryBackoffPolicy.nextDelayMs(1)
        val d2 = RetryBackoffPolicy.nextDelayMs(2)
        val d10 = RetryBackoffPolicy.nextDelayMs(10)
        assertTrue(d1 >= d0)
        assertTrue(d2 >= d1)
        assertEquals(RetryBackoffPolicy.MAX_DELAY_MS, d10)
    }

    @Test
    fun thumbnailRetryPolicyRespectsCooldownAndMaxFailures() {
        val now = 1_000_000L
        assertFalse(ThumbnailRetryPolicy.shouldSkip(0, now, now))
        assertTrue(ThumbnailRetryPolicy.shouldSkip(1, now, now + 5_000L))
        assertFalse(ThumbnailRetryPolicy.shouldSkip(1, now, now + 16_000L))
        assertTrue(ThumbnailRetryPolicy.shouldSkip(3, now, now + 65_000L))
        assertFalse(ThumbnailRetryPolicy.shouldSkip(3, now, now + 125_000L))
    }

    @Test
    fun cacheLimitSanitizerEnforcesAllowedValues() {
        assertEquals(100, HomePreferencesStore.sanitizeCacheLimitMb(100))
        assertEquals(250, HomePreferencesStore.sanitizeCacheLimitMb(250))
        assertEquals(500, HomePreferencesStore.sanitizeCacheLimitMb(500))
        assertEquals(1024, HomePreferencesStore.sanitizeCacheLimitMb(1024))
        assertEquals(1024, HomePreferencesStore.sanitizeCacheLimitMb(999))
        assertEquals(100, HomePreferencesStore.sanitizeCacheLimitMb(-10))
        assertEquals(HomePreferencesStore.DEFAULT_VIDEO_CACHE_LIMIT_MB, HomePreferencesStore.sanitizeCacheLimitMb(null))
    }

    @Test
    fun stableCacheKeyIgnoresSignedUrlRotations() {
        val keyA = VideoCacheManager.stableCacheKeyFor("vid-42")
        val keyB = VideoCacheManager.stableCacheKeyFor("vid-42")
        assertEquals("vid:vid-42", keyA)
        assertEquals(keyA, keyB)
    }

    @Test
    fun playerBufferProfileDiffersForLowDataMode() {
        val std = PlayerBufferProfile.forLowDataMode(false)
        val low = PlayerBufferProfile.forLowDataMode(true)
        assertTrue(std.bufferForPlaybackMs < low.bufferForPlaybackMs)
        assertTrue(low.maxBufferMs < std.maxBufferMs)
        assertTrue(low.targetBufferBytes < std.targetBufferBytes)
    }

    @Test
    fun playerControlsPolicyAutoHideAndLockRules() {
        assertTrue(PlayerControlsPolicy.shouldAutoHide(controlsVisible = true, isPlaying = true, hasError = false, isLocked = false))
        assertFalse(PlayerControlsPolicy.shouldAutoHide(controlsVisible = true, isPlaying = false, hasError = false, isLocked = false))
        assertFalse(PlayerControlsPolicy.shouldAutoHide(controlsVisible = true, isPlaying = true, hasError = true, isLocked = false))
        assertFalse(PlayerControlsPolicy.shouldAutoHide(controlsVisible = true, isPlaying = true, hasError = false, isLocked = true))
        assertFalse(PlayerControlsPolicy.shouldAllowSeek(isLocked = true, durationMs = 60_000L))
        assertTrue(PlayerControlsPolicy.shouldAllowSeek(isLocked = false, durationMs = 60_000L))
        assertFalse(PlayerControlsPolicy.shouldAllowPagerScroll(isLocked = true, zoomScale = 1f))
        assertTrue(PlayerControlsPolicy.shouldAllowPagerScroll(isLocked = false, zoomScale = 1f))
        assertFalse(PlayerControlsPolicy.shouldAllowPagerScroll(isLocked = false, zoomScale = 2.0f))
    }

    @Test
    fun versionBlockGatingBlocksNonAdminAllowsAdminAndFailsSafeOnOutage() = runTest {
        val fakeApi = VersionFakeApi()
        val crypto = object : KeystoreCryptoManager("test_version_alias") {
            private val masterKey = SecretKeySpec(ByteArray(32) { (it + 19).toByte() }, "AES")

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
        val db = Room.inMemoryDatabaseBuilder(context, KangleiSanaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val sessionStore = SessionTokenStore(context, crypto)
        val repo = KangleiSanaRepository(
            database = db,
            sessionStore = sessionStore,
            encryptedStorage = EncryptedMediaStorage(context, crypto, OkHttpClient()),
            apiService = fakeApi,
            backendConfiguredOverride = true
        )
        val vm = MainViewModel(
            repository = repo,
            adsManager = UnityAdsManager(context),
            homePreferencesStore = HomePreferencesStore(context)
        )
        try {
            awaitUntil { vm.uiState.value.bootChecked }
            assertNull(vm.uiState.value.versionBlock)

            // Backend outage fails safely (does not block users)
            fakeApi.throwNetworkOnCheck = true
            vm.checkAppVersion(manual = true)
            awaitUntil { !vm.uiState.value.versionCheckLoading }
            assertNull(vm.uiState.value.versionBlock)

            // Blocked version sets UpdateRequired state for non-admin
            fakeApi.nextVersionCheck = VersionCheckResponse(
                versionControlEnabled = true,
                clientVersion = "1.0.0",
                allowed = false,
                blocked = true,
                reason = "BELOW_MIN_SUPPORTED",
                latestVersion = "2.0.0",
                minSupportedVersion = "1.5.0",
                updateMessage = "Please upgrade to v2.0.0.",
                downloadUrl = "https://updates.example.com/kangleisana.apk"
            )
            vm.checkAppVersion(manual = true)
            awaitUntil { vm.uiState.value.versionBlock != null }
            assertEquals("2.0.0", vm.uiState.value.versionBlock?.latestVersion)
            assertEquals("https://updates.example.com/kangleisana.apk", vm.uiState.value.versionBlock?.downloadUrl)

            // Admin login clears version block & bypasses checks
            fakeApi.nextLoginResponse = AuthResponse(
                sessionId = "adm-1",
                accessToken = "tok-adm",
                refreshToken = "ref-adm",
                userId = "u-adm",
                username = "admin",
                role = "ADMIN",
                isActive = true,
                expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L
            )
            vm.loginWithCredentials("admin", "password123")
            awaitUntil(failureMsg = { "Admin login did not complete; authError=${vm.uiState.value.authError}, authLoading=${vm.uiState.value.authLoading}, session=${vm.uiState.value.session}" }) {
                vm.uiState.value.session?.isAdmin == true
            }
            assertNull(vm.uiState.value.versionBlock)

            vm.checkAppVersion(manual = true)
            awaitUntil { !vm.uiState.value.versionCheckLoading }
            assertNull(vm.uiState.value.versionBlock)

            // Non-admin mid-session HTTP 426 APP_VERSION_BLOCKED locks immediately
            vm.signOut()
            awaitUntil { vm.uiState.value.session == null }
            fakeApi.nextVersionCheck = VersionCheckResponse(allowed = true, blocked = false)
            fakeApi.nextLoginResponse = AuthResponse(
                sessionId = "usr-1",
                accessToken = "tok-usr",
                refreshToken = "ref-usr",
                userId = "u-1",
                username = "viewer",
                role = "USER",
                isActive = true,
                expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L
            )
            vm.loginWithCredentials("viewer", "password123")
            awaitUntil(failureMsg = { "Viewer login failed; authError=${vm.uiState.value.authError}" }) {
                vm.uiState.value.session?.username == "viewer"
            }
            fakeApi.nextStream426 = true
            val ticket = vm.resolveStreamTicket("vid-1", forceRefresh = true)
            assertNull(ticket)
            assertNotNull(vm.uiState.value.versionBlock)
            assertEquals("1.8.0", vm.uiState.value.versionBlock?.minSupportedVersion)
        } finally {
            db.close()
        }
    }

    private class VersionFakeApi : BgmCloudApiService {
        var nextVersionCheck = VersionCheckResponse(allowed = true, blocked = false)
        var throwNetworkOnCheck = false
        var nextLoginResponse: AuthResponse? = null
        var nextStream426 = false

        override suspend fun login(request: LoginRequest): AuthResponse =
            nextLoginResponse ?: AuthResponse(
                sessionId = "s-1",
                accessToken = "t-1",
                refreshToken = "r-1",
                userId = "u-1",
                username = "viewer",
                role = "USER",
                isActive = true,
                expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L
            )

        override suspend fun checkVersion(): VersionCheckResponse {
            if (throwNetworkOnCheck) {
                throwNetworkOnCheck = false
                throw IOException("Network down")
            }
            return nextVersionCheck
        }

        override suspend fun requestStreamUrl(videoId: String): StreamUrlResponse {
            if (nextStream426) {
                nextStream426 = false
                val body = """
                    {
                      "error": "Update required",
                      "code": "APP_VERSION_BLOCKED",
                      "clientVersion": "1.0.0",
                      "latestVersion": "2.0.0",
                      "minSupportedVersion": "1.8.0",
                      "updateMessage": "Upgrade required mid-session",
                      "downloadUrl": "https://updates.example.com/app.apk"
                    }
                """.trimIndent().toResponseBody("application/json".toMediaType())
                throw HttpException(Response.error<StreamUrlResponse>(426, body))
            }
            return StreamUrlResponse(videoId = videoId, signedUrl = "https://example.com/v.mp4", expiresAtEpochMs = System.currentTimeMillis() + 60_000L)
        }

        override suspend fun loginWithSecretCode(request: SecretCodeRequest): AuthResponse = throw UnsupportedOperationException()
        override suspend fun refreshSession(request: RefreshRequest): AuthResponse = throw UnsupportedOperationException()
        override suspend fun logout() = Unit
        override suspend fun getSessionStatus(): SessionStatusResponse = throw UnsupportedOperationException()
        override suspend fun getControls(): BackendControlsDto = BackendControlsDto()
        override suspend fun getCatalog(query: String?, bucket: String?, page: Int, pageSize: Int): CatalogResponse =
            CatalogResponse(0, 0, page, pageSize, emptyList())
        override suspend fun recordWatched(videoId: String, request: WatchedUpdateRequest) = Unit
        override suspend fun getWatchedHistory(): List<WatchedEntryDto> = emptyList()
        override suspend fun authorizeOfflineSave(videoId: String, request: OfflineAuthorizeRequest): OfflineAuthorizeResponse = throw UnsupportedOperationException()
        override suspend fun verifyReward(request: RewardVerifyRequest): RewardVerifyResponse = throw UnsupportedOperationException()
        override suspend fun getAdminOverview(): AdminOverviewResponse = throw UnsupportedOperationException()
        override suspend fun updateControls(controls: BackendControlsDto): BackendControlsDto = controls
        override suspend fun updateVideoVisibility(videoId: String, request: VisibilityUpdateRequest): com.kanglei.sana.data.remote.VideoItemDto = throw UnsupportedOperationException()
        override suspend fun getAdminUsers(): List<AdminUserDto> = emptyList()
        override suspend fun updateUserStatus(userId: String, request: UserStatusUpdateRequest): AdminUserDto = throw UnsupportedOperationException()
        override suspend fun revokeSession(sessionId: String) = Unit
        override suspend fun getPublicConfig(): PublicConfigResponse = PublicConfigResponse()
        override suspend fun register(request: RegisterRequest): RegisterResponse = throw UnsupportedOperationException()
        override suspend fun createFreeAccessBatch(request: CreateBatchRequest): TicketBatchDto = throw UnsupportedOperationException()
        override suspend fun completeFreeAccessAd(batchId: String, request: CompleteAdRequest): CompleteAdResponse = throw UnsupportedOperationException()
        override suspend fun earnFreeAccessTicket(request: EarnTicketRequest): EarnTicketResponse = throw UnsupportedOperationException()
        override suspend fun redeemAvailableTickets(request: RedeemAvailableTicketsRequest): RedeemAvailableTicketsResponse = throw UnsupportedOperationException()
        override suspend fun redeemFreeAccessTicket(request: RedeemTicketRequest): RedeemTicketResponse = throw UnsupportedOperationException()
        override suspend fun getMyTickets(deviceId: String): TicketsMeResponse = TicketsMeResponse()
        override suspend fun submitStreamingAnalytics(request: StreamingAnalyticsBatchRequest): StreamingAnalyticsIngestResponse =
            StreamingAnalyticsIngestResponse(accepted = request.events.size)
        override suspend fun getAdminStreamingAnalytics(windowHours: Int): StreamingAnalyticsSummaryDto =
            StreamingAnalyticsSummaryDto(windowHours = windowHours)
        override suspend fun getAdminVersionPolicy(): AdminVersionPolicyResponse =
            AdminVersionPolicyResponse(policy = VersionPolicyDto())
        override suspend fun updateAdminVersionPolicy(request: UpdateVersionPolicyRequest): AdminVersionPolicyResponse =
            AdminVersionPolicyResponse(policy = VersionPolicyDto())
        override suspend fun blockVersion(request: BlockVersionRequest): AdminVersionPolicyResponse =
            AdminVersionPolicyResponse(policy = VersionPolicyDto())
        override suspend fun unblockVersion(version: String): AdminVersionPolicyResponse =
            AdminVersionPolicyResponse(policy = VersionPolicyDto())
    }
}
