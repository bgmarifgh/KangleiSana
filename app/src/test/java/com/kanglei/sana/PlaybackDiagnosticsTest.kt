package com.kanglei.sana

import com.kanglei.sana.data.repository.StreamUrlTicket
import com.kanglei.sana.player.PlaybackDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackDiagnosticsTest {

    @Test
    fun sanitizeUrlStripsPresignedSecretsAndObjectPaths() {
        val signed = "https://storage.ap-southeast-1.neon.tech/telegram-archive/secret/clip-99.mp4" +
            "?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=AKIASECRET&X-Amz-Signature=deadbeef"
        val safe = PlaybackDiagnostics.sanitizeUrl(signed)
        assertEquals("https://storage.ap-southeast-1.neon.tech/*.mp4", safe)
        assertFalse(safe.contains("AKIASECRET"))
        assertFalse(safe.contains("deadbeef"))
        assertFalse(safe.contains("clip-99"))
        assertFalse(safe.contains("?"))

        val extless = "https://storage.ap-southeast-1.neon.tech/telegram-archive/987654?X-Amz-Signature=xyz"
        assertEquals("https://storage.ap-southeast-1.neon.tech/<extensionless>", PlaybackDiagnostics.sanitizeUrl(extless))
        assertEquals("ksvault://<encrypted>", PlaybackDiagnostics.sanitizeUrl("ksvault://vid-123"))
    }

    @Test
    fun detectMimeTypeHintSniffsExtensionlessAndOctetStream() {
        assertEquals("video/mp4", PlaybackDiagnostics.detectMimeTypeHint("archive/clip.mp4", null))
        assertEquals("video/x-matroska", PlaybackDiagnostics.detectMimeTypeHint("archive/clip.MKV", "application/octet-stream"))
        assertEquals("video/webm", PlaybackDiagnostics.detectMimeTypeHint("archive/12345", "video/webm; codecs=vp9"))
        assertNull(PlaybackDiagnostics.detectMimeTypeHint("archive/12345", "application/octet-stream"))
        assertNull(PlaybackDiagnostics.detectMimeTypeHint("archive/12345", "video/octet-stream"))
        assertNull(PlaybackDiagnostics.detectMimeTypeHint("archive/v1.0/12345", null))
    }

    @Test
    fun streamUrlTicketRespectsExpirySafetyMargin() {
        val now = 1_700_000_000_000L
        val fresh = StreamUrlTicket(
            signedUrl = "https://storage.test/clip",
            expiresAtEpochMs = now + 120_000L,
            storageProject = "bgmCloud-01"
        )
        val expiringSoon = StreamUrlTicket(
            signedUrl = "https://storage.test/clip",
            expiresAtEpochMs = now + 30_000L,
            storageProject = "bgmCloud-01"
        )
        val blank = StreamUrlTicket(
            signedUrl = "",
            expiresAtEpochMs = now + 600_000L,
            storageProject = "bgmCloud-01"
        )
        assertTrue(fresh.isUsable(now))
        assertFalse(expiringSoon.isUsable(now))
        assertFalse(blank.isUsable(now))
    }
}
