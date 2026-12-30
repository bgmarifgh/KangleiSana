package com.kanglei.sana.core.security

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

private val Context.playbackStateDataStore by preferencesDataStore(name = "kangleisana_secure_playback_state")

/**
 * Encrypted playback and navigation snapshot persisted across backgrounding, process death,
 * and app restarts. Strictly NEVER stores authentication tokens, passwords, or secret codes.
 */
data class SavedPlaybackState(
    val videoId: String? = null,
    val videoTitle: String? = null,
    val storageProject: String? = null,
    val isOfflineEncrypted: Boolean = false,
    val positionMs: Long = 0L,
    val wasPlaying: Boolean = false,
    val previousRoute: String = "HOME",
    val routeStack: List<String> = listOf("HOME"),
    val feedStartIndex: Int = 0,
    val catalogBucket: String? = null,
    val catalogSearchQuery: String = "",
    val catalogScrollIndex: Int = 0,
    val catalogScrollOffsetPx: Int = 0,
    val shuffleMode: Boolean = false,
    val savedAtEpochMs: Long = System.currentTimeMillis()
)

class SecurePlaybackStateStore(
    private val context: Context,
    private val cryptoManager: KeystoreCryptoManager
) {
    private val cipherKey = stringPreferencesKey("playback_cipher")
    private val ivKey = stringPreferencesKey("playback_iv")

    suspend fun save(state: SavedPlaybackState) {
        val raw = encodeToJson(state).toByteArray(StandardCharsets.UTF_8)
        val wrapped = cryptoManager.encryptSmallPayload(raw, PLAYBACK_AAD)
        context.playbackStateDataStore.edit { prefs ->
            prefs[cipherKey] = wrapped.ciphertextBase64
            prefs[ivKey] = wrapped.ivBase64
        }
    }

    suspend fun read(): SavedPlaybackState? {
        return context.playbackStateDataStore.data.map { prefs ->
            val c = prefs[cipherKey] ?: return@map null
            val iv = prefs[ivKey] ?: return@map null
            runCatching {
                val decrypted = cryptoManager.decryptSmallPayload(WrappedKey(c, iv), PLAYBACK_AAD)
                decodeFromJson(String(decrypted, StandardCharsets.UTF_8))
            }.getOrNull()
        }.first()
    }

    suspend fun clear() {
        context.playbackStateDataStore.edit { it.clear() }
    }

    companion object {
        private val PLAYBACK_AAD = "kangleisana_playback_state_v1".toByteArray(StandardCharsets.UTF_8)

        fun encodeToJson(state: SavedPlaybackState): String {
            val stackArray = JSONArray().apply {
                state.routeStack.forEach { put(it) }
            }
            return JSONObject().apply {
                put("videoId", state.videoId ?: JSONObject.NULL)
                put("videoTitle", state.videoTitle ?: JSONObject.NULL)
                put("storageProject", state.storageProject ?: JSONObject.NULL)
                put("isOfflineEncrypted", state.isOfflineEncrypted)
                put("positionMs", state.positionMs.coerceAtLeast(0L))
                put("wasPlaying", state.wasPlaying)
                put("previousRoute", state.previousRoute)
                put("routeStack", stackArray)
                put("feedStartIndex", state.feedStartIndex.coerceAtLeast(0))
                put("catalogBucket", state.catalogBucket ?: JSONObject.NULL)
                put("catalogSearchQuery", state.catalogSearchQuery)
                put("catalogScrollIndex", state.catalogScrollIndex.coerceAtLeast(0))
                put("catalogScrollOffsetPx", state.catalogScrollOffsetPx.coerceAtLeast(0))
                put("shuffleMode", state.shuffleMode)
                put("savedAtEpochMs", state.savedAtEpochMs)
            }.toString()
        }

        fun decodeFromJson(raw: String): SavedPlaybackState {
            val obj = JSONObject(raw)
            val stackJson = obj.optJSONArray("routeStack")
            val stack = buildList {
                if (stackJson != null) {
                    for (i in 0 until stackJson.length()) {
                        val item = stackJson.optString(i)
                        if (item.isNotBlank()) add(item)
                    }
                }
            }.ifEmpty { listOf("HOME") }

            fun optNullableString(key: String): String? =
                if (obj.isNull(key)) null else obj.optString(key).takeIf { it.isNotBlank() }

            return SavedPlaybackState(
                videoId = optNullableString("videoId"),
                videoTitle = optNullableString("videoTitle"),
                storageProject = optNullableString("storageProject"),
                isOfflineEncrypted = obj.optBoolean("isOfflineEncrypted", false),
                positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                wasPlaying = obj.optBoolean("wasPlaying", false),
                previousRoute = obj.optString("previousRoute", "HOME").ifBlank { "HOME" },
                routeStack = stack,
                feedStartIndex = obj.optInt("feedStartIndex", 0).coerceAtLeast(0),
                catalogBucket = optNullableString("catalogBucket"),
                catalogSearchQuery = obj.optString("catalogSearchQuery", ""),
                catalogScrollIndex = obj.optInt("catalogScrollIndex", 0).coerceAtLeast(0),
                catalogScrollOffsetPx = obj.optInt("catalogScrollOffsetPx", 0).coerceAtLeast(0),
                shuffleMode = obj.optBoolean("shuffleMode", false),
                savedAtEpochMs = obj.optLong("savedAtEpochMs", 0L)
            )
        }
    }
}
