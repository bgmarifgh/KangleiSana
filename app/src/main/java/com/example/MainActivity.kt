package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.kanglei.sana.KangleiSanaApplication
import com.kanglei.sana.core.security.SecureFlagController
import com.kanglei.sana.ui.KangleiSanaApp
import com.kanglei.sana.ui.MainViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val app = application as KangleiSanaApplication
        MainViewModel.Factory(
            repository = app.container.repository,
            adsManager = app.container.unityAdsManager,
            playbackStateStore = app.container.playbackStateStore,
            homePreferencesStore = app.container.homePreferencesStore,
            deviceIdStore = app.container.deviceIdStore,
            videoCacheManager = app.container.videoCacheManager,
            mediaThumbnailLoader = app.container.mediaThumbnailLoader,
            onLowDataModeChanged = app.container::updateLowDataModeFlag
        )
    }

    private fun applyScreenshotPolicy(isAdmin: Boolean) {
        if (isAdmin) {
            SecureFlagController.disable(this)
        } else {
            SecureFlagController.enable(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Protect all non-admin screens from standard screenshots, recording, and Recent Apps preview.
        SecureFlagController.enable(this)

        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState
                    .map { it.session?.isAdmin == true }
                    .distinctUntilChanged()
                    .collect { isAdmin ->
                        applyScreenshotPolicy(isAdmin)
                    }
            }
        }

        val app = application as KangleiSanaApplication
        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val isAdmin = state.session?.isAdmin == true
            KangleiSanaApp(
                viewModel = viewModel,
                container = app.container,
                flagSecureActive = !isAdmin
            )
        }
    }

    override fun onStart() {
        super.onStart()
        applyScreenshotPolicy(viewModel.uiState.value.session?.isAdmin == true)
        viewModel.checkAppVersion()
    }

    override fun onPause() {
        super.onPause()
        val app = application as KangleiSanaApplication
        if (!isChangingConfigurations && !app.container.unityAdsManager.isShowingAd.value) {
            viewModel.persistPlaybackStateNow()
        }
    }

    override fun onStop() {
        super.onStop()
        val app = application as KangleiSanaApplication
        // Do not lock when rotating the screen for landscape video or when Unity's in-app ad Activity is showing.
        if (!isChangingConfigurations && !app.container.unityAdsManager.isShowingAd.value) {
            viewModel.lockForReauthentication(reason = null)
        }
    }
}
