package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
import com.example.ui.CoachViewModel
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LiveStudioScreen
import com.example.ui.theme.CadenceTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before rendering UI or creating ViewModels
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            CadenceTheme {
                CadenceApp()
            }
        }
    }
}

@Composable
fun CadenceApp(viewModel: CoachViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    Crossfade(
        targetState = uiState.isStudioActive,
        label = "screen_transition"
    ) { inStudio ->
        if (inStudio) {
            LiveStudioScreen(
                uiState = uiState,
                onToggleMute = viewModel::toggleMute,
                onEnableMicMidSession = viewModel::enableMicrophoneMidSession,
                onSendTypedAnswer = viewModel::sendTypedAnswer,
                onRequestNotes = viewModel::requestPacingAndClarityNotes,
                onDismissNotes = viewModel::dismissNotesSheet,
                onNextQuestion = viewModel::askNextQuestion,
                onRetryConnection = { viewModel.startPracticeSession(uiState.hasMicPermission) },
                onEndSession = viewModel::endPracticeSession
            )
        } else {
            HomeScreen(
                uiState = uiState,
                onSelectRole = viewModel::selectRole,
                onOpenCustomRole = viewModel::openCustomRoleDialog,
                onDismissCustomRole = viewModel::dismissCustomRoleDialog,
                onAddCustomRole = viewModel::addCustomRole,
                onSelectStyle = viewModel::selectStyle,
                onSelectVoice = viewModel::selectVoice,
                onStartPractice = viewModel::startPracticeSession,
                onInspectHistory = viewModel::inspectHistoryEntry,
                onDismissHistory = viewModel::dismissHistoryEntry
            )
        }
    }
}
