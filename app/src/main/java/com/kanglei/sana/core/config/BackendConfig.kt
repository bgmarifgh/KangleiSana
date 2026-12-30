package com.kanglei.sana.core.config

import com.example.BuildConfig

data class ConfigReadiness(
    val backendApiConfigured: Boolean,
    val backendApiBaseUrl: String,
    val unityGameIdConfigured: Boolean,
    val unityBannerConfigured: Boolean,
    val unityRewardedConfigured: Boolean,
    val unityTestMode: Boolean,
    val unityTestModeExplicit: Boolean,
    val unityProductionReady: Boolean,
    val missingItems: List<String>,
    val warnings: List<String> = emptyList()
) {
    val unityAdsReady: Boolean
        get() = unityGameIdConfigured && unityBannerConfigured
}

object BackendConfig {
    private val PLACEHOLDER_VALUES = setOf("UNCONFIGURED", "REPLACE_ME", "TODO", "PLACEHOLDER", "YOUR_KEY_HERE")

    private fun cleanValue(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.isEmpty() || PLACEHOLDER_VALUES.any { trimmed.equals(it, ignoreCase = true) }) {
            ""
        } else {
            trimmed
        }
    }

    val apiBaseUrl: String
        get() = cleanValue(BuildConfig.BGMCLOUD_API_BASE_URL).trimEnd('/')

    val unityGameId: String
        get() = cleanValue(BuildConfig.UNITY_GAME_ID)

    val unityBannerAdUnitId: String
        get() = cleanValue(BuildConfig.UNITY_BANNER_AD_UNIT_ID)

    val unityRewardedAdUnitId: String
        get() = cleanValue(BuildConfig.UNITY_REWARDED_AD_UNIT_ID)

    val unityTestModeExplicit: Boolean
        get() {
            val raw = BuildConfig.UNITY_TEST_MODE.trim().lowercase()
            return raw == "true" || raw == "false"
        }

    /**
     * Parses UNITY_TEST_MODE strictly.
     * - "true"  -> test mode ON
     * - "false" -> production mode (real ads)
     * - blank/invalid -> false in release builds, true in debug builds (never silently locks release into test mode)
     */
    val unityTestMode: Boolean
        get() = when (BuildConfig.UNITY_TEST_MODE.trim().lowercase()) {
            "true" -> true
            "false" -> false
            else -> BuildConfig.DEBUG
        }

    fun isBackendConfigured(): Boolean {
        val url = apiBaseUrl
        return url.startsWith("https://") &&
            !url.contains("example.com", ignoreCase = true) &&
            !url.contains("REPLACE_ME", ignoreCase = true)
    }

    fun isUnityGameIdConfigured(): Boolean {
        val id = unityGameId
        return id.length >= 5 && id.all { it.isDigit() }
    }

    fun isUnityBannerConfigured(): Boolean = unityBannerAdUnitId.isNotEmpty()

    fun isUnityRewardedConfigured(): Boolean = unityRewardedAdUnitId.isNotEmpty()

    fun readiness(): ConfigReadiness {
        val missing = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        if (!isBackendConfigured()) {
            missing.add("BGMCLOUD_API_BASE_URL (must be https:// endpoint)")
        }
        if (!isUnityGameIdConfigured()) {
            missing.add("UNITY_GAME_ID (numeric Android Unity Ads Game ID)")
        }
        if (!isUnityBannerConfigured()) {
            missing.add("UNITY_BANNER_AD_UNIT_ID (production Banner Ad Unit ID)")
        }
        if (!isUnityRewardedConfigured()) {
            missing.add("UNITY_REWARDED_AD_UNIT_ID (production Rewarded Ad Unit ID)")
        }
        if (!unityTestModeExplicit) {
            warnings.add("UNITY_TEST_MODE not explicitly set; defaulting to ${if (unityTestMode) "TEST" else "PRODUCTION"}.")
        } else if (unityTestMode && !BuildConfig.DEBUG) {
            warnings.add("UNITY_TEST_MODE=true in a non-debug build (serving test ads, not production ads).")
        }
        val prodReady = isUnityGameIdConfigured() &&
            isUnityBannerConfigured() &&
            isUnityRewardedConfigured() &&
            !unityTestMode

        return ConfigReadiness(
            backendApiConfigured = isBackendConfigured(),
            backendApiBaseUrl = apiBaseUrl,
            unityGameIdConfigured = isUnityGameIdConfigured(),
            unityBannerConfigured = isUnityBannerConfigured(),
            unityRewardedConfigured = isUnityRewardedConfigured(),
            unityTestMode = unityTestMode,
            unityTestModeExplicit = unityTestModeExplicit,
            unityProductionReady = prodReady,
            missingItems = missing,
            warnings = warnings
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
