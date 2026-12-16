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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.Speaker
import com.example.model.TranscriptTurn
import com.example.model.VoiceSessionState
import com.example.ui.CoachUiState
import com.example.ui.components.PacingClarityNotesSheet

@Composable
fun LiveStudioScreen(
    uiState: CoachUiState,
    onToggleMute: () -> Unit,
    onEnableMicMidSession: () -> Unit,
    onSendTypedAnswer: (String) -> Unit,
    onRequestNotes: () -> Unit,
    onDismissNotes: () -> Unit,
    onNextQuestion: () -> Unit,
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
            StudioBottomDock(
                uiState = uiState,
                showTextComposer = showTextComposer,
                draftText = draftText,
                onDraftChange = { draftText = it },
                onToggleTextComposer = { showTextComposer = !showTextComposer },
                onSendDraft = {
                    onSendTypedAnswer(draftText)
                    draftText = ""
                },
                onToggleMute = {
                    if (!uiState.hasMicPermission) {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        onToggleMute()
                    }
                },
                onRequestNotes = onRequestNotes,
                onNextQuestion = onNextQuestion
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
                StudioTopBar(
                    roleTitle = uiState.selectedRole.title,
                    styleLabel = uiState.selectedStyle.label,
                    timerSeconds = uiState.sessionTimerSeconds,
                    estimatedWpm = uiState.estimatedWpm,
                    speakingSeconds = uiState.speakingSeconds,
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

                VoicePresenceStage(
                    sessionState = uiState.sessionState,
                    isMuted = uiState.isMuted,
                    micLevel = uiState.micLevel,
                    coachName = uiState.selectedVoice.label
                )

                ActiveQuestionCard(question = uiState.activeQuestion)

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
                                    .padding(vertical = 20.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Live transcript appears here as you and ${uiState.selectedVoice.label} talk.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        items(uiState.transcriptTurns, key = { it.id }) { turn ->
                            TranscriptBubble(
                                turn = turn,
                                coachName = uiState.selectedVoice.label
                            )
                        }
                    }
                }
            }
        }
    }

    if (uiState.showNotesSheet) {
        PacingClarityNotesSheet(
            notesUiState = uiState.notesUiState,
            onDismiss = onDismissNotes,
            onRetry = onRequestNotes,
            onNextQuestion = {
                onDismissNotes()
                onNextQuestion()
            }
        )
    }
}

@Composable
private fun StudioTopBar(
    roleTitle: String,
    styleLabel: String,
    timerSeconds: Int,
    estimatedWpm: Int,
    speakingSeconds: Int,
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
                text = roleTitle,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = styleLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(50.dp)
        ) {
            val paceText = if (estimatedWpm > 0 && speakingSeconds >= 2) {
                "${formatClock(timerSeconds)} • $estimatedWpm WPM"
            } else {
                formatClock(timerSeconds)
            }
            Text(
                text = paceText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
            )
        }
    }
}

@Composable
private fun VoicePresenceStage(
    sessionState: VoiceSessionState,
    isMuted: Boolean,
    micLevel: Float,
    coachName: String
) {
    val infiniteTransition = rememberInfiniteTransition(label = "voice_pulse")
    val ambientPulse by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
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
    val mutedColor = MaterialTheme.colorScheme.outline

    val orbColor = when {
        sessionState is VoiceSessionState.Error -> MaterialTheme.colorScheme.error
        sessionState is VoiceSessionState.CoachSpeaking -> secondaryColor
        isMuted -> mutedColor
        else -> primaryColor
    }

    val statusText = when {
        sessionState is VoiceSessionState.Connecting -> stringResource(R.string.studio_status_connecting)
        sessionState is VoiceSessionState.CoachSpeaking -> "$coachName is speaking…"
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
            modifier = Modifier.size(116.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val baseRadius = size.minDimension * 0.28f
                val activeBoost = when (sessionState) {
                    is VoiceSessionState.CoachSpeaking -> ambientPulse * 18.dp.toPx()
                    is VoiceSessionState.Listening -> if (isMuted) 0f else (smoothMic * 24.dp.toPx() + ambientPulse * 6.dp.toPx())
                    is VoiceSessionState.Connecting, is VoiceSessionState.Thinking -> ambientPulse * 10.dp.toPx()
                    else -> 0f
                }
                drawCircle(
                    color = orbColor.copy(alpha = 0.14f),
                    radius = baseRadius + activeBoost + 10.dp.toPx()
                )
                drawCircle(
                    color = orbColor.copy(alpha = 0.26f),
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
                    sessionState is VoiceSessionState.CoachSpeaking -> Icons.Rounded.GraphicEq
                    isMuted -> Icons.Rounded.MicOff
                    else -> Icons.Rounded.Mic
                },
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(28.dp)
            )
        }

        Surface(
            color = orbColor.copy(alpha = 0.12f),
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
private fun ActiveQuestionCard(question: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.38f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "CURRENT PROMPT",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = question.ifBlank { "Listen for your first question…" },
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun TranscriptBubble(
    turn: TranscriptTurn,
    coachName: String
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
                    text = if (isUser) "You" else "Coach $coachName",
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
                    Text("Type Answer")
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
private fun StudioBottomDock(
    uiState: CoachUiState,
    showTextComposer: Boolean,
    draftText: String,
    onDraftChange: (String) -> Unit,
    onToggleTextComposer: () -> Unit,
    onSendDraft: () -> Unit,
    onToggleMute: () -> Unit,
    onRequestNotes: () -> Unit,
    onNextQuestion: () -> Unit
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
                        placeholder = { Text("Type an answer or ask the coach…") },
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
                horizontalArrangement = Arrangement.spacedBy(10.dp)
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
                        .size(56.dp)
                        .testTag("mic_toggle_button")
                ) {
                    Icon(
                        imageVector = if (uiState.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                        contentDescription = stringResource(R.string.cd_mic_toggle),
                        modifier = Modifier.size(24.dp)
                    )
                }

                Button(
                    onClick = onRequestNotes,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary,
                        contentColor = MaterialTheme.colorScheme.onSecondary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .testTag("get_notes_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Pacing & Clarity",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                FilledTonalButton(
                    onClick = onNextQuestion,
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .height(52.dp)
                        .testTag("next_question_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = stringResource(R.string.action_next_question),
                        modifier = Modifier.size(20.dp)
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
