package com.kanglei.sana.data.remote

import com.kanglei.sana.core.config.BackendConfig
import com.kanglei.sana.core.security.SessionTokenStore
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

object NetworkClientFactory {

    fun createOkHttpClient(
        sessionTokenStore: SessionTokenStore,
        enableDebugLogging: Boolean = false
    ): OkHttpClient {
        val authInterceptor = Interceptor { chain ->
            val session = runBlocking { sessionTokenStore.read() }
            val original = chain.request()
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
                // Never log Authorization header or credentials
                redactHeader("Authorization")
                redactHeader("Cookie")
                level = HttpLoggingInterceptor.Level.BASIC
            }
            clientBuilder.addInterceptor(logging)
        }

        return clientBuilder.build()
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
