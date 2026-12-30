package com.kanglei.sana

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.kanglei.sana.ads.BannerRetryPolicy
import com.kanglei.sana.core.config.HomeLayoutMode
import com.kanglei.sana.core.config.HomePreferencesStore
import com.kanglei.sana.ui.screens.FeedGesturePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedAndHomeAndAdsPolicyTest {

    // --- FeedScreen VerticalPager gesture conflict policy ---

    @Test
    fun singleFingerUnzoomedDragDoesNotConsumeSoVerticalPagerScrolls() {
        assertFalse(FeedGesturePolicy.shouldConsumeTransform(pressedPointerCount = 1, currentZoomScale = 1f))
        assertFalse(FeedGesturePolicy.shouldConsumeTransform(pressedPointerCount = 1, currentZoomScale = 1.04f))
        assertFalse(FeedGesturePolicy.shouldConsumeTransform(pressedPointerCount = 0, currentZoomScale = 1f))
    }

    @Test
    fun pinchZoomOrZoomedPanConsumesTransform() {
        assertTrue(FeedGesturePolicy.shouldConsumeTransform(pressedPointerCount = 2, currentZoomScale = 1f))
        assertTrue(FeedGesturePolicy.shouldConsumeTransform(pressedPointerCount = 3, currentZoomScale = 1f))
        assertTrue(FeedGesturePolicy.shouldConsumeTransform(pressedPointerCount = 1, currentZoomScale = 1.06f))
        assertTrue(FeedGesturePolicy.shouldConsumeTransform(pressedPointerCount = 1, currentZoomScale = 2.5f))
    }

    @Test
    fun clampZoomBoundsBetweenOneAndFour() {
        assertEquals(1f, FeedGesturePolicy.clampZoom(0.2f), 0.0001f)
        assertEquals(1f, FeedGesturePolicy.clampZoom(1f), 0.0001f)
        assertEquals(2.25f, FeedGesturePolicy.clampZoom(2.25f), 0.0001f)
        assertEquals(4f, FeedGesturePolicy.clampZoom(8f), 0.0001f)
    }

    @Test
    fun clampPanResetsWhenUnzoomedAndBoundsWhenZoomed() {
        val size = IntSize(width = 1000, height = 2000)
        assertEquals(Offset.Zero, FeedGesturePolicy.clampPan(Offset(150f, -300f), 1f, size))
        assertEquals(Offset.Zero, FeedGesturePolicy.clampPan(Offset(150f, -300f), 1.05f, size))
        assertEquals(Offset.Zero, FeedGesturePolicy.clampPan(Offset(150f, -300f), 2f, IntSize.Zero))

        // At 2x zoom: maxX = 1000 * 1 / 2 = 500, maxY = 2000 * 1 / 2 = 1000
        val clamped = FeedGesturePolicy.clampPan(Offset(900f, -1500f), 2f, size)
        assertEquals(500f, clamped.x, 0.0001f)
        assertEquals(-1000f, clamped.y, 0.0001f)
    }

    // --- Home layout preference parsing (GRID default / LIST alternative) ---

    @Test
    fun homeLayoutModeDefaultsToGridAndParsesListCaseInsensitively() {
        assertEquals(HomeLayoutMode.GRID, HomePreferencesStore.parseLayoutMode(null))
        assertEquals(HomeLayoutMode.GRID, HomePreferencesStore.parseLayoutMode(""))
        assertEquals(HomeLayoutMode.GRID, HomePreferencesStore.parseLayoutMode("UNKNOWN"))
        assertEquals(HomeLayoutMode.GRID, HomePreferencesStore.parseLayoutMode("GRID"))
        assertEquals(HomeLayoutMode.GRID, HomePreferencesStore.parseLayoutMode("grid"))
        assertEquals(HomeLayoutMode.LIST, HomePreferencesStore.parseLayoutMode("LIST"))
        assertEquals(HomeLayoutMode.LIST, HomePreferencesStore.parseLayoutMode("list"))
        assertEquals(HomeLayoutMode.LIST, HomePreferencesStore.parseLayoutMode("List"))
    }

    // --- Unity banner NO_FILL backoff & deduplication policy ---

    @Test
    fun bannerBackoffScheduleCapsAtThreeRetriesAndStopsOnConfigErrors() {
        assertEquals(30_000L, BannerRetryPolicy.nextAutoRetryDelayMs(1, "NO_FILL"))
        assertEquals(60_000L, BannerRetryPolicy.nextAutoRetryDelayMs(2, "NO_FILL"))
        assertEquals(120_000L, BannerRetryPolicy.nextAutoRetryDelayMs(3, "NO_FILL"))
        assertNull(BannerRetryPolicy.nextAutoRetryDelayMs(4, "NO_FILL"))
        assertNull(BannerRetryPolicy.nextAutoRetryDelayMs(0, "NO_FILL"))

        assertTrue(BannerRetryPolicy.isRetryableErrorCode("NO_FILL"))
        assertTrue(BannerRetryPolicy.isRetryableErrorCode("TIMEOUT"))
        assertTrue(BannerRetryPolicy.isRetryableErrorCode("NETWORK_ERROR"))
        assertFalse(BannerRetryPolicy.isRetryableErrorCode("INVALID_CONFIGURATION"))
        assertFalse(BannerRetryPolicy.isRetryableErrorCode("INVALID_PLACEMENT"))
        assertFalse(BannerRetryPolicy.isRetryableErrorCode("NATIVE_ERROR"))
        assertNull(BannerRetryPolicy.nextAutoRetryDelayMs(1, "INVALID_PLACEMENT"))
    }

    @Test
    fun bannerCanIssueLoadPreventsConcurrentAndRapidLoops() {
        // Never allow duplicate concurrent requests
        assertFalse(
            BannerRetryPolicy.canIssueLoad(
                nowMs = 100_000L,
                inFlight = true,
                isLoaded = false,
                lastAttemptMs = 0L,
                nextRetryEpochMs = 0L,
                manual = true
            )
        )
        // Do not auto-reload when already loaded
        assertFalse(
            BannerRetryPolicy.canIssueLoad(
                nowMs = 100_000L,
                inFlight = false,
                isLoaded = true,
                lastAttemptMs = 10_000L,
                nextRetryEpochMs = 0L,
                manual = false
            )
        )
        // Respect active backoff window for auto retry
        assertFalse(
            BannerRetryPolicy.canIssueLoad(
                nowMs = 100_000L,
                inFlight = false,
                isLoaded = false,
                lastAttemptMs = 80_000L,
                nextRetryEpochMs = 110_000L,
                manual = false
            )
        )
        // Allow auto retry once backoff window expires
        assertTrue(
            BannerRetryPolicy.canIssueLoad(
                nowMs = 110_000L,
                inFlight = false,
                isLoaded = false,
                lastAttemptMs = 80_000L,
                nextRetryEpochMs = 110_000L,
                manual = false
            )
        )
        // Manual retry respects short cooldown (5s)
        assertFalse(
            BannerRetryPolicy.canIssueLoad(
                nowMs = 103_000L,
                inFlight = false,
                isLoaded = false,
                lastAttemptMs = 100_000L,
                nextRetryEpochMs = 130_000L,
                manual = true
            )
        )
        assertTrue(
            BannerRetryPolicy.canIssueLoad(
                nowMs = 105_000L,
                inFlight = false,
                isLoaded = false,
                lastAttemptMs = 100_000L,
                nextRetryEpochMs = 130_000L,
                manual = true
            )
        )
    }

    @Test
    fun bannerStandardDimensionsAre320x50() {
        assertEquals(320, BannerRetryPolicy.BANNER_WIDTH)
        assertEquals(50, BannerRetryPolicy.BANNER_HEIGHT)
    }
}
