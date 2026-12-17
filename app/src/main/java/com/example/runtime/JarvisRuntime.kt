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
import android.speech.tts.TextToSpeech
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
import com.example.model.AvatarStyle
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
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "JarvisRuntime"
private const val RUNTIME_PREFS = "jarvis_runtime_prefs"
private const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"
private const val KEY_FLOATING_ORB_ENABLED = "floating_orb_enabled"
private const val KEY_AVATAR_STYLE = "avatar_style"
private const val KEY_HINDI_CAPTION_ENABLED = "hindi_caption_enabled"
private const val MIC_SILENCE_TIMEOUT_SECONDS = 7
private const val OVERLAY_AUTO_HIDE_SECONDS = 30
private const val CAPTION_IDLE_HIDE_DELAY_MS = 1800L

data class JarvisUiState(
    val selectedVoice: AssistantVoice = AssistantVoice.CHARON,
    val avatarStyle: AvatarStyle = AvatarStyle.PANDA,
    val hindiCaptionEnabled: Boolean = false,
    val isConsoleActive: Boolean = false,
    val isServiceRunning: Boolean = false,
    val isWakeWordEnabled: Boolean = false,
    val isFloatingOrbEnabled: Boolean = false,
    val isFloatingOverlayVisible: Boolean = false,
    val autoHideCountdownSeconds: Int? = null,
    val micTimeoutRemainingSeconds: Int? = null,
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
    val floatingCaptionText: String = "",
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
            avatarStyle = AvatarStyle.fromId(prefs.getString(KEY_AVATAR_STYLE, AvatarStyle.PANDA.id)),
            hindiCaptionEnabled = prefs.getBoolean(KEY_HINDI_CAPTION_ENABLED, false),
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
    private var micTimeoutJob: Job? = null
    private var overlayAutoHideJob: Job? = null
    private var captionHideJob: Job? = null
    private var outputDecayJob: Job? = null
    private var audioOutputChannel: Channel<ByteArray>? = null

    @Volatile
    private var isAudioPlaybackBusy = false

    @Volatile
    private var turnCompletedWaitingPlayback = false

    private val pendingAudioChunks = AtomicInteger(0)

    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false

    private val currentAssistantTurnBuffer = StringBuilder()
    private val currentUserTurnBuffer = StringBuilder()

    init {
        initOfflineTts()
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

    private fun initOfflineTts() {
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                ttsReady = (status == TextToSpeech.SUCCESS)
                if (ttsReady) {
                    val locale = if (_uiState.value.hindiCaptionEnabled) Locale("hi", "IN") else Locale("en", "IN")
                    tts?.language = locale
                }
            }
        }
    }

    private fun speakOffline(text: String) {
        if (text.isBlank()) return
        captionHideJob?.cancel()
        if (_uiState.value.hindiCaptionEnabled) {
            _uiState.update { it.copy(floatingCaptionText = text) }
        }
        if (ttsReady) {
            runCatching {
                tts?.language = if (_uiState.value.hindiCaptionEnabled) Locale("hi", "IN") else Locale("en", "IN")
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_offline_${System.currentTimeMillis()}")
            }
        }
        // Clear floating caption shortly after offline speech completes
        captionHideJob = scope.launch {
            delay(3200L)
            _uiState.update { it.copy(floatingCaptionText = "") }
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

    fun selectAvatarStyle(style: AvatarStyle) {
        prefs.edit().putString(KEY_AVATAR_STYLE, style.id).apply()
        _uiState.update { it.copy(avatarStyle = style) }
    }

    fun setHindiCaptionsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HINDI_CAPTION_ENABLED, enabled).apply()
        _uiState.update { it.copy(hindiCaptionEnabled = enabled) }
        val session = liveSession
        if (session != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { repository.sendCaptionModeUpdate(session, enabled) }
            }
        }
    }

    fun toggleHindiCaptions() {
        setHindiCaptionsEnabled(!_uiState.value.hindiCaptionEnabled)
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
        _uiState.update {
            it.copy(
                isFloatingOrbEnabled = enabled,
                // Keep overlay hidden during standby; it pops up only when "Jarvis" is called
                isFloatingOverlayVisible = if (!enabled) false else it.isVoiceSessionActive,
                autoHideCountdownSeconds = if (!enabled) null else it.autoHideCountdownSeconds
            )
        }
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
        refreshSystemHealth()
        val apiKey = apiKeyManager.getActiveKey()
        val isOnline = _uiState.value.isNetworkOnline

        _uiState.update {
            it.copy(
                isFloatingOverlayVisible = true,
                isBackgroundSession = true,
                liveUserSubtitle = "",
                liveAssistantSubtitle = "",
                floatingCaptionText = ""
            )
        }

        if (!isOnline || apiKey.isBlank()) {
            val offlineMsg = if (_uiState.value.hindiCaptionEnabled) {
                "जी सर, मैं ऑफ़लाइन तैयार हूँ। बैटरी ${_uiState.value.batteryPercent} प्रतिशत है।"
            } else {
                "Jarvis online in offline mode. Battery is ${_uiState.value.batteryPercent} percent."
            }
            _uiState.update {
                it.copy(
                    sessionState = VoiceSessionState.Idle,
                    liveAssistantSubtitle = offlineMsg
                )
            }
            speakOffline(offlineMsg)
            start30SecondOverlayAutoHideTimer()
            return
        }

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

        if (!state.isNetworkOnline || !state.hasConfiguredApiKey) {
            val offlineReply = if (state.hindiCaptionEnabled) {
                "जी सर, अभी समय $nowStr है। बैटरी ${state.batteryPercent} प्रतिशत है।"
            } else {
                "System briefing: Time is $nowStr. Battery is ${state.batteryPercent} percent ($chargingTxt), network is $netTxt."
            }
            _uiState.update {
                it.copy(
                    liveAssistantSubtitle = offlineReply,
                    lastActionSummary = "Battery ${state.batteryPercent}% • $nowStr"
                )
            }
            speakOffline(offlineReply)
            return
        }

        val briefingPrompt =
            "Give me a crisp J.A.R.V.I.S. status briefing right now. Current time is $nowStr. Battery is ${state.batteryPercent}% ($chargingTxt), network is $netTxt. Keep it natural and under 3 sentences."

        if (state.isVoiceSessionActive && liveSession != null) {
            sendTypedCommand(briefingPrompt)
        } else {
            startVoiceSession(
                micGranted = micGranted,
                openConsole = false,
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
        refreshSystemHealth()
        val state = _uiState.value

        // If offline and initialPrompt matches an instant lock-screen shortcut, run it offline immediately!
        if ((!state.isNetworkOnline || !state.hasConfiguredApiKey) && !initialPrompt.isNullOrBlank()) {
            executeOfflineShortcutCommand(initialPrompt)
            return
        }

        val apiKey = apiKeyManager.getActiveKey()
        if (apiKey.isBlank()) {
            openApiKeyDialog(
                reason = "Add a Gemini API key to activate ${_uiState.value.selectedVoice.label}."
            )
            return
        }

        val voice = state.selectedVoice
        val hindiCaptions = state.hindiCaptionEnabled
        cancelMicSilenceTimeout()
        cancelOverlayAutoHideTimer()
        captionHideJob?.cancel()
        cleanupLiveResources()
        refreshCapabilities()

        isAudioPlaybackBusy = false
        turnCompletedWaitingPlayback = false
        pendingAudioChunks.set(0)
        currentAssistantTurnBuffer.clear()
        currentUserTurnBuffer.clear()

        _uiState.update {
            it.copy(
                isConsoleActive = openConsole || it.isConsoleActive,
                isBackgroundSession = backgroundTriggered,
                isFloatingOverlayVisible = backgroundTriggered || it.isFloatingOverlayVisible,
                micPermissionDeniedNotice = !micGranted,
                sessionState = VoiceSessionState.Connecting,
                isMuted = !micGranted,
                micLevel = 0f,
                inputBands = List(24) { 0f },
                outputLevel = 0f,
                outputBands = List(24) { 0f },
                liveUserSubtitle = "",
                liveAssistantSubtitle = "",
                floatingCaptionText = "",
                sessionTimerSeconds = 0
            )
        }

        audioEngine.isMuted = !micGranted
        audioEngine.startPlayback()

        val channel = Channel<ByteArray>(Channel.UNLIMITED)
        audioOutputChannel = channel

        playbackJob = scope.launch(Dispatchers.IO) {
            for (chunk in channel) {
                isAudioPlaybackBusy = true
                audioEngine.playPcmChunk(chunk) { telemetry ->
                    _uiState.update {
                        it.copy(
                            outputLevel = telemetry.level,
                            outputBands = telemetry.bands
                        )
                    }
                    scheduleOutputTelemetryDecay()
                }
                val remaining = pendingAudioChunks.decrementAndGet().coerceAtLeast(0)
                if (remaining == 0) {
                    isAudioPlaybackBusy = false
                    withContext(Dispatchers.Main.immediate) {
                        onPlaybackQueueDrainedIfTurnComplete()
                    }
                }
            }
            isAudioPlaybackBusy = false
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
                // Brief pause after WakeWordDetector releases AudioRecord
                if (backgroundTriggered) {
                    delay(120L)
                }

                val session = repository.connectLiveSession(
                    apiKey = apiKey,
                    voice = voice,
                    hindiCaptionsEnabled = hindiCaptions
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
                        cleanupLiveResources()
                        _uiState.update {
                            if (it.sessionState !is VoiceSessionState.Idle) {
                                it.copy(
                                    sessionState = VoiceSessionState.Error(
                                        e.localizedMessage ?: "Voice connection interrupted. Tap Speak to retry."
                                    ),
                                    floatingCaptionText = ""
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
                } else {
                    _uiState.update {
                        it.copy(
                            sessionState = VoiceSessionState.Listening,
                            liveAssistantSubtitle = "",
                            floatingCaptionText = ""
                        )
                    }
                    // Strict 7-second active mic rule: close Gemini Live & mic if nothing is spoken within 7s
                    reset7SecondMicTimeout()
                    if (_uiState.value.isFloatingOverlayVisible) {
                        start30SecondOverlayAutoHideTimer()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start Gemini Live session", e)
                cleanupLiveResources()
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Error(
                            e.localizedMessage ?: "Could not connect to Gemini Live API."
                        ),
                        floatingCaptionText = ""
                    )
                }
            }
        }
    }

    private fun executeOfflineShortcutCommand(commandText: String) {
        scope.launch {
            val result = toolExecutor.tryOfflineShortcut(commandText)
            val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
            if (result != null) {
                val logEntry = ToolActionLog(
                    id = UUID.randomUUID().toString(),
                    toolName = friendlyToolLabel(result.toolName),
                    summary = result.summary,
                    success = result.success,
                    timestampLabel = timeFmt.format(Date())
                )
                val spoken = if (_uiState.value.hindiCaptionEnabled) {
                    "जी सर, ${result.summary}"
                } else {
                    result.summary
                }
                _uiState.update { state ->
                    state.copy(
                        liveUserSubtitle = commandText,
                        liveAssistantSubtitle = spoken,
                        lastActionSummary = result.summary,
                        actionLogs = (listOf(logEntry) + state.actionLogs).take(30),
                        isFloatingOverlayVisible = true
                    )
                }
                speakOffline(spoken)
                start30SecondOverlayAutoHideTimer()
            } else {
                val msg = if (_uiState.value.hindiCaptionEnabled) {
                    "जी सर, इस कमांड के लिए इंटरनेट और एपीआई कुंजी आवश्यक है।"
                } else {
                    "Internet or Gemini API key required for that command. Battery, Time, Torch, Music & Calls work offline."
                }
                _uiState.update {
                    it.copy(
                        liveUserSubtitle = commandText,
                        liveAssistantSubtitle = msg
                    )
                }
                speakOffline(msg)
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
        reset7SecondMicTimeout()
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
                if (telemetry.isSpeechActive && !_uiState.value.isMuted) {
                    // User is actively speaking: reset the 7s silence countdown & delay overlay auto-hide
                    reset7SecondMicTimeout()
                    cancelOverlayAutoHideTimer()
                    captionHideJob?.cancel()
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
                cancelMicSilenceTimeout()
                cancelOverlayAutoHideTimer()
                captionHideJob?.cancel()
                isAudioPlaybackBusy = true
                if (audioOutputChannel?.trySend(event.pcmBytes)?.isSuccess == true) {
                    pendingAudioChunks.incrementAndGet()
                }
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
                isAudioPlaybackBusy = false
                turnCompletedWaitingPlayback = false
                pendingAudioChunks.set(0)
                finalizeStreamingTurns()
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Listening,
                        outputLevel = 0f,
                        outputBands = List(24) { 0f }
                    )
                }
                reset7SecondMicTimeout()
                scheduleFloatingCaptionHide()
            }

            is LiveAssistantEvent.UserTranscriptDelta -> {
                val filtered = sanitizeHindiEnglishText(event.text)
                if (filtered.isBlank() && event.text.any { !it.isWhitespace() }) {
                    // Drop spurious foreign-script hallucination (e.g., Hangul/CJK)
                    return
                }
                reset7SecondMicTimeout()
                cancelOverlayAutoHideTimer()
                captionHideJob?.cancel()
                if (currentAssistantTurnBuffer.isNotEmpty()) {
                    finalizeAssistantTurn()
                }
                currentUserTurnBuffer.append(filtered)
                val userText = currentUserTurnBuffer.toString().trim()
                _uiState.update { state ->
                    state.copy(
                        liveUserSubtitle = userText,
                        floatingCaptionText = userText,
                        transcriptTurns = upsertStreamingTurn(
                            turns = state.transcriptTurns,
                            speaker = Speaker.USER,
                            text = userText
                        )
                    )
                }
            }

            is LiveAssistantEvent.AssistantTranscriptDelta -> {
                val filtered = sanitizeHindiEnglishText(event.text)
                if (filtered.isBlank() && event.text.any { !it.isWhitespace() }) {
                    return
                }
                cancelMicSilenceTimeout()
                cancelOverlayAutoHideTimer()
                captionHideJob?.cancel()
                if (currentUserTurnBuffer.isNotEmpty()) {
                    finalizeUserTurn()
                }
                currentAssistantTurnBuffer.append(filtered)
                val replyText = currentAssistantTurnBuffer.toString().trim()
                _uiState.update { state ->
                    state.copy(
                        liveAssistantSubtitle = replyText,
                        floatingCaptionText = replyText,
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
                val filtered = sanitizeHindiEnglishText(event.text)
                if (filtered.isBlank() && event.text.any { !it.isWhitespace() }) {
                    return
                }
                cancelMicSilenceTimeout()
                cancelOverlayAutoHideTimer()
                captionHideJob?.cancel()
                if (currentAssistantTurnBuffer.isEmpty()) {
                    currentAssistantTurnBuffer.append(filtered)
                    val replyText = currentAssistantTurnBuffer.toString().trim()
                    _uiState.update { state ->
                        state.copy(
                            liveAssistantSubtitle = replyText,
                            floatingCaptionText = replyText,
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
                cancelMicSilenceTimeout()
                cancelOverlayAutoHideTimer()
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
                val queuePending = isAudioPlaybackBusy || pendingAudioChunks.get() > 0
                if (queuePending) {
                    turnCompletedWaitingPlayback = true
                } else {
                    onAssistantTurnFinished()
                }
            }

            is LiveAssistantEvent.SessionGoingAway -> {
                Log.i(TAG, "Received Gemini GoAway signal; closing WebSocket cleanly immediately.")
                closeSessionKeepOverlayForAutoHide()
            }
        }
    }

    private fun onPlaybackQueueDrainedIfTurnComplete() {
        if (!turnCompletedWaitingPlayback) return
        turnCompletedWaitingPlayback = false
        scope.launch {
            // Brief tail grace for AudioTrack hardware stream buffer
            delay(220L)
            if (!isAudioPlaybackBusy) {
                onAssistantTurnFinished()
            }
        }
    }

    private fun onAssistantTurnFinished() {
        val current = _uiState.value
        if (current.sessionState is VoiceSessionState.Idle || current.sessionState is VoiceSessionState.Error) {
            return
        }
        _uiState.update { state ->
            if (state.sessionState !is VoiceSessionState.Idle &&
                state.sessionState !is VoiceSessionState.Error
            ) {
                state.copy(sessionState = VoiceSessionState.Listening)
            } else state
        }
        // Strict 7-second active mic rule after Jarvis finishes replying
        reset7SecondMicTimeout()
        // 30-second floating overlay auto-hide countdown starts when conversation/reply ends
        if (_uiState.value.isFloatingOverlayVisible) {
            start30SecondOverlayAutoHideTimer()
        }
        scheduleFloatingCaptionHide()
    }

    private fun reset7SecondMicTimeout() {
        micTimeoutJob?.cancel()
        micTimeoutJob = scope.launch {
            for (remaining in MIC_SILENCE_TIMEOUT_SECONDS downTo 1) {
                val state = _uiState.value
                if (state.sessionState is VoiceSessionState.Idle ||
                    state.sessionState is VoiceSessionState.Error
                ) {
                    _uiState.update { it.copy(micTimeoutRemainingSeconds = null) }
                    return@launch
                }
                if (state.sessionState is VoiceSessionState.Speaking ||
                    state.sessionState is VoiceSessionState.ExecutingTool ||
                    state.sessionState is VoiceSessionState.Thinking
                ) {
                    _uiState.update { it.copy(micTimeoutRemainingSeconds = null) }
                    return@launch
                }
                _uiState.update { it.copy(micTimeoutRemainingSeconds = remaining) }
                delay(1000L)
            }
            closeSessionKeepOverlayForAutoHide()
        }
    }

    private fun cancelMicSilenceTimeout() {
        micTimeoutJob?.cancel()
        micTimeoutJob = null
        if (_uiState.value.micTimeoutRemainingSeconds != null) {
            _uiState.update { it.copy(micTimeoutRemainingSeconds = null) }
        }
    }

    private fun closeSessionKeepOverlayForAutoHide() {
        Log.i(TAG, "7-second silence timeout or GoAway: closing Gemini Live session & turning OFF mic.")
        cancelMicSilenceTimeout()
        cleanupLiveResources()
        isAudioPlaybackBusy = false
        turnCompletedWaitingPlayback = false
        _uiState.update {
            it.copy(
                isBackgroundSession = false,
                sessionState = VoiceSessionState.Idle,
                micLevel = 0f,
                inputBands = List(24) { 0f },
                outputLevel = 0f,
                outputBands = List(24) { 0f },
                floatingCaptionText = ""
            )
        }
        if (_uiState.value.isFloatingOverlayVisible && overlayAutoHideJob?.isActive != true) {
            start30SecondOverlayAutoHideTimer()
        }
    }

    private fun start30SecondOverlayAutoHideTimer() {
        overlayAutoHideJob?.cancel()
        overlayAutoHideJob = scope.launch {
            for (remaining in OVERLAY_AUTO_HIDE_SECONDS downTo 1) {
                if (!_uiState.value.isFloatingOverlayVisible) {
                    _uiState.update { it.copy(autoHideCountdownSeconds = null) }
                    return@launch
                }
                _uiState.update { it.copy(autoHideCountdownSeconds = remaining) }
                delay(1000L)
            }
            Log.i(TAG, "30-second overlay auto-hide finished; removing floating avatar via WindowManager.")
            hideFloatingOverlay()
        }
    }

    private fun cancelOverlayAutoHideTimer() {
        overlayAutoHideJob?.cancel()
        overlayAutoHideJob = null
        if (_uiState.value.autoHideCountdownSeconds != null) {
            _uiState.update { it.copy(autoHideCountdownSeconds = null) }
        }
    }

    private fun hideFloatingOverlay() {
        overlayAutoHideJob = null
        captionHideJob?.cancel()
        _uiState.update {
            it.copy(
                isFloatingOverlayVisible = false,
                autoHideCountdownSeconds = null,
                floatingCaptionText = ""
            )
        }
    }

    private fun scheduleFloatingCaptionHide() {
        captionHideJob?.cancel()
        captionHideJob = scope.launch {
            delay(CAPTION_IDLE_HIDE_DELAY_MS)
            val state = _uiState.value
            if (state.sessionState !is VoiceSessionState.Speaking &&
                state.sessionState !is VoiceSessionState.Thinking &&
                state.sessionState !is VoiceSessionState.ExecutingTool
            ) {
                _uiState.update { it.copy(floatingCaptionText = "") }
            }
        }
    }

    /**
     * Restricts captions & voice transcriptions to Hindi (Devanagari) and English/ASCII only
     * so foreign scripts (e.g. Hangul/Korean, CJK, Cyrillic, Arabic) never appear.
     */
    private fun sanitizeHindiEnglishText(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val code = ch.code
            val isAscii = code in 0x0020..0x007E || ch == '\n' || ch == '\t'
            val isDevanagari = code in 0x0900..0x097F || code in 0xA8E0..0xA8FF
            val isAllowedPunct = ch == '’' || ch == '‘' || ch == '“' || ch == '”' ||
                ch == '—' || ch == '–' || ch == '…' || ch == '•' || ch == '₹' || ch == '°'
            if (isAscii || isDevanagari || isAllowedPunct) {
                sb.append(ch)
            }
        }
        return sb.toString()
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
        "control_media" -> "Media Control"
        "get_device_status" -> "System Status"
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
        val state = _uiState.value
        val session = liveSession

        if (!state.isNetworkOnline || !state.hasConfiguredApiKey) {
            executeOfflineShortcutCommand(trimmed)
            return
        }

        if (session == null) {
            val micGranted = hasPerm(Manifest.permission.RECORD_AUDIO)
            startVoiceSession(
                micGranted = micGranted,
                openConsole = state.isConsoleActive,
                initialPrompt = trimmed
            )
            return
        }

        cancelMicSilenceTimeout()
        cancelOverlayAutoHideTimer()
        captionHideJob?.cancel()
        _uiState.update { cur ->
            val turn = TranscriptTurn(
                id = UUID.randomUUID().toString(),
                speaker = Speaker.USER,
                text = trimmed,
                isStreaming = false
            )
            cur.copy(
                liveUserSubtitle = trimmed,
                floatingCaptionText = trimmed,
                transcriptTurns = cur.transcriptTurns + turn,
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

    fun endVoiceSession(closeConsole: Boolean = true, hideOverlay: Boolean = true) {
        cancelMicSilenceTimeout()
        if (hideOverlay) {
            cancelOverlayAutoHideTimer()
        }
        captionHideJob?.cancel()
        cleanupLiveResources()
        isAudioPlaybackBusy = false
        turnCompletedWaitingPlayback = false
        _uiState.update {
            it.copy(
                isConsoleActive = if (closeConsole) false else it.isConsoleActive,
                isBackgroundSession = false,
                isFloatingOverlayVisible = if (hideOverlay) false else it.isFloatingOverlayVisible,
                autoHideCountdownSeconds = if (hideOverlay) null else it.autoHideCountdownSeconds,
                micTimeoutRemainingSeconds = null,
                sessionState = VoiceSessionState.Idle,
                micLevel = 0f,
                inputBands = List(24) { 0f },
                outputLevel = 0f,
                outputBands = List(24) { 0f },
                floatingCaptionText = ""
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
        pendingAudioChunks.set(0)
        isAudioPlaybackBusy = false
        turnCompletedWaitingPlayback = false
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
