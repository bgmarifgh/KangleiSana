package com.kanglei.sana.ui

import android.app.Activity
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kanglei.sana.ads.AdRewardOutcome
import com.kanglei.sana.ads.UnityAdsManager
import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.core.config.ConfigReadiness
import com.kanglei.sana.core.config.DeviceIdStore
import com.kanglei.sana.core.config.HomeLayoutMode
import com.kanglei.sana.core.config.HomePreferencesStore
import com.kanglei.sana.core.security.AccessTimerClock
import com.kanglei.sana.core.security.SavedPlaybackState
import com.kanglei.sana.core.security.SecurePlaybackStateStore
import com.kanglei.sana.core.security.StoredSession
import com.kanglei.sana.core.security.TempAccessDeadline
import com.kanglei.sana.data.local.BackendControlsEntity
import com.kanglei.sana.data.local.CachedVideoEntity
import com.kanglei.sana.data.local.SavedVideoEntity
import com.kanglei.sana.data.local.WatchedHistoryEntity
import com.kanglei.sana.data.remote.AdminOverviewResponse
import com.kanglei.sana.data.remote.AdminUserDto
import com.kanglei.sana.data.remote.AdminVersionPolicyResponse
import com.kanglei.sana.data.remote.BackendControlsDto
import com.kanglei.sana.data.remote.IssuedTicketDto
import com.kanglei.sana.data.remote.PublicConfigResponse
import com.kanglei.sana.data.remote.StreamingAnalyticsSummaryDto
import com.kanglei.sana.data.remote.TicketBatchDto
import com.kanglei.sana.data.remote.TicketRecordDto
import com.kanglei.sana.data.remote.TicketSummaryDto
import com.kanglei.sana.data.remote.UpdateVersionPolicyRequest
import com.kanglei.sana.data.repository.KangleiSanaRepository
import com.kanglei.sana.data.repository.RepoResult
import com.kanglei.sana.data.repository.StreamUrlTicket
import com.kanglei.sana.data.repository.VersionBlockInfo
import com.kanglei.sana.player.MediaKind
import com.kanglei.sana.player.MediaThumbnailLoader
import com.kanglei.sana.player.VideoCacheManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicReference

enum class AppRoute {
    HOME,
    FEED,
    IMAGE_VIEWER,
    HISTORY,
    SAVED,
    TICKETS,
    REGISTER,
    ADMIN,
    SYSTEM
}

data class ActivePlayback(
    val videoId: String,
    val title: String,
    val storageProject: String,
    val sourceUri: String,
    val isOfflineEncrypted: Boolean,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val initialPositionMs: Long = 0L,
    val initialPlayWhenReady: Boolean = true
)

data class PlaybackRestoreTarget(
    val videoId: String,
    val positionMs: Long,
    val wasPlaying: Boolean,
    val token: Long = System.nanoTime()
)

data class MainUiState(
    val bootChecked: Boolean = false,
    val session: StoredSession? = null,
    val authLoading: Boolean = false,
    val authError: String? = null,
    val catalogLoading: Boolean = false,
    val catalogLoadingMore: Boolean = false,
    val catalogPage: Int = 1,
    val catalogHasMore: Boolean = false,
    val homeLayoutMode: HomeLayoutMode = HomeLayoutMode.GRID,
    val statusBanner: String? = null,
    val searchQuery: String = "",
    val selectedBucket: String? = null,
    val catalogScrollIndex: Int = 0,
    val catalogScrollOffsetPx: Int = 0,
    val shuffleMode: Boolean = false,
    val currentRoute: AppRoute = AppRoute.HOME,
    val routeStack: List<AppRoute> = listOf(AppRoute.HOME),
    val feedStartIndex: Int = 0,
    val imageViewerStartIndex: Int = 0,
    val pendingFeedRestore: PlaybackRestoreTarget? = null,
    val savingProgress: Map<String, Float> = emptyMap(),
    val rewardToken: String? = null,
    val rewardStatus: String? = null,
    val activePlayer: ActivePlayback? = null,
    val streamUrlCache: Map<String, StreamUrlTicket> = emptyMap(),
    val adminOverview: AdminOverviewResponse? = null,
    val adminUsers: List<AdminUserDto> = emptyList(),
    val adminLoading: Boolean = false,
    val configReadiness: ConfigReadiness = BackendConfig.readiness(),
    val publicConfig: PublicConfigResponse? = null,
    val registerLoading: Boolean = false,
    val registerStatus: String? = null,
    val registerError: String? = null,
    val activeBatch: TicketBatchDto? = null,
    val latestIssuedTicket: IssuedTicketDto? = null,
    val ticketSummary: TicketSummaryDto = TicketSummaryDto(),
    val ticketHistory: List<TicketRecordDto> = emptyList(),
    val freeAccessLoading: Boolean = false,
    val freeAccessStatus: String? = null,
    val freeAccessError: String? = null,
    val freeAccessDiagnostic: String? = null,
    val isTemporarySession: Boolean = false,
    val tempAccessRemainingMs: Long = 0L,
    val canCreateAccount: Boolean = false,
    val newlyIssuedSecretKey: String? = null,
    val lowDataMode: Boolean = false,
    val videoCacheLimitMb: Int = HomePreferencesStore.DEFAULT_VIDEO_CACHE_LIMIT_MB,
    val videoCacheUsageBytes: Long = 0L,
    val thumbnailCacheUsageBytes: Long = 0L,
    val versionBlock: VersionBlockInfo? = null,
    val versionCheckLoading: Boolean = false,
    val adminVersionPolicy: AdminVersionPolicyResponse? = null,
    val adminStreamingAnalytics: StreamingAnalyticsSummaryDto? = null,
    val versionActionStatus: String? = null,
    val versionActionError: String? = null,
    val thumbnailPrefetchDone: Int = 0,
    val thumbnailPrefetchTotal: Int = 0
) {
    val resolvedOwnerContactDestination: String?
        get() = publicConfig?.ownerContactDestination?.takeIf { it.isNotBlank() }
}

object TicketBalanceFormatter {
    const val FREE_TICKET_MINUTES_PER_AD = 5

    fun availableMinutes(summary: TicketSummaryDto): Int =
        if (summary.available > 0 && summary.availableMinutes > 0) summary.availableMinutes
        else summary.available.coerceAtLeast(0) * FREE_TICKET_MINUTES_PER_AD

    fun redeemActionLabel(summary: TicketSummaryDto): String {
        val count = summary.available.coerceAtLeast(0)
        if (count <= 0) return "Redeem Tickets"
        val minutes = availableMinutes(summary)
        val ticketWord = if (count == 1) "Ticket" else "Tickets"
        val minuteWord = if (minutes == 1) "Minute" else "Minutes"
        return "Redeem $count $ticketWord – $minutes $minuteWord"
    }
}

class MainViewModel(
    val repository: KangleiSanaRepository,
    val adsManager: UnityAdsManager,
    private val playbackStateStore: SecurePlaybackStateStore? = null,
    private val homePreferencesStore: HomePreferencesStore? = null,
    private val deviceIdStore: DeviceIdStore? = null,
    private val videoCacheManager: VideoCacheManager? = null,
    private val mediaThumbnailLoader: MediaThumbnailLoader? = null,
    private val onLowDataModeChanged: ((Boolean) -> Unit)? = null
) : ViewModel() {

    // Dedicated non-cancellable scope so state flushes during onPause/onStop finish cleanly
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val snapshotMutex = Mutex()
    private val pendingSnapshot = AtomicReference<SavedPlaybackState?>(null)
    private var tempTimerJob: Job? = null
    private var catalogAutoLoadJob: Job? = null
    private var thumbnailPrefetchJob: Job? = null
    @Volatile
    private var activeTempDeadline: TempAccessDeadline? = null

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    // In-memory live snapshot of the currently active video (updated every second + on pause/play/seek)
    @Volatile
    private var liveVideoId: String? = null
    @Volatile
    private var liveVideoTitle: String? = null
    @Volatile
    private var liveStorageProject: String? = null
    @Volatile
    private var liveIsOfflineEncrypted: Boolean = false
    @Volatile
    private var livePositionMs: Long = 0L
    @Volatile
    private var liveWasPlaying: Boolean = false
    @Volatile
    private var lastPeriodicPersistMs: Long = 0L

    // Cached snapshot read from encrypted storage on launch/lock, applied ONLY after auth succeeds
    private var cachedRestoreState: SavedPlaybackState? = null

    val controls: StateFlow<BackendControlsEntity> = repository.observeControls()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = BackendControlsEntity(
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
        )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val catalog: StateFlow<List<CachedVideoEntity>> = combine(
        _uiState,
        repository.observeCatalog(null, "")
    ) { state, _ -> state.selectedBucket to state.searchQuery }
        .flatMapLatest { (bucket, query) -> repository.observeCatalog(bucket, query) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val watchedHistory: StateFlow<List<WatchedHistoryEntity>> = repository.observeWatched()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val savedVideos: StateFlow<List<SavedVideoEntity>> = repository.observeSaved()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        bootstrap()
    }

    /**
     * Mandatory re-auth on every fresh launch / process restart:
     * NEVER auto-restores an authenticated session onto the screen.
     * Preloads only the encrypted playback snapshot for post-login restoration.
     */
    private fun bootstrap() {
        viewModelScope.launch {
            repository.purgeExpiredOfflineVideos()
            val existingSession = repository.getSavedSession()
            if (existingSession != null && existingSession.isExpired) {
                repository.logout()
            }
            cachedRestoreState = playbackStateStore?.read()
            val savedLayout = runCatching {
                homePreferencesStore?.getLayoutMode()
            }.getOrNull() ?: HomeLayoutMode.GRID
            val savedLowData = runCatching {
                homePreferencesStore?.getLowDataMode()
            }.getOrNull() ?: false
            val savedCacheLimitMb = runCatching {
                homePreferencesStore?.getVideoCacheLimitMb()
            }.getOrNull() ?: HomePreferencesStore.DEFAULT_VIDEO_CACHE_LIMIT_MB
            onLowDataModeChanged?.invoke(savedLowData)
            val persistedDeadline = runCatching { deviceIdStore?.readActiveTicketDeadline() }.getOrNull()
            val persistedRemainingMs = if (persistedDeadline != null) {
                val grantedMs = (persistedDeadline.serverExpiresAtEpochMs - persistedDeadline.serverTimeAtSyncEpochMs)
                    .coerceAtLeast(0L)
                val effectiveNow = maxOf(persistedDeadline.serverTimeAtSyncEpochMs, System.currentTimeMillis())
                val remaining = (persistedDeadline.serverExpiresAtEpochMs - effectiveNow).coerceIn(0L, grantedMs)
                if (remaining <= 0L) {
                    runCatching { deviceIdStore?.clearActiveTicketDeadline() }
                }
                remaining
            } else {
                0L
            }
            _uiState.update {
                it.copy(
                    session = null,
                    bootChecked = true,
                    homeLayoutMode = savedLayout,
                    lowDataMode = savedLowData,
                    videoCacheLimitMb = savedCacheLimitMb,
                    tempAccessRemainingMs = persistedRemainingMs,
                    isTemporarySession = false,
                    canCreateAccount = false,
                    configReadiness = BackendConfig.readiness()
                )
            }
            refreshCacheUsage()
            checkAppVersion()
            refreshPublicConfig()
            refreshTickets()
        }
    }

    private suspend fun getDeviceId(): String? = runCatching {
        deviceIdStore?.getOrCreateDeviceId()
    }.getOrNull()

    fun refreshPublicConfig() {
        if (!repository.isBackendConfigured) return
        viewModelScope.launch {
            when (val res = repository.fetchPublicConfig()) {
                is RepoResult.Success -> _uiState.update { it.copy(publicConfig = res.data) }
                is RepoResult.Failure -> Unit
            }
        }
    }

    /**
     * Checks the remote version policy from the backend.
     * - Admins always bypass client-side blocking (server also verifies DB role == ADMIN).
     * - Fails safely on transient network outages so healthy users are not locked out offline.
     */
    fun checkAppVersion(manual: Boolean = false) {
        if (!repository.isBackendConfigured) return
        if (_uiState.value.session?.isAdmin == true) {
            _uiState.update { it.copy(versionBlock = null, versionCheckLoading = false) }
            return
        }
        viewModelScope.launch {
            if (manual) {
                _uiState.update { it.copy(versionCheckLoading = true) }
            }
            when (val res = repository.checkAppVersion()) {
                is RepoResult.Success -> {
                    val data = res.data
                    val block = if (data.blocked && _uiState.value.session?.isAdmin != true) {
                        VersionBlockInfo(
                            currentVersion = data.clientVersion,
                            latestVersion = data.latestVersion,
                            minSupportedVersion = data.minSupportedVersion,
                            updateMessage = data.updateMessage,
                            downloadUrl = data.downloadUrl?.takeIf { it.startsWith("https://") },
                            reason = data.reason
                        )
                    } else {
                        null
                    }
                    _uiState.update {
                        it.copy(
                            versionBlock = block,
                            versionCheckLoading = false
                        )
                    }
                }
                is RepoResult.Failure -> {
                    val block = res.versionBlock?.takeIf { _uiState.value.session?.isAdmin != true }
                    _uiState.update {
                        it.copy(
                            versionBlock = block ?: it.versionBlock.takeIf { res.versionBlock != null },
                            versionCheckLoading = false
                        )
                    }
                }
            }
        }
    }

    private fun handleFailureVersionBlock(failure: RepoResult.Failure): Boolean {
        val block = failure.versionBlock ?: return false
        if (_uiState.value.session?.isAdmin == true) return false
        _uiState.update {
            it.copy(
                versionBlock = block,
                activePlayer = null,
                catalogLoading = false,
                catalogLoadingMore = false,
                authLoading = false
            )
        }
        return true
    }

    fun setLowDataMode(enabled: Boolean) {
        _uiState.update { it.copy(lowDataMode = enabled) }
        onLowDataModeChanged?.invoke(enabled)
        val store = homePreferencesStore ?: return
        persistenceScope.launch {
            runCatching { store.setLowDataMode(enabled) }
        }
    }

    fun setVideoCacheLimitMb(limitMb: Int) {
        val safe = HomePreferencesStore.sanitizeCacheLimitMb(limitMb)
        _uiState.update { it.copy(videoCacheLimitMb = safe) }
        val store = homePreferencesStore
        persistenceScope.launch {
            runCatching { store?.setVideoCacheLimitMb(safe) }
            runCatching { videoCacheManager?.setCacheLimitMb(safe) }
            refreshCacheUsage()
        }
    }

    fun refreshCacheUsage() {
        persistenceScope.launch {
            val videoBytes = runCatching { videoCacheManager?.getCacheUsageBytes() ?: 0L }.getOrDefault(0L)
            val thumbBytes = runCatching { mediaThumbnailLoader?.getCacheUsageBytes() ?: 0L }.getOrDefault(0L)
            _uiState.update {
                it.copy(
                    videoCacheUsageBytes = videoBytes,
                    thumbnailCacheUsageBytes = thumbBytes
                )
            }
        }
    }

    fun clearMediaCaches() {
        viewModelScope.launch {
            runCatching { videoCacheManager?.clearCache() }
            runCatching { mediaThumbnailLoader?.clearCache() }
            refreshCacheUsage()
            _uiState.update { it.copy(statusBanner = "Video and thumbnail cache cleared.") }
        }
    }

    fun refreshTickets(surfaceErrors: Boolean = false) {
        if (!repository.isBackendConfigured) return
        viewModelScope.launch {
            val deviceId = getDeviceId() ?: return@launch
            when (val res = repository.fetchMyTickets(deviceId)) {
                is RepoResult.Success -> {
                    _uiState.update {
                        it.copy(
                            ticketSummary = res.data.summary,
                            ticketHistory = res.data.tickets
                        )
                    }
                }
                is RepoResult.Failure -> {
                    adsManager.recordRewardedEndpointResult(
                        endpointPath = res.diagnostic?.endpointPath ?: "/v1/tickets/me",
                        httpStatus = res.diagnostic?.httpStatus,
                        summary = res.diagnostic?.errorCode ?: "REQUEST_FAILED",
                        errorCode = res.diagnostic?.errorCode
                    )
                    if (surfaceErrors) {
                        _uiState.update {
                            it.copy(
                                freeAccessError = formatSafeFreeAccessUserError(res, "refresh"),
                                freeAccessDiagnostic = null
                            )
                        }
                    }
                }
            }
        }
    }

    fun registerAccount(username: String, email: String, password: String, confirmPassword: String) {
        val current = _uiState.value
        if (current.session == null || !current.isTemporarySession || !current.canCreateAccount || current.tempAccessRemainingMs <= 0L) {
            _uiState.update {
                it.copy(
                    registerError = "Watch a completed rewarded ad and redeem your access ticket before creating an account.",
                    registerStatus = null
                )
            }
            return
        }
        if (username.trim().length < 3) {
            _uiState.update { it.copy(registerError = "Username must be at least 3 characters.", registerStatus = null) }
            return
        }
        if (!email.contains("@") || !email.contains(".")) {
            _uiState.update { it.copy(registerError = "Enter a valid email address.", registerStatus = null) }
            return
        }
        if (password.length < 8) {
            _uiState.update { it.copy(registerError = "Password must be at least 8 characters.", registerStatus = null) }
            return
        }
        if (password != confirmPassword) {
            _uiState.update { it.copy(registerError = "Passwords do not match.", registerStatus = null) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(registerLoading = true, registerError = null, registerStatus = null) }
            when (val res = repository.registerAccount(username, email, password)) {
                is RepoResult.Success -> {
                    // Single-use ticket claimed for this account; keep activeTempDeadline untouched
                    // so the remaining temporary access time is preserved verbatim without extending it.
                    _uiState.update {
                        it.copy(
                            registerLoading = false,
                            registerStatus = res.data.message,
                            registerError = null,
                            canCreateAccount = false
                        )
                    }
                    if (res.data.remainingAccessMs <= 0L) {
                        lockForReauthentication(reason = "Temporary FREE access ticket expired. Your new account is active — log in with your username and password.")
                    }
                }
                is RepoResult.Failure -> {
                    if (res.requiresReauth) {
                        lockForReauthentication(reason = res.message)
                    } else {
                        _uiState.update {
                            it.copy(
                                registerLoading = false,
                                registerError = res.message,
                                registerStatus = null
                            )
                        }
                    }
                }
            }
        }
    }

    fun clearRegistrationFeedback() {
        _uiState.update { it.copy(registerError = null, registerStatus = null) }
    }

    fun dismissNewlyIssuedSecretKey() {
        _uiState.update { it.copy(newlyIssuedSecretKey = null) }
    }

    fun startFreeAccessBatch(packageId: String) {
        if (!repository.isBackendConfigured) {
            _uiState.update { it.copy(freeAccessError = "Service is currently unavailable.") }
            return
        }
        viewModelScope.launch {
            val deviceId = getDeviceId()
            if (deviceId.isNullOrBlank()) {
                _uiState.update { it.copy(freeAccessError = "Unable to initialize device identifier.") }
                return@launch
            }
            _uiState.update {
                it.copy(
                    freeAccessLoading = true,
                    freeAccessError = null,
                    freeAccessStatus = null,
                    latestIssuedTicket = null
                )
            }
            when (val res = repository.createFreeAccessBatch(packageId, deviceId)) {
                is RepoResult.Success -> {
                    _uiState.update {
                        it.copy(
                            freeAccessLoading = false,
                            activeBatch = res.data,
                            freeAccessStatus = "Package selected: ${res.data.requiredAds} completed ad(s) = ${res.data.rewardMinutes} min access."
                        )
                    }
                }
                is RepoResult.Failure -> {
                    _uiState.update { it.copy(freeAccessLoading = false, freeAccessError = res.message) }
                }
            }
        }
    }

    fun watchFreeAccessAd(activity: Activity) {
        if (_uiState.value.freeAccessLoading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    freeAccessLoading = true,
                    freeAccessError = null,
                    freeAccessDiagnostic = null,
                    freeAccessStatus = null
                )
            }
            try {
                when (
                    val outcome = adsManager.watchRewardedAdWhenReady(
                        activity = activity,
                        enabledByBackend = controls.value.rewardedAdsEnabled
                    )
                ) {
                    is AdRewardOutcome.SkippedOrFailed -> {
                        _uiState.update {
                            it.copy(
                                freeAccessError = outcome.reason,
                                freeAccessDiagnostic = null,
                                freeAccessStatus = null
                            )
                        }
                    }
                    is AdRewardOutcome.VerifiedCompletion -> {
                        claimFreeAccessTicketAfterCompletion(
                            adUnitId = outcome.adUnitId,
                            completionToken = outcome.completionToken
                        )
                    }
                }
            } finally {
                _uiState.update { it.copy(freeAccessLoading = false) }
            }
        }
    }

    fun handleFreeAccessAdOutcome(outcome: AdRewardOutcome) {
        when (outcome) {
            is AdRewardOutcome.SkippedOrFailed -> {
                _uiState.update {
                    it.copy(
                        freeAccessLoading = false,
                        freeAccessError = outcome.reason,
                        freeAccessDiagnostic = null,
                        freeAccessStatus = null
                    )
                }
            }
            is AdRewardOutcome.VerifiedCompletion -> {
                if (_uiState.value.freeAccessLoading) return
                viewModelScope.launch {
                    _uiState.update {
                        it.copy(
                            freeAccessLoading = true,
                            freeAccessError = null,
                            freeAccessDiagnostic = null
                        )
                    }
                    try {
                        claimFreeAccessTicketAfterCompletion(
                            adUnitId = outcome.adUnitId,
                            completionToken = outcome.completionToken
                        )
                    } finally {
                        _uiState.update { it.copy(freeAccessLoading = false) }
                    }
                }
            }
        }
    }

    private suspend fun claimFreeAccessTicketAfterCompletion(
        adUnitId: String,
        completionToken: String
    ) {
        if (!repository.isBackendConfigured) {
            adsManager.recordRewardedEndpointResult(
                endpointPath = "/v1/free-access/tickets/earn",
                httpStatus = null,
                summary = "BACKEND_NOT_CONFIGURED",
                errorCode = "UNCONFIGURED"
            )
            _uiState.update {
                it.copy(
                    freeAccessLoading = false,
                    freeAccessError = "Ticket service is temporarily unavailable. Please try again.",
                    freeAccessDiagnostic = null
                )
            }
            return
        }
        val deviceId = getDeviceId()
        if (deviceId.isNullOrBlank()) {
            adsManager.recordRewardedEndpointResult(
                endpointPath = "/v1/free-access/tickets/earn",
                httpStatus = null,
                summary = "DEVICE_ID_UNAVAILABLE",
                errorCode = "DEVICE_ID_UNAVAILABLE"
            )
            _uiState.update {
                it.copy(
                    freeAccessLoading = false,
                    freeAccessError = "Unable to prepare access on this device. Please try again.",
                    freeAccessDiagnostic = null
                )
            }
            return
        }
        when (
            val res = repository.earnFreeAccessTicket(
                deviceId = deviceId,
                adUnitId = adUnitId,
                completionToken = completionToken
            )
        ) {
            is RepoResult.Success -> {
                val available = res.data.availableTickets ?: res.data.summary.available
                adsManager.recordRewardedEndpointResult(
                    endpointPath = "/v1/free-access/tickets/earn",
                    httpStatus = 200,
                    summary = "ISSUED_1_TICKET (saved=$available)",
                    errorCode = null
                )
                val earnedMins = res.data.issuedTicket.rewardMinutes
                    .takeIf { it > 0 } ?: TicketBalanceFormatter.FREE_TICKET_MINUTES_PER_AD
                _uiState.update {
                    it.copy(
                        freeAccessLoading = false,
                        activeBatch = null,
                        latestIssuedTicket = res.data.issuedTicket,
                        ticketSummary = res.data.summary.copy(available = available),
                        ticketHistory = res.data.tickets,
                        freeAccessError = null,
                        freeAccessDiagnostic = null,
                        freeAccessStatus = "1 ticket earned ($earnedMins ${if (earnedMins == 1) "minute" else "minutes"}). Saved Tickets: $available"
                    )
                }
            }
            is RepoResult.Failure -> {
                adsManager.recordRewardedEndpointResult(
                    endpointPath = res.diagnostic?.endpointPath ?: "/v1/free-access/tickets/earn",
                    httpStatus = res.diagnostic?.httpStatus,
                    summary = res.diagnostic?.errorCode ?: "REQUEST_FAILED",
                    errorCode = res.diagnostic?.errorCode
                )
                _uiState.update {
                    it.copy(
                        freeAccessLoading = false,
                        freeAccessError = formatSafeFreeAccessUserError(res, "earn"),
                        freeAccessDiagnostic = null
                    )
                }
            }
        }
    }

    private fun formatSafeFreeAccessUserError(failure: RepoResult.Failure, action: String): String {
        val code = failure.diagnostic?.errorCode
        val status = failure.diagnostic?.httpStatus
        return when {
            code == "DUPLICATE_REWARD_CALLBACK" || (action == "earn" && status == 409) ->
                "This advertisement reward was already claimed."
            action == "redeem" && (code == "NO_AVAILABLE_TICKETS" || status == 409) ->
                "No saved tickets available to redeem."
            status == 423 ->
                "Rewarded access is temporarily unavailable."
            status == 401 ->
                "Session expired. Please try again."
            code == "AD_NOT_COMPLETED" ->
                "Only completed advertisements earn tickets."
            code == "NETWORK_ERROR" ->
                "Connection unavailable. Please check your internet and try again."
            action == "earn" ->
                "Unable to claim reward ticket right now. Please try again."
            action == "redeem" ->
                "Unable to redeem tickets right now. Please try again."
            else ->
                "Unable to load ticket balance right now."
        }
    }

    fun redeemAvailableTickets() {
        if (_uiState.value.freeAccessLoading) return
        if (!repository.isBackendConfigured) {
            adsManager.recordRewardedEndpointResult(
                endpointPath = "/v1/free-access/tickets/redeem-available",
                httpStatus = null,
                summary = "BACKEND_NOT_CONFIGURED",
                errorCode = "UNCONFIGURED"
            )
            _uiState.update {
                it.copy(
                    freeAccessError = "Ticket service is temporarily unavailable. Please try again.",
                    freeAccessDiagnostic = null
                )
            }
            return
        }
        viewModelScope.launch {
            val deviceId = getDeviceId()
            if (deviceId.isNullOrBlank()) {
                _uiState.update {
                    it.copy(
                        freeAccessError = "Unable to prepare access on this device. Please try again.",
                        freeAccessDiagnostic = null
                    )
                }
                return@launch
            }
            _uiState.update {
                it.copy(
                    freeAccessLoading = true,
                    freeAccessError = null,
                    freeAccessDiagnostic = null
                )
            }
            when (val res = repository.redeemAvailableTickets(deviceId = deviceId)) {
                is RepoResult.Success -> {
                    val redeemed = res.data
                    adsManager.recordRewardedEndpointResult(
                        endpointPath = "/v1/free-access/tickets/redeem-available",
                        httpStatus = 200,
                        summary = "REDEEMED_${redeemed.redeemedCount}_TICKETS (${redeemed.rewardMinutes}m)",
                        errorCode = null
                    )
                    val deadline = AccessTimerClock.createDeadline(
                        expiresAtEpochMs = redeemed.session.expiresAtEpochMs,
                        serverTimeEpochMs = redeemed.serverTimeEpochMs,
                        rewardMinutes = redeemed.rewardMinutes,
                        nowElapsedRealtimeMs = SystemClock.elapsedRealtime()
                    )
                    runCatching {
                        deviceIdStore?.saveActiveTicketDeadline(
                            serverExpiresAtEpochMs = redeemed.session.expiresAtEpochMs,
                            serverTimeAtSyncEpochMs = redeemed.serverTimeEpochMs,
                            rewardMinutes = redeemed.rewardMinutes
                        )
                    }
                    startTempAccessCountdown(deadline)
                    val issuedKey = redeemed.issuedSecretKey?.takeIf { redeemed.secretKeyIssuedNow && it.isNotBlank() }
                    _uiState.update { state ->
                        state.copy(
                            freeAccessLoading = false,
                            activeBatch = null,
                            freeAccessStatus = null,
                            freeAccessError = null,
                            freeAccessDiagnostic = null,
                            latestIssuedTicket = null,
                            ticketSummary = redeemed.summary ?: state.ticketSummary,
                            isTemporarySession = true,
                            tempAccessRemainingMs = deadline.remainingMs(),
                            canCreateAccount = true,
                            newlyIssuedSecretKey = issuedKey ?: state.newlyIssuedSecretKey,
                            registerError = null,
                            registerStatus = null
                        )
                    }
                    onAuthenticated(redeemed.session)
                    refreshTickets()
                }
                is RepoResult.Failure -> {
                    adsManager.recordRewardedEndpointResult(
                        endpointPath = res.diagnostic?.endpointPath ?: "/v1/free-access/tickets/redeem-available",
                        httpStatus = res.diagnostic?.httpStatus,
                        summary = res.diagnostic?.errorCode ?: "REQUEST_FAILED",
                        errorCode = res.diagnostic?.errorCode
                    )
                    _uiState.update {
                        it.copy(
                            freeAccessLoading = false,
                            freeAccessError = formatSafeFreeAccessUserError(res, "redeem"),
                            freeAccessDiagnostic = null
                        )
                    }
                }
            }
        }
    }

    fun redeemTicketCode(ticketCode: String) {
        val clean = ticketCode.trim().uppercase()
        if (clean.isBlank()) {
            _uiState.update { it.copy(freeAccessError = "Enter a valid ticket code.", freeAccessDiagnostic = null) }
            return
        }
        viewModelScope.launch {
            val deviceId = getDeviceId() ?: return@launch
            _uiState.update { it.copy(freeAccessLoading = true, freeAccessError = null, freeAccessDiagnostic = null) }
            when (val res = repository.redeemAccessTicket(clean, deviceId)) {
                is RepoResult.Success -> {
                    val redeemed = res.data
                    val deadline = AccessTimerClock.createDeadline(
                        expiresAtEpochMs = redeemed.session.expiresAtEpochMs,
                        serverTimeEpochMs = redeemed.serverTimeEpochMs,
                        rewardMinutes = redeemed.rewardMinutes,
                        nowElapsedRealtimeMs = SystemClock.elapsedRealtime()
                    )
                    runCatching {
                        deviceIdStore?.saveActiveTicketDeadline(
                            serverExpiresAtEpochMs = redeemed.session.expiresAtEpochMs,
                            serverTimeAtSyncEpochMs = redeemed.serverTimeEpochMs,
                            rewardMinutes = redeemed.rewardMinutes
                        )
                    }
                    startTempAccessCountdown(deadline)
                    val issuedKey = redeemed.issuedSecretKey?.takeIf { redeemed.secretKeyIssuedNow && it.isNotBlank() }
                    _uiState.update { state ->
                        state.copy(
                            freeAccessLoading = false,
                            activeBatch = null,
                            freeAccessStatus = null,
                            freeAccessError = null,
                            freeAccessDiagnostic = null,
                            latestIssuedTicket = null,
                            isTemporarySession = true,
                            tempAccessRemainingMs = deadline.remainingMs(),
                            canCreateAccount = true,
                            newlyIssuedSecretKey = issuedKey ?: state.newlyIssuedSecretKey,
                            registerError = null,
                            registerStatus = null
                        )
                    }
                    onAuthenticated(redeemed.session)
                    refreshTickets()
                }
                is RepoResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            freeAccessLoading = false,
                            freeAccessError = formatSafeFreeAccessUserError(res, "redeem"),
                            freeAccessDiagnostic = null
                        )
                    }
                }
            }
        }
    }

    private fun startTempAccessCountdown(deadline: TempAccessDeadline) {
        tempTimerJob?.cancel()
        activeTempDeadline = deadline
        tempTimerJob = viewModelScope.launch {
            while (true) {
                val rem = deadline.remainingMs(SystemClock.elapsedRealtime())
                _uiState.update { it.copy(tempAccessRemainingMs = rem, isTemporarySession = true) }
                if (rem <= 0L) {
                    activeTempDeadline = null
                    runCatching { deviceIdStore?.clearActiveTicketDeadline() }
                    lockForReauthentication(reason = "Temporary FREE access ticket expired. Redeem another ticket or sign in.")
                    break
                }
                delay(1_000L)
            }
        }
    }

    private fun stopTempAccessCountdown() {
        tempTimerJob?.cancel()
        tempTimerJob = null
        activeTempDeadline = null
    }

    fun loginWithCredentials(identifier: String, password: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(authLoading = true, authError = null, canCreateAccount = false, isTemporarySession = false) }
            when (val result = repository.login(identifier, password)) {
                is RepoResult.Success -> onAuthenticated(result.data)
                is RepoResult.Failure -> {
                    if (!handleFailureVersionBlock(result)) {
                        _uiState.update { it.copy(authLoading = false, authError = result.message) }
                    }
                }
            }
        }
    }

    fun loginWithSecretCode(code: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(authLoading = true, authError = null, canCreateAccount = false, isTemporarySession = false) }
            when (val result = repository.loginWithSecretCode(code)) {
                is RepoResult.Success -> {
                    val session = result.data
                    if (session.isTemporaryTicketSession) {
                        val serverNow = if (session.serverTimeEpochMs > 0L) {
                            session.serverTimeEpochMs
                        } else {
                            System.currentTimeMillis()
                        }
                        val remainingMs = (session.expiresAtEpochMs - serverNow).coerceAtLeast(0L)
                        if (remainingMs <= 0L) {
                            lockForReauthentication(
                                reason = "Your temporary FREE access has expired. Watch rewarded ads to earn new tickets."
                            )
                            return@launch
                        }
                        val rewardMinutes = ((remainingMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                        val deadline = AccessTimerClock.createDeadline(
                            expiresAtEpochMs = session.expiresAtEpochMs,
                            serverTimeEpochMs = serverNow,
                            rewardMinutes = rewardMinutes,
                            nowElapsedRealtimeMs = SystemClock.elapsedRealtime()
                        )
                        runCatching {
                            deviceIdStore?.saveActiveTicketDeadline(
                                serverExpiresAtEpochMs = session.expiresAtEpochMs,
                                serverTimeAtSyncEpochMs = serverNow,
                                rewardMinutes = rewardMinutes
                            )
                        }
                        startTempAccessCountdown(deadline)
                        _uiState.update {
                            it.copy(
                                isTemporarySession = true,
                                tempAccessRemainingMs = deadline.remainingMs(),
                                canCreateAccount = true,
                                newlyIssuedSecretKey = null
                            )
                        }
                    }
                    onAuthenticated(session)
                }
                is RepoResult.Failure -> {
                    if (!handleFailureVersionBlock(result)) {
                        _uiState.update { it.copy(authLoading = false, authError = result.message) }
                    }
                }
            }
        }
    }

    /**
     * Called strictly AFTER backend authentication succeeds.
     * Restores saved navigation, catalogue filters/scroll, and video playback state.
     */
    private suspend fun onAuthenticated(session: StoredSession) {
        val saved = cachedRestoreState ?: playbackStateStore?.read()
        cachedRestoreState = null

        if (saved == null) {
            _uiState.update {
                it.copy(
                    session = session,
                    authLoading = false,
                    authError = null,
                    versionBlock = if (session.isAdmin) null else it.versionBlock,
                    currentRoute = AppRoute.HOME,
                    routeStack = listOf(AppRoute.HOME)
                )
            }
            refreshCatalog()
            refreshTickets()
            return
        }

        val validRouteNames = AppRoute.entries.map { it.name }.toSet()
        val parsedRoute = saved.previousRoute
            .takeIf { it in validRouteNames }
            ?.let { AppRoute.valueOf(it) }
            ?: AppRoute.HOME
        val safeRoute = when {
            parsedRoute == AppRoute.ADMIN && !session.isAdmin -> AppRoute.HOME
            parsedRoute == AppRoute.REGISTER && !_uiState.value.canCreateAccount -> AppRoute.HOME
            else -> parsedRoute
        }

        val parsedStack = saved.routeStack
            .filter { it in validRouteNames }
            .map { AppRoute.valueOf(it) }
            .filter { (it != AppRoute.ADMIN || session.isAdmin) && (it != AppRoute.REGISTER || _uiState.value.canCreateAccount) }
            .ifEmpty { listOf(AppRoute.HOME) }

        val targetVideoId = saved.videoId

        // Apply base navigation & catalogue filters first while keeping user locked out of stale video player
        val safeBucket = if (session.isAdmin) saved.catalogBucket else null
        _uiState.update {
            it.copy(
                session = session,
                authLoading = false,
                authError = null,
                versionBlock = if (session.isAdmin) null else it.versionBlock,
                selectedBucket = safeBucket,
                searchQuery = saved.catalogSearchQuery,
                catalogScrollIndex = saved.catalogScrollIndex,
                catalogScrollOffsetPx = saved.catalogScrollOffsetPx,
                shuffleMode = saved.shuffleMode,
                feedStartIndex = saved.feedStartIndex,
                currentRoute = if (targetVideoId != null && saved.isOfflineEncrypted) {
                    AppRoute.SAVED
                } else if (targetVideoId != null && safeRoute == AppRoute.FEED) {
                    AppRoute.HOME
                } else {
                    safeRoute
                },
                routeStack = if (targetVideoId != null && safeRoute == AppRoute.FEED) {
                    parsedStack.filterNot { r -> r == AppRoute.FEED }.ifEmpty { listOf(AppRoute.HOME) }
                } else {
                    parsedStack
                },
                pendingFeedRestore = null,
                activePlayer = null
            )
        }

        // Case 1: Restore offline encrypted video directly into OverlayPlayerScreen
        if (targetVideoId != null && saved.isOfflineEncrypted) {
            val savedEntry = repository.getSavedVideoById(targetVideoId)
            if (savedEntry != null && !savedEntry.isExpired) {
                seedLivePlaybackSnapshot(
                    videoId = savedEntry.videoId,
                    title = savedEntry.title,
                    storageProject = savedEntry.storageProject,
                    isOfflineEncrypted = true,
                    positionMs = saved.positionMs,
                    wasPlaying = saved.wasPlaying
                )
                _uiState.update {
                    it.copy(
                        activePlayer = ActivePlayback(
                            videoId = savedEntry.videoId,
                            title = savedEntry.title,
                            storageProject = savedEntry.storageProject,
                            sourceUri = "ksvault://${savedEntry.videoId}",
                            isOfflineEncrypted = true,
                            width = savedEntry.width,
                            height = savedEntry.height,
                            durationMs = savedEntry.durationMs,
                            initialPositionMs = saved.positionMs,
                            initialPlayWhenReady = saved.wasPlaying
                        )
                    )
                }
            } else {
                clearLivePlaybackVideo()
                persistPlaybackStateNow()
                _uiState.update {
                    it.copy(statusBanner = "Previously watched offline video is no longer available.")
                }
            }
            refreshCatalog(preserveBanner = true)
            return
        }

        // Refresh catalogue before restoring streaming video so deleted/unavailable items are caught cleanly
        refreshCatalogSuspend()

        // Case 2: Restore streaming video inside FeedScreen matched by videoId (not stale index)
        if (targetVideoId != null && safeRoute == AppRoute.FEED) {
            val currentList = repository.observeCatalog(
                bucket = _uiState.value.selectedBucket,
                query = _uiState.value.searchQuery
            ).first().filter { it.available }

            val matchedIdx = currentList.indexOfFirst { it.id == targetVideoId }
            val fallbackList = if (matchedIdx >= 0) {
                currentList
            } else {
                repository.observeCatalog(bucket = null, query = "").first().filter { it.available }
            }
            val finalIdx = if (matchedIdx >= 0) matchedIdx else fallbackList.indexOfFirst { it.id == targetVideoId }

            if (finalIdx >= 0) {
                val video = if (matchedIdx >= 0) currentList[matchedIdx] else fallbackList[finalIdx]
                if (matchedIdx < 0) {
                    _uiState.update { it.copy(selectedBucket = null, searchQuery = "") }
                }
                seedLivePlaybackSnapshot(
                    videoId = video.id,
                    title = video.title,
                    storageProject = video.storageProject,
                    isOfflineEncrypted = false,
                    positionMs = saved.positionMs,
                    wasPlaying = saved.wasPlaying
                )
                _uiState.update {
                    it.copy(
                        feedStartIndex = finalIdx,
                        currentRoute = AppRoute.FEED,
                        routeStack = it.routeStack.filterNot { r -> r == AppRoute.FEED } + AppRoute.FEED,
                        pendingFeedRestore = PlaybackRestoreTarget(
                            videoId = video.id,
                            positionMs = saved.positionMs,
                            wasPlaying = saved.wasPlaying
                        )
                    )
                }
            } else {
                clearLivePlaybackVideo()
                persistPlaybackStateNow()
                _uiState.update {
                    it.copy(
                        currentRoute = AppRoute.HOME,
                        routeStack = listOf(AppRoute.HOME),
                        statusBanner = "Previously watched video is unavailable."
                    )
                }
            }
        }
    }

    /**
     * Immediately locks the app to AuthScreen (called on onStop / background / Home / Recent Apps).
     * Persists playback & navigation state securely first, preserves watched history and saved videos,
     * and drops in-memory session & active players so zero authenticated frames or audio remain.
     */
    fun lockForReauthentication(reason: String? = null) {
        val hadSession = _uiState.value.session != null
        val snapshot = buildPlaybackSnapshot()
        if (hadSession) {
            cachedRestoreState = snapshot
            persistSnapshotAsync(snapshot)
        }
        stopTempAccessCountdown()
        catalogAutoLoadJob?.cancel()
        catalogAutoLoadJob = null
        thumbnailPrefetchJob?.cancel()
        thumbnailPrefetchJob = null
        // Always drop UI session & active player immediately so return frame is AuthScreen
        _uiState.update {
            it.copy(
                session = null,
                authLoading = false,
                authError = reason ?: it.authError,
                activePlayer = null,
                streamUrlCache = emptyMap(),
                rewardToken = null,
                pendingFeedRestore = null,
                isTemporarySession = false,
                tempAccessRemainingMs = 0L,
                canCreateAccount = false,
                newlyIssuedSecretKey = null
            )
        }
        if (hadSession) {
            persistenceScope.launch {
                // Clear stored bearer token on lock so re-entry requires real backend auth again,
                // unless the user already completed a fresh login while locking.
                // (Never clears watched history, saved videos, or SavedPlaybackState!)
                if (_uiState.value.session == null) {
                    repository.logout()
                }
            }
        }
    }

    fun updateLivePlaybackSnapshot(
        videoId: String,
        title: String,
        storageProject: String,
        isOfflineEncrypted: Boolean,
        positionMs: Long,
        wasPlaying: Boolean,
        forcePersist: Boolean = false
    ) {
        val stateChanged = liveVideoId != videoId || liveWasPlaying != wasPlaying
        liveVideoId = videoId
        liveVideoTitle = title
        liveStorageProject = storageProject
        liveIsOfflineEncrypted = isOfflineEncrypted
        livePositionMs = positionMs.coerceAtLeast(0L)
        liveWasPlaying = wasPlaying

        val now = System.currentTimeMillis()
        if (forcePersist || stateChanged || now - lastPeriodicPersistMs >= 2_000L) {
            lastPeriodicPersistMs = now
            persistPlaybackStateNow()
        }
    }

    fun consumePendingFeedRestore(token: Long) {
        _uiState.update { state ->
            if (state.pendingFeedRestore?.token == token) {
                state.copy(pendingFeedRestore = null)
            } else {
                state
            }
        }
    }

    fun persistPlaybackStateNow() {
        if (_uiState.value.session == null) return
        val snapshot = buildPlaybackSnapshot()
        cachedRestoreState = snapshot
        persistSnapshotAsync(snapshot)
    }

    private fun buildPlaybackSnapshot(): SavedPlaybackState {
        val state = _uiState.value
        val onVideoScreen = state.activePlayer != null || state.currentRoute == AppRoute.FEED
        return SavedPlaybackState(
            videoId = if (onVideoScreen) liveVideoId else null,
            videoTitle = if (onVideoScreen) liveVideoTitle else null,
            storageProject = if (onVideoScreen) liveStorageProject else null,
            isOfflineEncrypted = if (onVideoScreen) liveIsOfflineEncrypted else false,
            positionMs = if (onVideoScreen) livePositionMs else 0L,
            wasPlaying = if (onVideoScreen) liveWasPlaying else false,
            previousRoute = state.currentRoute.name,
            routeStack = state.routeStack.map { it.name },
            feedStartIndex = state.feedStartIndex,
            catalogBucket = state.selectedBucket,
            catalogSearchQuery = state.searchQuery,
            catalogScrollIndex = state.catalogScrollIndex,
            catalogScrollOffsetPx = state.catalogScrollOffsetPx,
            shuffleMode = state.shuffleMode,
            savedAtEpochMs = System.currentTimeMillis()
        )
    }

    private fun persistSnapshotAsync(snapshot: SavedPlaybackState) {
        val store = playbackStateStore ?: return
        pendingSnapshot.set(snapshot)
        persistenceScope.launch {
            snapshotMutex.withLock {
                while (true) {
                    val next = pendingSnapshot.getAndSet(null) ?: break
                    runCatching { store.save(next) }
                }
            }
        }
    }

    private fun seedLivePlaybackSnapshot(
        videoId: String,
        title: String,
        storageProject: String,
        isOfflineEncrypted: Boolean,
        positionMs: Long,
        wasPlaying: Boolean
    ) {
        liveVideoId = videoId
        liveVideoTitle = title
        liveStorageProject = storageProject
        liveIsOfflineEncrypted = isOfflineEncrypted
        livePositionMs = positionMs.coerceAtLeast(0L)
        liveWasPlaying = wasPlaying
    }

    private fun clearLivePlaybackVideo() {
        liveVideoId = null
        liveVideoTitle = null
        liveStorageProject = null
        liveIsOfflineEncrypted = false
        livePositionMs = 0L
        liveWasPlaying = false
    }

    fun updateCatalogScrollPosition(index: Int, offsetPx: Int) {
        _uiState.update {
            if (it.catalogScrollIndex == index && it.catalogScrollOffsetPx == offsetPx) it
            else it.copy(
                catalogScrollIndex = index.coerceAtLeast(0),
                catalogScrollOffsetPx = offsetPx.coerceAtLeast(0)
            )
        }
    }

    fun signOut() {
        viewModelScope.launch {
            stopTempAccessCountdown()
            catalogAutoLoadJob?.cancel()
            catalogAutoLoadJob = null
            thumbnailPrefetchJob?.cancel()
            thumbnailPrefetchJob = null
            clearLivePlaybackVideo()
            cachedRestoreState = null
            playbackStateStore?.clear()
            runCatching { deviceIdStore?.clearActiveTicketDeadline() }
            repository.logout()
            _uiState.update {
                MainUiState(
                    bootChecked = true,
                    configReadiness = BackendConfig.readiness()
                )
            }
            refreshPublicConfig()
            refreshTickets()
        }
    }

    fun navigateTo(route: AppRoute) {
        if (route == AppRoute.ADMIN && _uiState.value.session?.isAdmin != true) {
            return
        }
        if (route != AppRoute.FEED) {
            clearLivePlaybackVideo()
        }
        _uiState.update { state ->
            if (state.currentRoute == route) state
            else state.copy(
                currentRoute = route,
                routeStack = state.routeStack.filterNot { it == route } + route
            )
        }
        persistPlaybackStateNow()
        if (route == AppRoute.ADMIN && _uiState.value.session?.isAdmin == true) {
            refreshAdminData()
        }
        if (route == AppRoute.TICKETS) {
            refreshTickets()
        }
    }

    fun navigateBack(): Boolean {
        val state = _uiState.value
        if (state.activePlayer != null) {
            clearLivePlaybackVideo()
            _uiState.update { it.copy(activePlayer = null) }
            persistPlaybackStateNow()
            return true
        }
        if (state.routeStack.size > 1) {
            val popped = state.routeStack.dropLast(1)
            if (state.currentRoute == AppRoute.FEED) {
                clearLivePlaybackVideo()
            }
            _uiState.update {
                it.copy(
                    currentRoute = popped.last(),
                    routeStack = popped,
                    pendingFeedRestore = null
                )
            }
            persistPlaybackStateNow()
            return true
        }
        return false
    }

    fun setHomeLayoutMode(mode: HomeLayoutMode) {
        _uiState.update { it.copy(homeLayoutMode = mode) }
        val store = homePreferencesStore ?: return
        persistenceScope.launch {
            runCatching { store.setLayoutMode(mode) }
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update {
            it.copy(
                searchQuery = query,
                catalogScrollIndex = 0,
                catalogScrollOffsetPx = 0,
                catalogPage = 1,
                catalogHasMore = false
            )
        }
        persistPlaybackStateNow()
    }

    fun setBucketFilter(bucket: String?) {
        val safeBucket = if (_uiState.value.session?.isAdmin == true) bucket else null
        _uiState.update {
            it.copy(
                selectedBucket = safeBucket,
                catalogScrollIndex = 0,
                catalogScrollOffsetPx = 0,
                catalogPage = 1,
                catalogHasMore = false
            )
        }
        persistPlaybackStateNow()
    }

    fun toggleShuffle() {
        _uiState.update { it.copy(shuffleMode = !it.shuffleMode) }
        persistPlaybackStateNow()
    }

    fun openFeedAt(index: Int) {
        _uiState.update {
            it.copy(
                feedStartIndex = index.coerceAtLeast(0),
                currentRoute = AppRoute.FEED,
                routeStack = it.routeStack.filterNot { r -> r == AppRoute.FEED } + AppRoute.FEED,
                pendingFeedRestore = null
            )
        }
        persistPlaybackStateNow()
    }

    /**
     * Routes image items strictly to ImageViewerScreen and video items strictly to FeedScreen.
     * Images are never passed into ExoPlayer.
     */
    fun openMediaItem(item: CachedVideoEntity, allCatalog: List<CachedVideoEntity>) {
        if (repository.getMediaKindFor(item) == MediaKind.IMAGE) {
            val images = allCatalog.filter { repository.getMediaKindFor(it) == MediaKind.IMAGE }
            val imageIdx = images.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
            _uiState.update {
                it.copy(
                    imageViewerStartIndex = imageIdx,
                    currentRoute = AppRoute.IMAGE_VIEWER,
                    routeStack = it.routeStack.filterNot { r -> r == AppRoute.IMAGE_VIEWER } + AppRoute.IMAGE_VIEWER,
                    pendingFeedRestore = null
                )
            }
            persistPlaybackStateNow()
        } else {
            val videos = allCatalog.filter { it.available && repository.getMediaKindFor(it) == MediaKind.VIDEO }
            val videoIdx = videos.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
            openFeedAt(videoIdx)
        }
    }

    fun isImageItem(item: CachedVideoEntity): Boolean =
        repository.getMediaKindFor(item) == MediaKind.IMAGE

    fun refreshCatalog(preserveBanner: Boolean = false) {
        viewModelScope.launch {
            refreshCatalogSuspend(preserveBanner = preserveBanner)
        }
    }

    fun loadMoreCatalog() {
        val snapshot = _uiState.value
        if (snapshot.catalogLoading || snapshot.catalogLoadingMore || !snapshot.catalogHasMore) return
        if (!repository.isBackendConfigured) return
        val nextPage = snapshot.catalogPage + 1
        viewModelScope.launch {
            _uiState.update { it.copy(catalogLoadingMore = true) }
            when (val res = repository.refreshCatalog(
                query = _uiState.value.searchQuery,
                bucket = _uiState.value.selectedBucket,
                page = nextPage,
                pageSize = CATALOG_PAGE_SIZE
            )) {
                is RepoResult.Success -> {
                    _uiState.update {
                        it.copy(
                            catalogLoadingMore = false,
                            catalogPage = nextPage,
                            catalogHasMore = res.data >= CATALOG_PAGE_SIZE
                        )
                    }
                }
                is RepoResult.Failure -> {
                    when {
                        handleFailureVersionBlock(res) -> Unit
                        res.requiresReauth -> lockForReauthentication(reason = res.message)
                        else -> _uiState.update {
                            it.copy(catalogLoadingMore = false, statusBanner = res.message)
                        }
                    }
                }
            }
        }
    }

    private suspend fun refreshCatalogSuspend(preserveBanner: Boolean = false) {
        catalogAutoLoadJob?.cancel()
        catalogAutoLoadJob = null
        thumbnailPrefetchJob?.cancel()
        thumbnailPrefetchJob = null
        _uiState.update {
            it.copy(
                catalogLoading = true,
                catalogLoadingMore = false,
                catalogPage = 1,
                statusBanner = if (preserveBanner) it.statusBanner else null
            )
        }
        val initialQuery = _uiState.value.searchQuery
        val initialBucket = _uiState.value.selectedBucket
        when (val res = repository.refreshCatalog(
            query = initialQuery,
            bucket = initialBucket,
            page = 1,
            pageSize = CATALOG_PAGE_SIZE
        )) {
            is RepoResult.Success -> {
                val hasMore = res.data >= CATALOG_PAGE_SIZE
                _uiState.update {
                    it.copy(
                        catalogLoading = false,
                        catalogPage = 1,
                        catalogHasMore = hasMore,
                        statusBanner = if (preserveBanner) it.statusBanner else null
                    )
                }
                startThumbnailPrefetchForCatalog()
                if (hasMore) {
                    launchLoadAllRemainingCatalogPages(query = initialQuery, bucket = initialBucket)
                }
            }
            is RepoResult.Failure -> {
                when {
                    handleFailureVersionBlock(res) -> Unit
                    res.requiresReauth -> lockForReauthentication(reason = res.message)
                    else -> _uiState.update {
                        it.copy(catalogLoading = false, statusBanner = res.message)
                    }
                }
            }
        }
    }

    /**
     * Automatically loads all remaining catalogue pages in the background so users always see
     * the full library without having to hit the bottom of page 1 manually.
     */
    private fun launchLoadAllRemainingCatalogPages(query: String, bucket: String?) {
        if (!repository.isBackendConfigured) return
        catalogAutoLoadJob?.cancel()
        catalogAutoLoadJob = viewModelScope.launch {
            var nextPage = 2
            while (nextPage <= 50) {
                val snapshot = _uiState.value
                if (snapshot.session == null) break
                if (snapshot.searchQuery != query || snapshot.selectedBucket != bucket) break
                if (!snapshot.catalogHasMore) break
                _uiState.update { it.copy(catalogLoadingMore = true) }
                when (val res = repository.refreshCatalog(
                    query = query,
                    bucket = bucket,
                    page = nextPage,
                    pageSize = CATALOG_PAGE_SIZE
                )) {
                    is RepoResult.Success -> {
                        val hasMore = res.data >= CATALOG_PAGE_SIZE
                        _uiState.update {
                            it.copy(
                                catalogLoadingMore = false,
                                catalogPage = nextPage,
                                catalogHasMore = hasMore
                            )
                        }
                        if (!hasMore || res.data == 0) break
                        nextPage++
                    }
                    is RepoResult.Failure -> {
                        when {
                            handleFailureVersionBlock(res) -> Unit
                            res.requiresReauth -> lockForReauthentication(reason = res.message)
                            else -> _uiState.update { it.copy(catalogLoadingMore = false) }
                        }
                        break
                    }
                }
            }
            _uiState.update { it.copy(catalogLoadingMore = false) }
            startThumbnailPrefetchForCatalog()
        }
    }

    /**
     * Immediately warms preview thumbnails for the loaded catalogue on Home open using
     * compact low-data sizing and silent signed-URL lookup so failures never spam banners.
     */
    fun startThumbnailPrefetchForCatalog() {
        val loader = mediaThumbnailLoader ?: return
        val session = _uiState.value.session ?: return
        if (!repository.isBackendConfigured) return
        thumbnailPrefetchJob?.cancel()
        thumbnailPrefetchJob = viewModelScope.launch(Dispatchers.IO) {
            val items = runCatching {
                repository.observeCatalog(
                    bucket = _uiState.value.selectedBucket,
                    query = _uiState.value.searchQuery
                ).first()
            }.getOrDefault(emptyList())
                .filter { it.available && (session.isAdmin || it.visible) }

            if (items.isEmpty()) {
                _uiState.update { it.copy(thumbnailPrefetchDone = 0, thumbnailPrefetchTotal = 0) }
                return@launch
            }
            val total = items.size
            var done = 0
            _uiState.update { it.copy(thumbnailPrefetchDone = 0, thumbnailPrefetchTotal = total) }
            for (item in items) {
                if (_uiState.value.session == null) break
                val isImg = isImageItem(item)
                if (!isImg && loader.getCachedVideoFrameFile(item.id) != null) {
                    done++
                    if (done % 10 == 0 || done == total) {
                        _uiState.update { it.copy(thumbnailPrefetchDone = done, thumbnailPrefetchTotal = total) }
                    }
                    continue
                }
                val ticket = resolveStreamTicket(
                    videoId = item.id,
                    forceRefresh = false,
                    suppressErrorBanner = true
                )
                if (ticket != null && ticket.signedUrl.isNotBlank()) {
                    if (isImg) {
                        loader.prefetchImageThumbnail(
                            url = ticket.signedUrl,
                            lowDataMode = true
                        )
                    } else {
                        val file = loader.loadOrExtractVideoFrame(
                            videoId = item.id,
                            signedUrl = ticket.signedUrl,
                            lowDataMode = true
                        )
                        if (file == null) {
                            val fresh = resolveStreamTicket(
                                videoId = item.id,
                                forceRefresh = true,
                                suppressErrorBanner = true
                            )
                            if (fresh != null && fresh.signedUrl.isNotBlank() && fresh.signedUrl != ticket.signedUrl) {
                                loader.loadOrExtractVideoFrame(
                                    videoId = item.id,
                                    signedUrl = fresh.signedUrl,
                                    lowDataMode = true
                                )
                            }
                        }
                    }
                }
                done++
                if (done % 4 == 0 || done == total) {
                    _uiState.update { it.copy(thumbnailPrefetchDone = done, thumbnailPrefetchTotal = total) }
                }
            }
        }
    }

    /**
     * Resolves a fresh or non-expired presigned stream ticket (url + optional MIME type hint).
     * Never reuses an expired presigned URL; pass forceRefresh = true after playback errors/retry.
     */
    suspend fun resolveStreamTicket(
        videoId: String,
        forceRefresh: Boolean = false,
        suppressErrorBanner: Boolean = false
    ): StreamUrlTicket? {
        if (!forceRefresh) {
            val cached = _uiState.value.streamUrlCache[videoId]
            if (cached != null && cached.isUsable()) return cached
        }
        return when (val res = repository.requestStreamTicket(videoId)) {
            is RepoResult.Success -> {
                _uiState.update { it.copy(streamUrlCache = it.streamUrlCache + (videoId to res.data)) }
                res.data
            }
            is RepoResult.Failure -> {
                when {
                    handleFailureVersionBlock(res) -> Unit
                    res.requiresReauth -> lockForReauthentication(reason = res.message)
                    !suppressErrorBanner -> _uiState.update { it.copy(statusBanner = res.message) }
                    else -> Unit
                }
                null
            }
        }
    }

    fun markWatched(video: CachedVideoEntity, progressMs: Long, completed: Boolean) {
        viewModelScope.launch {
            repository.recordWatched(video, progressMs, completed)
        }
    }

    fun saveVideoExplicitly(video: CachedVideoEntity) {
        if (!controls.value.offlineSaveEnabled) {
            _uiState.update { it.copy(statusBanner = "Offline saving is currently unavailable.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(savingProgress = it.savingProgress + (video.id to 0.01f)) }
            val result = repository.saveVideoOffline(
                video = video,
                rewardVerificationToken = _uiState.value.rewardToken,
                onProgress = { progress ->
                    _uiState.update {
                        it.copy(savingProgress = it.savingProgress + (video.id to progress))
                    }
                }
            )
            when (result) {
                is RepoResult.Success -> {
                    _uiState.update {
                        it.copy(
                            savingProgress = it.savingProgress - video.id,
                            rewardToken = null,
                            statusBanner = "Saved for offline playback."
                        )
                    }
                }
                is RepoResult.Failure -> {
                    if (result.requiresReauth) {
                        lockForReauthentication(reason = result.message)
                    } else {
                        _uiState.update {
                            it.copy(
                                savingProgress = it.savingProgress - video.id,
                                statusBanner = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun deleteSaved(videoId: String) {
        viewModelScope.launch {
            repository.deleteSavedVideo(videoId)
            _uiState.update { it.copy(statusBanner = "Offline copy deleted.") }
        }
    }

    fun openOfflineVideo(entry: SavedVideoEntity) {
        if (entry.isExpired) {
            viewModelScope.launch {
                repository.deleteSavedVideo(entry.videoId)
                _uiState.update { it.copy(statusBanner = "Offline copy expired and was removed.") }
            }
            return
        }
        seedLivePlaybackSnapshot(
            videoId = entry.videoId,
            title = entry.title,
            storageProject = entry.storageProject,
            isOfflineEncrypted = true,
            positionMs = 0L,
            wasPlaying = true
        )
        _uiState.update {
            it.copy(
                activePlayer = ActivePlayback(
                    videoId = entry.videoId,
                    title = entry.title,
                    storageProject = entry.storageProject,
                    sourceUri = "ksvault://${entry.videoId}",
                    isOfflineEncrypted = true,
                    width = entry.width,
                    height = entry.height,
                    durationMs = entry.durationMs,
                    initialPositionMs = 0L,
                    initialPlayWhenReady = true
                )
            )
        }
        persistPlaybackStateNow()
    }

    fun closeOverlayPlayer() {
        clearLivePlaybackVideo()
        _uiState.update { it.copy(activePlayer = null) }
        persistPlaybackStateNow()
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearWatchedHistory()
            _uiState.update { it.copy(statusBanner = "Watched history cleared.") }
        }
    }

    fun handleRewardOutcome(outcome: AdRewardOutcome) {
        when (outcome) {
            is AdRewardOutcome.VerifiedCompletion -> {
                viewModelScope.launch {
                    when (val res = repository.verifyRewardedAd(outcome.adUnitId, outcome.completionToken)) {
                        is RepoResult.Success -> {
                            _uiState.update {
                                it.copy(
                                    rewardToken = res.data,
                                    rewardStatus = "Reward verified. One offline Save unlocked."
                                )
                            }
                        }
                        is RepoResult.Failure -> {
                            if (res.requiresReauth) {
                                lockForReauthentication(reason = res.message)
                            } else {
                                _uiState.update { it.copy(rewardStatus = res.message) }
                            }
                        }
                    }
                }
            }
            is AdRewardOutcome.SkippedOrFailed -> {
                _uiState.update { it.copy(rewardStatus = outcome.reason) }
            }
        }
    }

    fun refreshAdminData() {
        viewModelScope.launch {
            _uiState.update { it.copy(adminLoading = true) }
            val overview = repository.fetchAdminOverview()
            val users = repository.fetchAdminUsers()
            val versionPolicy = repository.fetchAdminVersionPolicy()
            val streamingAnalytics = repository.fetchAdminStreamingAnalytics()
            val reauthErr = (overview as? RepoResult.Failure)?.takeIf { it.requiresReauth }?.message
                ?: (users as? RepoResult.Failure)?.takeIf { it.requiresReauth }?.message
                ?: (versionPolicy as? RepoResult.Failure)?.takeIf { it.requiresReauth }?.message
            if (reauthErr != null) {
                lockForReauthentication(reason = reauthErr)
                return@launch
            }
            _uiState.update { state ->
                state.copy(
                    adminLoading = false,
                    adminOverview = (overview as? RepoResult.Success)?.data ?: state.adminOverview,
                    adminUsers = (users as? RepoResult.Success)?.data ?: state.adminUsers,
                    adminVersionPolicy = (versionPolicy as? RepoResult.Success)?.data ?: state.adminVersionPolicy,
                    adminStreamingAnalytics = (streamingAnalytics as? RepoResult.Success)?.data ?: state.adminStreamingAnalytics,
                    statusBanner = (overview as? RepoResult.Failure)?.message
                        ?: (users as? RepoResult.Failure)?.message
                )
            }
        }
    }

    fun saveAdminVersionPolicy(
        enabled: Boolean,
        latestVersion: String,
        minSupportedVersion: String,
        updateMessage: String,
        downloadUrl: String?
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(adminLoading = true, versionActionError = null, versionActionStatus = null) }
            val cleanedUrl = downloadUrl?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanedUrl != null && !cleanedUrl.startsWith("https://")) {
                _uiState.update {
                    it.copy(
                        adminLoading = false,
                        versionActionError = "Download URL must start with https://"
                    )
                }
                return@launch
            }
            val res = repository.updateAdminVersionPolicy(
                UpdateVersionPolicyRequest(
                    enabled = enabled,
                    latestVersion = latestVersion.trim(),
                    minSupportedVersion = minSupportedVersion.trim(),
                    updateMessage = updateMessage.trim(),
                    downloadUrl = cleanedUrl
                )
            )
            when (res) {
                is RepoResult.Success -> {
                    _uiState.update {
                        it.copy(
                            adminLoading = false,
                            adminVersionPolicy = res.data,
                            versionActionStatus = "Version policy saved."
                        )
                    }
                }
                is RepoResult.Failure -> {
                    if (res.requiresReauth) lockForReauthentication(res.message)
                    else _uiState.update {
                        it.copy(adminLoading = false, versionActionError = res.message)
                    }
                }
            }
        }
    }

    fun blockAppVersion(version: String, reason: String?) {
        val clean = version.trim()
        if (clean.isEmpty()) {
            _uiState.update { it.copy(versionActionError = "Enter a version number to block.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(adminLoading = true, versionActionError = null, versionActionStatus = null) }
            when (val res = repository.blockAppVersion(clean, reason)) {
                is RepoResult.Success -> {
                    _uiState.update {
                        it.copy(
                            adminLoading = false,
                            adminVersionPolicy = res.data,
                            versionActionStatus = "Blocked version $clean."
                        )
                    }
                }
                is RepoResult.Failure -> {
                    if (res.requiresReauth) lockForReauthentication(res.message)
                    else _uiState.update { it.copy(adminLoading = false, versionActionError = res.message) }
                }
            }
        }
    }

    fun unblockAppVersion(version: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(adminLoading = true, versionActionError = null, versionActionStatus = null) }
            when (val res = repository.unblockAppVersion(version)) {
                is RepoResult.Success -> {
                    _uiState.update {
                        it.copy(
                            adminLoading = false,
                            adminVersionPolicy = res.data,
                            versionActionStatus = "Unblocked version $version."
                        )
                    }
                }
                is RepoResult.Failure -> {
                    if (res.requiresReauth) lockForReauthentication(res.message)
                    else _uiState.update { it.copy(adminLoading = false, versionActionError = res.message) }
                }
            }
        }
    }

    fun clearVersionActionFeedback() {
        _uiState.update { it.copy(versionActionStatus = null, versionActionError = null) }
    }

    fun updateControls(dto: BackendControlsDto) {
        viewModelScope.launch {
            when (val res = repository.updateAdminControls(dto)) {
                is RepoResult.Success -> {
                    _uiState.update { it.copy(statusBanner = "Admin controls updated on backend.") }
                    refreshAdminData()
                }
                is RepoResult.Failure -> {
                    if (res.requiresReauth) lockForReauthentication(res.message)
                    else _uiState.update { it.copy(statusBanner = res.message) }
                }
            }
        }
    }

    fun toggleVideoVisibility(videoId: String, visible: Boolean) {
        viewModelScope.launch {
            when (val res = repository.setVideoVisibility(videoId, visible)) {
                is RepoResult.Success -> _uiState.update { it.copy(statusBanner = "Visibility updated.") }
                is RepoResult.Failure -> {
                    if (res.requiresReauth) lockForReauthentication(res.message)
                    else _uiState.update { it.copy(statusBanner = res.message) }
                }
            }
        }
    }

    fun toggleUserStatus(userId: String, isActive: Boolean) {
        viewModelScope.launch {
            when (val res = repository.setUserActive(userId, isActive)) {
                is RepoResult.Success -> refreshAdminData()
                is RepoResult.Failure -> {
                    if (res.requiresReauth) lockForReauthentication(res.message)
                    else _uiState.update { it.copy(statusBanner = res.message) }
                }
            }
        }
    }

    fun revokeUserSession(sessionId: String) {
        viewModelScope.launch {
            when (val res = repository.revokeSession(sessionId)) {
                is RepoResult.Success -> refreshAdminData()
                is RepoResult.Failure -> {
                    if (res.requiresReauth) lockForReauthentication(res.message)
                    else _uiState.update { it.copy(statusBanner = res.message) }
                }
            }
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null, rewardStatus = null) }
    }

    companion object {
        const val CATALOG_PAGE_SIZE = 200
    }

    class Factory(
        private val repository: KangleiSanaRepository,
        private val adsManager: UnityAdsManager,
        private val playbackStateStore: SecurePlaybackStateStore? = null,
        private val homePreferencesStore: HomePreferencesStore? = null,
        private val deviceIdStore: DeviceIdStore? = null,
        private val videoCacheManager: VideoCacheManager? = null,
        private val mediaThumbnailLoader: MediaThumbnailLoader? = null,
        private val onLowDataModeChanged: ((Boolean) -> Unit)? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(
                repository = repository,
                adsManager = adsManager,
                playbackStateStore = playbackStateStore,
                homePreferencesStore = homePreferencesStore,
                deviceIdStore = deviceIdStore,
                videoCacheManager = videoCacheManager,
                mediaThumbnailLoader = mediaThumbnailLoader,
                onLowDataModeChanged = onLowDataModeChanged
            ) as T
        }
    }
}
