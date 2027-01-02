package com.kanglei.sana.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.kanglei.sana.ads.UnityAdsManager
import com.kanglei.sana.ads.UnityBannerSlot
import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.core.config.HomeLayoutMode
import com.kanglei.sana.data.local.BackendControlsEntity
import com.kanglei.sana.data.local.CachedVideoEntity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Image as ImageIcon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.kanglei.sana.core.security.AccessTimerClock
import com.kanglei.sana.data.repository.StreamUrlTicket
import com.kanglei.sana.player.MediaThumbnailLoader
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.components.FilterTabButton
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.StatusBannerBar
import com.kanglei.sana.ui.components.formatBytes
import com.kanglei.sana.ui.components.formatDuration
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
fun HomeScreen(
    catalog: List<CachedVideoEntity>,
    watchedIds: Set<String>,
    savedIds: Set<String>,
    savingProgress: Map<String, Float>,
    controls: BackendControlsEntity,
    adsManager: UnityAdsManager,
    isAdmin: Boolean = false,
    layoutMode: HomeLayoutMode = HomeLayoutMode.GRID,
    searchQuery: String,
    selectedBucket: String?,
    shuffleMode: Boolean,
    initialScrollIndex: Int = 0,
    initialScrollOffsetPx: Int = 0,
    loading: Boolean,
    loadingMore: Boolean = false,
    hasMore: Boolean = false,
    statusBanner: String?,
    backendConfigured: Boolean,
    onLayoutModeChange: (HomeLayoutMode) -> Unit = {},
    onSearchChange: (String) -> Unit,
    onBucketChange: (String?) -> Unit,
    onToggleShuffle: () -> Unit,
    onScrollPositionChanged: (Int, Int) -> Unit = { _, _ -> },
    onLoadMore: () -> Unit = {},
    onRefresh: () -> Unit,
    onOpenFeedAt: (Int) -> Unit,
    onOpenMediaItem: ((CachedVideoEntity) -> Unit)? = null,
    isImageItem: (CachedVideoEntity) -> Boolean = { false },
    thumbnailLoader: MediaThumbnailLoader? = null,
    thumbnailVersion: Int = 0,
    thumbnailPrefetchDone: Int = 0,
    thumbnailPrefetchTotal: Int = 0,
    resolveStreamTicket: (suspend (String, Boolean) -> StreamUrlTicket?)? = null,
    savedTicketsCount: Int = 0,
    isTemporarySession: Boolean = false,
    tempAccessRemainingMs: Long = 0L,
    canCreateAccount: Boolean = false,
    newlyIssuedSecretKey: String? = null,
    onDismissSecretKey: () -> Unit = {},
    onOpenCreateAccount: () -> Unit = {},
    onOpenTickets: () -> Unit = {},
    lowDataMode: Boolean = false,
    onSaveVideo: (CachedVideoEntity) -> Unit,
    onDismissBanner: () -> Unit
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialScrollIndex.coerceAtLeast(0),
        initialFirstVisibleItemScrollOffset = initialScrollOffsetPx.coerceAtLeast(0)
    )
    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = initialScrollIndex.coerceAtLeast(0),
        initialFirstVisibleItemScrollOffset = initialScrollOffsetPx.coerceAtLeast(0)
    )
    val currentCatalogSize = rememberUpdatedState(catalog.size)
    val currentHasMore = rememberUpdatedState(hasMore)
    val currentLoadingMore = rememberUpdatedState(loadingMore)
    val currentLoading = rememberUpdatedState(loading)
    val currentOnLoadMore = rememberUpdatedState(onLoadMore)

    LaunchedEffect(listState, layoutMode) {
        if (layoutMode != HomeLayoutMode.LIST) return@LaunchedEffect
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            )
        }
            .distinctUntilChanged()
            .collect { (idx, offset, lastVisible) ->
                onScrollPositionChanged(idx, offset)
                val total = currentCatalogSize.value
                if (total > 0 && currentHasMore.value && !currentLoadingMore.value && !currentLoading.value &&
                    lastVisible >= total - 6
                ) {
                    currentOnLoadMore.value()
                }
            }
    }

    LaunchedEffect(gridState, layoutMode) {
        if (layoutMode != HomeLayoutMode.GRID) return@LaunchedEffect
        snapshotFlow {
            Triple(
                gridState.firstVisibleItemIndex,
                gridState.firstVisibleItemScrollOffset,
                gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            )
        }
            .distinctUntilChanged()
            .collect { (idx, offset, lastVisible) ->
                onScrollPositionChanged(idx, offset)
                val total = currentCatalogSize.value
                if (total > 0 && currentHasMore.value && !currentLoadingMore.value && !currentLoading.value &&
                    lastVisible >= total - 6
                ) {
                    currentOnLoadMore.value()
                }
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
    ) {
        // Header strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = stringResource(R.string.app_name).uppercase(),
                    style = MaterialTheme.typography.headlineMedium,
                    letterSpacing = 3.sp
                )
                Text(
                    text = if (isAdmin) {
                        "${controls.totalVerifiedArchive} VERIFIED · ${controls.totalUnavailableArchive} UNAVAILABLE"
                    } else {
                        stringResource(R.string.tagline)
                    },
                    style = MaterialTheme.typography.labelSmall
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(
                    onClick = onToggleShuffle,
                    modifier = Modifier.testTag("home_shuffle_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Shuffle,
                        contentDescription = stringResource(R.string.cd_shuffle),
                        tint = if (shuffleMode) PureBlack else CrimsonDeep,
                        modifier = Modifier
                            .background(if (shuffleMode) CrimsonDeep else PureBlack)
                            .border(1.dp, CrimsonDeep)
                            .padding(6.dp)
                            .size(20.dp)
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("home_refresh_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.action_refresh),
                        tint = CrimsonDeep
                    )
                }
            }
        }

        if (!statusBanner.isNullOrBlank()) {
            StatusBannerBar(
                message = statusBanner,
                onDismiss = onDismissBanner,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        // Search box
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            singleLine = true,
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = stringResource(R.string.cd_search),
                    tint = CrimsonDeep
                )
            },
            placeholder = {
                Text(
                    text = stringResource(R.string.search_hint),
                    color = CrimsonDeep,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = CrimsonDeep,
                unfocusedBorderColor = CrimsonDeep,
                focusedTextColor = CrimsonDeep,
                unfocusedTextColor = CrimsonDeep,
                cursorColor = CrimsonDeep,
                focusedContainerColor = PureBlack,
                unfocusedContainerColor = PureBlack
            ),
            shape = MaterialTheme.shapes.small,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag("home_search_input")
        )

        if (!newlyIssuedSecretKey.isNullOrBlank()) {
            val context = LocalContext.current
            var copied by remember(newlyIssuedSecretKey) { mutableStateOf(false) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .border(1.5.dp, CrimsonDeep)
                    .background(PureBlack)
                    .padding(12.dp)
                    .testTag("home_secret_key_card"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Key,
                        contentDescription = "Your Secret Key",
                        tint = CrimsonDeep,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "YOUR SECRET KEY (SAVE NOW)",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        letterSpacing = 1.sp,
                        color = CrimsonDeep
                    )
                }
                Text(
                    text = newlyIssuedSecretKey,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    letterSpacing = 1.2.sp,
                    color = CrimsonDeep,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CrimsonDeep)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("issued_secret_key_text")
                )
                Text(
                    text = "Save this Secret Key now. Use it in the KEY tab to sign back in and keep your remaining temporary access. It will not be shown again.",
                    style = MaterialTheme.typography.labelSmall,
                    color = CrimsonDeep
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CrimsonActionButton(
                        label = if (copied) "COPIED" else "COPY SECRET KEY",
                        icon = Icons.Default.ContentCopy,
                        filled = true,
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("KangleiSana Secret Key", newlyIssuedSecretKey))
                            copied = true
                        },
                        modifier = Modifier.weight(1f),
                        testTag = "copy_secret_key_button"
                    )
                    CrimsonActionButton(
                        label = "SAVED",
                        filled = false,
                        onClick = onDismissSecretKey,
                        testTag = "dismiss_secret_key_button"
                    )
                }
            }
        }

        // Five Neon storage buckets filter bar (Admin only)
        if (isAdmin) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterTabButton(
                    label = "ALL",
                    selected = selectedBucket == null,
                    onClick = { onBucketChange(null) },
                    testTag = "bucket_filter_all"
                )
                BackendConfig.storageProjects.forEachIndexed { idx, project ->
                    FilterTabButton(
                        label = "0${idx + 1}",
                        selected = selectedBucket == project,
                        onClick = { onBucketChange(project) },
                        testTag = "bucket_filter_0${idx + 1}"
                    )
                }
            }
        }

        // Compact catalogue count & persisted layout switch (GRID default / LIST)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val countLabel = buildString {
                append(if (hasMore || loadingMore) "${catalog.size} LOADED…" else "${catalog.size} ITEMS")
                if (thumbnailPrefetchTotal > 0 && thumbnailPrefetchDone < thumbnailPrefetchTotal) {
                    append(" · THUMBS $thumbnailPrefetchDone/$thumbnailPrefetchTotal")
                }
            }
            Text(
                text = countLabel,
                fontFamily = MonoFontFamily,
                fontSize = 10.sp,
                letterSpacing = 1.sp,
                color = CrimsonDeep,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isTemporarySession && tempAccessRemainingMs > 0L) {
                    Text(
                        text = "TIME ${AccessTimerClock.formatCountdown(tempAccessRemainingMs)}",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        color = PureBlack,
                        modifier = Modifier
                            .background(CrimsonDeep)
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                            .testTag("home_temp_timer_badge")
                    )
                }
                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .border(1.dp, CrimsonDeep)
                        .clickable(onClick = onOpenTickets)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                        .testTag("home_saved_tickets_chip"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ConfirmationNumber,
                        contentDescription = stringResource(R.string.cd_open_tickets),
                        tint = CrimsonDeep,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = "Saved Tickets: $savedTicketsCount",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        color = CrimsonDeep
                    )
                }
            }
        }

        // Unlocked Create Account prompt shown strictly after redeeming a rewarded-ad ticket
        if (canCreateAccount && isTemporarySession && tempAccessRemainingMs > 0L) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .minimumInteractiveComponentSize()
                    .background(CrimsonDeep)
                    .clickable(onClick = onOpenCreateAccount)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("home_create_account_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonAdd,
                        contentDescription = stringResource(R.string.action_create_account),
                        tint = PureBlack,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "CREATE ACCOUNT UNLOCKED",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        letterSpacing = 1.sp,
                        color = PureBlack
                    )
                }
                Text(
                    text = "TIME ${AccessTimerClock.formatCountdown(tempAccessRemainingMs)}",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = PureBlack
                )
            }
        }

        // Layout switcher row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LayoutToggleButton(
                    label = "GRID",
                    icon = Icons.Default.GridView,
                    selected = layoutMode == HomeLayoutMode.GRID,
                    onClick = { onLayoutModeChange(HomeLayoutMode.GRID) },
                    testTag = "home_layout_grid"
                )
                LayoutToggleButton(
                    label = "LIST",
                    icon = Icons.AutoMirrored.Filled.ViewList,
                    selected = layoutMode == HomeLayoutMode.LIST,
                    onClick = { onLayoutModeChange(HomeLayoutMode.LIST) },
                    testTag = "home_layout_list"
                )
            }
        }

        if (loading) {
            LinearProgressIndicator(
                color = CrimsonDeep,
                trackColor = PureBlack,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        // Catalogue view (GRID Preview default / LIST View preserved)
        Box(modifier = Modifier.weight(1f)) {
            if (catalog.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (!backendConfigured) "LIBRARY UNAVAILABLE" else stringResource(R.string.empty_catalog),
                        style = MaterialTheme.typography.titleMedium,
                        letterSpacing = 2.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (!backendConfigured) {
                            "Unable to load the media library right now. Tap Refresh to try again."
                        } else {
                            "No matching items found. Tap Refresh to reload."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = CrimsonDeep
                    )
                    Spacer(Modifier.height(16.dp))
                    CrimsonActionButton(
                        label = stringResource(R.string.action_refresh),
                        onClick = onRefresh,
                        filled = false,
                        testTag = "empty_refresh_button"
                    )
                }
            } else if (layoutMode == HomeLayoutMode.GRID) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 156.dp),
                    state = gridState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.testTag("home_grid_view")
                ) {
                    gridItemsIndexed(catalog, key = { _, item -> item.id }) { index, video ->
                        val isImg = isImageItem(video)
                        VideoPreviewGridCard(
                            video = video,
                            isImage = isImg,
                            isAdmin = isAdmin,
                            isWatched = video.id in watchedIds,
                            isSaved = video.id in savedIds,
                            savingProgress = savingProgress[video.id],
                            offlineSaveEnabled = controls.offlineSaveEnabled,
                            streamingEnabled = controls.streamingEnabled,
                            thumbnailLoader = thumbnailLoader,
                            thumbnailVersion = thumbnailVersion,
                            resolveStreamTicket = resolveStreamTicket,
                            lowDataMode = lowDataMode,
                            onPlay = {
                                if (onOpenMediaItem != null) onOpenMediaItem(video) else onOpenFeedAt(index)
                            },
                            onSave = { onSaveVideo(video) }
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.testTag("home_list_view")
                ) {
                    itemsIndexed(catalog, key = { _, item -> item.id }) { index, video ->
                        val isWatched = video.id in watchedIds
                        val isSaved = video.id in savedIds
                        val progress = savingProgress[video.id]
                        VideoCatalogueRow(
                            video = video,
                            isImage = isImageItem(video),
                            isAdmin = isAdmin,
                            isWatched = isWatched,
                            isSaved = isSaved,
                            savingProgress = progress,
                            offlineSaveEnabled = controls.offlineSaveEnabled,
                            streamingEnabled = controls.streamingEnabled,
                            thumbnailLoader = thumbnailLoader,
                            thumbnailVersion = thumbnailVersion,
                            resolveStreamTicket = resolveStreamTicket,
                            lowDataMode = lowDataMode,
                            onPlay = {
                                if (onOpenMediaItem != null) onOpenMediaItem(video) else onOpenFeedAt(index)
                            },
                            onSave = { onSaveVideo(video) }
                        )
                    }
                }
            }
        }

        if (loadingMore) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                LinearProgressIndicator(
                    color = CrimsonDeep,
                    trackColor = PureBlack,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "LOADING MORE...",
                    fontFamily = MonoFontFamily,
                    fontSize = 9.sp,
                    letterSpacing = 1.sp,
                    color = CrimsonDeep
                )
            }
        }

        // Unity Banner Ad strictly on Home screen bottom (never over full-screen video)
        UnityBannerSlot(
            enabledByBackend = controls.bannerAdsEnabled,
            adsManager = adsManager,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun LayoutToggleButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .background(if (selected) CrimsonDeep else PureBlack)
            .border(1.dp, CrimsonDeep)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) PureBlack else CrimsonDeep,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            letterSpacing = 0.8.sp,
            color = if (selected) PureBlack else CrimsonDeep
        )
    }
}

private fun shortBucketLabel(storageProject: String): String {
    val suffix = storageProject.substringAfterLast('-', storageProject)
    return suffix.take(4).uppercase()
}

@Composable
private fun VideoPreviewGridCard(
    video: CachedVideoEntity,
    isImage: Boolean,
    isAdmin: Boolean = false,
    isWatched: Boolean,
    isSaved: Boolean,
    savingProgress: Float?,
    offlineSaveEnabled: Boolean,
    streamingEnabled: Boolean,
    thumbnailLoader: MediaThumbnailLoader?,
    thumbnailVersion: Int = 0,
    resolveStreamTicket: (suspend (String, Boolean) -> StreamUrlTicket?)?,
    lowDataMode: Boolean = false,
    onPlay: () -> Unit,
    onSave: () -> Unit
) {
    val playable = video.available && streamingEnabled
    val orientationTag = if (isImage) "IMG" else if (video.width > video.height) "LAND" else "PORT"
    val context = LocalContext.current

    var imageUrl by remember(video.id) { mutableStateOf<String?>(null) }
    var videoThumbBitmap by remember(video.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(video.id, isImage, playable, thumbnailLoader, thumbnailVersion, lowDataMode) {
        if (!playable || thumbnailLoader == null || resolveStreamTicket == null) return@LaunchedEffect
        if (isImage) {
            if (imageUrl.isNullOrBlank()) {
                val ticket = resolveStreamTicket(video.id, false)
                if (ticket != null && ticket.signedUrl.isNotBlank()) {
                    imageUrl = ticket.signedUrl
                }
            }
        } else {
            if (videoThumbBitmap != null) return@LaunchedEffect
            val cachedFile = thumbnailLoader.getCachedVideoFrameFile(video.id)
            if (cachedFile != null) {
                videoThumbBitmap = thumbnailLoader.decodeLocalThumbBitmap(cachedFile)
                return@LaunchedEffect
            }
            val ticket = resolveStreamTicket(video.id, false) ?: return@LaunchedEffect
            var extracted = thumbnailLoader.loadOrExtractVideoFrame(
                videoId = video.id,
                signedUrl = ticket.signedUrl,
                lowDataMode = lowDataMode
            )
            if (extracted == null) {
                val fresh = resolveStreamTicket(video.id, true)
                if (fresh != null && fresh.signedUrl.isNotBlank() && fresh.signedUrl != ticket.signedUrl) {
                    extracted = thumbnailLoader.loadOrExtractVideoFrame(
                        videoId = video.id,
                        signedUrl = fresh.signedUrl,
                        lowDataMode = lowDataMode
                    )
                }
            }
            if (extracted != null) {
                videoThumbBitmap = thumbnailLoader.decodeLocalThumbBitmap(extracted)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(PureBlack)
            .border(1.dp, CrimsonDeep)
            .clickable(enabled = playable, onClick = onPlay)
            .testTag("video_grid_card_${video.id}")
    ) {
        // Real thumbnail preview (Coil for images, cached keyframe JPEG for videos) with clean placeholder fallback
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .background(PureBlack)
                .border(1.dp, CrimsonDeep)
        ) {
            if (isImage && !imageUrl.isNullOrBlank() && thumbnailLoader != null) {
                val requestSize = if (lowDataMode) 240 else 360
                val imgRequest = remember(imageUrl, requestSize) {
                    ImageRequest.Builder(context)
                        .data(imageUrl)
                        .size(requestSize)
                        .crossfade(false)
                        .build()
                }
                SubcomposeAsyncImage(
                    model = imgRequest,
                    imageLoader = thumbnailLoader.imageLoader,
                    contentDescription = stringResource(R.string.cd_image_preview),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (!isImage && videoThumbBitmap != null) {
                Image(
                    bitmap = videoThumbBitmap!!.asImageBitmap(),
                    contentDescription = stringResource(R.string.cd_video_thumbnail),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Top-left storage bucket index (Admin only)
            if (isAdmin && video.storageProject.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .background(PureBlack)
                        .border(1.dp, CrimsonDeep)
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = shortBucketLabel(video.storageProject),
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        color = CrimsonDeep
                    )
                }
            }

            // Top-right media type / orientation badge
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .background(PureBlack)
                    .border(1.dp, CrimsonDeep)
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            ) {
                Text(
                    text = orientationTag,
                    fontFamily = MonoFontFamily,
                    fontSize = 9.sp,
                    color = CrimsonDeep
                )
            }

            // Center play or image icon affordance
            if (!isImage || imageUrl.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(36.dp)
                        .background(if (playable) CrimsonDeep else PureBlack)
                        .border(1.dp, CrimsonDeep),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isImage) Icons.Default.ImageIcon else Icons.Default.PlayArrow,
                        contentDescription = if (isImage) stringResource(R.string.cd_image_preview) else stringResource(R.string.action_play),
                        tint = if (playable) PureBlack else CrimsonDeep,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Bottom-right duration badge for videos when available
            if (!isImage && video.durationMs > 0L) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .background(PureBlack)
                        .border(1.dp, CrimsonDeep)
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = formatDuration(video.durationMs),
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        color = CrimsonDeep
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = video.title,
                style = MaterialTheme.typography.titleSmall,
                color = CrimsonDeep,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = formatBytes(video.sizeBytes),
                    fontFamily = MonoFontFamily,
                    fontSize = 9.sp,
                    color = CrimsonDeep,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (video.available && offlineSaveEnabled && !isSaved && savingProgress == null) {
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .border(1.dp, CrimsonDeep)
                            .clickable(onClick = onSave)
                            .padding(8.dp)
                            .testTag("save_video_${video.id}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = stringResource(R.string.cd_save_video),
                            tint = CrimsonDeep,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (!video.available) {
                    StateChip(label = stringResource(R.string.state_unavailable), filled = false)
                } else {
                    StateChip(label = stringResource(R.string.state_streaming), filled = false)
                }
                if (isWatched) {
                    StateChip(label = stringResource(R.string.state_watched), filled = false)
                }
                if (isSaved) {
                    StateChip(label = stringResource(R.string.state_saved), filled = true)
                }
                if (isAdmin && !video.visible) {
                    StateChip(label = "HIDDEN", filled = false)
                }
            }

            if (savingProgress != null) {
                LinearProgressIndicator(
                    progress = { savingProgress.coerceIn(0f, 1f) },
                    color = CrimsonDeep,
                    trackColor = PureBlack,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, CrimsonDeep)
                        .height(6.dp)
                )
                Text(
                    text = "SAVING ${(savingProgress * 100).toInt()}%",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 9.sp,
                    color = CrimsonDeep
                )
            }
        }
    }
}

@Composable
private fun VideoCatalogueRow(
    video: CachedVideoEntity,
    isImage: Boolean = false,
    isAdmin: Boolean = false,
    isWatched: Boolean,
    isSaved: Boolean,
    savingProgress: Float?,
    offlineSaveEnabled: Boolean,
    streamingEnabled: Boolean,
    thumbnailLoader: MediaThumbnailLoader? = null,
    thumbnailVersion: Int = 0,
    resolveStreamTicket: (suspend (String, Boolean) -> StreamUrlTicket?)? = null,
    lowDataMode: Boolean = false,
    onPlay: () -> Unit,
    onSave: () -> Unit
) {
    val playable = video.available && streamingEnabled
    val context = LocalContext.current
    var imageUrl by remember(video.id) { mutableStateOf<String?>(null) }
    var videoThumbBitmap by remember(video.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(video.id, isImage, playable, thumbnailLoader, thumbnailVersion, lowDataMode) {
        if (!playable || thumbnailLoader == null || resolveStreamTicket == null) return@LaunchedEffect
        if (isImage) {
            if (imageUrl.isNullOrBlank()) {
                val ticket = resolveStreamTicket(video.id, false)
                if (ticket != null && ticket.signedUrl.isNotBlank()) {
                    imageUrl = ticket.signedUrl
                }
            }
        } else {
            if (videoThumbBitmap != null) return@LaunchedEffect
            val cachedFile = thumbnailLoader.getCachedVideoFrameFile(video.id)
            if (cachedFile != null) {
                videoThumbBitmap = thumbnailLoader.decodeLocalThumbBitmap(cachedFile)
                return@LaunchedEffect
            }
            val ticket = resolveStreamTicket(video.id, false) ?: return@LaunchedEffect
            val extracted = thumbnailLoader.loadOrExtractVideoFrame(
                videoId = video.id,
                signedUrl = ticket.signedUrl,
                lowDataMode = true
            )
            if (extracted != null) {
                videoThumbBitmap = thumbnailLoader.decodeLocalThumbBitmap(extracted)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(PureBlack)
            .border(1.dp, CrimsonDeep)
            .clickable(enabled = playable, onClick = onPlay)
            .padding(12.dp)
            .testTag("video_card_${video.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier
                    .size(width = 72.dp, height = 46.dp)
                    .background(PureBlack)
                    .border(1.dp, CrimsonDeep),
                contentAlignment = Alignment.Center
            ) {
                if (isImage && !imageUrl.isNullOrBlank() && thumbnailLoader != null) {
                    val imgRequest = remember(imageUrl) {
                        ImageRequest.Builder(context)
                            .data(imageUrl)
                            .size(180)
                            .crossfade(false)
                            .build()
                    }
                    SubcomposeAsyncImage(
                        model = imgRequest,
                        imageLoader = thumbnailLoader.imageLoader,
                        contentDescription = stringResource(R.string.cd_image_preview),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (!isImage && videoThumbBitmap != null) {
                    Image(
                        bitmap = videoThumbBitmap!!.asImageBitmap(),
                        contentDescription = stringResource(R.string.cd_video_thumbnail),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = if (isImage) Icons.Default.ImageIcon else Icons.Default.PlayArrow,
                        contentDescription = if (isImage) stringResource(R.string.cd_image_preview) else stringResource(R.string.action_play),
                        tint = CrimsonDeep,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = video.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                val metaText = buildList {
                    if (isAdmin && video.storageProject.isNotBlank()) add(video.storageProject)
                    add(formatDuration(video.durationMs))
                    add(formatBytes(video.sizeBytes))
                    add(if (video.width > video.height) "LANDSCAPE" else "PORTRAIT")
                }.joinToString(" · ")
                Text(
                    text = metaText,
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (video.available && offlineSaveEnabled && !isSaved && savingProgress == null) {
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .border(1.dp, CrimsonDeep)
                            .clickable(onClick = onSave)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                            .testTag("save_video_${video.id}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = stringResource(R.string.cd_save_video),
                            tint = CrimsonDeep,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                }
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .background(if (video.available && streamingEnabled) CrimsonDeep else PureBlack)
                        .border(1.dp, CrimsonDeep)
                        .clickable(enabled = video.available && streamingEnabled, onClick = onPlay)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isImage) Icons.Default.ImageIcon else Icons.Default.PlayArrow,
                        contentDescription = if (isImage) stringResource(R.string.cd_image_preview) else stringResource(R.string.action_play),
                        tint = if (video.available && streamingEnabled) PureBlack else CrimsonDeep,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Three strictly separate state indicators: STREAMING / WATCHED / SAVED
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!video.available) {
                StateChip(label = stringResource(R.string.state_unavailable), filled = false)
            } else {
                StateChip(label = stringResource(R.string.state_streaming), filled = false)
            }
            if (isWatched) {
                StateChip(label = stringResource(R.string.state_watched), filled = false)
            }
            if (isSaved) {
                StateChip(label = stringResource(R.string.state_saved), filled = true)
            }
            if (isAdmin && !video.visible) {
                StateChip(label = "HIDDEN", filled = false)
            }
        }

        if (savingProgress != null) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { savingProgress.coerceIn(0f, 1f) },
                color = CrimsonDeep,
                trackColor = PureBlack,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, CrimsonDeep)
                    .height(6.dp)
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "SAVING ${(savingProgress * 100).toInt()}%",
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
                color = CrimsonDeep
            )
        }
    }
}
