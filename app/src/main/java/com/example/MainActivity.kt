package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.JarvisViewModel
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LiveStudioScreen
import com.example.ui.theme.JarvisTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            JarvisTheme {
                JarvisApp()
            }
        }
    }
}

@Composable
fun JarvisApp(viewModel: JarvisViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshCapabilities()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Crossfade(
        targetState = uiState.isConsoleActive,
        label = "screen_transition"
    ) { inConsole ->
        if (inConsole) {
            LiveStudioScreen(
                uiState = uiState,
                onToggleMute = viewModel::toggleMute,
                onEnableMicMidSession = viewModel::enableMicrophoneMidSession,
                onSendTypedCommand = viewModel::sendTypedCommand,
                onRetryConnection = { viewModel.startVoiceSession(uiState.capabilities.hasMic) },
                onEndSession = viewModel::endVoiceSession
            )
        } else {
            HomeScreen(
                uiState = uiState,
                onSelectVoice = viewModel::selectVoice,
                onStartVoice = viewModel::startVoiceSession,
                onStartOverlay = viewModel::startFloatingOverlay,
                onStopOverlay = viewModel::stopFloatingOverlay,
                onOpenOverlaySettings = viewModel::openOverlaySettings,
                onOpenWriteSettings = viewModel::openWriteSettings,
                onOpenAccessibilitySettings = viewModel::openAccessibilitySettings,
                onRefreshCapabilities = viewModel::refreshCapabilities,
                onOpenApiKeyDialog = { viewModel.openApiKeyDialog() },
                onDismissApiKeyDialog = viewModel::dismissApiKeyDialog,
                onSaveApiKey = viewModel::saveApiKey,
                onClearApiKey = viewModel::clearApiKey
            )
        }
    }
}
