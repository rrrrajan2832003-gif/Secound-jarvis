package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.CoachAiRepository
import com.example.ai.LiveCoachEvent
import com.example.audio.LiveAudioEngine
import com.example.model.CoachVoice
import com.example.model.InterviewRole
import com.example.model.NotesUiState
import com.example.model.PacingMetrics
import com.example.model.PracticeNoteEntry
import com.example.model.PracticeStyle
import com.example.model.PresetRoles
import com.example.model.RoleCategory
import com.example.model.Speaker
import com.example.model.TranscriptTurn
import com.example.model.VoiceSessionState
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

private const val TAG = "CoachViewModel"

data class CoachUiState(
    val roles: List<InterviewRole> = PresetRoles.defaults,
    val selectedRole: InterviewRole = PresetRoles.defaults.first(),
    val selectedStyle: PracticeStyle = PracticeStyle.WARM_UP,
    val selectedVoice: CoachVoice = CoachVoice.SULAFAT,
    val isStudioActive: Boolean = false,
    val hasMicPermission: Boolean = false,
    val micPermissionDeniedNotice: Boolean = false,
    val showCustomRoleDialog: Boolean = false,
    val sessionState: VoiceSessionState = VoiceSessionState.Idle,
    val isMuted: Boolean = false,
    val micLevel: Float = 0f,
    val activeQuestion: String = "",
    val transcriptTurns: List<TranscriptTurn> = emptyList(),
    val currentUserAnswer: String = "",
    val speakingSeconds: Int = 0,
    val wordCount: Int = 0,
    val estimatedWpm: Int = 0,
    val paceBand: String = "Ready",
    val notesUiState: NotesUiState = NotesUiState.Idle,
    val showNotesSheet: Boolean = false,
    val sessionHistory: List<PracticeNoteEntry> = emptyList(),
    val inspectedHistoryEntry: PracticeNoteEntry? = null,
    val sessionTimerSeconds: Int = 0
)

@OptIn(PublicPreviewAPI::class)
class CoachViewModel(
    private val repository: CoachAiRepository = CoachAiRepository(),
    private val audioEngine: LiveAudioEngine = LiveAudioEngine()
) : ViewModel() {

    private val _uiState = MutableStateFlow(CoachUiState())
    val uiState: StateFlow<CoachUiState> = _uiState.asStateFlow()

    private var liveSession: LiveSession? = null
    private var receiveJob: Job? = null
    private var playbackJob: Job? = null
    private var timerJob: Job? = null
    private var audioOutputChannel: Channel<ByteArray>? = null

    @Volatile
    private var activeSpeechMillis: Long = 0L

    @Volatile
    private var lastSpeechTickMs: Long = 0L

    private val currentCoachTurnBuffer = StringBuilder()
    private val currentUserTurnBuffer = StringBuilder()

    fun selectRole(role: InterviewRole) {
        _uiState.update { it.copy(selectedRole = role) }
    }

    fun openCustomRoleDialog() {
        _uiState.update { it.copy(showCustomRoleDialog = true) }
    }

    fun dismissCustomRoleDialog() {
        _uiState.update { it.copy(showCustomRoleDialog = false) }
    }

    fun addCustomRole(title: String, focus: String) {
        val trimmedTitle = title.trim()
        if (trimmedTitle.isBlank()) return
        val focusText = focus.trim().ifBlank { "Role clarity, judgment, and communication" }
        val customRole = InterviewRole(
            id = "custom_${UUID.randomUUID().toString().take(6)}",
            title = trimmedTitle,
            tagline = focusText,
            focusAreas = focusText,
            category = RoleCategory.CUSTOM,
            isCustom = true
        )
        _uiState.update { state ->
            val updated = listOf(customRole) + state.roles.filterNot { it.title.equals(trimmedTitle, ignoreCase = true) }
            state.copy(
                roles = updated,
                selectedRole = customRole,
                showCustomRoleDialog = false
            )
        }
    }

    fun selectStyle(style: PracticeStyle) {
        _uiState.update { it.copy(selectedStyle = style) }
    }

    fun selectVoice(voice: CoachVoice) {
        _uiState.update { it.copy(selectedVoice = voice) }
    }

    fun onMicPermissionResult(granted: Boolean) {
        _uiState.update {
            it.copy(
                hasMicPermission = granted,
                micPermissionDeniedNotice = !granted
            )
        }
    }

    fun startPracticeSession(micGranted: Boolean) {
        val state = _uiState.value
        cleanupLiveResources()

        currentCoachTurnBuffer.clear()
        currentUserTurnBuffer.clear()
        activeSpeechMillis = 0L
        lastSpeechTickMs = 0L

        _uiState.update {
            it.copy(
                isStudioActive = true,
                hasMicPermission = micGranted,
                micPermissionDeniedNotice = !micGranted,
                sessionState = VoiceSessionState.Connecting,
                isMuted = !micGranted,
                micLevel = 0f,
                activeQuestion = "Getting your ${state.selectedRole.title} warm-up ready…",
                transcriptTurns = emptyList(),
                currentUserAnswer = "",
                speakingSeconds = 0,
                wordCount = 0,
                estimatedWpm = 0,
                paceBand = "Ready",
                notesUiState = NotesUiState.Idle,
                showNotesSheet = false,
                sessionTimerSeconds = 0
            )
        }

        audioEngine.isMuted = !micGranted
        audioEngine.startPlayback()

        val channel = Channel<ByteArray>(Channel.UNLIMITED)
        audioOutputChannel = channel

        playbackJob = viewModelScope.launch(Dispatchers.IO) {
            for (chunk in channel) {
                audioEngine.playPcmChunk(chunk)
            }
        }

        timerJob = viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                val current = _uiState.value
                if (current.isStudioActive &&
                    current.sessionState !is VoiceSessionState.Connecting &&
                    current.sessionState !is VoiceSessionState.Error
                ) {
                    _uiState.update { it.copy(sessionTimerSeconds = it.sessionTimerSeconds + 1) }
                }
            }
        }

        viewModelScope.launch {
            try {
                val session = repository.connectLiveSession(
                    role = state.selectedRole,
                    style = state.selectedStyle,
                    voice = state.selectedVoice
                )
                liveSession = session

                receiveJob = launch(Dispatchers.IO) {
                    try {
                        repository.collectLiveEvents(session) { event ->
                            handleLiveEvent(event)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Live receive stream ended with error", e)
                        _uiState.update {
                            if (it.isStudioActive) {
                                it.copy(
                                    sessionState = VoiceSessionState.Error(
                                        e.localizedMessage ?: "Voice connection interrupted. Tap retry to reconnect."
                                    )
                                )
                            } else it
                        }
                    }
                }

                if (micGranted) {
                    startMicCapture(session)
                }

                _uiState.update { it.copy(sessionState = VoiceSessionState.CoachSpeaking) }
                repository.sendTextPrompt(
                    session = session,
                    text = "Hi! Please warmly welcome me to this ${state.selectedRole.title} (${state.selectedStyle.label}) practice and ask your first interview question."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start Gemini Live session", e)
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Error(
                            e.localizedMessage ?: "Could not connect to live voice coach."
                        )
                    )
                }
            }
        }
    }

    fun enableMicrophoneMidSession() {
        val session = liveSession ?: return
        _uiState.update {
            it.copy(
                hasMicPermission = true,
                micPermissionDeniedNotice = false,
                isMuted = false
            )
        }
        audioEngine.isMuted = false
        startMicCapture(session)
    }

    private fun startMicCapture(session: LiveSession) {
        audioEngine.startCapture(
            scope = viewModelScope,
            onAudioChunk = { chunk ->
                runCatching {
                    repository.sendRealtimeAudio(session, chunk)
                }.onFailure {
                    Log.w(TAG, "Failed to stream mic audio chunk", it)
                }
            },
            onAudioLevel = { level, isSpeechActive ->
                val now = System.currentTimeMillis()
                if (isSpeechActive) {
                    val delta = if (lastSpeechTickMs == 0L) 64L else (now - lastSpeechTickMs).coerceIn(0L, 250L)
                    activeSpeechMillis += delta
                    lastSpeechTickMs = now
                } else {
                    lastSpeechTickMs = 0L
                }

                val secs = (activeSpeechMillis / 1000L).toInt()
                _uiState.update { current ->
                    val words = current.wordCount
                    val wpm = computeWpm(words, secs)
                    current.copy(
                        micLevel = level,
                        speakingSeconds = secs,
                        estimatedWpm = wpm,
                        paceBand = classifyPace(wpm, secs)
                    )
                }
            },
            onCaptureError = { errorMsg ->
                _uiState.update {
                    it.copy(
                        isMuted = true,
                        sessionState = VoiceSessionState.Error(errorMsg)
                    )
                }
            }
        )
    }

    private fun handleLiveEvent(event: LiveCoachEvent) {
        when (event) {
            is LiveCoachEvent.AudioOutput -> {
                audioOutputChannel?.trySend(event.pcmBytes)
                _uiState.update {
                    if (it.sessionState !is VoiceSessionState.CoachSpeaking) {
                        it.copy(sessionState = VoiceSessionState.CoachSpeaking)
                    } else it
                }
            }

            is LiveCoachEvent.Interrupted -> {
                drainAudioOutputChannel()
                audioEngine.clearPlaybackBuffer()
                finalizeStreamingTurns()
                _uiState.update { it.copy(sessionState = VoiceSessionState.Listening) }
            }

            is LiveCoachEvent.UserTranscriptDelta -> {
                if (currentCoachTurnBuffer.isNotEmpty()) {
                    finalizeCoachTurn()
                }
                currentUserTurnBuffer.append(event.text)
                val userText = currentUserTurnBuffer.toString().trim()
                val words = countWords(userText)
                val secs = (activeSpeechMillis / 1000L).toInt().coerceAtLeast(1)
                val wpm = computeWpm(words, secs)
                _uiState.update { state ->
                    val updatedTurns = upsertStreamingTurn(
                        turns = state.transcriptTurns,
                        speaker = Speaker.USER,
                        text = userText
                    )
                    state.copy(
                        transcriptTurns = updatedTurns,
                        currentUserAnswer = userText,
                        wordCount = words,
                        estimatedWpm = wpm,
                        paceBand = classifyPace(wpm, secs)
                    )
                }
            }

            is LiveCoachEvent.CoachTranscriptDelta -> {
                if (currentUserTurnBuffer.isNotEmpty()) {
                    finalizeUserTurn()
                }
                currentCoachTurnBuffer.append(event.text)
                val coachText = currentCoachTurnBuffer.toString().trim()
                _uiState.update { state ->
                    val updatedTurns = upsertStreamingTurn(
                        turns = state.transcriptTurns,
                        speaker = Speaker.COACH,
                        text = coachText
                    )
                    val detectedQuestion = extractQuestionPrompt(coachText)
                    state.copy(
                        transcriptTurns = updatedTurns,
                        activeQuestion = detectedQuestion ?: state.activeQuestion,
                        sessionState = VoiceSessionState.CoachSpeaking
                    )
                }
            }

            is LiveCoachEvent.CoachTextDelta -> {
                // Fallback if model emits text alongside audio
                if (currentCoachTurnBuffer.isEmpty()) {
                    currentCoachTurnBuffer.append(event.text)
                    val coachText = currentCoachTurnBuffer.toString().trim()
                    _uiState.update { state ->
                        state.copy(
                            transcriptTurns = upsertStreamingTurn(
                                turns = state.transcriptTurns,
                                speaker = Speaker.COACH,
                                text = coachText
                            ),
                            activeQuestion = extractQuestionPrompt(coachText) ?: state.activeQuestion
                        )
                    }
                }
            }

            is LiveCoachEvent.TurnComplete -> {
                finalizeStreamingTurns()
                _uiState.update { state ->
                    if (state.isStudioActive && state.sessionState !is VoiceSessionState.Error) {
                        state.copy(sessionState = VoiceSessionState.Listening)
                    } else state
                }
            }

            is LiveCoachEvent.SessionGoingAway -> {
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Error(
                            "Live session reached the 10-minute window. Tap Retry to start a fresh turn."
                        )
                    )
                }
            }
        }
    }

    private fun drainAudioOutputChannel() {
        val channel = audioOutputChannel ?: return
        while (true) {
            if (channel.tryReceive().isFailure) break
        }
    }

    private fun finalizeStreamingTurns() {
        finalizeUserTurn()
        finalizeCoachTurn()
    }

    private fun finalizeUserTurn() {
        if (currentUserTurnBuffer.isEmpty()) return
        currentUserTurnBuffer.clear()
        _uiState.update { state ->
            state.copy(
                transcriptTurns = state.transcriptTurns.map {
                    if (it.speaker == Speaker.USER && it.isStreaming) it.copy(isStreaming = false) else it
                }
            )
        }
    }

    private fun finalizeCoachTurn() {
        if (currentCoachTurnBuffer.isEmpty()) return
        currentCoachTurnBuffer.clear()
        _uiState.update { state ->
            state.copy(
                transcriptTurns = state.transcriptTurns.map {
                    if (it.speaker == Speaker.COACH && it.isStreaming) it.copy(isStreaming = false) else it
                }
            )
        }
    }

    private fun upsertStreamingTurn(
        turns: List<TranscriptTurn>,
        speaker: Speaker,
        text: String
    ): List<TranscriptTurn> {
        val last = turns.lastOrNull()
        return if (last != null && last.speaker == speaker && last.isStreaming) {
            turns.dropLast(1) + last.copy(text = text)
        } else {
            turns + TranscriptTurn(
                id = UUID.randomUUID().toString(),
                speaker = speaker,
                text = text,
                isStreaming = true
            )
        }
    }

    fun toggleMute() {
        val newMuted = !_uiState.value.isMuted
        audioEngine.isMuted = newMuted
        if (newMuted) {
            lastSpeechTickMs = 0L
        }
        _uiState.update {
            it.copy(
                isMuted = newMuted,
                micLevel = if (newMuted) 0f else it.micLevel
            )
        }
    }

    fun sendTypedAnswer(text: String) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return
        val session = liveSession ?: return

        val words = countWords(trimmed)
        val estimatedSecs = (words / 2.2f).roundToInt().coerceAtLeast(3)
        val wpm = computeWpm(words, estimatedSecs)

        _uiState.update { state ->
            val turn = TranscriptTurn(
                id = UUID.randomUUID().toString(),
                speaker = Speaker.USER,
                text = trimmed,
                isStreaming = false
            )
            state.copy(
                transcriptTurns = state.transcriptTurns + turn,
                currentUserAnswer = trimmed,
                wordCount = words,
                speakingSeconds = estimatedSecs,
                estimatedWpm = wpm,
                paceBand = classifyPace(wpm, estimatedSecs),
                sessionState = VoiceSessionState.Thinking
            )
        }

        viewModelScope.launch {
            runCatching {
                repository.sendTextPrompt(session, trimmed)
            }.onFailure { e ->
                Log.e(TAG, "Failed to send typed prompt", e)
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Error(
                            e.localizedMessage ?: "Failed to send response."
                        )
                    )
                }
            }
        }
    }

    fun askNextQuestion() {
        val session = liveSession ?: return
        resetAnswerTelemetry()
        _uiState.update { it.copy(sessionState = VoiceSessionState.Thinking) }

        viewModelScope.launch {
            runCatching {
                repository.sendTextPrompt(
                    session,
                    "Please ask me the next concise interview question for ${_uiState.value.selectedRole.title}."
                )
            }.onFailure { e ->
                Log.e(TAG, "Failed to request next question", e)
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Error(
                            e.localizedMessage ?: "Could not request next question."
                        )
                    )
                }
            }
        }
    }

    fun requestPacingAndClarityNotes() {
        val state = _uiState.value
        val answerToEvaluate = state.currentUserAnswer.ifBlank {
            state.transcriptTurns.lastOrNull { it.speaker == Speaker.USER }?.text.orEmpty()
        }

        if (answerToEvaluate.isBlank()) {
            _uiState.update {
                it.copy(
                    showNotesSheet = true,
                    notesUiState = NotesUiState.Error(
                        "Speak or type a short answer first so Cadence can review your pacing and clarity."
                    )
                )
            }
            return
        }

        val words = countWords(answerToEvaluate)
        val secs = state.speakingSeconds.coerceAtLeast((words / 2.3f).roundToInt()).coerceAtLeast(1)
        val wpm = computeWpm(words, secs)
        val metrics = PacingMetrics(
            speakingSeconds = secs,
            wordCount = words,
            estimatedWpm = wpm,
            paceBand = classifyPace(wpm, secs)
        )

        _uiState.update {
            it.copy(
                showNotesSheet = true,
                notesUiState = NotesUiState.Loading
            )
        }

        viewModelScope.launch {
            try {
                val notes = repository.generatePacingAndClarityNotes(
                    role = state.selectedRole,
                    style = state.selectedStyle,
                    questionAsked = state.activeQuestion,
                    userAnswer = answerToEvaluate,
                    metrics = metrics
                )
                val historyEntry = PracticeNoteEntry(
                    id = UUID.randomUUID().toString(),
                    roleTitle = state.selectedRole.title,
                    styleLabel = state.selectedStyle.label,
                    answerExcerpt = answerToEvaluate.take(120),
                    metrics = metrics,
                    notes = notes
                )
                _uiState.update { current ->
                    current.copy(
                        notesUiState = NotesUiState.Success(notes, metrics),
                        sessionHistory = listOf(historyEntry) + current.sessionHistory
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Pacing and clarity notes timed out", e)
                _uiState.update {
                    it.copy(
                        notesUiState = NotesUiState.Error(
                            "Feedback generation timed out. Please try again."
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to generate pacing and clarity notes", e)
                _uiState.update {
                    it.copy(
                        notesUiState = NotesUiState.Error(
                            e.localizedMessage ?: "Unable to generate notes right now."
                        )
                    )
                }
            }
        }
    }

    fun dismissNotesSheet() {
        _uiState.update { it.copy(showNotesSheet = false) }
    }

    fun inspectHistoryEntry(entry: PracticeNoteEntry) {
        _uiState.update { it.copy(inspectedHistoryEntry = entry) }
    }

    fun dismissHistoryEntry() {
        _uiState.update { it.copy(inspectedHistoryEntry = null) }
    }

    fun endPracticeSession() {
        cleanupLiveResources()
        _uiState.update {
            it.copy(
                isStudioActive = false,
                sessionState = VoiceSessionState.Idle,
                micLevel = 0f,
                showNotesSheet = false
            )
        }
    }

    private fun resetAnswerTelemetry() {
        currentUserTurnBuffer.clear()
        activeSpeechMillis = 0L
        lastSpeechTickMs = 0L
        _uiState.update {
            it.copy(
                currentUserAnswer = "",
                speakingSeconds = 0,
                wordCount = 0,
                estimatedWpm = 0,
                paceBand = "Ready",
                notesUiState = NotesUiState.Idle,
                showNotesSheet = false
            )
        }
    }

    private fun cleanupLiveResources() {
        timerJob?.cancel()
        timerJob = null
        receiveJob?.cancel()
        receiveJob = null
        playbackJob?.cancel()
        playbackJob = null
        audioOutputChannel?.close()
        audioOutputChannel = null
        audioEngine.stopAll()
        val sessionToClose = liveSession
        liveSession = null
        if (sessionToClose != null) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { sessionToClose.close() }
            }
        }
    }

    private fun countWords(text: String): Int {
        if (text.isBlank()) return 0
        return text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
    }

    private fun computeWpm(wordCount: Int, speakingSeconds: Int): Int {
        if (wordCount == 0 || speakingSeconds <= 0) return 0
        return ((wordCount.toFloat() / speakingSeconds.toFloat()) * 60f).roundToInt()
    }

    private fun classifyPace(wpm: Int, speakingSeconds: Int): String {
        if (wpm == 0 || speakingSeconds < 2) return "Listening"
        return when {
            wpm < 105 -> "Measured"
            wpm <= 155 -> "Balanced"
            wpm <= 180 -> "Brisk"
            else -> "Too Fast"
        }
    }

    private fun extractQuestionPrompt(coachText: String): String? {
        if (coachText.isBlank()) return null
        val sentences = coachText.split(Regex("(?<=[?.!])\\s+"))
        val question = sentences.lastOrNull { it.trim().endsWith("?") }?.trim()
        return question ?: coachText.takeIf { it.length > 18 }
    }

    override fun onCleared() {
        super.onCleared()
        cleanupLiveResources()
    }
}
