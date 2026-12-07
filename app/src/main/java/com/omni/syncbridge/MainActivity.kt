package com.omni.syncbridge

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.omni.syncbridge.ui.OmniSyncAppUI
import com.omni.syncbridge.ui.SyncBridgeViewModel
import com.omni.syncbridge.ui.theme.SyncBridgeTheme
import com.omni.syncbridge.ui.theme.resolveUseDarkTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val pendingSharedUris = MutableStateFlow<List<Uri>>(emptyList())

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extractSharedUris(intent)
        enableEdgeToEdge()
        if (isInMultiWindowMode) {
            WindowCompat.setDecorFitsSystemWindows(window, true)
        }
        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val bridgeViewModel: SyncBridgeViewModel = viewModel()
            val uiState by bridgeViewModel.uiState.collectAsStateWithLifecycle()
            val sharedUris by pendingSharedUris.collectAsStateWithLifecycle()
            val lifecycleOwner = LocalLifecycleOwner.current
            val useDarkTheme = resolveUseDarkTheme(uiState.themeMode)

            LaunchedEffect(useDarkTheme) {
                val barStyle = if (useDarkTheme) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
                if (isInMultiWindowMode) {
                    WindowCompat.setDecorFitsSystemWindows(window, true)
                }
            }

            LaunchedEffect(sharedUris) {
                if (sharedUris.isNotEmpty()) {
                    bridgeViewModel.onExternalShareUrisReceived(sharedUris)
                    pendingSharedUris.value = emptyList()
                }
            }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        bridgeViewModel.refreshSystemStatus()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            SyncBridgeTheme(
                themeMode = uiState.themeMode,
                fontPreset = uiState.fontPreset,
                dynamicColor = uiState.dynamicColor,
                materialPalette = uiState.materialPalette
            ) {
                OmniSyncAppUI(
                    windowSizeClass = windowSizeClass,
                    viewModel = bridgeViewModel
                )
            }
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        WindowCompat.setDecorFitsSystemWindows(window, isInMultiWindowMode)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSharedUris(intent)
    }

    private fun extractSharedUris(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val single = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (single != null) {
                    pendingSharedUris.value = listOf(single)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!list.isNullOrEmpty()) {
                    pendingSharedUris.value = list
                }
            }
        }
    }
}
