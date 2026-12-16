package com.example.runtime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.ai.ApiKeyManager
import com.example.ai.ApiKeySource
import com.example.ai.GeminiToolCall
import com.example.ai.GeminiToolResponse
import com.example.ai.JarvisAiRepository
import com.example.ai.LiveAssistantEvent
import com.example.ai.LiveAssistantSession
import com.example.audio.LiveAudioEngine
import com.example.model.AssistantVoice
import com.example.model.CapabilityStatus
import com.example.model.Speaker
import com.example.model.ToolActionLog
import com.example.model.TranscriptTurn
import com.example.model.VoiceSessionState
import com.example.service.JarvisAccessibilityService
import com.example.tools.PhoneActionExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val TAG = "JarvisRuntime"

data class JarvisUiState(
    val selectedVoice: AssistantVoice = AssistantVoice.CHARON,
    val isConsoleActive: Boolean = false,
    val isOverlayRunning: Boolean = false,
    val capabilities: CapabilityStatus = CapabilityStatus(),
    val micPermissionDeniedNotice: Boolean = false,
    val apiKeySource: ApiKeySource = ApiKeySource.NONE,
    val savedApiKey: String = "",
    val hasConfiguredApiKey: Boolean = false,
    val showApiKeyDialog: Boolean = false,
    val apiKeyPromptReason: String? = null,
    val sessionState: VoiceSessionState = VoiceSessionState.Idle,
    val isMuted: Boolean = false,
    val micLevel: Float = 0f,
    val transcriptTurns: List<TranscriptTurn> = emptyList(),
    val actionLogs: List<ToolActionLog> = emptyList(),
    val sessionTimerSeconds: Int = 0
)

class JarvisRuntime private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val repository = JarvisAiRepository()
    private val audioEngine = LiveAudioEngine()
    private val apiKeyManager = ApiKeyManager(appContext)
    private val toolExecutor = PhoneActionExecutor(appContext)

    private val _uiState = MutableStateFlow(
        JarvisUiState(
            apiKeySource = apiKeyManager.getKeySource(),
            savedApiKey = apiKeyManager.getSavedKey(),
            hasConfiguredApiKey = apiKeyManager.getActiveKey().isNotBlank()
        )
    )
    val uiState: StateFlow<JarvisUiState> = _uiState.asStateFlow()

    private var liveSession: LiveAssistantSession? = null
    private var connectJob: Job? = null
    private var receiveJob: Job? = null
    private var playbackJob: Job? = null
    private var timerJob: Job? = null
    private var audioOutputChannel: Channel<ByteArray>? = null

    private val currentAssistantTurnBuffer = StringBuilder()
    private val currentUserTurnBuffer = StringBuilder()

    init {
        scope.launch {
            JarvisAccessibilityService.isConnected.collect { connected ->
                _uiState.update { state ->
                    state.copy(capabilities = state.capabilities.copy(hasAccessibility = connected))
                }
            }
        }
        refreshCapabilities()
    }

    fun refreshCapabilities() {
        val hasMic = hasPerm(Manifest.permission.RECORD_AUDIO)
        val hasPhone = hasPerm(Manifest.permission.CALL_PHONE)
        val hasSms = hasPerm(Manifest.permission.SEND_SMS)
        val hasContacts = hasPerm(Manifest.permission.READ_CONTACTS)
        val hasBluetooth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasPerm(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            true
        }
        val hasNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPerm(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
        val hasOverlay = Settings.canDrawOverlays(appContext)
        val hasWriteSettings = Settings.System.canWrite(appContext)
        val hasAccessibility = JarvisAccessibilityService.instance != null ||
            JarvisAccessibilityService.isConnected.value

        _uiState.update {
            it.copy(
                capabilities = CapabilityStatus(
                    hasMic = hasMic,
                    hasPhone = hasPhone,
                    hasSms = hasSms,
                    hasContacts = hasContacts,
                    hasBluetooth = hasBluetooth,
                    hasNotifications = hasNotifications,
                    hasOverlay = hasOverlay,
                    hasWriteSettings = hasWriteSettings,
                    hasAccessibility = hasAccessibility
                ),
                apiKeySource = apiKeyManager.getKeySource(),
                savedApiKey = apiKeyManager.getSavedKey(),
                hasConfiguredApiKey = apiKeyManager.getActiveKey().isNotBlank()
            )
        }
    }

    private fun hasPerm(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(appContext, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun selectVoice(voice: AssistantVoice) {
        _uiState.update { it.copy(selectedVoice = voice) }
    }

    fun setOverlayRunning(running: Boolean) {
        _uiState.update { it.copy(isOverlayRunning = running) }
    }

    fun openApiKeyDialog(reason: String? = null) {
        _uiState.update {
            it.copy(
                showApiKeyDialog = true,
                apiKeyPromptReason = reason,
                savedApiKey = apiKeyManager.getSavedKey(),
                apiKeySource = apiKeyManager.getKeySource(),
                hasConfiguredApiKey = apiKeyManager.getActiveKey().isNotBlank()
            )
        }
    }

    fun dismissApiKeyDialog() {
        _uiState.update { it.copy(showApiKeyDialog = false, apiKeyPromptReason = null) }
    }

    fun saveApiKey(key: String) {
        apiKeyManager.saveKey(key)
        refreshApiKeyState(closeDialog = true)
    }

    fun clearApiKey() {
        apiKeyManager.clearSavedKey()
        refreshApiKeyState(closeDialog = false)
    }

    private fun refreshApiKeyState(closeDialog: Boolean) {
        val activeKey = apiKeyManager.getActiveKey()
        _uiState.update {
            it.copy(
                apiKeySource = apiKeyManager.getKeySource(),
                savedApiKey = apiKeyManager.getSavedKey(),
                hasConfiguredApiKey = activeKey.isNotBlank(),
                showApiKeyDialog = if (closeDialog) false else it.showApiKeyDialog,
                apiKeyPromptReason = if (closeDialog) null else it.apiKeyPromptReason
            )
        }
    }

    fun startVoiceSession(
        micGranted: Boolean,
        openConsole: Boolean = true,
        initialPrompt: String? = null
    ) {
        val apiKey = apiKeyManager.getActiveKey()
        if (apiKey.isBlank()) {
            if (_uiState.value.isConsoleActive) {
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Error(
                            "Missing Gemini API key. Return home and enter your API key in Settings."
                        )
                    )
                }
            } else {
                openApiKeyDialog(
                    reason = "Add a Gemini API key to start talking with ${_uiState.value.selectedVoice.label}."
                )
            }
            return
        }

        val voice = _uiState.value.selectedVoice
        cleanupLiveResources()
        refreshCapabilities()

        currentAssistantTurnBuffer.clear()
        currentUserTurnBuffer.clear()

        _uiState.update {
            it.copy(
                isConsoleActive = openConsole || it.isConsoleActive,
                micPermissionDeniedNotice = !micGranted,
                sessionState = VoiceSessionState.Connecting,
                isMuted = !micGranted,
                micLevel = 0f,
                transcriptTurns = emptyList(),
                sessionTimerSeconds = 0
            )
        }

        audioEngine.isMuted = !micGranted
        audioEngine.startPlayback()

        val channel = Channel<ByteArray>(Channel.UNLIMITED)
        audioOutputChannel = channel

        playbackJob = scope.launch(Dispatchers.IO) {
            for (chunk in channel) {
                audioEngine.playPcmChunk(chunk)
            }
        }

        timerJob = scope.launch {
            while (isActive) {
                delay(1000L)
                val current = _uiState.value
                if (current.sessionState !is VoiceSessionState.Idle &&
                    current.sessionState !is VoiceSessionState.Connecting &&
                    current.sessionState !is VoiceSessionState.Error
                ) {
                    _uiState.update { it.copy(sessionTimerSeconds = it.sessionTimerSeconds + 1) }
                }
            }
        }

        connectJob = scope.launch {
            try {
                val session = repository.connectLiveSession(
                    apiKey = apiKey,
                    voice = voice
                )
                liveSession = session

                receiveJob = launch(Dispatchers.IO) {
                    try {
                        repository.collectLiveEvents(session) { event ->
                            handleLiveEvent(session, event)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Live receive stream ended with error", e)
                        _uiState.update {
                            if (it.sessionState !is VoiceSessionState.Idle) {
                                it.copy(
                                    sessionState = VoiceSessionState.Error(
                                        e.localizedMessage ?: "Voice connection interrupted. Tap Retry to reconnect."
                                    )
                                )
                            } else it
                        }
                    }
                }

                if (micGranted) {
                    startMicCapture(session)
                }

                val greetingPrompt = initialPrompt?.takeIf { it.isNotBlank() }
                    ?: "Hi ${voice.label}, I'm ready. Briefly greet me and let me know you're listening."
                _uiState.update { it.copy(sessionState = VoiceSessionState.Speaking) }
                launch(Dispatchers.IO) {
                    runCatching {
                        repository.sendTextPrompt(session = session, text = greetingPrompt)
                    }.onFailure { e ->
                        Log.e(TAG, "Failed to send greeting prompt", e)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start Gemini Live session", e)
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Error(
                            e.localizedMessage ?: "Could not connect to Gemini Live API."
                        )
                    )
                }
            }
        }
    }

    fun toggleFromFloatingOrb(): Boolean {
        val state = _uiState.value
        val isActive = liveSession != null ||
            state.sessionState is VoiceSessionState.Connecting ||
            state.sessionState is VoiceSessionState.Listening ||
            state.sessionState is VoiceSessionState.Speaking ||
            state.sessionState is VoiceSessionState.Thinking ||
            state.sessionState is VoiceSessionState.ExecutingTool

        return if (!isActive) {
            if (apiKeyManager.getActiveKey().isBlank()) {
                false
            } else {
                val micGranted = hasPerm(Manifest.permission.RECORD_AUDIO)
                startVoiceSession(micGranted = micGranted, openConsole = false)
                true
            }
        } else {
            toggleMute()
            true
        }
    }

    fun enableMicrophoneMidSession() {
        val session = liveSession ?: return
        refreshCapabilities()
        _uiState.update {
            it.copy(
                micPermissionDeniedNotice = false,
                isMuted = false
            )
        }
        audioEngine.isMuted = false
        startMicCapture(session)
    }

    private fun startMicCapture(session: LiveAssistantSession) {
        audioEngine.startCapture(
            scope = scope,
            onAudioChunk = { chunk ->
                runCatching {
                    repository.sendRealtimeAudio(session, chunk)
                }.onFailure {
                    Log.w(TAG, "Failed to stream mic audio chunk", it)
                }
            },
            onAudioLevel = { level, _ ->
                _uiState.update { current ->
                    current.copy(micLevel = level)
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

    private fun handleLiveEvent(session: LiveAssistantSession, event: LiveAssistantEvent) {
        when (event) {
            is LiveAssistantEvent.AudioOutput -> {
                audioOutputChannel?.trySend(event.pcmBytes)
                _uiState.update {
                    if (it.sessionState !is VoiceSessionState.Speaking &&
                        it.sessionState !is VoiceSessionState.ExecutingTool
                    ) {
                        it.copy(sessionState = VoiceSessionState.Speaking)
                    } else it
                }
            }

            is LiveAssistantEvent.Interrupted -> {
                drainAudioOutputChannel()
                audioEngine.clearPlaybackBuffer()
                finalizeStreamingTurns()
                _uiState.update { it.copy(sessionState = VoiceSessionState.Listening) }
            }

            is LiveAssistantEvent.UserTranscriptDelta -> {
                if (currentAssistantTurnBuffer.isNotEmpty()) {
                    finalizeAssistantTurn()
                }
                currentUserTurnBuffer.append(event.text)
                val userText = currentUserTurnBuffer.toString().trim()
                _uiState.update { state ->
                    state.copy(
                        transcriptTurns = upsertStreamingTurn(
                            turns = state.transcriptTurns,
                            speaker = Speaker.USER,
                            text = userText
                        )
                    )
                }
            }

            is LiveAssistantEvent.AssistantTranscriptDelta -> {
                if (currentUserTurnBuffer.isNotEmpty()) {
                    finalizeUserTurn()
                }
                currentAssistantTurnBuffer.append(event.text)
                val replyText = currentAssistantTurnBuffer.toString().trim()
                _uiState.update { state ->
                    state.copy(
                        transcriptTurns = upsertStreamingTurn(
                            turns = state.transcriptTurns,
                            speaker = Speaker.ASSISTANT,
                            text = replyText
                        ),
                        sessionState = VoiceSessionState.Speaking
                    )
                }
            }

            is LiveAssistantEvent.AssistantTextDelta -> {
                if (currentAssistantTurnBuffer.isEmpty()) {
                    currentAssistantTurnBuffer.append(event.text)
                    val replyText = currentAssistantTurnBuffer.toString().trim()
                    _uiState.update { state ->
                        state.copy(
                            transcriptTurns = upsertStreamingTurn(
                                turns = state.transcriptTurns,
                                speaker = Speaker.ASSISTANT,
                                text = replyText
                            )
                        )
                    }
                }
            }

            is LiveAssistantEvent.ToolCallRequested -> {
                finalizeStreamingTurns()
                scope.launch {
                    executeToolCalls(session, event.calls)
                }
            }

            is LiveAssistantEvent.ToolCallCancelled -> {
                Log.i(TAG, "Tool call cancelled by server: ${event.ids}")
            }

            is LiveAssistantEvent.TurnComplete -> {
                finalizeStreamingTurns()
                _uiState.update { state ->
                    if (state.sessionState !is VoiceSessionState.Idle &&
                        state.sessionState !is VoiceSessionState.Error
                    ) {
                        state.copy(sessionState = VoiceSessionState.Listening)
                    } else state
                }
            }

            is LiveAssistantEvent.SessionGoingAway -> {
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Error(
                            "Live session reached the 10-minute window. Tap Retry to reconnect."
                        )
                    )
                }
            }
        }
    }

    private suspend fun executeToolCalls(
        session: LiveAssistantSession,
        calls: List<GeminiToolCall>
    ) {
        val responses = mutableListOf<GeminiToolResponse>()
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

        for (call in calls) {
            _uiState.update {
                it.copy(sessionState = VoiceSessionState.ExecutingTool(friendlyToolLabel(call.name)))
            }
            val result = toolExecutor.execute(call.name, call.args)
            val logEntry = ToolActionLog(
                id = UUID.randomUUID().toString(),
                toolName = friendlyToolLabel(call.name),
                summary = result.summary,
                success = result.success,
                timestampLabel = timeFmt.format(Date())
            )
            _uiState.update { state ->
                state.copy(actionLogs = (listOf(logEntry) + state.actionLogs).take(30))
            }
            responses.add(
                GeminiToolResponse(
                    id = call.id,
                    name = call.name,
                    response = result.responsePayload
                )
            )
        }

        refreshCapabilities()
        withContext(Dispatchers.IO) {
            runCatching {
                repository.sendToolResponses(session, responses)
            }.onFailure { e ->
                Log.e(TAG, "Failed to send tool responses", e)
            }
        }
        _uiState.update { state ->
            if (state.sessionState is VoiceSessionState.ExecutingTool) {
                state.copy(sessionState = VoiceSessionState.Thinking)
            } else state
        }
    }

    private fun friendlyToolLabel(name: String): String = when (name) {
        "open_app" -> "Open App"
        "make_phone_call" -> "Phone Call"
        "send_message" -> "Send Message"
        "control_device_setting" -> "Device Setting"
        "search_web" -> "Web Search"
        "tap_screen" -> "Tap Screen"
        "scroll_screen" -> "Scroll Screen"
        "system_navigation" -> "Navigation"
        "read_screen_elements" -> "Read Screen"
        else -> name
    }

    private fun drainAudioOutputChannel() {
        val channel = audioOutputChannel ?: return
        while (true) {
            if (channel.tryReceive().isFailure) break
        }
    }

    private fun finalizeStreamingTurns() {
        finalizeUserTurn()
        finalizeAssistantTurn()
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

    private fun finalizeAssistantTurn() {
        if (currentAssistantTurnBuffer.isEmpty()) return
        currentAssistantTurnBuffer.clear()
        _uiState.update { state ->
            state.copy(
                transcriptTurns = state.transcriptTurns.map {
                    if (it.speaker == Speaker.ASSISTANT && it.isStreaming) it.copy(isStreaming = false) else it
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
        _uiState.update {
            it.copy(
                isMuted = newMuted,
                micLevel = if (newMuted) 0f else it.micLevel
            )
        }
    }

    fun sendTypedCommand(text: String) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return
        val session = liveSession ?: return

        _uiState.update { state ->
            val turn = TranscriptTurn(
                id = UUID.randomUUID().toString(),
                speaker = Speaker.USER,
                text = trimmed,
                isStreaming = false
            )
            state.copy(
                transcriptTurns = state.transcriptTurns + turn,
                sessionState = VoiceSessionState.Thinking
            )
        }

        scope.launch(Dispatchers.IO) {
            runCatching {
                repository.sendTextPrompt(session, trimmed)
            }.onFailure { e ->
                Log.e(TAG, "Failed to send typed command", e)
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Error(
                            e.localizedMessage ?: "Failed to send command."
                        )
                    )
                }
            }
        }
    }

    fun openConsole() {
        _uiState.update { it.copy(isConsoleActive = true) }
    }

    fun endVoiceSession(closeConsole: Boolean = true) {
        cleanupLiveResources()
        _uiState.update {
            it.copy(
                isConsoleActive = if (closeConsole) false else it.isConsoleActive,
                sessionState = VoiceSessionState.Idle,
                micLevel = 0f
            )
        }
    }

    private fun cleanupLiveResources() {
        connectJob?.cancel()
        connectJob = null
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
            runCatching { sessionToClose.close() }
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: JarvisRuntime? = null

        fun getInstance(context: Context): JarvisRuntime {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: JarvisRuntime(context).also { INSTANCE = it }
            }
        }
    }
}
