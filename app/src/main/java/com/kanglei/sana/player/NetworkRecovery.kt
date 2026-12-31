package com.kanglei.sana.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure, unit-testable exponential backoff & error classification policy for weak-network recovery.
 * Enforces a hard retry cap so playback never loops infinitely.
 */
object RetryBackoffPolicy {
    const val DEFAULT_MAX_RETRIES = 4
    const val BASE_DELAY_MS = 1_000L
    const val MAX_DELAY_MS = 15_000L

    fun nextDelayMs(attemptIndex: Int): Long {
        if (attemptIndex <= 0) return BASE_DELAY_MS
        val shift = attemptIndex.coerceAtMost(5)
        val raw = BASE_DELAY_MS * (1L shl shift)
        return raw.coerceAtMost(MAX_DELAY_MS)
    }

    fun canRetry(attemptNumber: Int, maxRetries: Int = DEFAULT_MAX_RETRIES): Boolean {
        return attemptNumber in 1..maxRetries
    }

    @OptIn(UnstableApi::class)
    fun extractHttpStatus(error: PlaybackException): Int? {
        val cause = error.cause
        return if (cause is HttpDataSource.InvalidResponseCodeException) cause.responseCode else null
    }

    @OptIn(UnstableApi::class)
    fun shouldRefreshSignedUrl(error: PlaybackException): Boolean {
        val status = extractHttpStatus(error)
        return status == 403 || status == 410 || status == 401
    }

    @OptIn(UnstableApi::class)
    fun isRecoverableError(error: PlaybackException): Boolean {
        val status = extractHttpStatus(error)
        if (status != null) {
            return status == 403 || status == 410 || status == 408 || status == 429 || status >= 500
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> true
            else -> false
        }
    }

    @OptIn(UnstableApi::class)
    fun classifyErrorCategory(error: PlaybackException): String {
        val status = extractHttpStatus(error)
        if (status != null) {
            return when (status) {
                401 -> "HTTP_401_AUTH"
                403 -> "HTTP_403_EXPIRED"
                404 -> "HTTP_404_NOT_FOUND"
                410 -> "HTTP_410_GONE"
                416 -> "HTTP_416_RANGE"
                in 500..599 -> "HTTP_${status}_SERVER"
                else -> "HTTP_${status}"
            }
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "NETWORK_DISCONNECTED"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "NETWORK_TIMEOUT"
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> "CONTAINER_UNSUPPORTED"
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> "DECODER_ERROR"
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "OFFLINE_FILE_MISSING"
            else -> error.errorCodeName
        }
    }
}

/**
 * Tracks live connectivity state via ConnectivityManager.NetworkCallback (uses normal
 * ACCESS_NETWORK_STATE permission already declared in AndroidManifest.xml).
 */
class NetworkMonitor(context: Context) {
    private val connectivityManager =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)

    private val _isOnline = MutableStateFlow(readCurrentOnline())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _isOnline.value = true
        }

        override fun onLost(network: Network) {
            _isOnline.value = readCurrentOnline()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            _isOnline.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    init {
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(callback)
        }
    }

    private fun readCurrentOnline(): Boolean {
        val cm = connectivityManager ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun currentNetworkType(): String {
        val cm = connectivityManager ?: return "UNKNOWN"
        val active = cm.activeNetwork ?: return "OFFLINE"
        val caps = cm.getNetworkCapabilities(active) ?: return "OFFLINE"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "OTHER"
            else -> "OFFLINE"
        }
    }

    fun release() {
        runCatching {
            connectivityManager?.unregisterNetworkCallback(callback)
        }
    }
}
