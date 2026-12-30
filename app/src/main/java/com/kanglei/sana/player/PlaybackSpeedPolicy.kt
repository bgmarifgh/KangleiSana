package com.kanglei.sana.player

import java.util.Locale
import kotlin.math.abs

/**
 * Single source of truth for playback speed rules across FeedScreen and OverlayPlayerScreen.
 *
 * Guarantees:
 * - Default playback speed is ALWAYS 1.0x.
 * - Switching to another video resets to 1.0x so an unintended slow speed never carries over.
 * - Rejects NaN, infinite, or out-of-range speeds.
 * - Only explicit user selection from the speed control menu may change playback speed.
 */
object PlaybackSpeedPolicy {
    const val DEFAULT_SPEED = 1.0f
    const val DEFAULT_PITCH = 1.0f

    val SUPPORTED_SPEEDS: List<Float> = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    fun sanitizeSpeed(rawSpeed: Float): Float {
        if (!rawSpeed.isFinite() || rawSpeed <= 0f) return DEFAULT_SPEED
        val nearest = SUPPORTED_SPEEDS.minByOrNull { abs(it - rawSpeed) } ?: DEFAULT_SPEED
        return if (abs(nearest - rawSpeed) <= 0.05f) nearest else DEFAULT_SPEED
    }

    fun formatSpeed(speed: Float): String {
        val safe = sanitizeSpeed(speed)
        return when (safe) {
            0.5f -> "0.5x"
            0.75f -> "0.75x"
            1.0f -> "1.0x"
            1.25f -> "1.25x"
            1.5f -> "1.5x"
            2.0f -> "2.0x"
            else -> String.format(Locale.US, "%.2gx", safe)
        }
    }

    fun nextSpeedAfterReset(previousVideoId: String?, nextVideoId: String, currentSpeed: Float): Float {
        if (previousVideoId == null || previousVideoId != nextVideoId) {
            return DEFAULT_SPEED
        }
        return sanitizeSpeed(currentSpeed)
    }
}
