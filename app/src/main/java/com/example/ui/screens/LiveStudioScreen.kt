package com.example.ui.screens

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.Speaker
import com.example.model.ToolActionLog
import com.example.model.TranscriptTurn
import com.example.model.VoiceSessionState
import com.example.runtime.JarvisUiState

@Composable
fun LiveStudioScreen(
    uiState: JarvisUiState,
    onToggleMute: () -> Unit,
    onEnableMicMidSession: () -> Unit,
    onSendTypedCommand: (String) -> Unit,
    onRetryConnection: () -> Unit,
    onEndSession: () -> Unit
) {
    BackHandler {
        onEndSession()
    }

    var showTextComposer by remember { mutableStateOf(false) }
    var draftText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onEnableMicMidSession()
        }
    }

    LaunchedEffect(uiState.transcriptTurns.size, uiState.transcriptTurns.lastOrNull()?.text?.length) {
        if (uiState.transcriptTurns.isNotEmpty()) {
            listState.animateScrollToItem(uiState.transcriptTurns.lastIndex)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            AssistantBottomDock(
                uiState = uiState,
                showTextComposer = showTextComposer,
                draftText = draftText,
                onDraftChange = { draftText = it },
                onToggleTextComposer = { showTextComposer = !showTextComposer },
                onSendDraft = {
                    onSendTypedCommand(draftText)
                    draftText = ""
                },
                onToggleMute = {
                    if (!uiState.capabilities.hasMic) {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        onToggleMute()
                    }
                },
                onEndSession = onEndSession
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ConsoleTopBar(
                    voiceLabel = uiState.selectedVoice.label,
                    timerSeconds = uiState.sessionTimerSeconds,
                    onEndSession = onEndSession
                )

                if (uiState.micPermissionDeniedNotice) {
                    MicPermissionBanner(
                        onGrantMic = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onTypeInstead = { showTextComposer = true }
                    )
                }

                if (uiState.sessionState is VoiceSessionState.Error) {
                    SessionErrorBanner(
                        message = uiState.sessionState.message,
                        onRetry = onRetryConnection
                    )
                }

                ArcVoiceStage(
                    sessionState = uiState.sessionState,
                    isMuted = uiState.isMuted,
                    micLevel = uiState.micLevel,
                    assistantName = uiState.selectedVoice.label
                )

                uiState.actionLogs.firstOrNull()?.let { latestAction ->
                    LatestActionBanner(action = latestAction)
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (uiState.transcriptTurns.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Speak naturally — ask ${uiState.selectedVoice.label} to open apps, call, text, search, toggle settings, or tap & scroll.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        items(uiState.transcriptTurns, key = { it.id }) { turn ->
                            TranscriptBubble(
                                turn = turn,
                                assistantName = uiState.selectedVoice.label
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConsoleTopBar(
    voiceLabel: String,
    timerSeconds: Int,
    onEndSession: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onEndSession,
            modifier = Modifier.testTag("end_session_button")
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.cd_end_session)
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = voiceLabel,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Gemini Live • Tools Enabled",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(50.dp)
        ) {
            Text(
                text = formatClock(timerSeconds),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
            )
        }
    }
}

@Composable
private fun ArcVoiceStage(
    sessionState: VoiceSessionState,
    isMuted: Boolean,
    micLevel: Float,
    assistantName: String
) {
    val infiniteTransition = rememberInfiniteTransition(label = "arc_pulse")
    val ambientPulse by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ambient_pulse"
    )
    val smoothMic by animateFloatAsState(
        targetValue = micLevel,
        animationSpec = spring(stiffness = 450f),
        label = "smooth_mic"
    )

    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val mutedColor = MaterialTheme.colorScheme.outline

    val orbColor = when {
        sessionState is VoiceSessionState.Error -> MaterialTheme.colorScheme.error
        sessionState is VoiceSessionState.ExecutingTool -> tertiaryColor
        sessionState is VoiceSessionState.Speaking -> secondaryColor
        isMuted -> mutedColor
        else -> primaryColor
    }

    val statusText = when {
        sessionState is VoiceSessionState.Connecting -> stringResource(R.string.studio_status_connecting)
        sessionState is VoiceSessionState.ExecutingTool -> "Running ${sessionState.toolLabel}…"
        sessionState is VoiceSessionState.Speaking -> "$assistantName is speaking…"
        sessionState is VoiceSessionState.Thinking -> stringResource(R.string.studio_status_thinking)
        sessionState is VoiceSessionState.Error -> "Voice session paused"
        isMuted -> stringResource(R.string.studio_status_muted)
        else -> stringResource(R.string.studio_status_listening)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier.size(124.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val baseRadius = size.minDimension * 0.28f
                val activeBoost = when (sessionState) {
                    is VoiceSessionState.Speaking -> ambientPulse * 18.dp.toPx()
                    is VoiceSessionState.Listening -> if (isMuted) 0f else (smoothMic * 24.dp.toPx() + ambientPulse * 6.dp.toPx())
                    is VoiceSessionState.Connecting,
                    is VoiceSessionState.Thinking,
                    is VoiceSessionState.ExecutingTool -> ambientPulse * 12.dp.toPx()
                    else -> 0f
                }
                drawCircle(
                    color = orbColor.copy(alpha = 0.14f),
                    radius = baseRadius + activeBoost + 10.dp.toPx()
                )
                drawCircle(
                    color = orbColor.copy(alpha = 0.30f),
                    radius = baseRadius + activeBoost * 0.65f,
                    style = Stroke(width = 2.dp.toPx())
                )
                drawCircle(
                    color = orbColor,
                    radius = baseRadius
                )
            }

            Icon(
                imageVector = when {
                    sessionState is VoiceSessionState.ExecutingTool -> Icons.Rounded.Bolt
                    sessionState is VoiceSessionState.Speaking -> Icons.Rounded.GraphicEq
                    isMuted -> Icons.Rounded.MicOff
                    else -> Icons.Rounded.Mic
                },
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(28.dp)
            )
        }

        Surface(
            color = orbColor.copy(alpha = 0.14f),
            shape = RoundedCornerShape(50.dp)
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                color = orbColor,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun LatestActionBanner(action: ToolActionLog) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.38f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (action.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = if (action.success) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = action.toolName.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = action.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun TranscriptBubble(
    turn: TranscriptTurn,
    assistantName: String
) {
    val isUser = turn.speaker == Speaker.USER
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = if (isUser) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp
            ),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = if (isUser) "You" else assistantName,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isUser) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondary
                    }
                )
                Text(
                    text = turn.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun MicPermissionBanner(
    onGrantMic: () -> Unit,
    onTypeInstead: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.mic_permission_needed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = onGrantMic,
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("Enable Mic")
                }
                TextButton(
                    onClick = onTypeInstead,
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("Type Command")
                }
            }
        }
    }
}

@Composable
private fun SessionErrorBanner(
    message: String,
    onRetry: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier
                    .height(48.dp)
                    .testTag("retry_session_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.action_retry))
            }
        }
    }
}

@Composable
private fun AssistantBottomDock(
    uiState: JarvisUiState,
    showTextComposer: Boolean,
    draftText: String,
    onDraftChange: (String) -> Unit,
    onToggleTextComposer: () -> Unit,
    onSendDraft: () -> Unit,
    onToggleMute: () -> Unit,
    onEndSession: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        shadowElevation = 10.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            AnimatedVisibility(visible = showTextComposer) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = onDraftChange,
                        placeholder = { Text("Type a command for ${uiState.selectedVoice.label}…") },
                        maxLines = 3,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("typed_answer_input")
                    )
                    IconButton(
                        onClick = onSendDraft,
                        enabled = draftText.isNotBlank(),
                        modifier = Modifier.testTag("send_typed_answer_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = stringResource(R.string.cd_send_text),
                            tint = if (draftText.isNotBlank()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                IconButton(
                    onClick = onToggleTextComposer,
                    modifier = Modifier.testTag("toggle_text_input_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Keyboard,
                        contentDescription = stringResource(R.string.cd_type_toggle),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Button(
                    onClick = onToggleMute,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (uiState.isMuted) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        contentColor = if (uiState.isMuted) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onPrimary
                        }
                    ),
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier
                        .size(60.dp)
                        .testTag("mic_toggle_button")
                ) {
                    Icon(
                        imageVector = if (uiState.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                        contentDescription = stringResource(R.string.cd_mic_toggle),
                        modifier = Modifier.size(26.dp)
                    )
                }

                FilledTonalButton(
                    onClick = onEndSession,
                    shape = CircleShape,
                    contentPadding = PaddingValues(0.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier
                        .size(52.dp)
                        .testTag("end_voice_dock_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CallEnd,
                        contentDescription = stringResource(R.string.cd_end_session),
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

private fun formatClock(seconds: Int): String {
    val mins = seconds / 60
    val secs = seconds % 60
    return "%02d:%02d".format(mins, secs)
}
