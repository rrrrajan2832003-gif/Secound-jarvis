package com.example.runtime

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.ai.ApiKeyManager
import com.example.ai.ApiKeySource
import com.example.ai.GeminiToolCall
import com.example.ai.GeminiToolResponse
import com.example.ai.JarvisAiRepository
import com.example.ai.LiveAssistantEvent
import com.example.ai.LiveAssistantSession
import com.example.audio.AudioTelemetry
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
private const val RUNTIME_PREFS = "jarvis_runtime_prefs"
private const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"
private const val KEY_FLOATING_ORB_ENABLED = "floating_orb_enabled"
private const val AUTO_HIDE_BACKGROUND_DELAY_MS = 4500L

data class JarvisUiState(
    val selectedVoice: AssistantVoice = AssistantVoice.CHARON,
    val isConsoleActive: Boolean = false,
    val isServiceRunning: Boolean = false,
    val isWakeWordEnabled: Boolean = false,
    val isFloatingOrbEnabled: Boolean = false,
    val isWakeWordListening: Boolean = false,
    val isAppInForeground: Boolean = true,
    val isBackgroundSession: Boolean = false,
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
    val inputBands: List<Float> = List(24) { 0f },
    val outputLevel: Float = 0f,
    val outputBands: List<Float> = List(24) { 0f },
    val liveUserSubtitle: String = "",
    val liveAssistantSubtitle: String = "",
    val lastActionSummary: String? = null,
    val transcriptTurns: List<TranscriptTurn> = emptyList(),
    val actionLogs: List<ToolActionLog> = emptyList(),
    val sessionTimerSeconds: Int = 0,
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val isNetworkOnline: Boolean = true
) {
    val isVoiceSessionActive: Boolean
        get() = sessionState !is VoiceSessionState.Idle && sessionState !is VoiceSessionState.Error

    val combinedAudioLevel: Float
        get() = maxOf(micLevel, outputLevel)

    val activeBands: List<Float>
        get() = if (sessionState is VoiceSessionState.Speaking && outputLevel > 0.02f) {
            outputBands
        } else {
            inputBands
        }
}

class JarvisRuntime private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val repository = JarvisAiRepository()
    private val audioEngine = LiveAudioEngine(appContext)
    private val apiKeyManager = ApiKeyManager(appContext)
    private val toolExecutor = PhoneActionExecutor(appContext)

    private val _uiState = MutableStateFlow(
        JarvisUiState(
            isWakeWordEnabled = prefs.getBoolean(KEY_WAKE_WORD_ENABLED, false),
            isFloatingOrbEnabled = prefs.getBoolean(KEY_FLOATING_ORB_ENABLED, false),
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
    private var backgroundHideJob: Job? = null
    private var outputDecayJob: Job? = null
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
        scope.launch {
            while (isActive) {
                refreshSystemHealth()
                delay(10_000L)
            }
        }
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
        val hasSpeechRecognizer = runCatching {
            SpeechRecognizer.isRecognitionAvailable(appContext)
        }.getOrDefault(false)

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
                    hasAccessibility = hasAccessibility,
                    hasSpeechRecognizer = hasSpeechRecognizer
                ),
                apiKeySource = apiKeyManager.getKeySource(),
                savedApiKey = apiKeyManager.getSavedKey(),
                hasConfiguredApiKey = apiKeyManager.getActiveKey().isNotBlank()
            )
        }
        refreshSystemHealth()
    }

    fun refreshSystemHealth() {
        val batteryIntent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else 100
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = cm?.activeNetwork
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

        _uiState.update {
            it.copy(
                batteryPercent = pct,
                isCharging = charging,
                isNetworkOnline = online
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

    fun setAppInForeground(inForeground: Boolean) {
        _uiState.update { it.copy(isAppInForeground = inForeground) }
    }

    fun setServiceRunning(running: Boolean) {
        _uiState.update { it.copy(isServiceRunning = running) }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WAKE_WORD_ENABLED, enabled).apply()
        _uiState.update { it.copy(isWakeWordEnabled = enabled) }
    }

    fun setFloatingOrbEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FLOATING_ORB_ENABLED, enabled).apply()
        _uiState.update { it.copy(isFloatingOrbEnabled = enabled) }
    }

    fun setWakeWordListening(listening: Boolean) {
        _uiState.update { it.copy(isWakeWordListening = listening) }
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

    fun wakeFromBackground(inlineCommand: String?) {
        if (apiKeyManager.getActiveKey().isBlank()) return
        val micGranted = hasPerm(Manifest.permission.RECORD_AUDIO)
        startVoiceSession(
            micGranted = micGranted,
            openConsole = false,
            initialPrompt = inlineCommand?.takeIf { it.isNotBlank() },
            backgroundTriggered = true
        )
    }

    fun triggerBriefing(micGranted: Boolean) {
        refreshSystemHealth()
        val state = _uiState.value
        val timeFmt = SimpleDateFormat("hh:mm a, EEEE, MMM d", Locale.getDefault())
        val nowStr = timeFmt.format(Date())
        val chargingTxt = if (state.isCharging) "charging" else "on battery"
        val netTxt = if (state.isNetworkOnline) "online" else "offline"
        val briefingPrompt =
            "Give me a crisp J.A.R.V.I.S. status briefing right now. Current time is $nowStr. Battery is ${state.batteryPercent}% ($chargingTxt), network is $netTxt. Keep it natural and under 3 sentences."

        if (state.isVoiceSessionActive && liveSession != null) {
            sendTypedCommand(briefingPrompt)
        } else {
            startVoiceSession(
                micGranted = micGranted,
                openConsole = true,
                initialPrompt = briefingPrompt,
                backgroundTriggered = false
            )
        }
    }

    fun startVoiceSession(
        micGranted: Boolean,
        openConsole: Boolean = true,
        initialPrompt: String? = null,
        backgroundTriggered: Boolean = false
    ) {
        val apiKey = apiKeyManager.getActiveKey()
        if (apiKey.isBlank()) {
            openApiKeyDialog(
                reason = "Add a Gemini API key to activate ${_uiState.value.selectedVoice.label}."
            )
            return
        }

        val voice = _uiState.value.selectedVoice
        cleanupLiveResources()
        refreshCapabilities()
        backgroundHideJob?.cancel()

        currentAssistantTurnBuffer.clear()
        currentUserTurnBuffer.clear()

        _uiState.update {
            it.copy(
                isConsoleActive = openConsole || it.isConsoleActive,
                isBackgroundSession = backgroundTriggered,
                micPermissionDeniedNotice = !micGranted,
                sessionState = VoiceSessionState.Connecting,
                isMuted = !micGranted,
                micLevel = 0f,
                inputBands = List(24) { 0f },
                outputLevel = 0f,
                outputBands = List(24) { 0f },
                liveUserSubtitle = "",
                liveAssistantSubtitle = "",
                sessionTimerSeconds = 0
            )
        }

        audioEngine.isMuted = !micGranted
        audioEngine.startPlayback()

        val channel = Channel<ByteArray>(Channel.UNLIMITED)
        audioOutputChannel = channel

        playbackJob = scope.launch(Dispatchers.IO) {
            for (chunk in channel) {
                audioEngine.playPcmChunk(chunk) { telemetry ->
                    _uiState.update {
                        it.copy(
                            outputLevel = telemetry.level,
                            outputBands = telemetry.bands
                        )
                    }
                    scheduleOutputTelemetryDecay()
                }
            }
        }

        timerJob = scope.launch {
            while (isActive) {
                delay(1000L)
                val current = _uiState.value
                if (current.isVoiceSessionActive && current.sessionState !is VoiceSessionState.Connecting) {
                    _uiState.update { it.copy(sessionTimerSeconds = it.sessionTimerSeconds + 1) }
                }
            }
        }

        connectJob = scope.launch {
            try {
                // Allow SpeechRecognizer (if just stopped for wake word) a brief window to release hardware mic
                if (backgroundTriggered) {
                    delay(180L)
                }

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
                                        e.localizedMessage ?: "Voice connection interrupted. Tap Speak to retry."
                                    )
                                )
                            } else it
                        }
                    }
                }

                if (micGranted) {
                    startMicCapture(session)
                }

                if (!initialPrompt.isNullOrBlank()) {
                    _uiState.update { it.copy(sessionState = VoiceSessionState.Thinking) }
                    launch(Dispatchers.IO) {
                        runCatching {
                            repository.sendTextPrompt(session = session, text = initialPrompt)
                        }.onFailure { e ->
                            Log.e(TAG, "Failed to send initial prompt", e)
                        }
                    }
                } else if (backgroundTriggered) {
                    _uiState.update {
                        it.copy(
                            sessionState = VoiceSessionState.Listening,
                            liveAssistantSubtitle = "Yes? Listening…"
                        )
                    }
                    scheduleBackgroundAutoHide()
                } else {
                    _uiState.update {
                        it.copy(
                            sessionState = VoiceSessionState.Listening,
                            liveAssistantSubtitle = "Online and listening. Speak in English, Hindi, or Hinglish."
                        )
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

    private fun scheduleOutputTelemetryDecay() {
        outputDecayJob?.cancel()
        outputDecayJob = scope.launch {
            delay(220L)
            _uiState.update {
                it.copy(
                    outputLevel = 0f,
                    outputBands = List(24) { 0f }
                )
            }
        }
    }

    fun toggleFromFloatingOrb(): Boolean {
        val state = _uiState.value
        return if (!state.isVoiceSessionActive) {
            if (apiKeyManager.getActiveKey().isBlank()) {
                false
            } else {
                val micGranted = hasPerm(Manifest.permission.RECORD_AUDIO)
                startVoiceSession(
                    micGranted = micGranted,
                    openConsole = false,
                    backgroundTriggered = true
                )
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
            onAudioTelemetry = { telemetry: AudioTelemetry ->
                if (telemetry.isSpeechActive) {
                    backgroundHideJob?.cancel()
                }
                _uiState.update { current ->
                    current.copy(
                        micLevel = telemetry.level,
                        inputBands = telemetry.bands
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

    private fun handleLiveEvent(session: LiveAssistantSession, event: LiveAssistantEvent) {
        when (event) {
            is LiveAssistantEvent.AudioOutput -> {
                backgroundHideJob?.cancel()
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
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Listening,
                        outputLevel = 0f,
                        outputBands = List(24) { 0f }
                    )
                }
            }

            is LiveAssistantEvent.UserTranscriptDelta -> {
                backgroundHideJob?.cancel()
                if (currentAssistantTurnBuffer.isNotEmpty()) {
                    finalizeAssistantTurn()
                }
                currentUserTurnBuffer.append(event.text)
                val userText = currentUserTurnBuffer.toString().trim()
                _uiState.update { state ->
                    state.copy(
                        liveUserSubtitle = userText,
                        transcriptTurns = upsertStreamingTurn(
                            turns = state.transcriptTurns,
                            speaker = Speaker.USER,
                            text = userText
                        )
                    )
                }
            }

            is LiveAssistantEvent.AssistantTranscriptDelta -> {
                backgroundHideJob?.cancel()
                if (currentUserTurnBuffer.isNotEmpty()) {
                    finalizeUserTurn()
                }
                currentAssistantTurnBuffer.append(event.text)
                val replyText = currentAssistantTurnBuffer.toString().trim()
                _uiState.update { state ->
                    state.copy(
                        liveAssistantSubtitle = replyText,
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
                backgroundHideJob?.cancel()
                if (currentAssistantTurnBuffer.isEmpty()) {
                    currentAssistantTurnBuffer.append(event.text)
                    val replyText = currentAssistantTurnBuffer.toString().trim()
                    _uiState.update { state ->
                        state.copy(
                            liveAssistantSubtitle = replyText,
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
                backgroundHideJob?.cancel()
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
                if (_uiState.value.isBackgroundSession || !_uiState.value.isAppInForeground) {
                    scheduleBackgroundAutoHide()
                }
            }

            is LiveAssistantEvent.SessionGoingAway -> {
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Error(
                            "Live session reached the 10-minute window. Tap Speak to reconnect."
                        )
                    )
                }
            }
        }
    }

    private fun scheduleBackgroundAutoHide() {
        backgroundHideJob?.cancel()
        backgroundHideJob = scope.launch {
            delay(AUTO_HIDE_BACKGROUND_DELAY_MS)
            val state = _uiState.value
            val stillQuiet = state.sessionState is VoiceSessionState.Listening &&
                state.outputLevel < 0.03f &&
                (state.isBackgroundSession || !state.isAppInForeground)
            if (stillQuiet) {
                Log.i(TAG, "Background task idle timeout reached; returning to standby.")
                endVoiceSession(closeConsole = false)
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
                it.copy(
                    sessionState = VoiceSessionState.ExecutingTool(friendlyToolLabel(call.name)),
                    lastActionSummary = "Running ${friendlyToolLabel(call.name)}…"
                )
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
                state.copy(
                    lastActionSummary = result.summary,
                    actionLogs = (listOf(logEntry) + state.actionLogs).take(30)
                )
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
                micLevel = if (newMuted) 0f else it.micLevel,
                inputBands = if (newMuted) List(24) { 0f } else it.inputBands
            )
        }
    }

    fun sendTypedCommand(text: String) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return
        val session = liveSession
        if (session == null) {
            val micGranted = hasPerm(Manifest.permission.RECORD_AUDIO)
            startVoiceSession(
                micGranted = micGranted,
                openConsole = _uiState.value.isConsoleActive,
                initialPrompt = trimmed
            )
            return
        }

        backgroundHideJob?.cancel()
        _uiState.update { state ->
            val turn = TranscriptTurn(
                id = UUID.randomUUID().toString(),
                speaker = Speaker.USER,
                text = trimmed,
                isStreaming = false
            )
            state.copy(
                liveUserSubtitle = trimmed,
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
        backgroundHideJob?.cancel()
        cleanupLiveResources()
        _uiState.update {
            it.copy(
                isConsoleActive = if (closeConsole) false else it.isConsoleActive,
                isBackgroundSession = false,
                sessionState = VoiceSessionState.Idle,
                micLevel = 0f,
                inputBands = List(24) { 0f },
                outputLevel = 0f,
                outputBands = List(24) { 0f }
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
        outputDecayJob?.cancel()
        outputDecayJob = null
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
