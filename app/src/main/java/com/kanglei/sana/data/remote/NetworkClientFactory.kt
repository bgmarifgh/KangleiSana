package com.kanglei.sana.data.remote

import android.util.Log
import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.core.security.SessionTokenStore
import com.kanglei.sana.player.PlaybackDiagnostics
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.net.URI
import java.util.concurrent.TimeUnit

object NetworkClientFactory {

    /**
     * API-only OkHttpClient.
     * Attaches Authorization Bearer ONLY when targeting the configured BGMCloud API host
     * so presigned S3 URLs can never receive conflicting Authorization headers.
     */
    fun createOkHttpClient(
        sessionTokenStore: SessionTokenStore,
        enableDebugLogging: Boolean = false
    ): OkHttpClient {
        val apiHost = runCatching {
            if (BackendConfig.isBackendConfigured()) URI(BackendConfig.apiBaseUrl).host else null
        }.getOrNull()

        val authInterceptor = Interceptor { chain ->
            val original = chain.request()
            val matchesApiHost = apiHost != null && original.url.host.equals(apiHost, ignoreCase = true)
            if (!matchesApiHost) {
                return@Interceptor chain.proceed(original)
            }
            val session = runBlocking { sessionTokenStore.read() }
            val builder = original.newBuilder()
                .header("Accept", "application/json")
                .header("X-Client-App", "KangleiSana-Android")
            if (session != null && session.accessToken.isNotBlank() && !original.url.encodedPath.startsWith("/v1/auth/")) {
                builder.header("Authorization", "Bearer ${session.accessToken}")
            }
            chain.proceed(builder.build())
        }

        val clientBuilder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(authInterceptor)

        if (enableDebugLogging) {
            val logging = HttpLoggingInterceptor().apply {
                redactHeader("Authorization")
                redactHeader("Cookie")
                level = HttpLoggingInterceptor.Level.BASIC
            }
            clientBuilder.addInterceptor(logging)
        }

        return clientBuilder.build()
    }

    /**
     * Dedicated media OkHttpClient for presigned S3 streaming and explicit offline Save downloads.
     * Strictly NO Authorization header, NO Accept: application/json, and NO query-string logging.
     * Preserves HTTP Range requests (206 Partial Content) for ExoPlayer seeking.
     */
    fun createMediaOkHttpClient(enableDebugLogging: Boolean = false): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)

        if (enableDebugLogging) {
            builder.addNetworkInterceptor { chain ->
                val req = chain.request()
                val reqRange = req.header("Range") ?: "none"
                val hasAuth = req.header("Authorization") != null
                val safeTarget = PlaybackDiagnostics.sanitizeUrl(req.url.toString())
                val response = chain.proceed(req)
                val ct = response.header("Content-Type") ?: "missing"
                val cl = response.header("Content-Length") ?: "unknown"
                val cr = response.header("Content-Range") ?: "none"
                val ar = response.header("Accept-Ranges") ?: "missing"
                Log.d(
                    PlaybackDiagnostics.TAG,
                    "MediaHTTP target=$safeTarget code=${response.code} reqRange=$reqRange " +
                        "hasAuth=$hasAuth contentType=$ct contentLength=$cl contentRange=$cr acceptRanges=$ar"
                )
                response
            }
        }

        return builder.build()
    }

    fun createApiService(okHttpClient: OkHttpClient): BgmCloudApiService? {
        if (!BackendConfig.isBackendConfigured()) return null
        val baseUrl = BackendConfig.apiBaseUrl.let { if (it.endsWith("/")) it else "$it/" }
        val moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(BgmCloudApiService::class.java)
    }
}
