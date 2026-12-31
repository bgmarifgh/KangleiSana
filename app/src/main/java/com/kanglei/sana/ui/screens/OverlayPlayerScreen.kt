package com.kanglei.sana.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.LayoutInflater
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.kanglei.sana.player.PlaybackDiagnostics
import com.kanglei.sana.player.PlaybackSpeedPolicy
import com.kanglei.sana.player.PlayerFactory
import com.kanglei.sana.player.VideoCacheManager
import com.kanglei.sana.ui.ActivePlayback
import com.kanglei.sana.ui.components.PlaybackSpeedButton
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.formatDuration
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient

/**
 * Dedicated full-screen player for encrypted offline vault playback (`ksvault://`).
 * Zero ads, zero plaintext temp files, TextureView surface for zoom/pan, portrait & landscape FIT,
 * secret-safe error diagnostics + RETRY, and exact restore/snapshot callbacks.
 */
@OptIn(UnstableApi::class)
@Composable
fun OverlayPlayerScreen(
    playback: ActivePlayback,
    mediaOkHttpClient: OkHttpClient,
    cryptoManager: KeystoreCryptoManager,
    descriptorProvider: (String) -> EncryptedPlaybackDescriptor?,
    lowDataMode: Boolean = false,
    videoCacheManager: VideoCacheManager? = null,
    onPlaybackSnapshot: (
        videoId: String,
        title: String,
        storageProject: String,
        isOfflineEncrypted: Boolean,
        positionMs: Long,
        wasPlaying: Boolean,
        forcePersist: Boolean
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    val activity = context as? Activity
    var landscape by remember { mutableStateOf(playback.width > playback.height) }
    var retryNonce by remember(playback.sourceUri) { mutableIntStateOf(0) }
    var playerError by remember { mutableStateOf<String?>(null) }
    var isBuffering by remember { mutableStateOf(true) }
    var hasReachedReady by remember { mutableStateOf(false) }
    var initialSeekApplied by remember(playback.sourceUri) { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(playback.initialPlayWhenReady) }
    var positionMs by remember { mutableLongStateOf(playback.initialPositionMs.coerceAtLeast(0L)) }
    var durationMs by remember { mutableLongStateOf(playback.durationMs) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var playbackSpeed by remember(playback.sourceUri) { mutableFloatStateOf(PlaybackSpeedPolicy.DEFAULT_SPEED) }
    var controlsVisible by remember { mutableStateOf(true) }
    var controlsLocked by remember { mutableStateOf(false) }
    var lockHintVisible by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }

    val latestPlayback by rememberUpdatedState(playback)
    val latestOnSnapshot by rememberUpdatedState(onPlaybackSnapshot)

    LaunchedEffect(controlsVisible, isPlaying, playerError, controlsLocked, interactionTick) {
        if (PlayerControlsPolicy.shouldAutoHide(controlsVisible, isPlaying, playerError != null, controlsLocked)) {
            delay(PlayerControlsPolicy.AUTO_HIDE_DELAY_MS)
            controlsVisible = false
        }
    }

    LaunchedEffect(lockHintVisible, controlsLocked) {
        if (controlsLocked && lockHintVisible) {
            delay(PlayerControlsPolicy.LOCK_HINT_HIDE_DELAY_MS)
            lockHintVisible = false
        }
    }

    val player = remember(playback.sourceUri, lowDataMode) {
        PlayerFactory.create(
            context = context,
            mediaOkHttpClient = mediaOkHttpClient,
            cryptoManager = cryptoManager,
            descriptorProvider = descriptorProvider,
            videoCacheManager = videoCacheManager,
            lowDataMode = lowDataMode
        ).apply {
            playbackParameters = PlaybackParameters(
                PlaybackSpeedPolicy.DEFAULT_SPEED,
                PlaybackSpeedPolicy.DEFAULT_PITCH
            )
            playWhenReady = playback.initialPlayWhenReady
        }
    }

    LaunchedEffect(player, playback.sourceUri, retryNonce) {
        playerError = null
        isBuffering = true
        hasReachedReady = false
        playbackSpeed = PlaybackSpeedPolicy.DEFAULT_SPEED
        player.playbackParameters = PlaybackParameters(
            PlaybackSpeedPolicy.DEFAULT_SPEED,
            PlaybackSpeedPolicy.DEFAULT_PITCH
        )
        PlaybackDiagnostics.logPlaybackSpeed(
            videoId = playback.videoId,
            speed = PlaybackSpeedPolicy.DEFAULT_SPEED,
            pitch = PlaybackSpeedPolicy.DEFAULT_PITCH,
            reason = if (retryNonce > 0) "overlay_retry_reset" else "overlay_start_reset"
        )
        val item = PlayerFactory.buildMediaItem(uriString = playback.sourceUri)
        player.setMediaItem(item)
        val startPos = if (retryNonce == 0) playback.initialPositionMs.coerceAtLeast(0L) else positionMs
        if (startPos > 0L) {
            player.seekTo(startPos)
        }
        player.playWhenReady = playback.initialPlayWhenReady
        player.prepare()
        if (playback.initialPlayWhenReady) player.play() else player.pause()
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                val pb = latestPlayback
                val dur = player.duration.coerceAtLeast(0L)
                if (dur > 0L) durationMs = dur
                PlaybackDiagnostics.logStateChange(pb.videoId, playbackState, player.playWhenReady, dur)
                when (playbackState) {
                    Player.STATE_BUFFERING -> if (playerError == null) isBuffering = true
                    Player.STATE_READY -> {
                        hasReachedReady = true
                        isBuffering = false
                        if (!initialSeekApplied) {
                            initialSeekApplied = true
                            val target = if (dur > 0L) pb.initialPositionMs.coerceIn(0L, dur) else pb.initialPositionMs.coerceAtLeast(0L)
                            if (target > 0L) {
                                player.seekTo(target)
                                positionMs = target
                            }
                            player.playWhenReady = pb.initialPlayWhenReady
                            if (pb.initialPlayWhenReady) player.play() else player.pause()
                            isPlaying = pb.initialPlayWhenReady
                        }
                    }
                    Player.STATE_ENDED, Player.STATE_IDLE -> isBuffering = false
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing && playerError == null && !controlsLocked) {
                    controlsVisible = true
                }
                if (hasReachedReady && initialSeekApplied) {
                    val pb = latestPlayback
                    latestOnSnapshot(
                        pb.videoId,
                        pb.title,
                        pb.storageProject,
                        pb.isOfflineEncrypted,
                        player.currentPosition.coerceAtLeast(0L),
                        playing,
                        true
                    )
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val pb = latestPlayback
                PlaybackDiagnostics.logPlaybackError(pb.videoId, pb.sourceUri, error)
                playerError = PlaybackDiagnostics.describePlaybackError(error)
                isBuffering = false
                isPlaying = false
                controlsVisible = true
            }

            override fun onTracksChanged(tracks: Tracks) {
                PlaybackDiagnostics.logTracks(latestPlayback.videoId, tracks)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                PlaybackDiagnostics.logVideoSize(latestPlayback.videoId, videoSize)
            }

            override fun onRenderedFirstFrame() {
                isBuffering = false
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                playbackSpeed = PlaybackSpeedPolicy.sanitizeSpeed(playbackParameters.speed)
                PlaybackDiagnostics.logPlaybackSpeed(
                    videoId = latestPlayback.videoId,
                    speed = playbackParameters.speed,
                    pitch = playbackParameters.pitch,
                    reason = "overlay_listener_changed"
                )
            }
        }
        player.addListener(listener)
        onDispose {
            if (hasReachedReady && initialSeekApplied) {
                val pb = latestPlayback
                latestOnSnapshot(
                    pb.videoId,
                    pb.title,
                    pb.storageProject,
                    pb.isOfflineEncrypted,
                    player.currentPosition.coerceAtLeast(0L),
                    player.playWhenReady,
                    true
                )
            }
            player.removeListener(listener)
            player.release()
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(player) {
        var lastSnapshotMs = 0L
        while (true) {
            if (hasReachedReady && initialSeekApplied) {
                isPlaying = player.isPlaying
                val curPos = player.currentPosition.coerceAtLeast(0L)
                positionMs = curPos
                if (player.duration > 0L) durationMs = player.duration
                val now = System.currentTimeMillis()
                if (now - lastSnapshotMs >= 1_000L) {
                    lastSnapshotMs = now
                    val pb = latestPlayback
                    latestOnSnapshot(
                        pb.videoId,
                        pb.title,
                        pb.storageProject,
                        pb.isOfflineEncrypted,
                        curPos,
                        player.playWhenReady,
                        false
                    )
                }
            }
            delay(400L)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .pointerInput(controlsLocked) {
                detectTapGestures(
                    onTap = {
                        if (controlsLocked) {
                            lockHintVisible = true
                        } else {
                            controlsVisible = !controlsVisible
                            interactionTick++
                        }
                    },
                    onDoubleTap = {
                        if (controlsLocked) {
                            lockHintVisible = true
                            return@detectTapGestures
                        }
                        if (scale > 1.2f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.2f
                        }
                    }
                )
            }
            .pointerInput(controlsLocked) {
                if (controlsLocked) return@pointerInput
                detectTransformGestures { _, pan, zoom, _ ->
                    val next = (scale * zoom).coerceIn(1f, 4f)
                    scale = next
                    offset = if (next > 1.05f) offset + pan else Offset.Zero
                }
            }
    ) {
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.view_texture_player, null) as PlayerView).apply {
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
            onRelease = { view ->
                if (view.player === player) view.player = null
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }
        )

        if (isBuffering && playerError == null) {
            CircularProgressIndicator(
                color = CrimsonDeep,
                strokeWidth = 2.dp,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        if (playerError != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp)
                    .border(1.5.dp, CrimsonDeep)
                    .background(PureBlack)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = playerError ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = CrimsonDeep,
                    textAlign = TextAlign.Center
                )
                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .background(CrimsonDeep)
                        .clickable {
                            playerError = null
                            isBuffering = true
                            retryNonce++
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .testTag("overlay_retry_button"),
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

        if (controlsLocked && lockHintVisible) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(top = 12.dp)
                    .minimumInteractiveComponentSize()
                    .background(CrimsonDeep)
                    .border(1.dp, PureBlack)
                    .clickable {
                        controlsLocked = false
                        lockHintVisible = false
                        controlsVisible = true
                        interactionTick++
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .testTag("overlay_unlock_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.LockOpen,
                    contentDescription = stringResource(R.string.cd_unlock_controls),
                    tint = PureBlack
                )
                Text(
                    text = stringResource(R.string.player_unlock_controls),
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    color = PureBlack
                )
            }
        }

        if (!controlsLocked && controlsVisible) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(10.dp)
                    .align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .background(PureBlack)
                        .border(1.dp, CrimsonDeep)
                        .testTag("overlay_back_button")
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
                            interactionTick++
                            val safe = PlaybackSpeedPolicy.sanitizeSpeed(speed)
                            playbackSpeed = safe
                            player.playbackParameters = PlaybackParameters(safe, PlaybackSpeedPolicy.DEFAULT_PITCH)
                            PlaybackDiagnostics.logPlaybackSpeed(
                                videoId = playback.videoId,
                                speed = safe,
                                pitch = PlaybackSpeedPolicy.DEFAULT_PITCH,
                                reason = "overlay_user_selected"
                            )
                        },
                        testTag = "overlay_speed_button"
                    )
                    IconButton(
                        onClick = {
                            controlsLocked = true
                            controlsVisible = false
                            lockHintVisible = true
                        },
                        modifier = Modifier
                            .background(PureBlack)
                            .border(1.dp, CrimsonDeep)
                            .testTag("overlay_lock_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = stringResource(R.string.cd_lock_controls),
                            tint = CrimsonDeep
                        )
                    }
                    if (scale > 1.05f) {
                        IconButton(
                            onClick = {
                                interactionTick++
                                scale = 1f
                                offset = Offset.Zero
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
                    IconButton(
                        onClick = {
                            interactionTick++
                            landscape = !landscape
                            activity?.requestedOrientation = if (landscape) {
                                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            } else {
                                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                            }
                        },
                        modifier = Modifier
                            .background(PureBlack)
                            .border(1.dp, CrimsonDeep)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ScreenRotation,
                            contentDescription = stringResource(R.string.cd_orientation_toggle),
                            tint = CrimsonDeep
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(PureBlack)
                    .border(1.dp, CrimsonDeep)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = playback.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    StateChip(
                        label = if (playback.isOfflineEncrypted) "OFFLINE" else "STREAM",
                        filled = playback.isOfflineEncrypted
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            interactionTick++
                            if (playerError == null) {
                                if (player.isPlaying) player.pause() else player.play()
                            } else {
                                playerError = null
                                isBuffering = true
                                retryNonce++
                            }
                        },
                        modifier = Modifier.testTag("overlay_play_pause_button")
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
                    Slider(
                        value = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                        onValueChange = {
                            interactionTick++
                            if (PlayerControlsPolicy.shouldAllowSeek(controlsLocked, durationMs)) {
                                val target = (it * durationMs).toLong()
                                positionMs = target
                                player.seekTo(target)
                            }
                        },
                        onValueChangeFinished = {
                            interactionTick++
                            if (hasReachedReady && initialSeekApplied) {
                                val pb = latestPlayback
                                latestOnSnapshot(
                                    pb.videoId,
                                    pb.title,
                                    pb.storageProject,
                                    pb.isOfflineEncrypted,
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
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                    )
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
}
