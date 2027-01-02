package com.kanglei.sana

import com.kanglei.sana.ads.UnityAdsDiagnostics
import com.kanglei.sana.core.security.AccessTimerClock
import com.kanglei.sana.player.MediaKind
import com.kanglei.sana.player.MediaTypeDetector
import com.kanglei.sana.player.PlaybackSpeedPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaAndSpeedAndTimerTest {

    @Test
    fun mediaTypeDetector_classifiesImagesAndVideosAndExtensionless() {
        assertEquals(MediaKind.IMAGE, MediaTypeDetector.detectKind("archive/photo_01.JPG"))
        assertEquals(MediaKind.IMAGE, MediaTypeDetector.detectKind("archive/pic.webp"))
        assertEquals(MediaKind.IMAGE, MediaTypeDetector.detectKind("archive/heic_photo.heic"))
        assertEquals(MediaKind.IMAGE, MediaTypeDetector.detectKind("archive/no_ext_id", contentType = "image/jpeg; charset=utf-8"))
        assertEquals(MediaKind.IMAGE, MediaTypeDetector.detectKind("archive/no_ext_id", serverMediaKind = "IMAGE"))
        assertEquals(MediaKind.VIDEO, MediaTypeDetector.detectKind("archive/clip.mp4"))
        assertEquals(MediaKind.VIDEO, MediaTypeDetector.detectKind("archive/no_ext_id", contentType = "video/mp4"))
        assertEquals(MediaKind.VIDEO, MediaTypeDetector.detectKind("archive/no_ext_id", contentType = "application/octet-stream"))
        assertTrue(MediaTypeDetector.isImage("gallery/frame.png"))
        assertFalse(MediaTypeDetector.isImage("gallery/movie.mkv"))
    }

    @Test
    fun playbackSpeedPolicy_defaultsToNormalAndResetsOnVideoSwitch() {
        assertEquals(1.0f, PlaybackSpeedPolicy.DEFAULT_SPEED, 0.0001f)
        assertEquals(listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f), PlaybackSpeedPolicy.SUPPORTED_SPEEDS)
        assertEquals(1.0f, PlaybackSpeedPolicy.sanitizeSpeed(Float.NaN), 0.0001f)
        assertEquals(1.0f, PlaybackSpeedPolicy.sanitizeSpeed(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(1.0f, PlaybackSpeedPolicy.sanitizeSpeed(-1.5f), 0.0001f)
        assertEquals(1.0f, PlaybackSpeedPolicy.sanitizeSpeed(9.0f), 0.0001f)
        assertEquals(0.5f, PlaybackSpeedPolicy.sanitizeSpeed(0.5f), 0.0001f)
        assertEquals(1.5f, PlaybackSpeedPolicy.sanitizeSpeed(1.51f), 0.0001f)
        assertEquals("1.0x", PlaybackSpeedPolicy.formatSpeed(1.0f))
        assertEquals("0.75x", PlaybackSpeedPolicy.formatSpeed(0.75f))

        // Switching to a new video MUST reset slow speed back to 1.0x
        assertEquals(1.0f, PlaybackSpeedPolicy.nextSpeedAfterReset("vid_1", "vid_2", 0.5f), 0.0001f)
        assertEquals(1.0f, PlaybackSpeedPolicy.nextSpeedAfterReset(null, "vid_1", 0.5f), 0.0001f)
        assertEquals(1.25f, PlaybackSpeedPolicy.nextSpeedAfterReset("vid_1", "vid_1", 1.25f), 0.0001f)
    }

    @Test
    fun accessTimerClock_usesMonotonicElapsedRealtimeAndRejectsBackwardsClock() {
        val serverNow = 1_700_000_000_000L
        val serverExpiry = serverNow + 5 * 60_000L
        val syncElapsed = 10_000L

        val deadline = AccessTimerClock.createDeadline(
            expiresAtEpochMs = serverExpiry,
            serverTimeEpochMs = serverNow,
            rewardMinutes = 5,
            nowElapsedRealtimeMs = syncElapsed
        )

        assertEquals(300_000L, deadline.remainingMs(syncElapsed))
        assertEquals("05:00", AccessTimerClock.formatCountdown(deadline.remainingMs(syncElapsed)))
        assertEquals(240_000L, deadline.remainingMs(syncElapsed + 60_000L))
        assertEquals("04:00", AccessTimerClock.formatCountdown(deadline.remainingMs(syncElapsed + 60_000L)))
        assertFalse(deadline.isExpired(syncElapsed + 299_000L))
        assertTrue(deadline.isExpired(syncElapsed + 300_000L))
        assertTrue(deadline.isExpired(syncElapsed + 400_000L))

        // Simulated device reboot / backwards elapsedRealtime jump must expire rather than grant extra time
        assertEquals(0L, deadline.remainingMs(syncElapsed - 1L))
        assertTrue(deadline.isExpired(syncElapsed - 5_000L))
    }

    @Test
    fun unityAdsDiagnostics_defaultsIncludeSuccessAndErrorCodeCounters() {
        val diag = UnityAdsDiagnostics()
        assertEquals(0, diag.bannerSuccessCount)
        assertEquals(0, diag.bannerNoFillCount)
        assertEquals("NONE", diag.lastBannerErrorCode)
        assertEquals("NONE", diag.lastBannerResult)
        assertEquals("NONE", diag.lastRewardedCallback)
        assertEquals(0, diag.rewardedCompletedCount)
        assertEquals(0, diag.rewardedSkippedCount)
        assertEquals("NONE", diag.lastTicketEndpoint)
        assertEquals(null, diag.lastTicketHttpStatus)
        assertEquals("NONE", diag.lastTicketResponse)
        assertEquals(0, diag.duplicateCallbackRejectedCount)
    }

    @Test
    fun registrationGateAndOwnerContact_defaultsAreLockedAndEmailFree() {
        val lockedState = com.kanglei.sana.ui.MainUiState()
        assertFalse(lockedState.canCreateAccount)
        assertFalse(lockedState.isTemporarySession)
        assertEquals(null, lockedState.resolvedOwnerContactDestination)

        val unconfiguredConfig = com.kanglei.sana.data.remote.PublicConfigResponse()
        assertFalse(unconfiguredConfig.ownerContactAvailable)
        assertEquals(null, unconfiguredConfig.ownerContactDestination)

        val blankDestState = lockedState.copy(
            publicConfig = com.kanglei.sana.data.remote.PublicConfigResponse(
                ownerContactAvailable = true,
                ownerContactDestination = "   "
            )
        )
        assertEquals(null, blankDestState.resolvedOwnerContactDestination)

        val configuredState = lockedState.copy(
            publicConfig = com.kanglei.sana.data.remote.PublicConfigResponse(
                ownerContactAvailable = true,
                ownerContactDestination = "https://t.me/example_owner"
            )
        )
        assertEquals("https://t.me/example_owner", configuredState.resolvedOwnerContactDestination)

        val regResp = com.kanglei.sana.data.remote.RegisterResponse(
            registered = true,
            pendingApproval = false,
            userId = "u1",
            username = "newuser",
            message = "Activated",
            isActive = true,
            sessionExpiresAtEpochMs = 1_700_000_060_000L,
            remainingAccessMs = 42_000L,
            serverTimeEpochMs = 1_700_000_018_000L,
            isTemporaryTicketSession = true,
            redeemedTicketId = "t1"
        )
        assertFalse(regResp.pendingApproval)
        assertTrue(regResp.isActive)
        assertTrue(regResp.isTemporaryTicketSession)
        assertEquals(42_000L, regResp.remainingAccessMs)
    }

    @Test
    fun apiDiagnostic_formatsSafelyWithoutSecrets() {
        val diag = com.kanglei.sana.data.repository.ApiDiagnostic(
            method = "POST",
            endpointPath = "/v1/free-access/tickets/earn",
            httpStatus = 404,
            errorCode = "ENDPOINT_NOT_FOUND"
        )
        assertEquals("POST /v1/free-access/tickets/earn · HTTP 404 · ENDPOINT_NOT_FOUND", diag.formatSafe())

        val networkDiag = com.kanglei.sana.data.repository.ApiDiagnostic(
            method = "GET",
            endpointPath = "/v1/tickets/me",
            httpStatus = null,
            errorCode = "NETWORK_ERROR"
        )
        assertEquals("GET /v1/tickets/me · NETWORK_ERROR", networkDiag.formatSafe())
    }

    @Test
    fun ticketBalanceFormatter_computesDynamicMinutesAndLabels() {
        val zero = com.kanglei.sana.data.remote.TicketSummaryDto(available = 0, availableMinutes = 0)
        assertEquals(0, com.kanglei.sana.ui.TicketBalanceFormatter.availableMinutes(zero))
        assertEquals("Redeem Tickets", com.kanglei.sana.ui.TicketBalanceFormatter.redeemActionLabel(zero))

        val one = com.kanglei.sana.data.remote.TicketSummaryDto(available = 1, availableMinutes = 5)
        assertEquals(5, com.kanglei.sana.ui.TicketBalanceFormatter.availableMinutes(one))
        assertEquals("Redeem 1 Ticket – 5 Minutes", com.kanglei.sana.ui.TicketBalanceFormatter.redeemActionLabel(one))

        val two = com.kanglei.sana.data.remote.TicketSummaryDto(available = 2, availableMinutes = 10)
        assertEquals(10, com.kanglei.sana.ui.TicketBalanceFormatter.availableMinutes(two))
        assertEquals("Redeem 2 Tickets – 10 Minutes", com.kanglei.sana.ui.TicketBalanceFormatter.redeemActionLabel(two))

        val threeFallback = com.kanglei.sana.data.remote.TicketSummaryDto(available = 3, availableMinutes = 0)
        assertEquals(15, com.kanglei.sana.ui.TicketBalanceFormatter.availableMinutes(threeFallback))
        assertEquals("Redeem 3 Tickets – 15 Minutes", com.kanglei.sana.ui.TicketBalanceFormatter.redeemActionLabel(threeFallback))

        val twelve = com.kanglei.sana.data.remote.TicketSummaryDto(available = 12, availableMinutes = 60)
        assertEquals(60, com.kanglei.sana.ui.TicketBalanceFormatter.availableMinutes(twelve))
        assertEquals("Redeem 12 Tickets – 60 Minutes", com.kanglei.sana.ui.TicketBalanceFormatter.redeemActionLabel(twelve))
    }
}
