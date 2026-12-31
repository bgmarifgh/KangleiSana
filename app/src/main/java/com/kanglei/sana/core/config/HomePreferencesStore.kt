package com.kanglei.sana.core.config

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.homePrefsDataStore by preferencesDataStore(name = "kangleisana_home_prefs")

enum class HomeLayoutMode {
    GRID,
    LIST
}

/**
 * Stores non-sensitive UI & streaming preferences (Home layout mode, Low Data Mode,
 * smart video segment cache limit) across app restarts.
 */
class HomePreferencesStore(private val context: Context) {
    private val layoutKey = stringPreferencesKey("home_layout_mode")
    private val lowDataKey = booleanPreferencesKey("low_data_mode")
    private val videoCacheLimitMbKey = intPreferencesKey("video_cache_limit_mb")

    val layoutModeFlow: Flow<HomeLayoutMode> = context.homePrefsDataStore.data.map { prefs ->
        parseLayoutMode(prefs[layoutKey])
    }

    val lowDataModeFlow: Flow<Boolean> = context.homePrefsDataStore.data.map { prefs ->
        prefs[lowDataKey] ?: false
    }

    val videoCacheLimitMbFlow: Flow<Int> = context.homePrefsDataStore.data.map { prefs ->
        sanitizeCacheLimitMb(prefs[videoCacheLimitMbKey])
    }

    suspend fun getLayoutMode(): HomeLayoutMode = layoutModeFlow.first()

    suspend fun setLayoutMode(mode: HomeLayoutMode) {
        context.homePrefsDataStore.edit { prefs ->
            prefs[layoutKey] = mode.name
        }
    }

    suspend fun getLowDataMode(): Boolean = lowDataModeFlow.first()

    suspend fun setLowDataMode(enabled: Boolean) {
        context.homePrefsDataStore.edit { prefs ->
            prefs[lowDataKey] = enabled
        }
    }

    suspend fun getVideoCacheLimitMb(): Int = videoCacheLimitMbFlow.first()

    suspend fun setVideoCacheLimitMb(limitMb: Int) {
        val safe = sanitizeCacheLimitMb(limitMb)
        context.homePrefsDataStore.edit { prefs ->
            prefs[videoCacheLimitMbKey] = safe
        }
    }

    companion object {
        const val DEFAULT_VIDEO_CACHE_LIMIT_MB = 250
        val ALLOWED_CACHE_LIMITS_MB: List<Int> = listOf(100, 250, 500, 1024)

        fun parseLayoutMode(raw: String?): HomeLayoutMode =
            if (raw.equals(HomeLayoutMode.LIST.name, ignoreCase = true)) {
                HomeLayoutMode.LIST
            } else {
                HomeLayoutMode.GRID
            }

        fun sanitizeCacheLimitMb(raw: Int?): Int {
            if (raw == null) return DEFAULT_VIDEO_CACHE_LIMIT_MB
            return ALLOWED_CACHE_LIMITS_MB.minByOrNull { kotlin.math.abs(it - raw) }
                ?: DEFAULT_VIDEO_CACHE_LIMIT_MB
        }
    }
}

