package com.kanglei.sana.core.config

import android.content.Context
import androidx.datastore.preferences.core.edit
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
 * Stores non-sensitive UI preferences (Home catalogue layout mode) across app restarts.
 * Defaults to GRID Preview.
 */
class HomePreferencesStore(private val context: Context) {
    private val layoutKey = stringPreferencesKey("home_layout_mode")

    val layoutModeFlow: Flow<HomeLayoutMode> = context.homePrefsDataStore.data.map { prefs ->
        parseLayoutMode(prefs[layoutKey])
    }

    suspend fun getLayoutMode(): HomeLayoutMode = layoutModeFlow.first()

    suspend fun setLayoutMode(mode: HomeLayoutMode) {
        context.homePrefsDataStore.edit { prefs ->
            prefs[layoutKey] = mode.name
        }
    }

    companion object {
        fun parseLayoutMode(raw: String?): HomeLayoutMode =
            if (raw.equals(HomeLayoutMode.LIST.name, ignoreCase = true)) {
                HomeLayoutMode.LIST
            } else {
                HomeLayoutMode.GRID
            }
    }
}
