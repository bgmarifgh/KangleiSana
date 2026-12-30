package com.kanglei.sana.core.config

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.util.UUID

private val Context.deviceIdDataStore by preferencesDataStore(name = "kangleisana_device_prefs")

data class PersistedTempAccessSnapshot(
    val serverExpiresAtEpochMs: Long,
    val serverTimeAtSyncEpochMs: Long,
    val rewardMinutes: Int
)

/**
 * Generates and persists a random app-scoped UUID used strictly to associate pre-auth
 * rewarded-ad tickets and saved ticket balances with this installation.
 * Also keeps the server-anchored temporary access deadline across app restarts without
 * bypassing mandatory re-authentication or extending granted time.
 * Uses zero PII, zero ANDROID_ID, and zero hardware identifiers.
 */
class DeviceIdStore(private val context: Context) {

    @Volatile
    private var cached: String? = null

    suspend fun getOrCreateDeviceId(): String {
        cached?.let { return it }
        val prefs = context.deviceIdDataStore.data.first()
        val existing = prefs[KEY_DEVICE_ID]?.trim()
        if (!existing.isNullOrBlank() && existing.length >= 16) {
            cached = existing
            return existing
        }
        val fresh = UUID.randomUUID().toString()
        context.deviceIdDataStore.edit { it[KEY_DEVICE_ID] = fresh }
        cached = fresh
        return fresh
    }

    suspend fun saveActiveTicketDeadline(
        serverExpiresAtEpochMs: Long,
        serverTimeAtSyncEpochMs: Long,
        rewardMinutes: Int
    ) {
        context.deviceIdDataStore.edit { prefs ->
            prefs[KEY_TEMP_EXPIRES_MS] = serverExpiresAtEpochMs
            prefs[KEY_TEMP_SYNC_MS] = serverTimeAtSyncEpochMs
            prefs[KEY_TEMP_MINUTES] = rewardMinutes
        }
    }

    suspend fun readActiveTicketDeadline(): PersistedTempAccessSnapshot? {
        val prefs = context.deviceIdDataStore.data.first()
        val expires = prefs[KEY_TEMP_EXPIRES_MS] ?: return null
        val sync = prefs[KEY_TEMP_SYNC_MS] ?: return null
        val mins = prefs[KEY_TEMP_MINUTES] ?: 0
        if (expires <= 0L || mins <= 0) return null
        return PersistedTempAccessSnapshot(expires, sync, mins)
    }

    suspend fun clearActiveTicketDeadline() {
        context.deviceIdDataStore.edit { prefs ->
            prefs.remove(KEY_TEMP_EXPIRES_MS)
            prefs.remove(KEY_TEMP_SYNC_MS)
            prefs.remove(KEY_TEMP_MINUTES)
        }
    }

    companion object {
        private val KEY_DEVICE_ID = stringPreferencesKey("app_instance_device_id")
        private val KEY_TEMP_EXPIRES_MS = longPreferencesKey("temp_access_expires_epoch_ms")
        private val KEY_TEMP_SYNC_MS = longPreferencesKey("temp_access_sync_epoch_ms")
        private val KEY_TEMP_MINUTES = intPreferencesKey("temp_access_reward_minutes")
    }
}
