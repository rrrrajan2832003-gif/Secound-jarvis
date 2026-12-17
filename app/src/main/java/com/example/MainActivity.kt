package com.example

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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

    private val openSettingsSignal = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureLockScreenBehavior()
        handleShortcutIntent(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            JarvisTheme(darkTheme = true) {
                JarvisApp(openSettingsSignal = openSettingsSignal.intValue)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShortcutIntent(intent)
    }

    private fun handleShortcutIntent(intent: Intent?) {
        val requestedSettings = intent?.action == ACTION_OPEN_SETTINGS ||
            intent?.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) == true
        if (requestedSettings) {
            openSettingsSignal.intValue++
        }
    }

    @Suppress("DEPRECATION")
    private fun configureLockScreenBehavior() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
    }

    companion object {
        const val ACTION_OPEN_SETTINGS = "com.example.action.OPEN_SETTINGS"
        const val EXTRA_OPEN_SETTINGS = "extra_open_settings"
    }
}

@Composable
fun JarvisApp(
    openSettingsSignal: Int = 0,
    viewModel: JarvisViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.setAppInForeground(true)
                Lifecycle.Event.ON_RESUME -> {
                    viewModel.setAppInForeground(true)
                    viewModel.refreshCapabilities()
                }
                Lifecycle.Event.ON_STOP -> viewModel.setAppInForeground(false)
                else -> Unit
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
                onRetryConnection = { viewModel.startVoiceSession(uiState.capabilities.hasMic, openConsole = true) },
                onEndSession = { viewModel.endVoiceSession(closeConsole = true) }
            )
        } else {
            HomeScreen(
                uiState = uiState,
                openSettingsSignal = openSettingsSignal,
                onSelectVoice = viewModel::selectVoice,
                onSelectAvatarStyle = viewModel::selectAvatarStyle,
                onToggleHindiCaptions = viewModel::toggleHindiCaptions,
                onStartVoice = viewModel::startVoiceSession,
                onToggleMute = viewModel::toggleMute,
                onSendTypedCommand = viewModel::sendTypedCommand,
                onTriggerBriefing = viewModel::triggerBriefing,
                onStandby = { viewModel.endVoiceSession(closeConsole = false) },
                onOpenConsole = viewModel::openFullConsole,
                onOpenOverlaySettings = viewModel::openOverlaySettings,
                onOpenWriteSettings = viewModel::openWriteSettings,
                onOpenAccessibilitySettings = viewModel::openAccessibilitySettings,
                onRefreshCapabilities = viewModel::refreshCapabilities,
                onOpenApiKeyDialog = { viewModel.openApiKeyDialog() },
                onDismissApiKeyDialog = viewModel::dismissApiKeyDialog,
                onSaveApiKey = viewModel::saveApiKey,
                onClearApiKey = viewModel::clearApiKey,
                onSaveMemory = viewModel::saveManualMemory,
                onDeleteMemory = viewModel::deleteMemoryById,
                onClearMemories = viewModel::clearAllMemories
            )
        }
    }
}
