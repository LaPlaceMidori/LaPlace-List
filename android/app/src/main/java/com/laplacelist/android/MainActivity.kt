package com.laplacelist.android

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.laplace.ui.components.LaPlaceToastHost
import com.laplace.ui.components.LocalToastController
import com.laplace.ui.components.ToastKind
import com.laplace.ui.components.rememberToastController
import com.laplace.ui.theme.LaPlacePalettes
import com.laplace.ui.theme.LocalLaPlaceTokens
import com.laplacelist.android.background.LaPlaceDaemonService
import com.laplacelist.android.background.NotificationHelper
import com.laplacelist.android.data.AppRepository
import com.laplacelist.android.ui.screens.ConnectScreen
import com.laplacelist.android.ui.screens.MainShellScreen
import com.laplacelist.android.ui.theme.LaPlaceTheme

class MainActivity : ComponentActivity() {
    private lateinit var repo: AppRepository

    private val requestNotificationPerm =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                LaPlaceDaemonService.start(this)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        repo = AppRepository.get(this)

        handleLaunchIntent(intent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !NotificationHelper.hasPostNotificationPermission(this)
        ) {
            requestNotificationPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            val uiState by repo.state.collectAsStateWithLifecycle()
            val prefs = uiState.data?.preferences
            val toastController = rememberToastController()

            LaunchedEffect(uiState.activeProfile?.id) {
                if (uiState.activeProfile != null) {
                    repo.refresh()
                }
            }

            // Bridge repository toast messages into unified LDS 3.0 ToastController
            LaunchedEffect(uiState.toastId, uiState.toastMessage) {
                val msg = uiState.toastMessage ?: return@LaunchedEffect
                val kind = when {
                    msg.contains("失败") || msg.contains("错误") || msg.contains("无效") || msg.contains("不是有效") -> ToastKind.ERROR
                    msg.contains("已") || msg.contains("完成") || msg.contains("成功") -> ToastKind.SUCCESS
                    else -> ToastKind.INFO
                }
                toastController.show(text = msg, kind = kind)
            }

            LaPlaceTheme(
                themeMode = prefs?.effectiveTheme ?: "system",
                accentKey = prefs?.effectiveAccent ?: LaPlacePalettes.LIST_DEFAULT_ACCENT_HEX,
                oledTrueDark = uiState.oledTrueDark
            ) {
                val tokens = LocalLaPlaceTokens.current
                CompositionLocalProvider(LocalToastController provides toastController) {
                    when {
                        uiState.activeProfile == null -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(tokens.surfaceCanvas)
                            ) {
                                ConnectScreen(repo = repo, uiState = uiState)
                                LaPlaceToastHost(
                                    controller = toastController,
                                    alignment = Alignment.BottomCenter,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .navigationBarsPadding()
                                )
                            }
                        }

                        uiState.data == null -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(tokens.surfaceCanvas),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = tokens.accent)
                            }
                        }

                        else -> MainShellScreen(repo = repo, uiState = uiState)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        val kind = intent?.getStringExtra(NotificationHelper.EXTRA_ENTITY_KIND)
        val id = intent?.getStringExtra(NotificationHelper.EXTRA_ENTITY_ID)
        if (!kind.isNullOrBlank()) {
            repo.handleNotificationNavigation(kind, id)
            return
        }
        val dataUri = intent?.data
        if (dataUri != null && dataUri.scheme.equals("laplace-list", ignoreCase = true)) {
            repo.handleDeepLink(dataUri.host, dataUri.path)
        }
    }
}
