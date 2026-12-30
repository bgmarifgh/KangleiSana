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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.flow.distinctUntilChanged
import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.data.local.BackendControlsEntity
import com.kanglei.sana.data.local.CachedVideoEntity
import com.kanglei.sana.ui.components.CrimsonActionButton
import com.kanglei.sana.ui.components.FilterTabButton
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.StatusBannerBar
import com.kanglei.sana.ui.components.formatBytes
import com.kanglei.sana.ui.components.formatDuration
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack

@Composable
fun HomeScreen(
    catalog: List<CachedVideoEntity>,
    watchedIds: Set<String>,
    savedIds: Set<String>,
    savingProgress: Map<String, Float>,
    controls: BackendControlsEntity,
    adsManager: UnityAdsManager,
    searchQuery: String,
    selectedBucket: String?,
    shuffleMode: Boolean,
    initialScrollIndex: Int = 0,
    initialScrollOffsetPx: Int = 0,
    loading: Boolean,
    statusBanner: String?,
    backendConfigured: Boolean,
    onSearchChange: (String) -> Unit,
    onBucketChange: (String?) -> Unit,
    onToggleShuffle: () -> Unit,
    onScrollPositionChanged: (Int, Int) -> Unit = { _, _ -> },
    onRefresh: () -> Unit,
    onOpenFeedAt: (Int) -> Unit,
    onSaveVideo: (CachedVideoEntity) -> Unit,
    onDismissBanner: () -> Unit
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialScrollIndex.coerceAtLeast(0),
        initialFirstVisibleItemScrollOffset = initialScrollOffsetPx.coerceAtLeast(0)
    )

    LaunchedEffect(listState) {
        snapshotFlow {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }
            .distinctUntilChanged()
            .collect { (idx, offset) ->
                onScrollPositionChanged(idx, offset)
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
                    text = "${controls.totalVerifiedArchive} VERIFIED · ${controls.totalUnavailableArchive} UNAVAILABLE",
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

        // Five Neon storage buckets filter bar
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

        if (loading) {
            LinearProgressIndicator(
                color = CrimsonDeep,
                trackColor = PureBlack,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            )
        }

        // Catalogue list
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
                        text = if (!backendConfigured) "BACKEND REQUIRED" else stringResource(R.string.empty_catalog),
                        style = MaterialTheme.typography.titleMedium,
                        letterSpacing = 2.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (!backendConfigured) {
                            "Connect BGMCLOUD_API_BASE_URL to load the 1,879 verified archive entries across bgmCloud-01 to bgmCloud-05."
                        } else {
                            "No matching videos cached. Tap Refresh to query BGMCloud."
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
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(catalog, key = { _, item -> item.id }) { index, video ->
                        val isWatched = video.id in watchedIds
                        val isSaved = video.id in savedIds
                        val progress = savingProgress[video.id]
                        VideoCatalogueRow(
                            video = video,
                            isWatched = isWatched,
                            isSaved = isSaved,
                            savingProgress = progress,
                            offlineSaveEnabled = controls.offlineSaveEnabled,
                            streamingEnabled = controls.streamingEnabled,
                            onPlay = { onOpenFeedAt(index) },
                            onSave = { onSaveVideo(video) }
                        )
                    }
                }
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
private fun VideoCatalogueRow(
    video: CachedVideoEntity,
    isWatched: Boolean,
    isSaved: Boolean,
    savingProgress: Float?,
    offlineSaveEnabled: Boolean,
    streamingEnabled: Boolean,
    onPlay: () -> Unit,
    onSave: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(PureBlack)
            .border(1.dp, CrimsonDeep)
            .clickable(enabled = video.available && streamingEnabled, onClick = onPlay)
            .padding(12.dp)
            .testTag("video_card_${video.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = video.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${video.storageProject} · ${formatDuration(video.durationMs)} · ${formatBytes(video.sizeBytes)} · ${if (video.width > video.height) "LANDSCAPE" else "PORTRAIT"}",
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
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = stringResource(R.string.action_play),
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
            if (!video.visible) {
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
                text = "ENCRYPTING AES-GCM ${(savingProgress * 100).toInt()}%",
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 9.sp,
                color = CrimsonDeep
            )
        }
    }
}
