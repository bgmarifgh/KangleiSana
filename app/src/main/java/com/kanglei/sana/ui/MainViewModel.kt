package com.kanglei.sana.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kanglei.sana.ads.AdRewardOutcome
import com.kanglei.sana.ads.UnityAdsManager
import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.core.config.ConfigReadiness
import com.kanglei.sana.core.security.StoredSession
import com.kanglei.sana.data.local.BackendControlsEntity
import com.kanglei.sana.data.local.CachedVideoEntity
import com.kanglei.sana.data.local.SavedVideoEntity
import com.kanglei.sana.data.local.WatchedHistoryEntity
import com.kanglei.sana.data.remote.AdminOverviewResponse
import com.kanglei.sana.data.remote.AdminUserDto
import com.kanglei.sana.data.remote.BackendControlsDto
import com.kanglei.sana.data.repository.KangleiSanaRepository
import com.kanglei.sana.data.repository.RepoResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppRoute {
    HOME,
    FEED,
    HISTORY,
    SAVED,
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
    val durationMs: Long
)

data class MainUiState(
    val bootChecked: Boolean = false,
    val session: StoredSession? = null,
    val authLoading: Boolean = false,
    val authError: String? = null,
    val catalogLoading: Boolean = false,
    val statusBanner: String? = null,
    val searchQuery: String = "",
    val selectedBucket: String? = null,
    val shuffleMode: Boolean = false,
    val currentRoute: AppRoute = AppRoute.HOME,
    val routeStack: List<AppRoute> = listOf(AppRoute.HOME),
    val feedStartIndex: Int = 0,
    val savingProgress: Map<String, Float> = emptyMap(),
    val rewardToken: String? = null,
    val rewardStatus: String? = null,
    val activePlayer: ActivePlayback? = null,
    val streamUrlCache: Map<String, String> = emptyMap(),
    val adminOverview: AdminOverviewResponse? = null,
    val adminUsers: List<AdminUserDto> = emptyList(),
    val adminLoading: Boolean = false,
    val configReadiness: ConfigReadiness = BackendConfig.readiness()
)

class MainViewModel(
    val repository: KangleiSanaRepository,
    val adsManager: UnityAdsManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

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

    private fun bootstrap() {
        viewModelScope.launch {
            repository.purgeExpiredOfflineVideos()
            val stored = repository.getSavedSession()
            if (stored != null) {
                _uiState.update { it.copy(session = stored, bootChecked = true) }
                if (repository.isBackendConfigured) {
                    when (val check = repository.validateSession()) {
                        is RepoResult.Success -> {
                            _uiState.update { it.copy(session = check.data) }
                            refreshCatalog()
                        }
                        is RepoResult.Failure -> {
                            if (check.requiresReauth) {
                                _uiState.update {
                                    it.copy(session = null, authError = check.message)
                                }
                            } else {
                                _uiState.update { it.copy(statusBanner = check.message) }
                            }
                        }
                    }
                }
            } else {
                _uiState.update { it.copy(bootChecked = true) }
            }
        }
    }

    fun loginWithCredentials(identifier: String, password: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(authLoading = true, authError = null) }
            when (val result = repository.login(identifier, password)) {
                is RepoResult.Success -> {
                    _uiState.update {
                        it.copy(
                            session = result.data,
                            authLoading = false,
                            authError = null,
                            currentRoute = AppRoute.HOME,
                            routeStack = listOf(AppRoute.HOME)
                        )
                    }
                    refreshCatalog()
                }
                is RepoResult.Failure -> {
                    _uiState.update { it.copy(authLoading = false, authError = result.message) }
                }
            }
        }
    }

    fun loginWithSecretCode(code: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(authLoading = true, authError = null) }
            when (val result = repository.loginWithSecretCode(code)) {
                is RepoResult.Success -> {
                    _uiState.update {
                        it.copy(
                            session = result.data,
                            authLoading = false,
                            authError = null,
                            currentRoute = AppRoute.HOME,
                            routeStack = listOf(AppRoute.HOME)
                        )
                    }
                    refreshCatalog()
                }
                is RepoResult.Failure -> {
                    _uiState.update { it.copy(authLoading = false, authError = result.message) }
                }
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            repository.logout()
            _uiState.update {
                MainUiState(
                    bootChecked = true,
                    configReadiness = BackendConfig.readiness()
                )
            }
        }
    }

    fun navigateTo(route: AppRoute) {
        _uiState.update { state ->
            if (state.currentRoute == route) state
            else state.copy(
                currentRoute = route,
                routeStack = state.routeStack.filterNot { it == route } + route
            )
        }
        if (route == AppRoute.ADMIN && _uiState.value.session?.isAdmin == true) {
            refreshAdminData()
        }
    }

    fun navigateBack(): Boolean {
        val state = _uiState.value
        if (state.activePlayer != null) {
            _uiState.update { it.copy(activePlayer = null) }
            return true
        }
        if (state.routeStack.size > 1) {
            val popped = state.routeStack.dropLast(1)
            _uiState.update { it.copy(currentRoute = popped.last(), routeStack = popped) }
            return true
        }
        return false
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setBucketFilter(bucket: String?) {
        _uiState.update { it.copy(selectedBucket = bucket) }
    }

    fun toggleShuffle() {
        _uiState.update { it.copy(shuffleMode = !it.shuffleMode) }
    }

    fun openFeedAt(index: Int) {
        _uiState.update {
            it.copy(
                feedStartIndex = index.coerceAtLeast(0),
                currentRoute = AppRoute.FEED,
                routeStack = it.routeStack.filterNot { r -> r == AppRoute.FEED } + AppRoute.FEED
            )
        }
    }

    fun refreshCatalog() {
        viewModelScope.launch {
            _uiState.update { it.copy(catalogLoading = true, statusBanner = null) }
            when (val res = repository.refreshCatalog(
                query = _uiState.value.searchQuery,
                bucket = _uiState.value.selectedBucket
            )) {
                is RepoResult.Success -> {
                    _uiState.update { it.copy(catalogLoading = false, statusBanner = null) }
                }
                is RepoResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            catalogLoading = false,
                            statusBanner = res.message,
                            session = if (res.requiresReauth) null else it.session
                        )
                    }
                }
            }
        }
    }

    suspend fun resolveStreamUrl(videoId: String): String? {
        val cached = _uiState.value.streamUrlCache[videoId]
        if (!cached.isNullOrBlank()) return cached
        return when (val res = repository.requestStreamUrl(videoId)) {
            is RepoResult.Success -> {
                _uiState.update { it.copy(streamUrlCache = it.streamUrlCache + (videoId to res.data)) }
                res.data
            }
            is RepoResult.Failure -> {
                _uiState.update {
                    it.copy(
                        statusBanner = res.message,
                        session = if (res.requiresReauth) null else it.session
                    )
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
            _uiState.update { it.copy(statusBanner = "Offline saving is disabled by administrator.") }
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
                            statusBanner = "Saved encrypted offline copy."
                        )
                    }
                }
                is RepoResult.Failure -> {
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

    fun deleteSaved(videoId: String) {
        viewModelScope.launch {
            repository.deleteSavedVideo(videoId)
            _uiState.update { it.copy(statusBanner = "Encrypted offline copy deleted.") }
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
                    durationMs = entry.durationMs
                )
            )
        }
    }

    fun closeOverlayPlayer() {
        _uiState.update { it.copy(activePlayer = null) }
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
                            _uiState.update { it.copy(rewardStatus = res.message) }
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
            _uiState.update { state ->
                state.copy(
                    adminLoading = false,
                    adminOverview = (overview as? RepoResult.Success)?.data ?: state.adminOverview,
                    adminUsers = (users as? RepoResult.Success)?.data ?: state.adminUsers,
                    statusBanner = (overview as? RepoResult.Failure)?.message
                        ?: (users as? RepoResult.Failure)?.message
                )
            }
        }
    }

    fun updateControls(dto: BackendControlsDto) {
        viewModelScope.launch {
            when (val res = repository.updateAdminControls(dto)) {
                is RepoResult.Success -> {
                    _uiState.update { it.copy(statusBanner = "Admin controls updated on backend.") }
                    refreshAdminData()
                }
                is RepoResult.Failure -> {
                    _uiState.update { it.copy(statusBanner = res.message) }
                }
            }
        }
    }

    fun toggleVideoVisibility(videoId: String, visible: Boolean) {
        viewModelScope.launch {
            when (val res = repository.setVideoVisibility(videoId, visible)) {
                is RepoResult.Success -> _uiState.update { it.copy(statusBanner = "Visibility updated.") }
                is RepoResult.Failure -> _uiState.update { it.copy(statusBanner = res.message) }
            }
        }
    }

    fun toggleUserStatus(userId: String, isActive: Boolean) {
        viewModelScope.launch {
            when (val res = repository.setUserActive(userId, isActive)) {
                is RepoResult.Success -> refreshAdminData()
                is RepoResult.Failure -> _uiState.update { it.copy(statusBanner = res.message) }
            }
        }
    }

    fun revokeUserSession(sessionId: String) {
        viewModelScope.launch {
            when (val res = repository.revokeSession(sessionId)) {
                is RepoResult.Success -> refreshAdminData()
                is RepoResult.Failure -> _uiState.update { it.copy(statusBanner = res.message) }
            }
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null, rewardStatus = null) }
    }

    class Factory(
        private val repository: KangleiSanaRepository,
        private val adsManager: UnityAdsManager
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(repository, adsManager) as T
        }
    }
}
