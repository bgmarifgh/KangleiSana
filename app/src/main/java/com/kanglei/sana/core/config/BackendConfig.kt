package com.kanglei.sana.core.config

import com.example.BuildConfig

data class ConfigReadiness(
    val backendApiConfigured: Boolean,
    val backendApiBaseUrl: String,
    val unityGameIdConfigured: Boolean,
    val unityBannerConfigured: Boolean,
    val unityRewardedConfigured: Boolean,
    val unityTestMode: Boolean,
    val missingItems: List<String>
) {
    val unityAdsReady: Boolean
        get() = unityGameIdConfigured && unityBannerConfigured
}

object BackendConfig {
    val apiBaseUrl: String
        get() = BuildConfig.BGMCLOUD_API_BASE_URL.trim().let {
            if (it.equals("UNCONFIGURED", ignoreCase = true)) "" else it.trimEnd('/')
        }

    val unityGameId: String
        get() = BuildConfig.UNITY_GAME_ID.trim().let {
            if (it.equals("UNCONFIGURED", ignoreCase = true)) "" else it
        }

    val unityBannerAdUnitId: String
        get() = BuildConfig.UNITY_BANNER_AD_UNIT_ID.trim().let {
            if (it.equals("UNCONFIGURED", ignoreCase = true)) "" else it
        }

    val unityRewardedAdUnitId: String
        get() = BuildConfig.UNITY_REWARDED_AD_UNIT_ID.trim().let {
            if (it.equals("UNCONFIGURED", ignoreCase = true)) "" else it
        }

    val unityTestMode: Boolean
        get() = BuildConfig.UNITY_TEST_MODE.trim().lowercase() != "false"

    fun isBackendConfigured(): Boolean {
        val url = apiBaseUrl
        return url.startsWith("https://") && !url.contains("example.com") && !url.contains("REPLACE_ME")
    }

    fun isUnityGameIdConfigured(): Boolean {
        val id = unityGameId
        return id.isNotEmpty() && id.all { it.isDigit() }
    }

    fun isUnityBannerConfigured(): Boolean = unityBannerAdUnitId.isNotEmpty()

    fun isUnityRewardedConfigured(): Boolean = unityRewardedAdUnitId.isNotEmpty()

    fun readiness(): ConfigReadiness {
        val missing = mutableListOf<String>()
        if (!isBackendConfigured()) {
            missing.add("BGMCLOUD_API_BASE_URL (must be https:// endpoint)")
        }
        if (!isUnityGameIdConfigured()) {
            missing.add("UNITY_GAME_ID (numeric Unity Ads Game ID)")
        }
        if (!isUnityBannerConfigured()) {
            missing.add("UNITY_BANNER_AD_UNIT_ID")
        }
        if (!isUnityRewardedConfigured()) {
            missing.add("UNITY_REWARDED_AD_UNIT_ID")
        }
        return ConfigReadiness(
            backendApiConfigured = isBackendConfigured(),
            backendApiBaseUrl = apiBaseUrl,
            unityGameIdConfigured = isUnityGameIdConfigured(),
            unityBannerConfigured = isUnityBannerConfigured(),
            unityRewardedConfigured = isUnityRewardedConfigured(),
            unityTestMode = unityTestMode,
            missingItems = missing
        )
    }

    val storageProjects: List<String> = listOf(
        "bgmCloud-01",
        "bgmCloud-02",
        "bgmCloud-03",
        "bgmCloud-04",
        "bgmCloud-05"
    )
}
