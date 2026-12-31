package com.kanglei.sana.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.kanglei.sana.core.security.EncryptedPlaybackDescriptor
import com.kanglei.sana.core.security.KeystoreCryptoManager
import com.kanglei.sana.data.local.BackendControlsEntity
import com.kanglei.sana.data.local.CachedVideoEntity
import com.kanglei.sana.data.repository.StreamUrlTicket
import com.kanglei.sana.player.PlaybackDiagnostics
import com.kanglei.sana.player.PlaybackSpeedPolicy
import com.kanglei.sana.player.PlayerFactory
import com.kanglei.sana.ui.PlaybackRestoreTarget
import com.kanglei.sana.ui.components.PlaybackSpeedButton
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.formatDuration
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient

internal object FeedGesturePolicy {
    const val MIN_ZOOM = 1f
    const val MAX_ZOOM = 4f
    const val ZOOM_LOCK_THRESHOLD = 1.05f

    /**
     * Single-finger drags when unzoomed MUST remain unconsumed so VerticalPager handles
     * smooth vertical swiping between videos. Multi-touch pinch gestures always engage
     * zoom, and single-finger pan engages only while zoomed past ZOOM_LOCK_THRESHOLD.
     */
    fun shouldConsumeTransform(pressedPointerCount: Int, currentZoomScale: Float): Boolean {
        return pressedPointerCount >= 2 || currentZoomScale > ZOOM_LOCK_THRESHOLD
    }

    fun clampZoom(scale: Float): Float = scale.coerceIn(MIN_ZOOM, MAX_ZOOM)

    fun clampPan(offset: Offset, scale: Float, containerSize: IntSize): Offset {
        if (scale <= ZOOM_LOCK_THRESHOLD || containerSize.width <= 0 || containerSize.height <= 0) {
            return Offset.Zero
        }
        val maxX = (containerSize.width * (scale - 1f)) / 2f
        val maxY = (containerSize.height * (scale - 1f)) / 2f
        return Offset(
            x = offset.x.coerceIn(-maxX, maxX),
            y = offset.y.coerceIn(-maxY, maxY)
        )
    }
}

/**
 * TikTok-style vertical full-screen video feed.
 * - Portrait & landscape support WITHOUT cropping (RESIZE_MODE_FIT).
 * - TextureView surface so pinch-to-zoom (1x..4x) & pan transforms render cleanly inside VerticalPager.
 * - Single-finger vertical drags pass through unconsumed to VerticalPager when unzoomed.
 * - Clean media OkHttpClient (zero Bearer headers on S3 signed URLs) + MIME sniffing for extensionless objects.
 * - Secret-safe diagnostics + actionable error message + RETRY with forced fresh signed URL.
 * - Exact timestamp & play/pause state restoration after mandatory re-authentication.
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
    isAdmin: Boolean = false,
    controls: BackendControlsEntity,
    mediaOkHttpClient: OkHttpClient,
    cryptoManager: KeystoreCryptoManager,
    descriptorProvider: (String) -> EncryptedPlaybackDescriptor?,
    resolveStreamTicket: suspend (String, Boolean) -> StreamUrlTicket?,
    restoreTarget: PlaybackRestoreTarget? = null,
    onRestoreConsumed: (Long) -> Unit = {},
    onPlaybackSnapshot: (
        videoId: String,
        title: String,
        storageProject: String,
        isOfflineEncrypted: Boolean,
        positionMs: Long,
        wasPlaying: Boolean,
        forcePersist: Boolean
    ) -> Unit = { _, _, _, _, _, _, _ -> },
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

    val orderedVideos = remember(videos, shuffleMode, restoreTarget?.token) {
        val playable = videos.filter { it.available }
        if (!shuffleMode) {
            playable
        } else {
            val shuffled = playable.shuffled()
            val targetId = restoreTarget?.videoId
            if (targetId != null) {
                val targetItem = shuffled.firstOrNull { it.id == targetId }
                if (targetItem != null) {
                    val idx = startIndex.coerceIn(0, shuffled.lastIndex)
                    val remaining = shuffled.filterNot { it.id == targetId }.toMutableList()
                    remaining.add(idx.coerceIn(0, remaining.size), targetItem)
                    remaining
                } else {
                    shuffled
                }
            } else {
                shuffled
            }
        }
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

    val initialPage = remember(restoreTarget?.token, startIndex, orderedVideos.size) {
        val byRestore = restoreTarget?.let { t ->
            orderedVideos.indexOfFirst { it.id == t.videoId }.takeIf { it >= 0 }
        }
        (byRestore ?: startIndex).coerceIn(0, orderedVideos.lastIndex)
    }
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { orderedVideos.size })
    var muted by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableFloatStateOf(PlaybackSpeedPolicy.DEFAULT_SPEED) }

    val player = remember {
        PlayerFactory.create(
            context = context,
            mediaOkHttpClient = mediaOkHttpClient,
            cryptoManager = cryptoManager,
            descriptorProvider = descriptorProvider
        ).apply {
            repeatMode = Player.REPEAT_MODE_ONE
            playbackParameters = PlaybackParameters(
                PlaybackSpeedPolicy.DEFAULT_SPEED,
                PlaybackSpeedPolicy.DEFAULT_PITCH
            )
            playWhenReady = restoreTarget?.wasPlaying ?: true
        }
    }

    val currentVideo = orderedVideos[pagerState.currentPage.coerceIn(0, orderedVideos.lastIndex)]
    var retryNonce by remember(currentVideo.id) { mutableIntStateOf(0) }
    var activeSourceUri by remember { mutableStateOf("") }
    var currentUrlError by remember { mutableStateOf<String?>(null) }
    var isBuffering by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(restoreTarget?.wasPlaying ?: true) }
    var hasReachedReady by remember(currentVideo.id) { mutableStateOf(false) }
    var positionMs by remember {
        mutableLongStateOf(
            if (restoreTarget?.videoId == currentVideo.id) restoreTarget.positionMs else 0L
        )
    }
    var durationMs by remember { mutableLongStateOf(currentVideo.durationMs) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var appliedRestoreToken by remember { mutableStateOf<Long?>(null) }

    val latestVideo by rememberUpdatedState(currentVideo)
    val latestSavedIds by rememberUpdatedState(savedIds)
    val latestRestoreTarget by rememberUpdatedState(restoreTarget)
    val latestOnRestoreConsumed by rememberUpdatedState(onRestoreConsumed)
    val latestOnSnapshot by rememberUpdatedState(onPlaybackSnapshot)
    val latestSourceUri by rememberUpdatedState(activeSourceUri)

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val vid = latestVideo
                val dur = player.duration.coerceAtLeast(0L)
                if (dur > 0L) durationMs = dur
                PlaybackDiagnostics.logStateChange(vid.id, playbackState, player.playWhenReady, dur)

                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        if (currentUrlError == null) isBuffering = true
                    }
                    Player.STATE_READY -> {
                        hasReachedReady = true
                        isBuffering = false
                        val pending = latestRestoreTarget
                        if (pending != null && pending.videoId == vid.id && appliedRestoreToken != pending.token) {
                            val clampedPos = if (dur > 0L) pending.positionMs.coerceIn(0L, dur) else pending.positionMs.coerceAtLeast(0L)
                            player.seekTo(clampedPos)
                            player.playWhenReady = pending.wasPlaying
                            if (pending.wasPlaying) player.play() else player.pause()
                            positionMs = clampedPos
                            isPlaying = pending.wasPlaying
                            appliedRestoreToken = pending.token
                            latestOnRestoreConsumed(pending.token)
                            latestOnSnapshot(
                                vid.id,
                                vid.title,
                                vid.storageProject,
                                vid.id in latestSavedIds,
                                clampedPos,
                                pending.wasPlaying,
                                true
                            )
                        }
                    }
                    Player.STATE_ENDED, Player.STATE_IDLE -> {
                        isBuffering = false
                    }
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                val vid = latestVideo
                val pending = latestRestoreTarget
                val awaitingRestore = pending != null && pending.videoId == vid.id && appliedRestoreToken != pending.token
                if (!awaitingRestore && hasReachedReady) {
                    latestOnSnapshot(
                        vid.id,
                        vid.title,
                        vid.storageProject,
                        vid.id in latestSavedIds,
                        player.currentPosition.coerceAtLeast(0L),
                        playing,
                        true
                    )
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val vid = latestVideo
                PlaybackDiagnostics.logPlaybackError(vid.id, latestSourceUri, error)
                currentUrlError = PlaybackDiagnostics.describePlaybackError(error)
                isBuffering = false
                isPlaying = false
            }

            override fun onTracksChanged(tracks: Tracks) {
                PlaybackDiagnostics.logTracks(latestVideo.id, tracks)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                PlaybackDiagnostics.logVideoSize(latestVideo.id, videoSize)
            }

            override fun onRenderedFirstFrame() {
                isBuffering = false
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                val sanitized = PlaybackSpeedPolicy.sanitizeSpeed(playbackParameters.speed)
                playbackSpeed = sanitized
                PlaybackDiagnostics.logPlaybackSpeed(
                    videoId = latestVideo.id,
                    speed = playbackParameters.speed,
                    pitch = playbackParameters.pitch,
                    reason = "listener_changed"
                )
            }
        }
        player.addListener(listener)
        onDispose {
            val vid = latestVideo
            val pending = latestRestoreTarget
            val awaitingRestore = pending != null && pending.videoId == vid.id && appliedRestoreToken != pending.token
            if (!awaitingRestore && hasReachedReady) {
                latestOnSnapshot(
                    vid.id,
                    vid.title,
                    vid.storageProject,
                    vid.id in latestSavedIds,
                    player.currentPosition.coerceAtLeast(0L),
                    player.playWhenReady,
                    true
                )
            }
            player.removeListener(listener)
            player.release()
        }
    }

    // Reset zoom, speed to 1.0x, & load active video + limited preload for immediate next item URL only
    LaunchedEffect(pagerState.currentPage, currentVideo.id, retryNonce) {
        zoomScale = 1f
        panOffset = Offset.Zero
        currentUrlError = null
        isBuffering = true
        hasReachedReady = false
        playbackSpeed = PlaybackSpeedPolicy.DEFAULT_SPEED
        player.playbackParameters = PlaybackParameters(
            PlaybackSpeedPolicy.DEFAULT_SPEED,
            PlaybackSpeedPolicy.DEFAULT_PITCH
        )
        PlaybackDiagnostics.logPlaybackSpeed(
            videoId = currentVideo.id,
            speed = PlaybackSpeedPolicy.DEFAULT_SPEED,
            pitch = PlaybackSpeedPolicy.DEFAULT_PITCH,
            reason = if (retryNonce > 0) "retry_reset" else "video_transition_reset"
        )

        val isSaved = currentVideo.id in savedIds
        if (!controls.streamingEnabled && !isSaved) {
            currentUrlError = "Streaming disabled by administrator."
            isBuffering = false
            player.stop()
            return@LaunchedEffect
        }

        val forceRefresh = retryNonce > 0
        val ticket = if (isSaved) null else resolveStreamTicket(currentVideo.id, forceRefresh)
        val targetUri = if (isSaved) "ksvault://${currentVideo.id}" else ticket?.signedUrl
        if (targetUri.isNullOrBlank()) {
            currentUrlError = "Stream URL unavailable. Tap Retry to request a fresh link."
            isBuffering = false
            player.stop()
            return@LaunchedEffect
        }

        activeSourceUri = targetUri
        val pending = restoreTarget?.takeIf { it.videoId == currentVideo.id && appliedRestoreToken != it.token }
        val shouldPlay = pending?.wasPlaying ?: true
        val mediaItem = PlayerFactory.buildMediaItem(
            uriString = targetUri,
            objectKey = currentVideo.objectKey,
            contentType = ticket?.contentType
        )

        player.setMediaItem(mediaItem)
        if (pending != null && pending.positionMs > 0L) {
            player.seekTo(pending.positionMs)
            positionMs = pending.positionMs
        } else {
            positionMs = 0L
        }
        player.volume = if (muted) 0f else 1f
        player.playWhenReady = shouldPlay
        isPlaying = shouldPlay
        player.prepare()
        if (shouldPlay) {
            player.play()
        } else {
            player.pause()
        }

        // Limited preloading: warm signed URL for immediate next video only
        val nextIndex = pagerState.currentPage + 1
        if (nextIndex < orderedVideos.size) {
            val next = orderedVideos[nextIndex]
            if (next.id !in savedIds) {
                resolveStreamTicket(next.id, false)
            }
        }
    }

    // Track progress, persist snapshots periodically, and record WATCHED state strictly separate from SAVED
    LaunchedEffect(player, currentVideo.id) {
        var reportedWatched = false
        var lastSnapshotMs = 0L
        while (true) {
            val curPos = player.currentPosition.coerceAtLeast(0L)
            val dur = player.duration.coerceAtLeast(0L)
            val pending = latestRestoreTarget
            val awaitingRestore = pending != null && pending.videoId == currentVideo.id && appliedRestoreToken != pending.token

            if (!awaitingRestore && (hasReachedReady || curPos > 0L)) {
                positionMs = curPos
                if (dur > 0L) durationMs = dur
                isPlaying = player.isPlaying
                val now = System.currentTimeMillis()
                if (now - lastSnapshotMs >= 1_000L) {
                    lastSnapshotMs = now
                    latestOnSnapshot(
                        currentVideo.id,
                        currentVideo.title,
                        currentVideo.storageProject,
                        currentVideo.id in latestSavedIds,
                        curPos,
                        player.playWhenReady,
                        false
                    )
                }
            }
            if (!awaitingRestore && !reportedWatched && curPos >= 4_000L) {
                reportedWatched = true
                onMarkWatched(currentVideo, curPos, false)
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
            key = { page -> orderedVideos[page].id },
            beyondViewportPageCount = 0,
            userScrollEnabled = zoomScale <= FeedGesturePolicy.ZOOM_LOCK_THRESHOLD,
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { containerSize = it }
                .testTag("feed_pager")
        ) { page ->
            val isCurrentPage = page == pagerState.currentPage
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(PureBlack)
                    .pointerInput(isCurrentPage) {
                        if (!isCurrentPage) return@pointerInput
                        detectTapGestures(
                            onTap = {
                                if (currentUrlError == null) {
                                    if (player.isPlaying) player.pause() else player.play()
                                }
                            },
                            onDoubleTap = {
                                if (zoomScale > 1.2f) {
                                    zoomScale = FeedGesturePolicy.MIN_ZOOM
                                    panOffset = Offset.Zero
                                } else {
                                    zoomScale = 2.2f
                                }
                            }
                        )
                    }
                    .pointerInput(isCurrentPage) {
                        if (!isCurrentPage) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (FeedGesturePolicy.shouldConsumeTransform(pressedCount, zoomScale)) {
                                    val zoomChange = if (pressedCount >= 2) event.calculateZoom() else 1f
                                    val panChange = event.calculatePan()
                                    val newScale = FeedGesturePolicy.clampZoom(zoomScale * zoomChange)
                                    zoomScale = newScale
                                    panOffset = FeedGesturePolicy.clampPan(
                                        offset = panOffset + panChange,
                                        scale = newScale,
                                        containerSize = containerSize
                                    )
                                    event.changes.forEach { change ->
                                        if (change.positionChanged()) {
                                            change.consume()
                                        }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                            // Never leave zoom stuck barely above the pager lock threshold
                            if (zoomScale <= FeedGesturePolicy.ZOOM_LOCK_THRESHOLD) {
                                zoomScale = FeedGesturePolicy.MIN_ZOOM
                                panOffset = Offset.Zero
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (isCurrentPage) {
                    AndroidView(
                        factory = { ctx ->
                            (LayoutInflater.from(ctx).inflate(R.layout.view_texture_player, null) as PlayerView).apply {
                                useController = false
                                isClickable = false
                                isFocusable = false
                                setOnTouchListener { _, _ -> false }
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                setBackgroundColor(android.graphics.Color.BLACK)
                                this.player = player
                            }
                        },
                        update = { view ->
                            if (view.player !== player) view.player = player
                            view.isClickable = false
                            view.isFocusable = false
                            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        },
                        onRelease = { view ->
                            if (view.player === player) view.player = null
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
                    Column(
                        modifier = Modifier
                            .padding(horizontal = 24.dp)
                            .border(1.5.dp, CrimsonDeep)
                            .background(PureBlack)
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = currentUrlError ?: "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = CrimsonDeep,
                            textAlign = TextAlign.Center
                        )
                        Row(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .background(CrimsonDeep)
                                .clickable {
                                    currentUrlError = null
                                    isBuffering = true
                                    retryNonce++
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .testTag("feed_retry_button"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Retry playback",
                                tint = PureBlack
                            )
                            Text(
                                text = "RETRY",
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = PureBlack
                            )
                        }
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
                PlaybackSpeedButton(
                    currentSpeed = playbackSpeed,
                    onSelectSpeed = { speed ->
                        val safe = PlaybackSpeedPolicy.sanitizeSpeed(speed)
                        playbackSpeed = safe
                        player.playbackParameters = PlaybackParameters(safe, PlaybackSpeedPolicy.DEFAULT_PITCH)
                        PlaybackDiagnostics.logPlaybackSpeed(
                            videoId = currentVideo.id,
                            speed = safe,
                            pitch = PlaybackSpeedPolicy.DEFAULT_PITCH,
                            reason = "user_selected"
                        )
                    },
                    testTag = "feed_speed_button"
                )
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
            val feedMeta = buildList {
                if (isAdmin && currentVideo.storageProject.isNotBlank()) add(currentVideo.storageProject)
                add(if (currentVideo.width > currentVideo.height) "LANDSCAPE" else "PORTRAIT")
                add(if (shuffleMode) "SHUFFLE" else "SEQUENTIAL")
            }.joinToString(" · ")
            Text(
                text = feedMeta,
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
                    onClick = {
                        if (currentUrlError == null) {
                            if (player.isPlaying) player.pause() else player.play()
                        } else {
                            currentUrlError = null
                            isBuffering = true
                            retryNonce++
                        }
                    }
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
                            val target = (fraction * durationMs).toLong()
                            positionMs = target
                            player.seekTo(target)
                        }
                    },
                    onValueChangeFinished = {
                        if (hasReachedReady) {
                            latestOnSnapshot(
                                currentVideo.id,
                                currentVideo.title,
                                currentVideo.storageProject,
                                currentVideo.id in latestSavedIds,
                                player.currentPosition.coerceAtLeast(0L),
                                player.playWhenReady,
                                true
                            )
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
