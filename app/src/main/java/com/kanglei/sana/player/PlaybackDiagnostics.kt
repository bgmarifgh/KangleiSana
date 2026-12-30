package com.kanglei.sana.player

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import java.net.URI
import java.util.Locale

/**
 * Secret-safe playback diagnostics and MIME-type helpers.
 * Never logs Authorization headers, bearer tokens, presigned query strings, or full object paths.
 */
object PlaybackDiagnostics {
    const val TAG = "KangleiSanaPlayer"

    private val EXTENSION_MIME_MAP = mapOf(
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mov" to "video/quicktime",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "avi" to "video/x-msvideo",
        "ts" to "video/mp2t",
        "m3u8" to "application/x-mpegURL",
        "3gp" to "video/3gpp",
        "mpg" to "video/mpeg",
        "mpeg" to "video/mpeg"
    )

    /**
     * Strips query strings, fragments, userInfo, and full paths so signed S3 URLs are never logged.
     */
    fun sanitizeUrl(raw: String): String {
        return runCatching {
            val uri = URI(raw)
            val scheme = uri.scheme ?: "unknown"
            if (scheme == "ksvault") return "ksvault://<encrypted>"
            val host = uri.host ?: "unknown-host"
            val path = uri.path ?: ""
            val ext = path.substringAfterLast('/', "")
                .substringAfterLast('.', "")
                .lowercase(Locale.US)
                .takeIf { it.isNotBlank() && it.length <= 6 && it.all(Char::isLetterOrDigit) }
            if (ext != null) "$scheme://$host/*.$ext" else "$scheme://$host/<extensionless>"
        }.getOrDefault("<invalid-uri>")
    }

    /**
     * Returns a validated Media3 MIME-type hint only when known to be a real video container.
     * For extensionless objects or `application/octet-stream`, returns null so ExoPlayer sniffs
     * the container bytes directly instead of misclassifying the stream.
     */
    fun detectMimeTypeHint(objectKey: String?, contentType: String?): String? {
        val cleanHeader = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (cleanHeader.startsWith("video/") && cleanHeader != "video/octet-stream") {
            return cleanHeader
        }
        val cleanKey = objectKey?.substringBefore('?')?.trim()?.lowercase(Locale.US).orEmpty()
        val fileName = cleanKey.substringAfterLast('/')
        val dot = fileName.lastIndexOf('.')
        if (dot in 0 until fileName.lastIndex) {
            val ext = fileName.substring(dot + 1)
            return EXTENSION_MIME_MAP[ext]
        }
        return null
    }

    fun stateName(state: Int): String = when (state) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "UNKNOWN($state)"
    }

    @OptIn(UnstableApi::class)
    fun describePlaybackError(error: PlaybackException): String {
        val codeName = error.errorCodeName
        val cause = error.cause
        return when {
            cause is HttpDataSource.InvalidResponseCodeException -> {
                val status = cause.responseCode
                when (status) {
                    400 -> "Storage rejected stream request (HTTP 400). Verify signed URL & headers."
                    401 -> "Stream authorization rejected (HTTP 401). Sign in again."
                    403 -> "Stream link expired or denied (HTTP 403). Tap Retry for a fresh link."
                    404 -> "Archive video object not found (HTTP 404)."
                    416 -> "HTTP Range not satisfiable (HTTP 416). Seeking may be unsupported."
                    else -> "Stream failed with HTTP $status ($codeName)."
                }
            }
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
                "Video format unsupported or unrecognized ($codeName). Check container/codec."
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
                "Device decoder cannot play this video codec ($codeName)."
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "Network connection failed while streaming video ($codeName)."
            error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                "Encrypted offline file is missing."
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
                "Unable to read media stream (${cause?.javaClass?.simpleName ?: codeName})."
            else -> "Playback error ($codeName). Tap Retry."
        }
    }

    @OptIn(UnstableApi::class)
    fun logPlaybackError(videoId: String, sourceUri: String, error: PlaybackException) {
        val cause = error.cause
        val httpInfo = if (cause is HttpDataSource.InvalidResponseCodeException) {
            val contentType = cause.headerFields["Content-Type"]?.firstOrNull()
                ?: cause.headerFields["content-type"]?.firstOrNull()
                ?: "unknown"
            val acceptRanges = cause.headerFields["Accept-Ranges"]?.firstOrNull()
                ?: cause.headerFields["accept-ranges"]?.firstOrNull()
                ?: "unknown"
            " httpStatus=${cause.responseCode} contentType=$contentType acceptRanges=$acceptRanges"
        } else {
            ""
        }
        Log.e(
            TAG,
            "Playback failed videoId=$videoId source=${sanitizeUrl(sourceUri)} " +
                "code=${error.errorCodeName} cause=${cause?.javaClass?.simpleName}$httpInfo"
        )
    }

    fun logStateChange(videoId: String, state: Int, playWhenReady: Boolean, durationMs: Long) {
        Log.d(
            TAG,
            "State videoId=$videoId state=${stateName(state)} playWhenReady=$playWhenReady durationMs=$durationMs"
        )
    }

    fun logTracks(videoId: String, tracks: Tracks) {
        val summary = buildList {
            for (group in tracks.groups) {
                if (!group.isSelected) continue
                for (i in 0 until group.length) {
                    if (!group.isTrackSelected(i)) continue
                    val fmt = group.getTrackFormat(i)
                    add("${fmt.sampleMimeType ?: "unknown"}(${fmt.codecs ?: "n/a"}, ${fmt.width}x${fmt.height})")
                }
            }
        }.joinToString(", ")
        Log.d(TAG, "Tracks videoId=$videoId selected=[$summary]")
    }

    fun logVideoSize(videoId: String, size: VideoSize) {
        Log.d(
            TAG,
            "VideoSize videoId=$videoId ${size.width}x${size.height} rot=${size.unappliedRotationDegrees}"
        )
    }

    fun logPlaybackSpeed(videoId: String, speed: Float, pitch: Float, reason: String) {
        Log.d(
            TAG,
            "PlaybackSpeed videoId=$videoId speed=${PlaybackSpeedPolicy.formatSpeed(speed)} " +
                "rawSpeed=$speed pitch=$pitch reason=$reason"
        )
    }
}
