package com.kanglei.sana.ads

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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

sealed interface AdRewardOutcome {
    data class VerifiedCompletion(val adUnitId: String, val completionToken: String) : AdRewardOutcome
    data class SkippedOrFailed(val reason: String) : AdRewardOutcome
}

/**
 * Direct official Unity Ads Android SDK integration.
 * Strictly NO Unity LevelPlay / mediation wrappers.
 * Banner ads are restricted to Home and Saved Videos screens only (NEVER over video player).
 */
class UnityAdsManager(private val appContext: Context) {

    private val _initialized = MutableStateFlow(false)
    val initialized: StateFlow<Boolean> = _initialized.asStateFlow()

    private val _statusMessage = MutableStateFlow(
        if (BackendConfig.isUnityGameIdConfigured()) "INITIALIZING"
        else "NOT CONFIGURED"
    )
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _rewardLoaded = MutableStateFlow(false)
    val rewardLoaded: StateFlow<Boolean> = _rewardLoaded.asStateFlow()

    fun initializeIfConfigured() {
        if (!BackendConfig.isUnityGameIdConfigured()) {
            _statusMessage.value = "NOT CONFIGURED"
            _initialized.value = false
            return
        }
        if (UnityAds.isInitialized) {
            _initialized.value = true
            _statusMessage.value = if (BackendConfig.unityTestMode) "TEST MODE READY" else "READY"
            preloadRewarded()
            return
        }
        runCatching {
            UnityAds.initialize(
                appContext,
                BackendConfig.unityGameId,
                BackendConfig.unityTestMode,
                object : IUnityAdsInitializationListener {
                    override fun onInitializationComplete() {
                        _initialized.value = true
                        _statusMessage.value = if (BackendConfig.unityTestMode) "TEST MODE READY" else "READY"
                        preloadRewarded()
                    }

                    override fun onInitializationFailed(
                        error: UnityAds.UnityAdsInitializationError?,
                        message: String?
                    ) {
                        _initialized.value = false
                        _statusMessage.value = "INIT FAILED"
                    }
                }
            )
        }.onFailure {
            _initialized.value = false
            _statusMessage.value = "SDK UNAVAILABLE"
        }
    }

    fun preloadRewarded() {
        if (!UnityAds.isInitialized || !BackendConfig.isUnityRewardedConfigured()) return
        val unitId = BackendConfig.unityRewardedAdUnitId
        runCatching {
            UnityAds.load(unitId, object : IUnityAdsLoadListener {
                override fun onUnityAdsAdLoaded(placementId: String?) {
                    _rewardLoaded.value = true
                }

                override fun onUnityAdsFailedToLoad(
                    placementId: String?,
                    error: UnityAds.UnityAdsLoadError?,
                    message: String?
                ) {
                    _rewardLoaded.value = false
                }
            })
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
            onResult(AdRewardOutcome.SkippedOrFailed("Unity Ads not ready yet."))
            return
        }
        val unitId = BackendConfig.unityRewardedAdUnitId
        val attemptToken = UUID.randomUUID().toString()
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
                        _rewardLoaded.value = false
                        preloadRewarded()
                        onResult(AdRewardOutcome.SkippedOrFailed("Ad failed to display."))
                    }

                    override fun onUnityAdsShowStart(placementId: String?) = Unit
                    override fun onUnityAdsShowClick(placementId: String?) = Unit

                    override fun onUnityAdsShowComplete(
                        placementId: String?,
                        state: UnityAds.UnityAdsShowCompletionState?
                    ) {
                        _rewardLoaded.value = false
                        preloadRewarded()
                        if (state == UnityAds.UnityAdsShowCompletionState.COMPLETED) {
                            onResult(AdRewardOutcome.VerifiedCompletion(unitId, attemptToken))
                        } else {
                            onResult(AdRewardOutcome.SkippedOrFailed("Ad skipped before completion."))
                        }
                    }
                }
            )
        }.onFailure {
            _rewardLoaded.value = false
            onResult(AdRewardOutcome.SkippedOrFailed("Unable to launch Unity rewarded ad."))
        }
    }
}

/**
 * Unity Banner Ad container used strictly on Home and Saved Videos screens.
 * Never breaks playback or crashes when IDs are missing or ad fails to load.
 */
@Composable
fun UnityBannerSlot(
    enabledByBackend: Boolean,
    modifier: Modifier = Modifier
) {
    if (!enabledByBackend) return

    val context = LocalContext.current
    val activity = context as? Activity
    val configured = BackendConfig.isUnityGameIdConfigured() && BackendConfig.isUnityBannerConfigured()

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

    var adFailed by remember { mutableStateOf(false) }

    if (adFailed) return

    val bannerView = remember(BackendConfig.unityBannerAdUnitId) {
        BannerView(
            activity,
            BackendConfig.unityBannerAdUnitId,
            UnityBannerSize(320, 50)
        ).apply {
            listener = object : BannerView.IListener {
                override fun onBannerLoaded(bannerAdView: BannerView?) = Unit
                override fun onBannerShown(bannerAdView: BannerView?) = Unit
                override fun onBannerClick(bannerAdView: BannerView?) = Unit
                override fun onBannerFailedToLoad(
                    bannerAdView: BannerView?,
                    errorInfo: BannerErrorInfo?
                ) {
                    adFailed = true
                }

                override fun onBannerLeftApplication(bannerAdView: BannerView?) = Unit
            }
            load()
        }
    }

    DisposableEffect(bannerView) {
        onDispose { bannerView.destroy() }
    }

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
