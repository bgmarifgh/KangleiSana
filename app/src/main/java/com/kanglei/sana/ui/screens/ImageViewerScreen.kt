package com.kanglei.sana.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import com.example.R
import com.kanglei.sana.data.local.CachedVideoEntity
import com.kanglei.sana.data.repository.StreamUrlTicket
import com.kanglei.sana.player.MediaThumbnailLoader
import com.kanglei.sana.ui.components.StateChip
import com.kanglei.sana.ui.components.formatBytes
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack
import kotlinx.coroutines.launch

/**
 * Full-screen JPG / PNG / WebP / GIF / HEIC image viewer using Coil + clean mediaOkHttpClient.
 * Strictly NEVER sends images to ExoPlayer.
 * Supports pinch-to-zoom (1x..5x), double-tap zoom, fit-to-screen reset, horizontal paging,
 * and secret-safe retry when a signed URL expires or fails.
 */
@Composable
fun ImageViewerScreen(
    images: List<CachedVideoEntity>,
    startIndex: Int,
    isAdmin: Boolean = false,
    thumbnailLoader: MediaThumbnailLoader,
    resolveStreamTicket: suspend (String, Boolean) -> StreamUrlTicket?,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    if (images.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PureBlack)
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("NO IMAGES AVAILABLE", style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back), tint = CrimsonDeep)
                }
            }
        }
        return
    }

    val safeStart = startIndex.coerceIn(0, images.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeStart, pageCount = { images.size })
    val scope = rememberCoroutineScope()
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    val currentImage = images[pagerState.currentPage.coerceIn(0, images.lastIndex)]

    LaunchedEffect(pagerState.currentPage) {
        zoomScale = 1f
        panOffset = Offset.Zero
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PureBlack)
            .testTag("image_viewer_screen")
    ) {
        HorizontalPager(
            state = pagerState,
            key = { page -> images[page].id },
            userScrollEnabled = zoomScale <= 1.05f,
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { containerSize = it }
                .testTag("image_viewer_pager")
        ) { page ->
            val item = images[page]
            val isCurrent = page == pagerState.currentPage
            var signedUrl by remember(item.id) { mutableStateOf<String?>(null) }
            var loadError by remember(item.id) { mutableStateOf<String?>(null) }
            var retryNonce by remember(item.id) { mutableIntStateOf(0) }

            LaunchedEffect(item.id, retryNonce) {
                loadError = null
                val ticket = resolveStreamTicket(item.id, retryNonce > 0)
                if (ticket == null || ticket.signedUrl.isBlank()) {
                    loadError = "Unable to retrieve image link. Tap Retry."
                } else {
                    signedUrl = ticket.signedUrl
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(PureBlack)
                    .pointerInput(isCurrent) {
                        if (!isCurrent) return@pointerInput
                        detectTapGestures(
                            onDoubleTap = {
                                if (zoomScale > 1.2f) {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    zoomScale = 2.5f
                                }
                            }
                        )
                    }
                    .pointerInput(isCurrent) {
                        if (!isCurrent) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount >= 2 || zoomScale > 1.05f) {
                                    val zoomChange = if (pressedCount >= 2) event.calculateZoom() else 1f
                                    val panChange = event.calculatePan()
                                    val nextScale = (zoomScale * zoomChange).coerceIn(1f, 5f)
                                    zoomScale = nextScale
                                    panOffset = FeedGesturePolicy.clampPan(
                                        offset = panOffset + panChange,
                                        scale = nextScale,
                                        containerSize = containerSize
                                    )
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                            if (zoomScale <= 1.05f) {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                when {
                    loadError != null -> {
                        ImageErrorCard(
                            message = loadError ?: "Image failed to load.",
                            onRetry = {
                                signedUrl = null
                                retryNonce++
                            }
                        )
                    }
                    signedUrl == null -> {
                        CircularProgressIndicator(color = CrimsonDeep, strokeWidth = 2.dp)
                    }
                    else -> {
                        SubcomposeAsyncImage(
                            model = signedUrl,
                            imageLoader = thumbnailLoader.imageLoader,
                            contentDescription = item.title,
                            contentScale = ContentScale.Fit,
                            loading = {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(color = CrimsonDeep, strokeWidth = 2.dp)
                                }
                            },
                            error = {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    ImageErrorCard(
                                        message = "Image could not be decoded or link expired.",
                                        onRetry = {
                                            signedUrl = null
                                            retryNonce++
                                        }
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    if (isCurrent) {
                                        scaleX = zoomScale
                                        scaleY = zoomScale
                                        translationX = panOffset.x
                                        translationY = panOffset.y
                                    }
                                }
                        )
                    }
                }
            }
        }

        // Top controls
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
                    .testTag("image_viewer_back")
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
                    text = "${pagerState.currentPage + 1}/${images.size}",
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
                    onClick = {
                        zoomScale = 1f
                        panOffset = Offset.Zero
                    },
                    modifier = Modifier
                        .background(PureBlack)
                        .border(1.dp, CrimsonDeep)
                        .testTag("image_viewer_fit_reset")
                ) {
                    Icon(
                        imageVector = Icons.Default.FitScreen,
                        contentDescription = "Fit to screen",
                        tint = CrimsonDeep
                    )
                }
            }
        }

        // Bottom info + prev/next navigation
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
                    text = currentImage.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                StateChip(label = "IMAGE", filled = true)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val imgMeta = buildList {
                    if (isAdmin && currentImage.storageProject.isNotBlank()) add(currentImage.storageProject)
                    add(formatBytes(currentImage.sizeBytes))
                    add("${(zoomScale * 100).toInt()}%")
                }.joinToString(" · ")
                Text(
                    text = imgMeta,
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    color = CrimsonDeep,
                    modifier = Modifier.weight(1f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        enabled = pagerState.currentPage > 0,
                        onClick = {
                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                        },
                        modifier = Modifier
                            .border(1.dp, CrimsonDeep)
                            .testTag("image_viewer_prev")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Previous image",
                            tint = CrimsonDeep
                        )
                    }
                    Spacer(Modifier.width(2.dp))
                    IconButton(
                        enabled = pagerState.currentPage < images.lastIndex,
                        onClick = {
                            scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                        },
                        modifier = Modifier
                            .border(1.dp, CrimsonDeep)
                            .testTag("image_viewer_next")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = "Next image",
                            tint = CrimsonDeep
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageErrorCard(message: String, onRetry: () -> Unit) {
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
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = CrimsonDeep,
            textAlign = TextAlign.Center
        )
        Row(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .background(CrimsonDeep)
                .clickable(onClick = onRetry)
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .testTag("image_viewer_retry"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Default.Refresh, contentDescription = "Retry image", tint = PureBlack)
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
