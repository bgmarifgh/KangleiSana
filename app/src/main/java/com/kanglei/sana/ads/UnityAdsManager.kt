package com.kanglei.sana.ads

import android.app.Activity
import android.content.Context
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

sealed interface AdRewardOutcome {
    data class VerifiedCompletion(val adUnitId: String, val completionToken: String) : AdRewardOutcome
    data class SkippedOrFailed(val reason: String) : AdRewardOutcome
}

data class UnityAdsDiagnostics(
    val mode: String = if (BackendConfig.unityTestMode) "TEST" else "PRODUCTION",
    val initialized: Boolean = false,
    val initError: String? = null,
    val rewardedState: String = "IDLE",
    val lastRewardedError: String? = null,
    val bannerState: String = "IDLE",
    val lastBannerError: String? = null
)

/**
 * Direct official Unity Ads Android SDK integration (com.unity3d.ads:unity-ads).
 * Strictly NO Unity LevelPlay / mediation wrappers.
 *
 * Guarantees:
 * - Single guarded initialization per process (never duplicates initialize calls).
 * - Waits for initialization completion before loading Banner or Rewarded ads.
 * - Handles NO_FILL, network errors, and SDK init failures honestly with diagnostic logs.
 * - Tracks in-flight rewarded display so in-app AdUnitActivity does not trigger app-lock.
 * - Never exposes production IDs or credentials in source code or logs.
 */
class UnityAdsManager(private val appContext: Context) {

    private val initializing = AtomicBoolean(false)
    private val rewardLoading = AtomicBoolean(false)

    private val _initialized = MutableStateFlow(false)
    val initialized: StateFlow<Boolean> = _initialized.asStateFlow()

    private val _isShowingAd = MutableStateFlow(false)
    val isShowingAd: StateFlow<Boolean> = _isShowingAd.asStateFlow()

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

    fun initializeIfConfigured() {
        val mode = modeLabel()
        if (!BackendConfig.isUnityGameIdConfigured()) {
            _initialized.value = false
            _statusMessage.value = "NOT CONFIGURED"
            _diagnostics.value = _diagnostics.value.copy(
                mode = mode,
                initialized = false,
                initError = "UNITY_GAME_ID missing or non-numeric"
            )
            Log.w(TAG, "Unity Ads init skipped: UNITY_GAME_ID is missing or invalid (mode=$mode)")
            return
        }

        if (UnityAds.isInitialized) {
            _initialized.value = true
            _statusMessage.value = if (BackendConfig.unityTestMode) "TEST MODE READY" else "PRODUCTION READY"
            _diagnostics.value = _diagnostics.value.copy(
                mode = mode,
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
                            initError = detail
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
                initError = detail
            )
            Log.e(TAG, "Unity Ads initialize threw exception: $detail")
        }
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
                        _diagnostics.value = _diagnostics.value.copy(
                            rewardedState = "SHOW FAILED",
                            lastRewardedError = detail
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
                        Log.i(TAG, "Unity rewarded ad completed with state=${state?.name ?: "UNKNOWN"}.")
                        preloadRewarded()
                        if (state == UnityAds.UnityAdsShowCompletionState.COMPLETED) {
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
            _diagnostics.value = _diagnostics.value.copy(
                rewardedState = "SHOW ERROR",
                lastRewardedError = detail
            )
            Log.e(TAG, "Unity Ads show threw exception: $detail")
            onResult(AdRewardOutcome.SkippedOrFailed("Unable to launch Unity rewarded ad."))
        }
    }

    internal fun updateBannerDiagnostic(state: String, error: String? = null) {
        _diagnostics.value = _diagnostics.value.copy(bannerState = state, lastBannerError = error)
    }

    companion object {
        const val TAG = "KangleiSanaUnityAds"
    }
}

/**
 * Unity Banner Ad container used strictly on Home and Saved Videos screens.
 * Waits for UnityAds initialization before calling BannerView.load(), logs every callback,
 * handles NO_FILL cleanly, and destroys BannerView on dispose to avoid duplicates/leaks.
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

    var adLoaded by remember { mutableStateOf(false) }
    var adFailed by remember { mutableStateOf(false) }

    val bannerView = remember(activity, BackendConfig.unityBannerAdUnitId, initialized) {
        adsManager.updateBannerDiagnostic("LOADING")
        Log.d(UnityAdsManager.TAG, "Creating & loading Unity BannerView (320x50)...")
        BannerView(
            activity,
            BackendConfig.unityBannerAdUnitId,
            UnityBannerSize(320, 50)
        ).apply {
            listener = object : BannerView.IListener {
                override fun onBannerLoaded(bannerAdView: BannerView?) {
                    adLoaded = true
                    adFailed = false
                    adsManager.updateBannerDiagnostic("LOADED")
                    Log.i(UnityAdsManager.TAG, "Unity banner loaded successfully.")
                }

                override fun onBannerShown(bannerAdView: BannerView?) {
                    adsManager.updateBannerDiagnostic("SHOWN")
                    Log.d(UnityAdsManager.TAG, "Unity banner shown.")
                }

                override fun onBannerClick(bannerAdView: BannerView?) {
                    Log.d(UnityAdsManager.TAG, "Unity banner clicked.")
                }

                override fun onBannerFailedToLoad(
                    bannerAdView: BannerView?,
                    errorInfo: BannerErrorInfo?
                ) {
                    adLoaded = false
                    adFailed = true
                    val code = errorInfo?.errorCode?.name ?: "UNKNOWN"
                    val detail = "$code: ${errorInfo?.errorMessage ?: "no detail"}"
                    adsManager.updateBannerDiagnostic(
                        state = if (code == "NO_FILL") "NO FILL" else "FAILED",
                        error = detail
                    )
                    Log.w(UnityAdsManager.TAG, "Unity banner failed to load: $detail")
                }

                override fun onBannerLeftApplication(bannerAdView: BannerView?) = Unit
            }
            load()
        }
    }

    DisposableEffect(bannerView) {
        onDispose {
            runCatching { bannerView.destroy() }
        }
    }

    if (adFailed) return

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(if (adLoaded) 54.dp else 50.dp)
            .background(PureBlack)
            .border(1.dp, CrimsonDeep)
            .testTag("unity_banner_active"),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(factory = { bannerView })
    }
}
