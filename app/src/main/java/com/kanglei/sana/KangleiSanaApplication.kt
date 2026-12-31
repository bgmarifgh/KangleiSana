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
import com.kanglei.sana.player.NetworkMonitor
import com.kanglei.sana.player.StreamingAnalyticsReporter
import com.kanglei.sana.player.VideoCacheManager
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean

class AppContainer(application: Application) {
    val cryptoManager = KeystoreCryptoManager()
    val sessionTokenStore = SessionTokenStore(application, cryptoManager)
    val playbackStateStore = SecurePlaybackStateStore(application, cryptoManager)
    val homePreferencesStore = HomePreferencesStore(application)
    val deviceIdStore = DeviceIdStore(application)
    private val lowDataModeFlag = AtomicBoolean(
        runCatching { runBlocking { homePreferencesStore.getLowDataMode() } }.getOrDefault(false)
    )

    // API-only client (attaches Bearer token strictly to BGMCloud API host)
    val apiOkHttpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(
        sessionTokenStore = sessionTokenStore,
        enableDebugLogging = BuildConfig.DEBUG
    )

    // Clean media-only client for presigned S3 streaming & offline saves (NO Bearer header)
    val mediaOkHttpClient: OkHttpClient = NetworkClientFactory.createMediaOkHttpClient(
        enableDebugLogging = BuildConfig.DEBUG
    )

    // Isolated client for thumbnails so grid scrolling never starves active video playback
    val thumbnailOkHttpClient: OkHttpClient = NetworkClientFactory.createThumbnailOkHttpClient()

    val videoCacheManager = VideoCacheManager(
        context = application,
        initialLimitMb = runCatching { runBlocking { homePreferencesStore.getVideoCacheLimitMb() } }
            .getOrDefault(com.kanglei.sana.core.config.HomePreferencesStore.DEFAULT_VIDEO_CACHE_LIMIT_MB)
    )

    val networkMonitor = NetworkMonitor(application)

    val mediaThumbnailLoader = MediaThumbnailLoader(application, thumbnailOkHttpClient)

    val database = KangleiSanaDatabase.getInstance(application)
    val encryptedMediaStorage = EncryptedMediaStorage(application, cryptoManager, mediaOkHttpClient)
    val apiService = NetworkClientFactory.createApiService(apiOkHttpClient)
    val repository = KangleiSanaRepository(
        database = database,
        sessionStore = sessionTokenStore,
        encryptedStorage = encryptedMediaStorage,
        apiService = apiService
    )
    val analyticsReporter = StreamingAnalyticsReporter(
        submitter = { events -> repository.submitStreamingAnalytics(events) },
        lowDataModeProvider = { lowDataModeFlag.get() }
    )
    val unityAdsManager = UnityAdsManager(application).apply {
        initializeIfConfigured()
    }

    fun updateLowDataModeFlag(enabled: Boolean) {
        lowDataModeFlag.set(enabled)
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
