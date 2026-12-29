package com.kanglei.sana.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.kanglei.sana.core.security.EncryptedPlaybackDescriptor
import com.kanglei.sana.core.security.KeystoreCryptoManager
import com.kanglei.sana.data.local.BackendControlsEntity
import com.kanglei.sana.data.local.CachedVideoEntity
import com.kanglei.sana.player.PlayerFactory
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.formatDuration
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient

/**
 * TikTok-style vertical full-screen video feed.
 * - Portrait & landscape support WITHOUT cropping (RESIZE_MODE_FIT).
 * - Pinch-to-zoom (1x..4x) and reposition/pan gestures.
 * - Swipe navigation with limited preloading (current + next only).
 * - Shuffle and sequential playback toggle.
 * - Strictly ZERO ads over full-screen video.
 * - Streaming marks video WATCHED only; NEVER triggers offline saving.
 */
@OptIn(UnstableApi::class)
@Composable
fun FeedScreen(
    videos: List<CachedVideoEntity>,
    startIndex: Int,
    savedIds: Set<String>,
    watchedIds: Set<String>,
    savingProgress: Map<String, Float>,
    shuffleMode: Boolean,
    controls: BackendControlsEntity,
    okHttpClient: OkHttpClient,
    cryptoManager: KeystoreCryptoManager,
    descriptorProvider: (String) -> EncryptedPlaybackDescriptor?,
    resolveStreamUrl: suspend (String) -> String?,
    onMarkWatched: (CachedVideoEntity, Long, Boolean) -> Unit,
    onSaveVideo: (CachedVideoEntity) -> Unit,
    onToggleShuffle: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val activity = context as? Activity
    var landscapeLocked by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    val orderedVideos = remember(videos, shuffleMode) {
        val playable = videos.filter { it.available }
        if (shuffleMode) playable.shuffled() else playable
    }

    if (orderedVideos.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PureBlack)
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = stringResource(R.string.empty_catalog),
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .border(1.dp, CrimsonDeep)
                        .clickable(onClick = onBack)
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                ) {
                    Text(text = "BACK", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        return
    }

    val initialPage = startIndex.coerceIn(0, orderedVideos.lastIndex)
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { orderedVideos.size })
    var muted by remember { mutableStateOf(false) }

    val player = remember {
        PlayerFactory.create(
            context = context,
            okHttpClient = okHttpClient,
            cryptoManager = cryptoManager,
            descriptorProvider = descriptorProvider
        ).apply {
            repeatMode = Player.REPEAT_MODE_ONE
            playWhenReady = true
        }
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    var currentUrlError by remember { mutableStateOf<String?>(null) }
    var isBuffering by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    val currentVideo = orderedVideos[pagerState.currentPage]

    // Reset zoom & load active video + limited preload for next item URL only
    LaunchedEffect(pagerState.currentPage, currentVideo.id) {
        zoomScale = 1f
        panOffset = Offset.Zero
        currentUrlError = null
        isBuffering = true
        if (!controls.streamingEnabled && currentVideo.id !in savedIds) {
            currentUrlError = "Streaming disabled by administrator."
            player.stop()
            return@LaunchedEffect
        }

        val targetUri = if (currentVideo.id in savedIds) {
            "ksvault://${currentVideo.id}"
        } else {
            resolveStreamUrl(currentVideo.id)
        }
        if (targetUri.isNullOrBlank()) {
            currentUrlError = "Stream URL unavailable."
            isBuffering = false
            return@LaunchedEffect
        }

        player.setMediaItem(MediaItem.fromUri(targetUri))
        player.volume = if (muted) 0f else 1f
        player.prepare()
        player.play()

        // Limited preloading: warm signed URL for immediate next video only
        val nextIndex = pagerState.currentPage + 1
        if (nextIndex < orderedVideos.size) {
            val next = orderedVideos[nextIndex]
            if (next.id !in savedIds) {
                resolveStreamUrl(next.id)
            }
        }
    }

    // Track progress & record WATCHED state strictly separate from SAVED
    LaunchedEffect(player, currentVideo.id) {
        var reportedWatched = false
        while (true) {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            durationMs = player.duration.coerceAtLeast(0L)
            isPlaying = player.isPlaying
            isBuffering = player.playbackState == Player.STATE_BUFFERING
            if (!reportedWatched && positionMs >= 4_000L) {
                reportedWatched = true
                onMarkWatched(currentVideo, positionMs, false)
            }
            delay(500L)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .testTag("feed_screen")
    ) {
        VerticalPager(
            state = pagerState,
            userScrollEnabled = zoomScale <= 1.05f,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val video = orderedVideos[page]
            val isCurrentPage = page == pagerState.currentPage
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(PureBlack)
                    .pointerInput(isCurrentPage) {
                        if (!isCurrentPage) return@pointerInput
                        detectTapGestures(
                            onTap = {
                                if (player.isPlaying) player.pause() else player.play()
                            },
                            onDoubleTap = {
                                if (zoomScale > 1.2f) {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    zoomScale = 2.2f
                                }
                            }
                        )
                    }
                    .pointerInput(isCurrentPage) {
                        if (!isCurrentPage) return@pointerInput
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (zoomScale * zoom).coerceIn(1f, 4f)
                            zoomScale = newScale
                            panOffset = if (newScale > 1.05f) {
                                panOffset + pan
                            } else {
                                Offset.Zero
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isCurrentPage) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                setBackgroundColor(android.graphics.Color.BLACK)
                                this.player = player
                            }
                        },
                        update = { view ->
                            if (view.player !== player) view.player = player
                            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoomScale
                                scaleY = zoomScale
                                translationX = panOffset.x
                                translationY = panOffset.y
                            }
                    )
                }

                if (isCurrentPage && isBuffering && currentUrlError == null) {
                    CircularProgressIndicator(
                        color = CrimsonDeep,
                        strokeWidth = 2.dp
                    )
                }

                if (isCurrentPage && currentUrlError != null) {
                    Box(
                        modifier = Modifier
                            .border(1.5.dp, CrimsonDeep)
                            .background(PureBlack)
                            .padding(16.dp)
                    ) {
                        Text(
                            text = currentUrlError ?: "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = CrimsonDeep
                        )
                    }
                }
            }
        }

        // Top minimal controls bar (NO ADS)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .background(PureBlack)
                    .border(1.dp, CrimsonDeep)
                    .testTag("feed_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = CrimsonDeep
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "${pagerState.currentPage + 1}/${orderedVideos.size}",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = CrimsonDeep,
                    modifier = Modifier
                        .background(PureBlack)
                        .border(1.dp, CrimsonDeep)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
                IconButton(
                    onClick = onToggleShuffle,
                    modifier = Modifier
                        .background(if (shuffleMode) CrimsonDeep else PureBlack)
                        .border(1.dp, CrimsonDeep)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shuffle,
                        contentDescription = stringResource(R.string.cd_shuffle),
                        tint = if (shuffleMode) PureBlack else CrimsonDeep
                    )
                }
                IconButton(
                    onClick = {
                        landscapeLocked = !landscapeLocked
                        activity?.requestedOrientation = if (landscapeLocked) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                    },
                    modifier = Modifier
                        .background(if (landscapeLocked) CrimsonDeep else PureBlack)
                        .border(1.dp, CrimsonDeep)
                        .testTag("feed_orientation_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.ScreenRotation,
                        contentDescription = stringResource(R.string.cd_orientation_toggle),
                        tint = if (landscapeLocked) PureBlack else CrimsonDeep
                    )
                }
            }
        }

        // Right vertical action stack
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            IconButton(
                onClick = {
                    muted = !muted
                    player.volume = if (muted) 0f else 1f
                },
                modifier = Modifier
                    .background(PureBlack)
                    .border(1.dp, CrimsonDeep)
            ) {
                Icon(
                    imageVector = if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = stringResource(R.string.cd_mute_toggle),
                    tint = CrimsonDeep
                )
            }
            if (zoomScale > 1.05f) {
                IconButton(
                    onClick = {
                        zoomScale = 1f
                        panOffset = Offset.Zero
                    },
                    modifier = Modifier
                        .background(PureBlack)
                        .border(1.dp, CrimsonDeep)
                ) {
                    Icon(
                        imageVector = Icons.Default.ZoomOutMap,
                        contentDescription = stringResource(R.string.cd_zoom_reset),
                        tint = CrimsonDeep
                    )
                }
            }
            val isSaved = currentVideo.id in savedIds
            if (controls.offlineSaveEnabled && !isSaved) {
                IconButton(
                    onClick = { onSaveVideo(currentVideo) },
                    modifier = Modifier
                        .background(PureBlack)
                        .border(1.dp, CrimsonDeep)
                        .testTag("feed_save_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = stringResource(R.string.cd_save_video),
                        tint = CrimsonDeep
                    )
                }
            }
        }

        // Bottom info + seek bar (strictly NO ads here)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .background(PureBlack)
                .border(1.dp, CrimsonDeep)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = currentVideo.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (currentVideo.id in savedIds) {
                    StateChip(label = "SAVED", filled = true)
                } else {
                    StateChip(label = "STREAM", filled = false)
                }
                if (currentVideo.id in watchedIds) {
                    StateChip(label = "WATCHED", filled = false)
                }
            }

            Spacer(Modifier.height(2.dp))
            Text(
                text = "${currentVideo.storageProject} · ${if (currentVideo.width > currentVideo.height) "LANDSCAPE" else "PORTRAIT"} · ${if (shuffleMode) "SHUFFLE" else "SEQUENTIAL"}",
                fontFamily = MonoFontFamily,
                fontSize = 10.sp,
                color = CrimsonDeep
            )

            val savePct = savingProgress[currentVideo.id]
            if (savePct != null) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { savePct.coerceIn(0f, 1f) },
                    color = CrimsonDeep,
                    trackColor = PureBlack,
                    modifier = Modifier.fillMaxWidth().border(1.dp, CrimsonDeep)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { if (player.isPlaying) player.pause() else player.play() }
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = stringResource(R.string.cd_play_pause),
                        tint = CrimsonDeep
                    )
                }
                Text(
                    text = formatDuration(positionMs),
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
                Spacer(Modifier.width(8.dp))
                Slider(
                    value = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                    onValueChange = { fraction ->
                        if (durationMs > 0L) {
                            player.seekTo((fraction * durationMs).toLong())
                        }
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = CrimsonDeep,
                        activeTrackColor = CrimsonDeep,
                        inactiveTrackColor = PureBlack
                    ),
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = formatDuration(durationMs),
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep
                )
            }
        }
    }
}
