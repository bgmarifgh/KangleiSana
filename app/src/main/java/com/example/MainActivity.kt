package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.kanglei.sana.KangleiSanaApplication
import com.kanglei.sana.core.security.SecureFlagController
import com.kanglei.sana.ui.KangleiSanaApp
import com.kanglei.sana.ui.MainViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val app = application as KangleiSanaApplication
        MainViewModel.Factory(app.container.repository, app.container.unityAdsManager)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Protect all KangleiSana screens from standard screenshots and screen recording.
        SecureFlagController.enable(this)

        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )

        val app = application as KangleiSanaApplication
        setContent {
            KangleiSanaApp(
                viewModel = viewModel,
                container = app.container,
                flagSecureActive = SecureFlagController.isActive(this)
            )
        }
    }
}
