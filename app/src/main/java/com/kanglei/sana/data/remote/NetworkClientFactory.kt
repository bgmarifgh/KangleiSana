package com.kanglei.sana.data.remote

import android.util.Log
import com.example.BuildConfig
import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.core.security.SessionTokenStore
import com.kanglei.sana.player.PlaybackDiagnostics
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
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
     * Attaches Authorization Bearer and X-App-Version ONLY when targeting the configured
     * BGMCloud API host so presigned S3 URLs can never receive conflicting headers.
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
                .header("X-App-Version", BuildConfig.VERSION_NAME)
            if (session != null && session.accessToken.isNotBlank() && !original.url.encodedPath.startsWith("/v1/auth/")) {
                builder.header("Authorization", "Bearer ${session.accessToken}")
            }
            chain.proceed(builder.build())
        }

        val clientBuilder = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(4, 3, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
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
     * Dedicated media OkHttpClient for presigned S3 video streaming and explicit offline Save downloads.
     * Strictly NO Authorization header, NO Accept: application/json, and NO query-string logging.
     * Preserves HTTP Range requests (206 Partial Content) and keeps warm connections pooled.
     */
    fun createMediaOkHttpClient(enableDebugLogging: Boolean = false): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 6
        }
        val builder = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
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

    /**
     * Isolated, concurrency-bounded HTTP client dedicated to image/preview thumbnails so
     * scrolling grids can never saturate ExoPlayer's video streaming sockets or memory.
     */
    fun createThumbnailOkHttpClient(): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 4
            maxRequestsPerHost = 2
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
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
