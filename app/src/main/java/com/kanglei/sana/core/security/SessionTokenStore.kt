package com.kanglei.sana.core.security

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.nio.charset.StandardCharsets

private val Context.sessionDataStore by preferencesDataStore(name = "kangleisana_secure_session")

data class StoredSession(
    val sessionId: String,
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    val username: String,
    val role: String,
    val isActive: Boolean,
    val expiresAtEpochMs: Long,
    val isTemporaryTicketSession: Boolean = false,
    val serverTimeEpochMs: Long = 0L
) {
    val isAdmin: Boolean
        get() = role.equals("ADMIN", ignoreCase = true)

    val isExpired: Boolean
        get() = System.currentTimeMillis() >= expiresAtEpochMs
}

/**
 * Stores session tokens encrypted with Android Keystore AES-256-GCM inside DataStore.
 * Tokens are never written in plaintext on disk.
 */
class SessionTokenStore(
    private val context: Context,
    private val cryptoManager: KeystoreCryptoManager
) {
    private val cipherKey = stringPreferencesKey("session_cipher")
    private val ivKey = stringPreferencesKey("session_iv")

    suspend fun save(session: StoredSession) {
        val json = JSONObject().apply {
            put("sessionId", session.sessionId)
            put("accessToken", session.accessToken)
            put("refreshToken", session.refreshToken)
            put("userId", session.userId)
            put("username", session.username)
            put("role", session.role)
            put("isActive", session.isActive)
            put("expiresAtEpochMs", session.expiresAtEpochMs)
            put("isTemporaryTicketSession", session.isTemporaryTicketSession)
        }.toString().toByteArray(StandardCharsets.UTF_8)

        val wrapped = cryptoManager.encryptSmallPayload(json, SESSION_AAD)
        context.sessionDataStore.edit { prefs ->
            prefs[cipherKey] = wrapped.ciphertextBase64
            prefs[ivKey] = wrapped.ivBase64
        }
    }

    suspend fun read(): StoredSession? {
        return context.sessionDataStore.data.map { prefs ->
            val c = prefs[cipherKey] ?: return@map null
            val iv = prefs[ivKey] ?: return@map null
            runCatching {
                val raw = cryptoManager.decryptSmallPayload(WrappedKey(c, iv), SESSION_AAD)
                val obj = JSONObject(String(raw, StandardCharsets.UTF_8))
                StoredSession(
                    sessionId = obj.getString("sessionId"),
                    accessToken = obj.getString("accessToken"),
                    refreshToken = obj.optString("refreshToken", ""),
                    userId = obj.getString("userId"),
                    username = obj.getString("username"),
                    role = obj.optString("role", "USER"),
                    isActive = obj.optBoolean("isActive", true),
                    expiresAtEpochMs = obj.getLong("expiresAtEpochMs"),
                    isTemporaryTicketSession = obj.optBoolean("isTemporaryTicketSession", false)
                )
            }.getOrNull()
        }.first()
    }

    suspend fun clear() {
        context.sessionDataStore.edit { it.clear() }
    }

    companion object {
        private val SESSION_AAD = "kangleisana_session_v1".toByteArray(StandardCharsets.UTF_8)
    }
}
