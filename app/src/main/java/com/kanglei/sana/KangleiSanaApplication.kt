package com.kanglei.sana

import android.app.Application
import com.example.BuildConfig
import com.kanglei.sana.ads.UnityAdsManager
import com.kanglei.sana.core.config.DeviceIdStore
import com.kanglei.sana.core.config.HomePreferencesStore
import com.kanglei.sana.core.security.EncryptedMediaStorage
import com.kanglei.sana.core.security.KeystoreCryptoManager
import com.kanglei.sana.core.security.SecurePlaybackStateStore
import com.kanglei.sana.core.security.SessionTokenStore
import com.kanglei.sana.data.local.KangleiSanaDatabase
import com.kanglei.sana.data.remote.NetworkClientFactory
import com.kanglei.sana.data.repository.KangleiSanaRepository
import com.kanglei.sana.player.MediaThumbnailLoader
import okhttp3.OkHttpClient

class AppContainer(application: Application) {
    val cryptoManager = KeystoreCryptoManager()
    val sessionTokenStore = SessionTokenStore(application, cryptoManager)
    val playbackStateStore = SecurePlaybackStateStore(application, cryptoManager)
    val homePreferencesStore = HomePreferencesStore(application)
    val deviceIdStore = DeviceIdStore(application)

    // API-only client (attaches Bearer token strictly to BGMCloud API host)
    val apiOkHttpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(
        sessionTokenStore = sessionTokenStore,
        enableDebugLogging = BuildConfig.DEBUG
    )

    // Clean media-only client for presigned S3 streaming, thumbnails, images & offline saves (NO Bearer header)
    val mediaOkHttpClient: OkHttpClient = NetworkClientFactory.createMediaOkHttpClient(
        enableDebugLogging = BuildConfig.DEBUG
    )

    val mediaThumbnailLoader = MediaThumbnailLoader(application, mediaOkHttpClient)

    val database = KangleiSanaDatabase.getInstance(application)
    val encryptedMediaStorage = EncryptedMediaStorage(application, cryptoManager, mediaOkHttpClient)
    val apiService = NetworkClientFactory.createApiService(apiOkHttpClient)
    val repository = KangleiSanaRepository(
        database = database,
        sessionStore = sessionTokenStore,
        encryptedStorage = encryptedMediaStorage,
        apiService = apiService
    )
    val unityAdsManager = UnityAdsManager(application).apply {
        initializeIfConfigured()
    }
}

class KangleiSanaApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
