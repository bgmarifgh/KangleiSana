package com.kanglei.sana.core.config

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.util.UUID

private val Context.deviceIdDataStore by preferencesDataStore(name = "kangleisana_device_prefs")

/**
 * Generates and persists a random app-scoped UUID used strictly to associate pre-auth
 * rewarded-ad ticket batches and saved tickets with this installation.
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

    companion object {
        private val KEY_DEVICE_ID = stringPreferencesKey("app_instance_device_id")
    }
}
