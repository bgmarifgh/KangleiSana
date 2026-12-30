package com.kanglei.sana.ads

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.ui.theme.CrimsonDeep
import com.kanglei.sana.ui.theme.MonoFontFamily
import com.kanglei.sana.ui.theme.PureBlack
import com.unity3d.ads.IUnityAdsInitializationListener
import com.unity3d.ads.IUnityAdsLoadListener
import com.unity3d.ads.IUnityAdsShowListener
import com.unity3d.ads.UnityAds
import com.unity3d.ads.UnityAdsShowOptions
import com.unity3d.services.banners.BannerErrorInfo
import com.unity3d.services.banners.BannerView
import com.unity3d.services.banners.UnityBannerSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

sealed interface AdRewardOutcome {
    data class VerifiedCompletion(val adUnitId: String, val completionToken: String) : AdRewardOutcome
    data class SkippedOrFailed(val reason: String) : AdRewardOutcome
}

data class UnityAdsDiagnostics(
    val mode: String = if (BackendConfig.unityTestMode) "TEST" else "PRODUCTION",
    val testModeExplicit: Boolean = BackendConfig.unityTestModeExplicit,
    val productionReady: Boolean = BackendConfig.readiness().unityProductionReady,
    val initialized: Boolean = false,
    val initError: String? = null,
    val rewardedState: String = "IDLE",
    val lastRewardedError: String? = null,
    val lastRewardedCallback: String = "NONE",
    val rewardedCompletedCount: Int = 0,
    val rewardedSkippedCount: Int = 0,
    val lastTicketEndpoint: String = "NONE",
    val lastTicketHttpStatus: Int? = null,
    val lastTicketResponse: String = "NONE",
    val duplicateCallbackRejectedCount: Int = 0,
    val bannerState: String = "IDLE",
    val bannerSize: String = "${BannerRetryPolicy.BANNER_WIDTH}x${BannerRetryPolicy.BANNER_HEIGHT}",
    val lastBannerResult: String = "NONE",
    val lastBannerErrorCode: String = "NONE",
    val lastBannerError: String? = null,
    val bannerAttemptCount: Int = 0,
    val bannerSuccessCount: Int = 0,
    val bannerNoFillCount: Int = 0,
    val lastBannerAttemptEpochMs: Long = 0L,
    val nextBannerRetryEpochMs: Long = 0L
)

/**
 * Pure retry/backoff policy for Unity banner loading.
 * Prevents tight request loops, duplicate concurrent requests, and futile retries on config errors.
 */
object BannerRetryPolicy {
    const val BANNER_WIDTH = 320
    const val BANNER_HEIGHT = 50
    const val MAX_AUTO_RETRIES = 3
    const val MANUAL_RETRY_COOLDOWN_MS = 5_000L

    private val BACKOFF_MS = longArrayOf(30_000L, 60_000L, 120_000L)

    fun isRetryableErrorCode(code: String): Boolean {
        return when (code.uppercase()) {
            "NO_FILL", "WEBVIEW_ERROR", "UNKNOWN", "TIMEOUT", "NETWORK_ERROR" -> true
            "NATIVE_ERROR", "INVALID_CONFIGURATION", "INVALID_PLACEMENT" -> false
            else -> true
        }
    }

    /**
     * Returns backoff delay in milliseconds for a failed attempt (1-indexed),
     * or null when auto-retry should stop.
     */
    fun nextAutoRetryDelayMs(consecutiveFailures: Int, errorCode: String): Long? {
        if (!isRetryableErrorCode(errorCode)) return null
        if (consecutiveFailures <= 0 || consecutiveFailures > MAX_AUTO_RETRIES) return null
        val idx = (consecutiveFailures - 1).coerceIn(0, BACKOFF_MS.lastIndex)
        return BACKOFF_MS[idx]
    }

    fun canIssueLoad(
        nowMs: Long,
        inFlight: Boolean,
        isLoaded: Boolean,
        lastAttemptMs: Long,
        nextRetryEpochMs: Long,
        manual: Boolean
    ): Boolean {
        if (inFlight) return false
        if (isLoaded && !manual) return false
        if (manual) {
            return lastAttemptMs == 0L || (nowMs - lastAttemptMs) >= MANUAL_RETRY_COOLDOWN_MS
        }
        if (nextRetryEpochMs > 0L && nowMs < nextRetryEpochMs) return false
        return true
    }
}

/**
 * Direct official Unity Ads Android SDK integration (com.unity3d.ads:unity-ads).
 * Strictly NO Unity LevelPlay / mediation wrappers.
 *
 * Guarantees:
 * - Single guarded initialization per process (never duplicates initialize calls).
 * - Waits for initialization completion before loading Banner or Rewarded ads.
 * - Network connectivity check distinguishes offline devices from genuine SDK NO_FILL.
 * - Backoff retry policy prevents tight banner request loops and duplicate concurrent loads.
 * - Tracks in-flight rewarded display so in-app AdUnitActivity does not trigger app-lock.
 * - Never displays fake advertisements or exposes production IDs/credentials in logs.
 */
class UnityAdsManager(private val appContext: Context) {

    private val initializing = AtomicBoolean(false)
    private val rewardLoading = AtomicBoolean(false)
    private val rewardFlowActive = AtomicBoolean(false)
    private val bannerInFlight = AtomicBoolean(false)
    @Volatile
    private var bannerLoaded = false
    @Volatile
    private var consecutiveBannerFailures = 0

    private val _initialized = MutableStateFlow(false)
    val initialized: StateFlow<Boolean> = _initialized.asStateFlow()

    private val _isShowingAd = MutableStateFlow(false)
    val isShowingAd: StateFlow<Boolean> = _isShowingAd.asStateFlow()

    private val _bannerRetryNonce = MutableStateFlow(0)
    val bannerRetryNonce: StateFlow<Int> = _bannerRetryNonce.asStateFlow()

    private val _statusMessage = MutableStateFlow(
        if (BackendConfig.isUnityGameIdConfigured()) {
            if (BackendConfig.unityTestMode) "INIT (TEST MODE)" else "INIT (PRODUCTION)"
        } else {
            "NOT CONFIGURED"
        }
    )
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _rewardLoaded = MutableStateFlow(false)
    val rewardLoaded: StateFlow<Boolean> = _rewardLoaded.asStateFlow()

    private val _diagnostics = MutableStateFlow(UnityAdsDiagnostics())
    val diagnostics: StateFlow<UnityAdsDiagnostics> = _diagnostics.asStateFlow()

    private fun modeLabel(): String = if (BackendConfig.unityTestMode) "TEST" else "PRODUCTION"

    fun hasNetworkConnection(): Boolean {
        return runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }

    fun initializeIfConfigured() {
        val mode = modeLabel()
        val readiness = BackendConfig.readiness()
        if (!BackendConfig.isUnityGameIdConfigured()) {
            _initialized.value = false
            _statusMessage.value = "NOT CONFIGURED"
            _diagnostics.value = _diagnostics.value.copy(
                mode = mode,
                testModeExplicit = readiness.unityTestModeExplicit,
                productionReady = readiness.unityProductionReady,
                initialized = false,
                initError = "UNITY_GAME_ID missing or non-numeric",
                bannerState = "CONFIG REQUIRED"
            )
            Log.w(TAG, "Unity Ads init skipped: UNITY_GAME_ID is missing or invalid (mode=$mode)")
            return
        }

        if (UnityAds.isInitialized) {
            _initialized.value = true
            _statusMessage.value = if (BackendConfig.unityTestMode) "TEST MODE READY" else "PRODUCTION READY"
            _diagnostics.value = _diagnostics.value.copy(
                mode = mode,
                testModeExplicit = readiness.unityTestModeExplicit,
                productionReady = readiness.unityProductionReady,
                initialized = true,
                initError = null
            )
            Log.d(TAG, "Unity Ads already initialized (mode=$mode)")
            preloadRewarded()
            return
        }

        if (!initializing.compareAndSet(false, true)) {
            Log.d(TAG, "Unity Ads initialization already in progress; skipping duplicate call.")
            return
        }

        _diagnostics.value = _diagnostics.value.copy(
            mode = mode,
            testModeExplicit = readiness.unityTestModeExplicit,
            productionReady = readiness.unityProductionReady,
            initError = null,
            bannerState = "WAITING FOR INIT"
        )
        Log.i(
            TAG,
            "Initializing Unity Ads SDK mode=$mode bannerConfigured=${BackendConfig.isUnityBannerConfigured()} " +
                "rewardedConfigured=${BackendConfig.isUnityRewardedConfigured()}"
        )
        runCatching {
            UnityAds.initialize(
                appContext,
                BackendConfig.unityGameId,
                BackendConfig.unityTestMode,
                object : IUnityAdsInitializationListener {
                    override fun onInitializationComplete() {
                        initializing.set(false)
                        _initialized.value = true
                        _statusMessage.value = if (BackendConfig.unityTestMode) {
                            "TEST MODE READY"
                        } else {
                            "PRODUCTION READY"
                        }
                        _diagnostics.value = _diagnostics.value.copy(
                            mode = mode,
                            initialized = true,
                            initError = null
                        )
                        Log.i(TAG, "Unity Ads initialization complete (mode=$mode)")
                        preloadRewarded()
                    }

                    override fun onInitializationFailed(
                        error: UnityAds.UnityAdsInitializationError?,
                        message: String?
                    ) {
                        initializing.set(false)
                        _initialized.value = false
                        val detail = "${error?.name ?: "UNKNOWN"}: ${message ?: "no detail"}"
                        _statusMessage.value = "INIT FAILED (${error?.name ?: "ERROR"})"
                        _diagnostics.value = _diagnostics.value.copy(
                            mode = mode,
                            initialized = false,
                            initError = detail,
                            bannerState = "INIT FAILED"
                        )
                        Log.e(TAG, "Unity Ads initialization failed mode=$mode $detail")
                    }
                }
            )
        }.onFailure { t ->
            initializing.set(false)
            _initialized.value = false
            val detail = "${t.javaClass.simpleName}: ${t.message ?: "error"}"
            _statusMessage.value = "SDK UNAVAILABLE"
            _diagnostics.value = _diagnostics.value.copy(
                mode = mode,
                initialized = false,
                initError = detail,
                bannerState = "SDK UNAVAILABLE"
            )
            Log.e(TAG, "Unity Ads initialize threw exception: $detail")
        }
    }

    /**
     * Checks policy + network before a BannerView triggers load().
     * Returns true if the caller may proceed to call bannerView.load().
     */
    fun beginBannerLoadAttempt(manual: Boolean = false): Boolean {
        if (!BackendConfig.isUnityGameIdConfigured() || !BackendConfig.isUnityBannerConfigured()) {
            _diagnostics.value = _diagnostics.value.copy(
                bannerState = "CONFIG REQUIRED",
                lastBannerResult = "CONFIG_MISSING",
                lastBannerErrorCode = "CONFIG_MISSING",
                lastBannerError = "UNITY_GAME_ID or UNITY_BANNER_AD_UNIT_ID missing"
            )
            return false
        }
        if (!_initialized.value || !UnityAds.isInitialized) {
            _diagnostics.value = _diagnostics.value.copy(bannerState = "WAITING FOR INIT")
            return false
        }
        if (!hasNetworkConnection()) {
            val now = System.currentTimeMillis()
            _diagnostics.value = _diagnostics.value.copy(
                bannerState = "NO NETWORK",
                lastBannerResult = "NO_NETWORK",
                lastBannerErrorCode = "NO_NETWORK",
                lastBannerError = "Device reports no active internet capability.",
                lastBannerAttemptEpochMs = now,
                nextBannerRetryEpochMs = now + 30_000L
            )
            Log.w(TAG, "Unity banner load skipped: no active network connection.")
            return false
        }

        val now = System.currentTimeMillis()
        val diag = _diagnostics.value
        val allowed = BannerRetryPolicy.canIssueLoad(
            nowMs = now,
            inFlight = bannerInFlight.get(),
            isLoaded = bannerLoaded,
            lastAttemptMs = diag.lastBannerAttemptEpochMs,
            nextRetryEpochMs = diag.nextBannerRetryEpochMs,
            manual = manual
        )
        if (!allowed) {
            return false
        }
        if (!bannerInFlight.compareAndSet(false, true)) {
            return false
        }
        _diagnostics.value = diag.copy(
            bannerState = "LOADING",
            lastBannerResult = "REQUESTED",
            bannerAttemptCount = diag.bannerAttemptCount + 1,
            lastBannerAttemptEpochMs = now,
            nextBannerRetryEpochMs = 0L
        )
        Log.d(
            TAG,
            "Requesting Unity banner (${BannerRetryPolicy.BANNER_WIDTH}x${BannerRetryPolicy.BANNER_HEIGHT}) " +
                "mode=${modeLabel()} attempt=${diag.bannerAttemptCount + 1} manual=$manual"
        )
        return true
    }

    fun onBannerLoadSucceeded() {
        bannerInFlight.set(false)
        bannerLoaded = true
        consecutiveBannerFailures = 0
        val current = _diagnostics.value
        _diagnostics.value = current.copy(
            bannerState = "LOADED",
            lastBannerResult = "LOADED",
            lastBannerErrorCode = "NONE",
            lastBannerError = null,
            bannerSuccessCount = current.bannerSuccessCount + 1,
            nextBannerRetryEpochMs = 0L
        )
        Log.i(TAG, "Unity banner loaded successfully (mode=${modeLabel()}, successes=${current.bannerSuccessCount + 1}).")
    }

    fun onBannerShown() {
        _diagnostics.value = _diagnostics.value.copy(
            bannerState = "SHOWN",
            lastBannerResult = "SHOWN"
        )
        Log.d(TAG, "Unity banner shown.")
    }

    fun onBannerLoadFailed(errorCode: String, errorMessage: String?) {
        bannerInFlight.set(false)
        bannerLoaded = false
        consecutiveBannerFailures += 1
        val normalizedCode = errorCode.ifBlank { "UNKNOWN" }.uppercase()
        val detail = "$normalizedCode: ${errorMessage?.takeIf { it.isNotBlank() } ?: "no detail"}"
        val now = System.currentTimeMillis()
        val delayMs = BannerRetryPolicy.nextAutoRetryDelayMs(consecutiveBannerFailures, normalizedCode)
        val nextRetry = if (delayMs != null) now + delayMs else 0L
        val current = _diagnostics.value
        val noFillInc = if (normalizedCode == "NO_FILL") 1 else 0
        val nextState = when {
            normalizedCode == "NO_FILL" && nextRetry > 0L -> "NO FILL (RETRY IN ${delayMs!! / 1000}s)"
            normalizedCode == "NO_FILL" -> "NO FILL"
            nextRetry > 0L -> "FAILED (RETRY IN ${delayMs!! / 1000}s)"
            else -> "FAILED"
        }
        _diagnostics.value = current.copy(
            bannerState = nextState,
            lastBannerResult = normalizedCode,
            lastBannerErrorCode = normalizedCode,
            lastBannerError = detail,
            bannerNoFillCount = current.bannerNoFillCount + noFillInc,
            nextBannerRetryEpochMs = nextRetry
        )
        Log.w(
            TAG,
            "Unity banner failed mode=${modeLabel()} $detail consecutiveFailures=$consecutiveBannerFailures " +
                "nextRetryInMs=${delayMs ?: -1}"
        )
    }

    fun onBannerViewDisposed() {
        // Keep attempt history/diagnostics & cooldown so rapid tab switches never spam requests
        bannerInFlight.set(false)
        bannerLoaded = false
    }

    /**
     * Triggers a safe manual retry of the Unity banner (from SystemScreen diagnostics).
     * Respects a short cooldown and resets auto-retry count on manual retry.
     */
    fun requestBannerRetry(manual: Boolean = true) {
        if (!BackendConfig.isUnityGameIdConfigured()) {
            initializeIfConfigured()
            return
        }
        if (!_initialized.value || !UnityAds.isInitialized) {
            initializeIfConfigured()
            return
        }
        val now = System.currentTimeMillis()
        val diag = _diagnostics.value
        if (manual && diag.lastBannerAttemptEpochMs > 0L &&
            (now - diag.lastBannerAttemptEpochMs) < BannerRetryPolicy.MANUAL_RETRY_COOLDOWN_MS
        ) {
            val waitSec = ((BannerRetryPolicy.MANUAL_RETRY_COOLDOWN_MS - (now - diag.lastBannerAttemptEpochMs)) / 1000L)
                .coerceAtLeast(1L)
            _diagnostics.value = diag.copy(bannerState = "COOLDOWN (${waitSec}s)")
            return
        }
        if (manual) {
            consecutiveBannerFailures = 0
            bannerLoaded = false
        }
        _diagnostics.value = _diagnostics.value.copy(nextBannerRetryEpochMs = 0L)
        _bannerRetryNonce.value += 1
    }

    fun preloadRewarded() {
        if (!BackendConfig.isUnityGameIdConfigured() || !BackendConfig.isUnityRewardedConfigured()) {
            _diagnostics.value = _diagnostics.value.copy(
                rewardedState = "NOT CONFIGURED",
                lastRewardedError = "UNITY_REWARDED_AD_UNIT_ID missing"
            )
            return
        }
        if (!UnityAds.isInitialized) {
            Log.d(TAG, "Rewarded preload deferred: Unity Ads SDK not initialized yet.")
            _diagnostics.value = _diagnostics.value.copy(rewardedState = "WAITING FOR INIT")
            return
        }
        if (_rewardLoaded.value) return
        if (!rewardLoading.compareAndSet(false, true)) return

        val unitId = BackendConfig.unityRewardedAdUnitId
        _diagnostics.value = _diagnostics.value.copy(rewardedState = "LOADING", lastRewardedError = null)
        Log.d(TAG, "Loading Unity rewarded ad (mode=${modeLabel()})...")

        runCatching {
            UnityAds.load(unitId, object : IUnityAdsLoadListener {
                override fun onUnityAdsAdLoaded(placementId: String?) {
                    rewardLoading.set(false)
                    _rewardLoaded.value = true
                    _diagnostics.value = _diagnostics.value.copy(
                        rewardedState = "LOADED",
                        lastRewardedError = null
                    )
                    Log.i(TAG, "Unity rewarded ad loaded successfully (mode=${modeLabel()}).")
                }

                override fun onUnityAdsFailedToLoad(
                    placementId: String?,
                    error: UnityAds.UnityAdsLoadError?,
                    message: String?
                ) {
                    rewardLoading.set(false)
                    _rewardLoaded.value = false
                    val errCode = error?.name ?: "UNKNOWN"
                    val detail = "$errCode: ${message ?: "no detail"}"
                    _diagnostics.value = _diagnostics.value.copy(
                        rewardedState = if (error == UnityAds.UnityAdsLoadError.NO_FILL) "NO FILL" else "LOAD FAILED",
                        lastRewardedError = detail
                    )
                    Log.w(TAG, "Unity rewarded ad failed to load (mode=${modeLabel()}) $detail")
                }
            })
        }.onFailure { t ->
            rewardLoading.set(false)
            _rewardLoaded.value = false
            val detail = "${t.javaClass.simpleName}: ${t.message ?: "error"}"
            _diagnostics.value = _diagnostics.value.copy(
                rewardedState = "LOAD ERROR",
                lastRewardedError = detail
            )
            Log.e(TAG, "Unity Ads load threw exception: $detail")
        }
    }

    fun recordRewardedEndpointResult(
        endpointPath: String,
        httpStatus: Int?,
        summary: String,
        errorCode: String? = null
    ) {
        val isDuplicate = errorCode == "DUPLICATE_REWARD_CALLBACK" || httpStatus == 409
        val current = _diagnostics.value
        _diagnostics.value = current.copy(
            lastTicketEndpoint = endpointPath,
            lastTicketHttpStatus = httpStatus,
            lastTicketResponse = summary,
            duplicateCallbackRejectedCount = current.duplicateCallbackRejectedCount + if (isDuplicate) 1 else 0
        )
        if (httpStatus != null && httpStatus in 200..299) {
            Log.i(TAG, "Ticket endpoint $endpointPath HTTP $httpStatus -> $summary")
        } else {
            Log.w(
                TAG,
                "Ticket endpoint $endpointPath HTTP ${httpStatus ?: "NETWORK"} code=${errorCode ?: "UNKNOWN"} summary=$summary dupRejected=$isDuplicate"
            )
        }
    }

    /**
     * Complete FREE rewarded-ad orchestration that keeps SDK initialization and ad loading
     * behind a single loading flow:
     * 1. Guards against repeated taps / concurrent requests.
     * 2. Initializes Unity Ads SDK if needed and awaits initialization (bounded timeout).
     * 3. Loads a rewarded advertisement and awaits readiness (bounded timeout).
     * 4. Shows the advertisement automatically on the Main thread and awaits completion callback.
     * 5. Records detailed technical diagnostics strictly for developer Logcat + SystemScreen,
     *    while returning clean, non-technical messages for FREE user UI.
     */
    suspend fun watchRewardedAdWhenReady(
        activity: Activity,
        enabledByBackend: Boolean
    ): AdRewardOutcome {
        if (!rewardFlowActive.compareAndSet(false, true)) {
            Log.d(TAG, "Rewarded ad request ignored: flow already active.")
            return AdRewardOutcome.SkippedOrFailed("Advertisement is loading. Please wait.")
        }
        try {
            if (!enabledByBackend) {
                Log.i(TAG, "Rewarded ad blocked by backend controls.")
                return AdRewardOutcome.SkippedOrFailed("Rewarded ads are currently unavailable.")
            }
            if (!BackendConfig.isUnityGameIdConfigured() || !BackendConfig.isUnityRewardedConfigured()) {
                _diagnostics.value = _diagnostics.value.copy(
                    rewardedState = "NOT CONFIGURED",
                    lastRewardedError = "UNITY_GAME_ID or UNITY_REWARDED_AD_UNIT_ID missing"
                )
                Log.w(TAG, "Rewarded ad unavailable: Unity Ads credentials missing.")
                return AdRewardOutcome.SkippedOrFailed(GENERIC_AD_UNAVAILABLE_MESSAGE)
            }
            if (!hasNetworkConnection()) {
                _diagnostics.value = _diagnostics.value.copy(
                    rewardedState = "NO NETWORK",
                    lastRewardedError = "NO_NETWORK"
                )
                Log.w(TAG, "Rewarded ad skipped: device offline.")
                return AdRewardOutcome.SkippedOrFailed(GENERIC_AD_UNAVAILABLE_MESSAGE)
            }

            if (!UnityAds.isInitialized || !_initialized.value) {
                withContext(Dispatchers.Main) {
                    initializeIfConfigured()
                }
                val initDone = withTimeoutOrNull(INIT_WAIT_TIMEOUT_MS) {
                    while (!(_initialized.value && UnityAds.isInitialized)) {
                        if (!initializing.get() && _diagnostics.value.initError != null) {
                            return@withTimeoutOrNull false
                        }
                        delay(150L)
                    }
                    true
                } ?: false

                if (!initDone || !UnityAds.isInitialized) {
                    Log.w(
                        TAG,
                        "Rewarded flow failed waiting for SDK init: error=${_diagnostics.value.initError ?: "TIMEOUT"}"
                    )
                    return AdRewardOutcome.SkippedOrFailed(GENERIC_AD_UNAVAILABLE_MESSAGE)
                }
            }

            if (!_rewardLoaded.value) {
                preloadRewarded()
                val loadDone = withTimeoutOrNull(LOAD_WAIT_TIMEOUT_MS) {
                    while (!_rewardLoaded.value) {
                        if (!rewardLoading.get() && _diagnostics.value.lastRewardedError != null) {
                            return@withTimeoutOrNull false
                        }
                        delay(150L)
                    }
                    true
                } ?: false

                if (!loadDone || !_rewardLoaded.value) {
                    if (rewardLoading.get()) {
                        rewardLoading.set(false)
                        _diagnostics.value = _diagnostics.value.copy(
                            rewardedState = "LOAD TIMEOUT",
                            lastRewardedError = "TIMEOUT"
                        )
                    }
                    Log.w(
                        TAG,
                        "Rewarded flow failed waiting for ad load: state=${_diagnostics.value.rewardedState} " +
                            "error=${_diagnostics.value.lastRewardedError ?: "TIMEOUT"}"
                    )
                    return AdRewardOutcome.SkippedOrFailed(GENERIC_AD_UNAVAILABLE_MESSAGE)
                }
            }

            val unitId = BackendConfig.unityRewardedAdUnitId
            val attemptToken = UUID.randomUUID().toString()
            return withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    _isShowingAd.value = true
                    _diagnostics.value = _diagnostics.value.copy(rewardedState = "SHOWING")

                    runCatching {
                        UnityAds.show(
                            activity,
                            unitId,
                            UnityAdsShowOptions(),
                            object : IUnityAdsShowListener {
                                override fun onUnityAdsShowFailure(
                                    placementId: String?,
                                    error: UnityAds.UnityAdsShowError?,
                                    message: String?
                                ) {
                                    _isShowingAd.value = false
                                    _rewardLoaded.value = false
                                    val detail = "${error?.name ?: "UNKNOWN"}: ${message ?: "no detail"}"
                                    val current = _diagnostics.value
                                    _diagnostics.value = current.copy(
                                        rewardedState = "SHOW FAILED",
                                        lastRewardedError = detail,
                                        lastRewardedCallback = "SHOW_FAILED",
                                        rewardedSkippedCount = current.rewardedSkippedCount + 1
                                    )
                                    Log.e(TAG, "Unity rewarded ad show failed callback=SHOW_FAILED $detail")
                                    preloadRewarded()
                                    if (continuation.isActive) {
                                        continuation.resume(
                                            AdRewardOutcome.SkippedOrFailed(GENERIC_AD_UNAVAILABLE_MESSAGE)
                                        )
                                    }
                                }

                                override fun onUnityAdsShowStart(placementId: String?) {
                                    _isShowingAd.value = true
                                    Log.i(TAG, "Unity rewarded ad playback started.")
                                }

                                override fun onUnityAdsShowClick(placementId: String?) {
                                    Log.d(TAG, "Unity rewarded ad clicked.")
                                }

                                override fun onUnityAdsShowComplete(
                                    placementId: String?,
                                    state: UnityAds.UnityAdsShowCompletionState?
                                ) {
                                    _isShowingAd.value = false
                                    _rewardLoaded.value = false
                                    val callbackState = state?.name ?: "UNKNOWN"
                                    val isCompleted = state == UnityAds.UnityAdsShowCompletionState.COMPLETED
                                    val current = _diagnostics.value
                                    _diagnostics.value = current.copy(
                                        rewardedState = if (isCompleted) "COMPLETED" else callbackState,
                                        lastRewardedCallback = callbackState,
                                        rewardedCompletedCount = current.rewardedCompletedCount + if (isCompleted) 1 else 0,
                                        rewardedSkippedCount = current.rewardedSkippedCount + if (isCompleted) 0 else 1
                                    )
                                    Log.i(TAG, "Unity rewarded ad callback=$callbackState (mode=${modeLabel()}).")
                                    preloadRewarded()
                                    if (continuation.isActive) {
                                        if (isCompleted) {
                                            continuation.resume(AdRewardOutcome.VerifiedCompletion(unitId, attemptToken))
                                        } else {
                                            continuation.resume(
                                                AdRewardOutcome.SkippedOrFailed("Advertisement skipped before completion.")
                                            )
                                        }
                                    }
                                }
                            }
                        )
                    }.onFailure { t ->
                        _isShowingAd.value = false
                        _rewardLoaded.value = false
                        val detail = "${t.javaClass.simpleName}: ${t.message ?: "error"}"
                        val current = _diagnostics.value
                        _diagnostics.value = current.copy(
                            rewardedState = "SHOW ERROR",
                            lastRewardedError = detail,
                            lastRewardedCallback = "SHOW_FAILED",
                            rewardedSkippedCount = current.rewardedSkippedCount + 1
                        )
                        Log.e(TAG, "Unity Ads show threw exception: $detail")
                        if (continuation.isActive) {
                            continuation.resume(AdRewardOutcome.SkippedOrFailed(GENERIC_AD_UNAVAILABLE_MESSAGE))
                        }
                    }
                }
            }
        } finally {
            _isShowingAd.value = false
            rewardFlowActive.set(false)
        }
    }

    fun showRewardedAd(
        activity: Activity,
        enabledByBackend: Boolean,
        onResult: (AdRewardOutcome) -> Unit
    ) {
        if (!enabledByBackend) {
            onResult(AdRewardOutcome.SkippedOrFailed("Rewarded ads disabled by administrator."))
            return
        }
        if (!BackendConfig.isUnityGameIdConfigured() || !BackendConfig.isUnityRewardedConfigured()) {
            onResult(AdRewardOutcome.SkippedOrFailed("Unity Rewarded Ad Unit not configured."))
            return
        }
        if (!UnityAds.isInitialized) {
            initializeIfConfigured()
            onResult(AdRewardOutcome.SkippedOrFailed("Unity Ads SDK is still initializing. Try again shortly."))
            return
        }
        if (!_rewardLoaded.value) {
            val diag = _diagnostics.value
            val msg = when {
                rewardLoading.get() -> "Rewarded ad is still loading. Try again in a moment."
                diag.rewardedState == "NO FILL" -> "No production rewarded ad available right now (NO_FILL)."
                !diag.lastRewardedError.isNullOrBlank() -> "Rewarded ad unavailable (${diag.lastRewardedError})."
                else -> "Rewarded ad not loaded yet. Loading now — try again shortly."
            }
            preloadRewarded()
            onResult(AdRewardOutcome.SkippedOrFailed(msg))
            return
        }

        val unitId = BackendConfig.unityRewardedAdUnitId
        val attemptToken = UUID.randomUUID().toString()
        _isShowingAd.value = true
        _diagnostics.value = _diagnostics.value.copy(rewardedState = "SHOWING")

        runCatching {
            UnityAds.show(
                activity,
                unitId,
                UnityAdsShowOptions(),
                object : IUnityAdsShowListener {
                    override fun onUnityAdsShowFailure(
                        placementId: String?,
                        error: UnityAds.UnityAdsShowError?,
                        message: String?
                    ) {
                        _isShowingAd.value = false
                        _rewardLoaded.value = false
                        val detail = "${error?.name ?: "UNKNOWN"}: ${message ?: "no detail"}"
                        val current = _diagnostics.value
                        _diagnostics.value = current.copy(
                            rewardedState = "SHOW FAILED",
                            lastRewardedError = detail,
                            lastRewardedCallback = "SHOW_FAILED",
                            rewardedSkippedCount = current.rewardedSkippedCount + 1
                        )
                        Log.e(TAG, "Unity rewarded ad show failed: $detail")
                        preloadRewarded()
                        onResult(AdRewardOutcome.SkippedOrFailed("Ad failed to display (${error?.name ?: "ERROR"})."))
                    }

                    override fun onUnityAdsShowStart(placementId: String?) {
                        _isShowingAd.value = true
                        Log.i(TAG, "Unity rewarded ad playback started.")
                    }

                    override fun onUnityAdsShowClick(placementId: String?) {
                        Log.d(TAG, "Unity rewarded ad clicked.")
                    }

                    override fun onUnityAdsShowComplete(
                        placementId: String?,
                        state: UnityAds.UnityAdsShowCompletionState?
                    ) {
                        _isShowingAd.value = false
                        _rewardLoaded.value = false
                        val callbackState = state?.name ?: "UNKNOWN"
                        val isCompleted = state == UnityAds.UnityAdsShowCompletionState.COMPLETED
                        val current = _diagnostics.value
                        _diagnostics.value = current.copy(
                            rewardedState = if (isCompleted) "COMPLETED" else callbackState,
                            lastRewardedCallback = callbackState,
                            rewardedCompletedCount = current.rewardedCompletedCount + if (isCompleted) 1 else 0,
                            rewardedSkippedCount = current.rewardedSkippedCount + if (isCompleted) 0 else 1
                        )
                        Log.i(TAG, "Unity rewarded ad completed with state=$callbackState.")
                        preloadRewarded()
                        if (isCompleted) {
                            onResult(AdRewardOutcome.VerifiedCompletion(unitId, attemptToken))
                        } else {
                            onResult(AdRewardOutcome.SkippedOrFailed("Ad skipped before completion."))
                        }
                    }
                }
            )
        }.onFailure { t ->
            _isShowingAd.value = false
            _rewardLoaded.value = false
            val detail = "${t.javaClass.simpleName}: ${t.message ?: "error"}"
            val current = _diagnostics.value
            _diagnostics.value = current.copy(
                rewardedState = "SHOW ERROR",
                lastRewardedError = detail,
                lastRewardedCallback = "SHOW_FAILED",
                rewardedSkippedCount = current.rewardedSkippedCount + 1
            )
            Log.e(TAG, "Unity Ads show threw exception: $detail")
            onResult(AdRewardOutcome.SkippedOrFailed("Unable to launch Unity rewarded ad."))
        }
    }

    companion object {
        const val TAG = "KangleiSanaUnityAds"
        const val GENERIC_AD_UNAVAILABLE_MESSAGE = "Advertisement temporarily unavailable. Please try again."
        private const val INIT_WAIT_TIMEOUT_MS = 15_000L
        private const val LOAD_WAIT_TIMEOUT_MS = 20_000L
    }
}

/**
 * Unity Banner Ad container used strictly on Home and Saved Videos screens.
 * - Waits for UnityAds initialization before issuing BannerView.load().
 * - Reuses a single BannerView instance across retries (no duplicates, no premature destroy).
 * - Uses exponential backoff on NO_FILL / transient failures (30s -> 60s -> 120s, max 3 auto retries).
 * - Keeps the UI clean when no banner is filled; never shows fake ads.
 */
@Composable
fun UnityBannerSlot(
    enabledByBackend: Boolean,
    adsManager: UnityAdsManager,
    modifier: Modifier = Modifier
) {
    if (!enabledByBackend) return

    val context = LocalContext.current
    val activity = context as? Activity
    val configured = BackendConfig.isUnityGameIdConfigured() && BackendConfig.isUnityBannerConfigured()
    val initialized by adsManager.initialized.collectAsStateWithLifecycle()
    val retryNonce by adsManager.bannerRetryNonce.collectAsStateWithLifecycle()
    val diagnostics by adsManager.diagnostics.collectAsStateWithLifecycle()

    LaunchedEffect(configured, initialized) {
        if (configured && !initialized) {
            adsManager.initializeIfConfigured()
        }
    }

    if (!configured || activity == null) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(PureBlack)
                .border(1.dp, CrimsonDeep)
                .padding(horizontal = 12.dp)
                .testTag("unity_banner_placeholder"),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "UNITY BANNER · CONFIG REQUIRED",
                color = CrimsonDeep,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 10.sp,
                letterSpacing = 1.sp
            )
        }
        return
    }

    if (!initialized) {
        return
    }

    var adLoaded by remember(activity, BackendConfig.unityBannerAdUnitId) { mutableStateOf(false) }

    val bannerView = remember(activity, BackendConfig.unityBannerAdUnitId) {
        BannerView(
            activity,
            BackendConfig.unityBannerAdUnitId,
            UnityBannerSize(BannerRetryPolicy.BANNER_WIDTH, BannerRetryPolicy.BANNER_HEIGHT)
        ).apply {
            listener = object : BannerView.IListener {
                override fun onBannerLoaded(bannerAdView: BannerView?) {
                    adLoaded = true
                    adsManager.onBannerLoadSucceeded()
                }

                override fun onBannerShown(bannerAdView: BannerView?) {
                    adsManager.onBannerShown()
                }

                override fun onBannerClick(bannerAdView: BannerView?) {
                    Log.d(UnityAdsManager.TAG, "Unity banner clicked.")
                }

                override fun onBannerFailedToLoad(
                    bannerAdView: BannerView?,
                    errorInfo: BannerErrorInfo?
                ) {
                    adLoaded = false
                    adsManager.onBannerLoadFailed(
                        errorCode = errorInfo?.errorCode?.name ?: "UNKNOWN",
                        errorMessage = errorInfo?.errorMessage
                    )
                }

                override fun onBannerLeftApplication(bannerAdView: BannerView?) = Unit
            }
        }
    }

    // Issue initial load or safe retry when retryNonce increments
    LaunchedEffect(bannerView, retryNonce) {
        val isManual = retryNonce > 0
        if (adsManager.beginBannerLoadAttempt(manual = isManual)) {
            runCatching { bannerView.load() }.onFailure { t ->
                adsManager.onBannerLoadFailed(
                    errorCode = t.javaClass.simpleName,
                    errorMessage = t.message
                )
            }
        }
    }

    // Schedule bounded exponential backoff auto-retry when policy allows
    LaunchedEffect(diagnostics.nextBannerRetryEpochMs, adLoaded) {
        val targetMs = diagnostics.nextBannerRetryEpochMs
        if (!adLoaded && targetMs > 0L) {
            val waitMs = (targetMs - System.currentTimeMillis()).coerceAtLeast(1_000L)
            delay(waitMs)
            if (adsManager.beginBannerLoadAttempt(manual = false)) {
                runCatching { bannerView.load() }.onFailure { t ->
                    adsManager.onBannerLoadFailed(
                        errorCode = t.javaClass.simpleName,
                        errorMessage = t.message
                    )
                }
            }
        }
    }

    DisposableEffect(bannerView) {
        onDispose {
            adsManager.onBannerViewDisposed()
            runCatching { bannerView.destroy() }
        }
    }

    // Keep UI clean (no fake banner / empty border) when Unity has no filled ad
    if (!adLoaded) return

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
            .background(PureBlack)
            .border(1.dp, CrimsonDeep)
            .testTag("unity_banner_active"),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(factory = { bannerView })
    }
}
