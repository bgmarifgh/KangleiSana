package com.kanglei.sana.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kanglei.sana.AppContainer
import com.kanglei.sana.ui.screens.AdminScreen
import com.kanglei.sana.ui.screens.AuthScreen
import com.kanglei.sana.ui.screens.CreateAccountScreen
import com.kanglei.sana.ui.screens.FeedScreen
import com.kanglei.sana.ui.screens.HistoryScreen
import com.kanglei.sana.ui.screens.HomeScreen
import com.kanglei.sana.ui.screens.ImageViewerScreen
import com.kanglei.sana.ui.screens.OverlayPlayerScreen
import com.kanglei.sana.ui.screens.SavedScreen
import com.kanglei.sana.ui.screens.SystemScreen
import com.kanglei.sana.ui.screens.TicketsScreen
import com.kanglei.sana.ui.screens.UpdateRequiredScreen
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.KangleiSanaTheme
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack

private data class NavTab(
    val route: AppRoute,
    val label: String,
    val icon: ImageVector,
    val tag: String
)

@Composable
fun KangleiSanaApp(
    viewModel: MainViewModel,
    container: AppContainer,
    flagSecureActive: Boolean
) {
    KangleiSanaTheme {
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        val controls by viewModel.controls.collectAsStateWithLifecycle()
        val catalog by viewModel.catalog.collectAsStateWithLifecycle()
        val watchedHistory by viewModel.watchedHistory.collectAsStateWithLifecycle()
        val savedVideos by viewModel.savedVideos.collectAsStateWithLifecycle()
        val unityStatus by container.unityAdsManager.statusMessage.collectAsStateWithLifecycle()
        val unityDiagnostics by container.unityAdsManager.diagnostics.collectAsStateWithLifecycle()

        if (!state.bootChecked) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(PureBlack),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = CrimsonDeep, strokeWidth = 2.dp)
            }
            return@KangleiSanaTheme
        }

        val session = state.session
        val versionBlock = state.versionBlock
        if (versionBlock != null && session?.isAdmin != true) {
            UpdateRequiredScreen(
                blockInfo = versionBlock,
                checking = state.versionCheckLoading,
                onRetry = { viewModel.checkAppVersion(manual = true) }
            )
            return@KangleiSanaTheme
        }

        if (session == null) {
            AuthScreen(
                loading = state.authLoading,
                errorMessage = state.authError,
                configReadiness = state.configReadiness,
                flagSecureActive = flagSecureActive,
                ownerContactDestination = state.resolvedOwnerContactDestination,
                ticketSummary = state.ticketSummary,
                freeAccessLoading = state.freeAccessLoading,
                freeAccessStatus = state.freeAccessStatus,
                freeAccessError = state.freeAccessError,
                tempAccessRemainingMs = state.tempAccessRemainingMs,
                onLogin = viewModel::loginWithCredentials,
                onSecretCode = viewModel::loginWithSecretCode,
                onWatchAds = viewModel::watchFreeAccessAd,
                onRedeemAvailable = viewModel::redeemAvailableTickets,
                onRefreshTickets = viewModel::refreshTickets
            )
            return@KangleiSanaTheme
        }

        val activeOverlay = state.activePlayer
        if (activeOverlay != null) {
            OverlayPlayerScreen(
                playback = activeOverlay,
                mediaOkHttpClient = container.mediaOkHttpClient,
                cryptoManager = container.cryptoManager,
                descriptorProvider = { id -> viewModel.repository.getEncryptedDescriptorBlocking(id) },
                lowDataMode = state.lowDataMode,
                videoCacheManager = container.videoCacheManager,
                onPlaybackSnapshot = viewModel::updateLivePlaybackSnapshot,
                onClose = viewModel::closeOverlayPlayer
            )
            return@KangleiSanaTheme
        }

        val watchedIds = watchedHistory.map { it.videoId }.toSet()
        val savedIds = savedVideos.map { it.videoId }.toSet()
        val videoCatalog = catalog.filter { !viewModel.isImageItem(it) }
        val imageCatalog = catalog.filter { viewModel.isImageItem(it) }

        if (state.currentRoute == AppRoute.IMAGE_VIEWER) {
            ImageViewerScreen(
                images = imageCatalog,
                startIndex = state.imageViewerStartIndex,
                isAdmin = session.isAdmin,
                thumbnailLoader = container.mediaThumbnailLoader,
                resolveStreamTicket = viewModel::resolveStreamTicket,
                onBack = { viewModel.navigateBack() }
            )
            return@KangleiSanaTheme
        }

        if (state.currentRoute == AppRoute.FEED) {
            FeedScreen(
                videos = videoCatalog,
                startIndex = state.feedStartIndex,
                savedIds = savedIds,
                watchedIds = watchedIds,
                savingProgress = state.savingProgress,
                shuffleMode = state.shuffleMode,
                isAdmin = session.isAdmin,
                controls = controls,
                mediaOkHttpClient = container.mediaOkHttpClient,
                cryptoManager = container.cryptoManager,
                descriptorProvider = { id -> viewModel.repository.getEncryptedDescriptorBlocking(id) },
                resolveStreamTicket = viewModel::resolveStreamTicket,
                lowDataMode = state.lowDataMode,
                videoCacheManager = container.videoCacheManager,
                networkMonitor = container.networkMonitor,
                analyticsReporter = container.analyticsReporter,
                restoreTarget = state.pendingFeedRestore,
                onRestoreConsumed = viewModel::consumePendingFeedRestore,
                onPlaybackSnapshot = viewModel::updateLivePlaybackSnapshot,
                onMarkWatched = viewModel::markWatched,
                onSaveVideo = viewModel::saveVideoExplicitly,
                onToggleShuffle = viewModel::toggleShuffle,
                onBack = { viewModel.navigateBack() }
            )
            return@KangleiSanaTheme
        }

        BackHandler(enabled = state.routeStack.size > 1) {
            viewModel.navigateBack()
        }

        val tabs = buildList {
            add(NavTab(AppRoute.HOME, "HOME", Icons.Default.Home, "nav_home"))
            add(NavTab(AppRoute.FEED, "FEED", Icons.Default.PlayCircle, "nav_feed"))
            add(NavTab(AppRoute.HISTORY, "WATCH", Icons.Default.History, "nav_history"))
            add(NavTab(AppRoute.SAVED, "SAVED", Icons.Default.Download, "nav_saved"))
            add(NavTab(AppRoute.TICKETS, "TIX", Icons.Default.ConfirmationNumber, "nav_tickets"))
            if (session.isAdmin) {
                add(NavTab(AppRoute.ADMIN, "ADMIN", Icons.Default.AdminPanelSettings, "nav_admin"))
            }
            add(NavTab(AppRoute.SYSTEM, if (session.isAdmin) "SYS" else "ACCT", Icons.Default.Settings, "nav_system"))
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(PureBlack)
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            Box(modifier = Modifier.weight(1f)) {
                when (state.currentRoute) {
                    AppRoute.HOME -> {
                        val thumbVersion by container.mediaThumbnailLoader.thumbnailVersion.collectAsStateWithLifecycle()
                        HomeScreen(
                            catalog = catalog,
                            watchedIds = watchedIds,
                            savedIds = savedIds,
                            savingProgress = state.savingProgress,
                            controls = controls,
                            adsManager = container.unityAdsManager,
                            isAdmin = session.isAdmin,
                            layoutMode = state.homeLayoutMode,
                            searchQuery = state.searchQuery,
                            selectedBucket = state.selectedBucket,
                            shuffleMode = state.shuffleMode,
                            initialScrollIndex = state.catalogScrollIndex,
                            initialScrollOffsetPx = state.catalogScrollOffsetPx,
                            loading = state.catalogLoading,
                            loadingMore = state.catalogLoadingMore,
                            hasMore = state.catalogHasMore,
                            statusBanner = state.statusBanner,
                            backendConfigured = viewModel.repository.isBackendConfigured,
                            onLayoutModeChange = viewModel::setHomeLayoutMode,
                            onSearchChange = viewModel::setSearchQuery,
                            onBucketChange = viewModel::setBucketFilter,
                            onToggleShuffle = viewModel::toggleShuffle,
                            onScrollPositionChanged = viewModel::updateCatalogScrollPosition,
                            onLoadMore = viewModel::loadMoreCatalog,
                            onRefresh = viewModel::refreshCatalog,
                            onOpenFeedAt = viewModel::openFeedAt,
                            onOpenMediaItem = { item -> viewModel.openMediaItem(item, catalog) },
                            isImageItem = viewModel::isImageItem,
                            thumbnailLoader = container.mediaThumbnailLoader,
                            thumbnailVersion = thumbVersion,
                            thumbnailPrefetchDone = state.thumbnailPrefetchDone,
                            thumbnailPrefetchTotal = state.thumbnailPrefetchTotal,
                            resolveStreamTicket = { id, forceRefresh ->
                                viewModel.resolveStreamTicket(id, forceRefresh, suppressErrorBanner = true)
                            },
                            savedTicketsCount = state.ticketSummary.available,
                            isTemporarySession = state.isTemporarySession,
                            tempAccessRemainingMs = state.tempAccessRemainingMs,
                            canCreateAccount = state.canCreateAccount,
                            newlyIssuedSecretKey = state.newlyIssuedSecretKey,
                            onDismissSecretKey = viewModel::dismissNewlyIssuedSecretKey,
                            onOpenCreateAccount = {
                                viewModel.clearRegistrationFeedback()
                                viewModel.navigateTo(AppRoute.REGISTER)
                            },
                            onOpenTickets = { viewModel.navigateTo(AppRoute.TICKETS) },
                            lowDataMode = state.lowDataMode,
                            onSaveVideo = viewModel::saveVideoExplicitly,
                            onDismissBanner = viewModel::dismissBanner
                        )
                    }
                    AppRoute.HISTORY -> HistoryScreen(
                        entries = watchedHistory,
                        isAdmin = session.isAdmin,
                        onReplayVideo = { videoId ->
                            val idx = videoCatalog.indexOfFirst { it.id == videoId }.coerceAtLeast(0)
                            viewModel.openFeedAt(idx)
                        },
                        onClearHistory = viewModel::clearHistory
                    )
                    AppRoute.SAVED -> SavedScreen(
                        savedVideos = savedVideos,
                        controls = controls,
                        adsManager = container.unityAdsManager,
                        isAdmin = session.isAdmin,
                        rewardStatus = state.rewardStatus,
                        hasRewardToken = !state.rewardToken.isNullOrBlank(),
                        onPlayOffline = viewModel::openOfflineVideo,
                        onDeleteSaved = viewModel::deleteSaved,
                        onRewardOutcome = viewModel::handleRewardOutcome,
                        onDismissBanner = viewModel::dismissBanner
                    )
                    AppRoute.TICKETS -> TicketsScreen(
                        summary = state.ticketSummary,
                        tickets = state.ticketHistory,
                        isTemporarySession = state.isTemporarySession,
                        tempAccessRemainingMs = state.tempAccessRemainingMs,
                        onRefresh = viewModel::refreshTickets
                    )
                    AppRoute.REGISTER -> CreateAccountScreen(
                        canCreateAccount = state.canCreateAccount,
                        isTemporarySession = state.isTemporarySession,
                        tempAccessRemainingMs = state.tempAccessRemainingMs,
                        loading = state.registerLoading,
                        statusMessage = state.registerStatus,
                        errorMessage = state.registerError,
                        onRegister = viewModel::registerAccount,
                        onBack = { viewModel.navigateBack() }
                    )
                    AppRoute.ADMIN -> AdminScreen(
                        isAdmin = session.isAdmin,
                        controls = controls,
                        overview = state.adminOverview,
                        users = state.adminUsers,
                        catalog = catalog,
                        loading = state.adminLoading,
                        versionPolicy = state.adminVersionPolicy,
                        streamingAnalytics = state.adminStreamingAnalytics,
                        versionActionStatus = state.versionActionStatus,
                        versionActionError = state.versionActionError,
                        onRefresh = viewModel::refreshAdminData,
                        onUpdateControls = viewModel::updateControls,
                        onToggleVideoVisibility = viewModel::toggleVideoVisibility,
                        onToggleUserStatus = viewModel::toggleUserStatus,
                        onRevokeSession = viewModel::revokeUserSession,
                        onSaveVersionPolicy = viewModel::saveAdminVersionPolicy,
                        onBlockVersion = viewModel::blockAppVersion,
                        onUnblockVersion = viewModel::unblockAppVersion,
                        onClearVersionFeedback = viewModel::clearVersionActionFeedback
                    )
                    AppRoute.SYSTEM -> SystemScreen(
                        session = session,
                        flagSecureActive = flagSecureActive,
                        readiness = state.configReadiness,
                        unityStatus = unityStatus,
                        unityDiagnostics = unityDiagnostics,
                        isTemporarySession = state.isTemporarySession,
                        tempAccessRemainingMs = state.tempAccessRemainingMs,
                        newlyIssuedSecretKey = state.newlyIssuedSecretKey,
                        onDismissSecretKey = viewModel::dismissNewlyIssuedSecretKey,
                        onRetryBanner = { container.unityAdsManager.requestBannerRetry(manual = true) },
                        lowDataMode = state.lowDataMode,
                        videoCacheLimitMb = state.videoCacheLimitMb,
                        videoCacheUsageBytes = state.videoCacheUsageBytes,
                        thumbnailCacheUsageBytes = state.thumbnailCacheUsageBytes,
                        onToggleLowDataMode = viewModel::setLowDataMode,
                        onSelectVideoCacheLimitMb = viewModel::setVideoCacheLimitMb,
                        onRefreshCacheUsage = viewModel::refreshCacheUsage,
                        onClearCaches = viewModel::clearMediaCaches,
                        onSignOut = viewModel::signOut
                    )
                    AppRoute.FEED, AppRoute.IMAGE_VIEWER -> Unit
                }
            }

            // Minimal crimson-and-black bottom navigation bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PureBlack)
                    .border(1.dp, CrimsonDeep)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .height(60.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                tabs.forEach { tab ->
                    val selected = state.currentRoute == tab.route
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .height(60.dp)
                            .background(if (selected) CrimsonDeep else PureBlack)
                            .testTag(tab.tag)
                            .clickable { viewModel.navigateTo(tab.route) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (selected) PureBlack else CrimsonDeep,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = tab.label,
                            color = if (selected) PureBlack else CrimsonDeep,
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 9.sp,
                            letterSpacing = 0.8.sp,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }
        }
    }
}
