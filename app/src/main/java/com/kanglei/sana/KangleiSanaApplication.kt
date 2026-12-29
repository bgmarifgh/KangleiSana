package com.kanglei.sana

import android.app.Application
import com.kanglei.sana.ads.UnityAdsManager
import com.kanglei.sana.core.security.EncryptedMediaStorage
import com.kanglei.sana.core.security.KeystoreCryptoManager
import com.kanglei.sana.core.security.SessionTokenStore
import com.kanglei.sana.data.local.KangleiSanaDatabase
import com.kanglei.sana.data.remote.NetworkClientFactory
import com.kanglei.sana.data.repository.KangleiSanaRepository
import com.example.BuildConfig
import okhttp3.OkHttpClient

class AppContainer(application: Application) {
    val cryptoManager = KeystoreCryptoManager()
    val sessionTokenStore = SessionTokenStore(application, cryptoManager)
    val okHttpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(
        sessionTokenStore = sessionTokenStore,
        enableDebugLogging = BuildConfig.DEBUG
    )
    val database = KangleiSanaDatabase.getInstance(application)
    val encryptedMediaStorage = EncryptedMediaStorage(application, cryptoManager, okHttpClient)
    val apiService = NetworkClientFactory.createApiService(okHttpClient)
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
