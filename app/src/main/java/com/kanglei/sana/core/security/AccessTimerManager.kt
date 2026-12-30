package com.kanglei.sana.core.security

import android.os.SystemClock

/**
 * Monotonic access-timer snapshot anchored strictly to server timestamps and
 * [SystemClock.elapsedRealtime] so changing the device wall clock cannot extend
 * or reset a redeemed temporary FREE access session.
 */
data class TempAccessDeadline(
    val serverExpiresAtEpochMs: Long,
    val serverTimeAtSyncEpochMs: Long,
    val elapsedRealtimeAtSyncMs: Long,
    val rewardMinutes: Int
) {
    /**
     * Remaining duration in milliseconds computed via monotonic elapsedRealtime delta.
     * Falls back to 0 when the monotonic clock delta meets or exceeds the granted duration.
     */
    fun remainingMs(nowElapsedRealtimeMs: Long = SystemClock.elapsedRealtime()): Long {
        val grantedDurationMs = (serverExpiresAtEpochMs - serverTimeAtSyncEpochMs).coerceAtLeast(0L)
        if (grantedDurationMs <= 0L) return 0L
        val elapsedSinceSync = nowElapsedRealtimeMs - elapsedRealtimeAtSyncMs
        // If elapsedRealtime jumped backwards (e.g., reboot before expiry), clamp strictly to 0
        // so restarting the device can never grant extra time.
        if (elapsedSinceSync < 0L) return 0L
        return (grantedDurationMs - elapsedSinceSync).coerceAtLeast(0L)
    }

    fun isExpired(nowElapsedRealtimeMs: Long = SystemClock.elapsedRealtime()): Boolean =
        remainingMs(nowElapsedRealtimeMs) <= 0L
}

object AccessTimerClock {
    fun createDeadline(
        expiresAtEpochMs: Long,
        serverTimeEpochMs: Long,
        rewardMinutes: Int,
        nowElapsedRealtimeMs: Long = SystemClock.elapsedRealtime()
    ): TempAccessDeadline {
        return TempAccessDeadline(
            serverExpiresAtEpochMs = expiresAtEpochMs,
            serverTimeAtSyncEpochMs = serverTimeEpochMs,
            elapsedRealtimeAtSyncMs = nowElapsedRealtimeMs,
            rewardMinutes = rewardMinutes
        )
    }

    fun formatCountdown(remainingMs: Long): String {
        val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
        val minutes = totalSec / 60L
        val seconds = totalSec % 60L
        return "%02d:%02d".format(minutes, seconds)
    }
}
