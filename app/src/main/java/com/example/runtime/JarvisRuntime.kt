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
import com.example.memory.JarvisMemoryStore
import com.example.memory.SavedMemory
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
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val TAG = "JarvisRuntime"
private const val RUNTIME_PREFS = "jarvis_runtime_prefs"
private const val KEY_AVATAR_STYLE = "avatar_style"
private const val KEY_HINDI_CAPTION_ENABLED = "hindi_caption_enabled"
private const val MIC_AND_OVERLAY_SILENCE_TIMEOUT_SECONDS = 40
private const val OVERLAY_AUTO_HIDE_SECONDS = 40
private const val SILENT_RESPONSE_WATCHDOG_MS = 4500L
private const val SILENT_RESPONSE_RETRY_MS = 5500L
private const val CAPTION_IDLE_HIDE_DELAY_MS = 1800L
private const val MAX_TASK_CONTINUATION_NUDGES = 8
private val READ_ONLY_TOOLS = setOf("get_device_status", "update_task_status", "finish_long_task")

data class JarvisUiState(
    val selectedVoice: AssistantVoice = AssistantVoice.CHARON,
    val avatarStyle: AvatarStyle = AvatarStyle.PANDA,
    val hindiCaptionEnabled: Boolean = false,
    val isConsoleActive: Boolean = false,
    val isServiceRunning: Boolean = false,
    val isFloatingOverlayVisible: Boolean = false,
    val autoHideCountdownSeconds: Int? = null,
    val micTimeoutRemainingSeconds: Int? = null,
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
    val isMicPausedForTask: Boolean = false,
    val isTaskRunning: Boolean = false,
    val activeTaskDescription: String? = null,
    val liveTaskStatusPill: String = "",
    val savedMemories: List<SavedMemory> = emptyList(),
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

    private val memoryStore = JarvisMemoryStore(appContext)
    private val repository = JarvisAiRepository()
    private val audioEngine = LiveAudioEngine(appContext)
    private val apiKeyManager = ApiKeyManager(appContext)
    private val toolExecutor = PhoneActionExecutor(appContext, memoryStore)

    private val _uiState = MutableStateFlow(
        JarvisUiState(
            avatarStyle = AvatarStyle.fromId(prefs.getString(KEY_AVATAR_STYLE, AvatarStyle.PANDA.id)),
            hindiCaptionEnabled = prefs.getBoolean(KEY_HINDI_CAPTION_ENABLED, false),
            apiKeySource = apiKeyManager.getKeySource(),
            savedApiKey = apiKeyManager.getSavedKey(),
            hasConfiguredApiKey = apiKeyManager.getActiveKey().isNotBlank(),
            savedMemories = memoryStore.getAllMemories()
        )
    )
    val uiState: StateFlow<JarvisUiState> = _uiState.asStateFlow()

    private var liveSession: LiveAssistantSession? = null
    private var connectJob: Job? = null
    private var receiveJob: Job? = null
    private var micSendJob: Job? = null
    private var activeToolJob: Job? = null
    private var reconnectJob: Job? = null
    private var timerJob: Job? = null
    private var micTimeoutJob: Job? = null
    private var overlayAutoHideJob: Job? = null
    private var captionHideJob: Job? = null
    private var outputDecayJob: Job? = null
    private var continuationNudgeJob: Job? = null
    private var silentResponseWatchdogJob: Job? = null
    private var micStreamChannel: Channel<ByteArray>? = null

    private val toolExecutionMutex = Mutex()
    private val taskProgressHistory = mutableListOf<String>()

    @Volatile
    private var longTaskModeActive = false

    @Volatile
    private var isReconnectingTaskSession = false

    @Volatile
    private var isToolCallInFlight = false

    @Volatile
    private var taskContinuationNudgesSent = 0

    @Volatile
    private var lastToolFinishedAtMs = 0L

    @Volatile
    private var lastActivityAtMs = 0L

    @Volatile
    private var hasPendingUserTurn = false

    @Volatile
    private var silentWatchdogAttempt = 0

    @Volatile
    private var lastUserUtterance = ""

    @Volatile
    private var wasSpeechActiveLastFrame = false

    @Volatile
    private var sessionHasMicPermission = false

    @Volatile
    private var userManuallyMuted = false

    @Volatile
    private var isAudioPlaybackBusy = false

    @Volatile
    private var turnCompletedWaitingPlayback = false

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

    fun refreshMemories() {
        _uiState.update { it.copy(savedMemories = memoryStore.getAllMemories()) }
    }

    fun saveManualMemory(fact: String) {
        if (memoryStore.saveMemory(fact) != null) {
            refreshMemories()
        }
    }

    fun deleteMemoryById(id: String) {
        if (memoryStore.deleteMemoryById(id)) {
            refreshMemories()
        }
    }

    fun clearAllMemories() {
        memoryStore.clearAllMemories()
        refreshMemories()
    }

    fun onReminderTriggered(task: String, onFinished: () -> Unit) {
        scope.launch {
            val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
            val spoken = if (_uiState.value.hindiCaptionEnabled) {
                "सर, रिमाइंडर: $task"
            } else {
                "Reminder: $task"
            }
            val logEntry = ToolActionLog(
                id = UUID.randomUUID().toString(),
                toolName = "Reminder",
                summary = task,
                success = true,
                timestampLabel = timeFmt.format(Date())
            )
            _uiState.update { state ->
                state.copy(
                    lastActionSummary = "Reminder: $task",
                    liveAssistantSubtitle = spoken,
                    actionLogs = (listOf(logEntry) + state.actionLogs).take(30)
                )
            }
            speakOffline(spoken)
            delay(4000L)
            onFinished()
        }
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
            start40SecondOverlayAutoHideTimer()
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
        longTaskModeActive = false
        isReconnectingTaskSession = false
        hasPendingUserTurn = false
        silentWatchdogAttempt = 0
        lastUserUtterance = ""
        wasSpeechActiveLastFrame = false
        lastActivityAtMs = SystemClock.uptimeMillis()
        taskProgressHistory.clear()
        sessionHasMicPermission = micGranted
        userManuallyMuted = !micGranted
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
                isMicPausedForTask = false,
                isTaskRunning = false,
                activeTaskDescription = null,
                liveTaskStatusPill = "",
                savedMemories = memoryStore.getAllMemories(),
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
        audioEngine.setSpeakingOutput(false)
        audioEngine.startPlayback()

        // Start 16kHz 20ms AudioRecord immediately in parallel with the WebSocket handshake
        // so the user's first spoken word is never cut off while connecting.
        val outboundMicChannel = if (micGranted) {
            Channel<ByteArray>(
                capacity = 250, // Up to 5 seconds of 20ms PCM frames buffered during handshake
                onBufferOverflow = BufferOverflow.DROP_OLDEST
            ).also { micChannel ->
                micStreamChannel = micChannel
                startMicCaptureToQueue(micChannel)
            }
        } else null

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
                val session = repository.connectLiveSession(
                    apiKey = apiKey,
                    voice = voice,
                    hindiCaptionsEnabled = hindiCaptions,
                    savedMemories = memoryStore.getAllMemories(),
                    recentTurns = memoryStore.getRecentTurns(10)
                )
                liveSession = session

                // Immediately flush queued handshake frames and stream live 20ms mic audio
                if (outboundMicChannel != null) {
                    micSendJob = launch(Dispatchers.IO) {
                        for (chunk in outboundMicChannel) {
                            runCatching {
                                repository.sendRealtimeAudio(session, chunk)
                            }.onFailure {
                                Log.w(TAG, "Failed to stream mic audio chunk", it)
                            }
                        }
                    }
                }

                receiveJob = launchReceiveJob(session)

                if (!initialPrompt.isNullOrBlank()) {
                    memoryStore.appendTurn("User", initialPrompt)
                    lastUserUtterance = initialPrompt
                    markConversationActivity()
                    hasPendingUserTurn = true
                    silentWatchdogAttempt = 0
                    _uiState.update { it.copy(sessionState = VoiceSessionState.Thinking) }
                    launch(Dispatchers.IO) {
                        runCatching {
                            repository.sendTextPrompt(session = session, text = initialPrompt)
                        }.onFailure { e ->
                            Log.e(TAG, "Failed to send initial prompt", e)
                        }
                    }
                    scheduleSilentResponseWatchdog()
                } else {
                    _uiState.update {
                        it.copy(
                            sessionState = VoiceSessionState.Listening,
                            liveAssistantSubtitle = "",
                            floatingCaptionText = ""
                        )
                    }
                    // Unified 40-second silence rule: close Gemini Live, mic & overlay together after 40s of silence
                    markConversationActivity()
                    reset40SecondSilenceTimeout()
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

    private fun launchReceiveJob(session: LiveAssistantSession): Job = scope.launch(Dispatchers.IO) {
        try {
            repository.collectLiveEvents(session) { event ->
                handleLiveEvent(session, event)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (_uiState.value.isTaskRunning || longTaskModeActive) {
                Log.w(TAG, "Live receive interrupted during active task; reconnecting silently", e)
                withContext(Dispatchers.Main.immediate) {
                    silentlyReconnectLiveSessionDuringTask()
                }
                return@launch
            }
            Log.e(TAG, "Live receive stream ended with error", e)
            withContext(Dispatchers.Main.immediate) {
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
                start40SecondOverlayAutoHideTimer()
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
        sessionHasMicPermission = true
        userManuallyMuted = false
        _uiState.update {
            it.copy(
                micPermissionDeniedNotice = false,
                isMuted = false,
                isMicPausedForTask = false
            )
        }
        audioEngine.isMuted = false
        attachLiveMicStream(session)
        markConversationActivity()
        reset40SecondSilenceTimeout()
    }

    private fun attachLiveMicStream(session: LiveAssistantSession) {
        micSendJob?.cancel()
        micStreamChannel?.close()
        val micChannel = Channel<ByteArray>(
            capacity = 250,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        micStreamChannel = micChannel
        startMicCaptureToQueue(micChannel)
        micSendJob = scope.launch(Dispatchers.IO) {
            for (chunk in micChannel) {
                runCatching {
                    repository.sendRealtimeAudio(session, chunk)
                }.onFailure {
                    Log.w(TAG, "Failed to stream mic audio chunk", it)
                }
            }
        }
    }

    private fun pauseMicForSilentTaskStep() {
        if (_uiState.value.isMicPausedForTask) return
        audioEngine.stopCapture()
        micSendJob?.cancel()
        micSendJob = null
        micStreamChannel?.close()
        micStreamChannel = null
        _uiState.update {
            it.copy(
                isMicPausedForTask = true,
                micLevel = 0f,
                inputBands = List(24) { 0f }
            )
        }
    }

    private fun resumeMicAfterTaskStep() {
        if (!_uiState.value.isMicPausedForTask) return
        _uiState.update { it.copy(isMicPausedForTask = false) }
        val session = liveSession ?: return
        if (sessionHasMicPermission && !userManuallyMuted) {
            audioEngine.isMuted = false
            attachLiveMicStream(session)
        }
    }

    private fun startMicCaptureToQueue(outboundChannel: Channel<ByteArray>) {
        audioEngine.startCapture(
            scope = scope,
            onAudioChunk = { chunk ->
                outboundChannel.trySend(chunk)
            },
            onAudioTelemetry = { telemetry: AudioTelemetry ->
                val state = _uiState.value
                val micActive = !state.isMuted && !state.isMicPausedForTask
                if (micActive && telemetry.bargeInDetected && state.sessionState is VoiceSessionState.Speaking) {
                    handleLocalBargeIn()
                } else if (micActive && telemetry.isSpeechActive) {
                    markConversationActivity()
                    // User is actively speaking: reset the 40s silence countdown once listening is active
                    if (state.sessionState is VoiceSessionState.Listening && !state.isTaskRunning && !longTaskModeActive) {
                        reset40SecondSilenceTimeout()
                    }
                    if (!state.isTaskRunning && !longTaskModeActive) {
                        cancelOverlayAutoHideTimer()
                    }
                    captionHideJob?.cancel()
                } else if (micActive && wasSpeechActiveLastFrame && !telemetry.isSpeechActive) {
                    // User finished a spoken phrase; start the 4.5s silent non-response watchdog
                    if (state.sessionState is VoiceSessionState.Listening && !state.isTaskRunning && !longTaskModeActive) {
                        hasPendingUserTurn = true
                        silentWatchdogAttempt = 0
                        scheduleSilentResponseWatchdog()
                    }
                }
                wasSpeechActiveLastFrame = micActive && telemetry.isSpeechActive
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
                markConversationActivity()
                clearSilentResponseWatchdog()
                cancelMicSilenceTimeout()
                cancelOverlayAutoHideTimer()
                captionHideJob?.cancel()
                isAudioPlaybackBusy = true
                // Keep full-duplex mic active with hardware AEC / raised barge-in threshold
                audioEngine.setSpeakingOutput(true)
                audioEngine.enqueuePlaybackPcm(
                    pcmData = event.pcmBytes,
                    onDrainStateChanged = { busy ->
                        isAudioPlaybackBusy = busy
                        if (!busy) {
                            audioEngine.setSpeakingOutput(false)
                            scope.launch(Dispatchers.Main.immediate) {
                                onPlaybackQueueDrainedIfTurnComplete()
                            }
                        }
                    },
                    onOutputTelemetry = { telemetry ->
                        _uiState.update {
                            it.copy(
                                outputLevel = telemetry.level,
                                outputBands = telemetry.bands
                            )
                        }
                        scheduleOutputTelemetryDecay()
                    }
                )
                _uiState.update {
                    if (it.sessionState !is VoiceSessionState.Speaking &&
                        it.sessionState !is VoiceSessionState.ExecutingTool
                    ) {
                        it.copy(sessionState = VoiceSessionState.Speaking)
                    } else it
                }
            }

            is LiveAssistantEvent.Interrupted -> {
                audioEngine.clearPlaybackBuffer()
                audioEngine.setSpeakingOutput(false)
                isAudioPlaybackBusy = false
                turnCompletedWaitingPlayback = false
                finalizeStreamingTurns()
                markConversationActivity()
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.Listening,
                        outputLevel = 0f,
                        outputBands = List(24) { 0f }
                    )
                }
                reset40SecondSilenceTimeout()
                scheduleFloatingCaptionHide()
            }

            is LiveAssistantEvent.UserTranscriptDelta -> {
                val filtered = sanitizeHindiEnglishText(event.text)
                if (filtered.isBlank() && event.text.any { !it.isWhitespace() }) {
                    // Drop spurious foreign-script hallucination (e.g., Hangul/CJK)
                    return
                }
                markConversationActivity()
                reset40SecondSilenceTimeout()
                cancelOverlayAutoHideTimer()
                captionHideJob?.cancel()
                if (currentAssistantTurnBuffer.isNotEmpty()) {
                    finalizeAssistantTurn()
                }
                currentUserTurnBuffer.append(filtered)
                val userText = currentUserTurnBuffer.toString().trim()
                if (userText.isNotBlank()) {
                    lastUserUtterance = userText
                }
                hasPendingUserTurn = true
                silentWatchdogAttempt = 0
                scheduleSilentResponseWatchdog()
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
                markConversationActivity()
                clearSilentResponseWatchdog()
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
                markConversationActivity()
                clearSilentResponseWatchdog()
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
                markConversationActivity()
                clearSilentResponseWatchdog()
                cancelMicSilenceTimeout()
                cancelOverlayAutoHideTimer()
                finalizeStreamingTurns()
                activeToolJob = scope.launch {
                    executeToolCalls(session, event.calls)
                }
            }

            is LiveAssistantEvent.ToolCallCancelled -> {
                Log.i(TAG, "Tool call cancelled by server: ${event.ids}")
            }

            is LiveAssistantEvent.TurnComplete -> {
                clearSilentResponseWatchdog()
                markConversationActivity()
                finalizeStreamingTurns()
                if (isAudioPlaybackBusy) {
                    turnCompletedWaitingPlayback = true
                } else {
                    audioEngine.setSpeakingOutput(false)
                    onAssistantTurnFinished()
                }
            }

            is LiveAssistantEvent.SessionGoingAway -> {
                if (_uiState.value.isTaskRunning || longTaskModeActive) {
                    Log.i(TAG, "Received GoAway during active task; silently rotating WebSocket without cancelling task.")
                    scope.launch {
                        silentlyReconnectLiveSessionDuringTask()
                    }
                } else {
                    Log.i(TAG, "Received Gemini GoAway signal; closing WebSocket and overlay cleanly.")
                    closeSessionAndHideOverlay()
                }
            }
        }
    }

    private fun onPlaybackQueueDrainedIfTurnComplete() {
        if (!turnCompletedWaitingPlayback) return
        turnCompletedWaitingPlayback = false
        scope.launch {
            delay(250L)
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
        if (longTaskModeActive) {
            // Task is ongoing; keep timers paused and resume mic after 250ms echo guard
            resumeMicAfterTaskStep()
            _uiState.update { state ->
                if (state.sessionState !is VoiceSessionState.Idle &&
                    state.sessionState !is VoiceSessionState.Error
                ) {
                    state.copy(sessionState = VoiceSessionState.Listening)
                } else state
            }
            scheduleLongTaskContinuationWatchdog()
            return
        }

        _uiState.update { state ->
            if (state.sessionState !is VoiceSessionState.Idle &&
                state.sessionState !is VoiceSessionState.Error
            ) {
                state.copy(
                    isTaskRunning = false,
                    activeTaskDescription = null,
                    sessionState = VoiceSessionState.Listening
                )
            } else state
        }
        resumeMicAfterTaskStep()
        markConversationActivity()
        // Unified 40-second silence rule: keep mic & floating avatar active for 40s of silence, then close both together
        reset40SecondSilenceTimeout()
        scheduleFloatingCaptionHide()
    }

    private fun markConversationActivity() {
        lastActivityAtMs = SystemClock.uptimeMillis()
    }

    private fun handleLocalBargeIn() {
        Log.i(TAG, "Full-duplex barge-in detected; interrupting Jarvis playback immediately.")
        audioEngine.clearPlaybackBuffer()
        audioEngine.setSpeakingOutput(false)
        isAudioPlaybackBusy = false
        turnCompletedWaitingPlayback = false
        finalizeStreamingTurns()
        markConversationActivity()
        hasPendingUserTurn = true
        silentWatchdogAttempt = 0
        _uiState.update {
            it.copy(
                sessionState = VoiceSessionState.Listening,
                outputLevel = 0f,
                outputBands = List(24) { 0f }
            )
        }
        reset40SecondSilenceTimeout()
        scheduleSilentResponseWatchdog()
        scheduleFloatingCaptionHide()
    }

    private fun scheduleSilentResponseWatchdog(delayMs: Long = SILENT_RESPONSE_WATCHDOG_MS) {
        if (!hasPendingUserTurn || isToolCallInFlight || isReconnectingTaskSession || longTaskModeActive) {
            return
        }
        silentResponseWatchdogJob?.cancel()
        silentResponseWatchdogJob = scope.launch {
            delay(delayMs)
            val state = _uiState.value
            if (!hasPendingUserTurn || isToolCallInFlight || isReconnectingTaskSession || longTaskModeActive ||
                isAudioPlaybackBusy ||
                state.sessionState is VoiceSessionState.Speaking ||
                state.sessionState is VoiceSessionState.ExecutingTool ||
                state.sessionState is VoiceSessionState.Idle ||
                state.sessionState is VoiceSessionState.Error
            ) {
                return@launch
            }
            val session = liveSession ?: return@launch
            if (silentWatchdogAttempt == 0) {
                silentWatchdogAttempt = 1
                Log.i(TAG, "Silent non-response watchdog triggered (attempt 1); sending nudge.")
                _uiState.update { cur ->
                    if (cur.sessionState !is VoiceSessionState.Idle &&
                        cur.sessionState !is VoiceSessionState.Error
                    ) {
                        cur.copy(sessionState = VoiceSessionState.Thinking)
                    } else cur
                }
                withContext(Dispatchers.IO) {
                    runCatching {
                        repository.sendTextPrompt(
                            session = session,
                            text = "[System: User just spoke. Respond immediately or call the appropriate tool.]",
                            turnComplete = true
                        )
                    }.onFailure { err ->
                        Log.w(TAG, "Silent watchdog nudge failed", err)
                    }
                }
                scheduleSilentResponseWatchdog(SILENT_RESPONSE_RETRY_MS)
            } else {
                Log.w(TAG, "Silent non-response watchdog triggered (attempt 2); silently reconnecting WebSocket.")
                val utteranceToReplay = lastUserUtterance.trim()
                clearSilentResponseWatchdog()
                silentlyReconnectAfterSilence(utteranceToReplay)
            }
        }
    }

    private fun clearSilentResponseWatchdog() {
        silentResponseWatchdogJob?.cancel()
        silentResponseWatchdogJob = null
        hasPendingUserTurn = false
        silentWatchdogAttempt = 0
    }

    private fun silentlyReconnectAfterSilence(utteranceToReplay: String) {
        if (isReconnectingTaskSession) return
        val currentState = _uiState.value
        if (currentState.sessionState is VoiceSessionState.Idle ||
            currentState.sessionState is VoiceSessionState.Error
        ) return
        isReconnectingTaskSession = true
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            try {
                val apiKey = apiKeyManager.getActiveKey()
                if (apiKey.isBlank()) return@launch

                receiveJob?.cancel()
                receiveJob = null
                micSendJob?.cancel()
                micSendJob = null
                micStreamChannel?.close()
                micStreamChannel = null
                val oldSession = liveSession
                liveSession = null
                if (oldSession != null) {
                    runCatching { oldSession.close() }
                }

                val state = _uiState.value
                val newSession = runCatching {
                    repository.connectLiveSession(
                        apiKey = apiKey,
                        voice = state.selectedVoice,
                        hindiCaptionsEnabled = state.hindiCaptionEnabled,
                        savedMemories = memoryStore.getAllMemories(),
                        recentTurns = memoryStore.getRecentTurns(10)
                    )
                }.onFailure { err ->
                    Log.w(TAG, "Silent reconnect after non-response failed", err)
                }.getOrNull() ?: return@launch

                liveSession = newSession
                receiveJob = launchReceiveJob(newSession)
                if (!_uiState.value.isMicPausedForTask && sessionHasMicPermission && !userManuallyMuted) {
                    attachLiveMicStream(newSession)
                }
                if (utteranceToReplay.isNotBlank()) {
                    markConversationActivity()
                    _uiState.update { it.copy(sessionState = VoiceSessionState.Thinking) }
                    withContext(Dispatchers.IO) {
                        runCatching {
                            repository.sendTextPrompt(newSession, utteranceToReplay, turnComplete = true)
                        }
                    }
                } else {
                    _uiState.update { it.copy(sessionState = VoiceSessionState.Listening) }
                    markConversationActivity()
                    reset40SecondSilenceTimeout()
                }
                Log.i(TAG, "Silently reconnected Gemini Live after non-response.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Silent reconnect after non-response threw error", e)
            } finally {
                isReconnectingTaskSession = false
            }
        }
    }

    private fun reset40SecondSilenceTimeout() {
        if (_uiState.value.isTaskRunning || longTaskModeActive) {
            cancelMicSilenceTimeout()
            return
        }
        micTimeoutJob?.cancel()
        micTimeoutJob = scope.launch {
            var remaining = MIC_AND_OVERLAY_SILENCE_TIMEOUT_SECONDS
            while (remaining > 0) {
                val state = _uiState.value
                if (state.isTaskRunning || longTaskModeActive) {
                    _uiState.update { it.copy(micTimeoutRemainingSeconds = null) }
                    return@launch
                }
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
                if (lastActivityAtMs > 0L && (SystemClock.uptimeMillis() - lastActivityAtMs) < 2000L) {
                    remaining = MIC_AND_OVERLAY_SILENCE_TIMEOUT_SECONDS
                }
                _uiState.update { it.copy(micTimeoutRemainingSeconds = remaining) }
                delay(1000L)
                remaining--
            }
            closeSessionAndHideOverlay()
        }
    }

    private fun cancelMicSilenceTimeout() {
        micTimeoutJob?.cancel()
        micTimeoutJob = null
        if (_uiState.value.micTimeoutRemainingSeconds != null) {
            _uiState.update { it.copy(micTimeoutRemainingSeconds = null) }
        }
    }

    private fun closeSessionAndHideOverlay() {
        if (_uiState.value.isTaskRunning || longTaskModeActive) {
            Log.i(TAG, "Ignoring idle timeout because a long-running task is active.")
            return
        }
        Log.i(TAG, "40-second silence timeout or GoAway: closing Gemini Live session, mic & floating avatar simultaneously.")
        endVoiceSession(closeConsole = false, hideOverlay = true)
    }

    private fun start40SecondOverlayAutoHideTimer() {
        if (_uiState.value.isTaskRunning || longTaskModeActive) {
            cancelOverlayAutoHideTimer()
            return
        }
        overlayAutoHideJob?.cancel()
        overlayAutoHideJob = scope.launch {
            for (remaining in OVERLAY_AUTO_HIDE_SECONDS downTo 1) {
                if (_uiState.value.isTaskRunning || longTaskModeActive) {
                    _uiState.update { it.copy(autoHideCountdownSeconds = null) }
                    return@launch
                }
                if (!_uiState.value.isFloatingOverlayVisible) {
                    _uiState.update { it.copy(autoHideCountdownSeconds = null) }
                    return@launch
                }
                _uiState.update { it.copy(autoHideCountdownSeconds = remaining) }
                delay(1000L)
            }
            Log.i(TAG, "40-second overlay auto-hide finished; removing floating avatar via WindowManager.")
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

    fun cancelActiveLongTask() {
        if (!_uiState.value.isTaskRunning && !longTaskModeActive && activeToolJob?.isActive != true) {
            return
        }
        Log.i(TAG, "Single-tap avatar cancel: stopping active task immediately.")
        longTaskModeActive = false
        isReconnectingTaskSession = false
        taskContinuationNudgesSent = 0
        continuationNudgeJob?.cancel()
        continuationNudgeJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        activeToolJob?.cancel()
        activeToolJob = null
        taskProgressHistory.clear()

        audioEngine.clearPlaybackBuffer()
        audioEngine.setSpeakingOutput(false)
        isAudioPlaybackBusy = false
        turnCompletedWaitingPlayback = false

        val currentSession = liveSession
        _uiState.update {
            it.copy(
                isTaskRunning = false,
                activeTaskDescription = null,
                liveTaskStatusPill = "",
                isMicPausedForTask = false,
                lastActionSummary = "Task stopped",
                liveAssistantSubtitle = "Task stopped",
                floatingCaptionText = if (it.hindiCaptionEnabled) "टास्क रोक दिया गया" else "Task stopped",
                outputLevel = 0f,
                outputBands = List(24) { 0f },
                sessionState = if (currentSession != null) VoiceSessionState.Listening else VoiceSessionState.Idle
            )
        }

        speakOffline("Task stopped")

        clearSilentResponseWatchdog()
        if (currentSession != null) {
            resumeMicAfterTaskStep()
            markConversationActivity()
            reset40SecondSilenceTimeout()
        } else {
            cancelMicSilenceTimeout()
            if (_uiState.value.isFloatingOverlayVisible) {
                start40SecondOverlayAutoHideTimer()
            }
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

    private fun buildTaskCheckpoint(): String? {
        val desc = _uiState.value.activeTaskDescription
        if (!longTaskModeActive && desc.isNullOrBlank() && taskProgressHistory.isEmpty()) return null
        return buildString {
            if (!desc.isNullOrBlank()) {
                appendLine("Task: $desc")
            }
            if (taskProgressHistory.isNotEmpty()) {
                appendLine("Completed steps so far: ${taskProgressHistory.takeLast(15).joinToString(" -> ")}")
            }
        }.trim()
    }

    private fun silentlyReconnectLiveSessionDuringTask() {
        if (isReconnectingTaskSession || (!_uiState.value.isTaskRunning && !longTaskModeActive)) return
        isReconnectingTaskSession = true

        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            try {
                val apiKey = apiKeyManager.getActiveKey()
                if (apiKey.isBlank()) {
                    return@launch
                }

                // Close expired WebSocket cleanly without touching activeToolJob or WakeLock
                receiveJob?.cancel()
                receiveJob = null
                micSendJob?.cancel()
                micSendJob = null
                micStreamChannel?.close()
                micStreamChannel = null
                val oldSession = liveSession
                liveSession = null
                if (oldSession != null) {
                    runCatching { oldSession.close() }
                }

                val checkpoint = buildTaskCheckpoint()
                val state = _uiState.value
                var connectedSession: LiveAssistantSession? = null
                for (attempt in 1..3) {
                    currentCoroutineContext().ensureActive()
                    val candidate = runCatching {
                        repository.connectLiveSession(
                            apiKey = apiKey,
                            voice = state.selectedVoice,
                            hindiCaptionsEnabled = state.hindiCaptionEnabled,
                            savedMemories = memoryStore.getAllMemories(),
                            recentTurns = memoryStore.getRecentTurns(10),
                            activeTaskCheckpoint = checkpoint
                        )
                    }.onFailure { err ->
                        Log.w(TAG, "Mid-task reconnect attempt $attempt failed", err)
                    }.getOrNull()

                    if (candidate != null) {
                        connectedSession = candidate
                        break
                    }
                    delay(1200L * attempt)
                }

                val newSession = connectedSession ?: run {
                    Log.e(TAG, "Exhausted mid-task WebSocket reconnect retries")
                    return@launch
                }

                liveSession = newSession
                receiveJob = launchReceiveJob(newSession)

                if (!_uiState.value.isMicPausedForTask && sessionHasMicPermission && !userManuallyMuted) {
                    attachLiveMicStream(newSession)
                }

                if (activeToolJob?.isActive != true && longTaskModeActive) {
                    val resumePrompt = "[Session rotated seamlessly. Continue active task '${_uiState.value.activeTaskDescription ?: "task"}'. Completed steps: ${taskProgressHistory.takeLast(10).joinToString("; ")}. Inspect screen if needed and proceed without stopping until done, then call finish_long_task.]"
                    withContext(Dispatchers.IO) {
                        runCatching {
                            repository.sendTextPrompt(newSession, resumePrompt, turnComplete = true)
                        }
                    }
                }
                Log.i(TAG, "Silently reconnected Gemini Live session mid-task.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Silent mid-task WebSocket reconnect failed", e)
            } finally {
                isReconnectingTaskSession = false
            }
        }
    }

    private fun scheduleLongTaskContinuationWatchdog() {
        if (!longTaskModeActive || isToolCallInFlight || activeToolJob?.isActive == true || isReconnectingTaskSession) {
            return
        }
        if (taskContinuationNudgesSent >= MAX_TASK_CONTINUATION_NUDGES) {
            Log.w(TAG, "Reached max continuation nudges ($MAX_TASK_CONTINUATION_NUDGES); waiting for user input.")
            return
        }
        continuationNudgeJob?.cancel()
        continuationNudgeJob = scope.launch {
            delay(350L)
            if (!longTaskModeActive || isToolCallInFlight || activeToolJob?.isActive == true || isReconnectingTaskSession) {
                return@launch
            }
            val session = liveSession ?: return@launch
            if (taskContinuationNudgesSent >= MAX_TASK_CONTINUATION_NUDGES) return@launch
            taskContinuationNudgesSent++
            val taskLabel = _uiState.value.activeTaskDescription?.ifBlank { "Active task" } ?: "Active task"
            val nudge = "[System: Long task '$taskLabel' is still active. Inspect current_screen_elements, perform the next required step, or call wait_seconds if still generating/loading. Call finish_long_task only when completely done.]"
            Log.i(TAG, "Continuation watchdog nudge #$taskContinuationNudgesSent/$MAX_TASK_CONTINUATION_NUDGES for '$taskLabel'")
            _uiState.update { state ->
                if (state.sessionState !is VoiceSessionState.Idle &&
                    state.sessionState !is VoiceSessionState.Error
                ) {
                    state.copy(sessionState = VoiceSessionState.Thinking)
                } else state
            }
            withContext(Dispatchers.IO) {
                runCatching {
                    repository.sendTextPrompt(session, nudge, turnComplete = true)
                }.onFailure { err ->
                    Log.w(TAG, "Failed to send continuation watchdog nudge", err)
                }
            }
        }
    }

    private suspend fun executeToolCalls(
        originalSession: LiveAssistantSession,
        calls: List<GeminiToolCall>
    ) {
        toolExecutionMutex.withLock {
            currentCoroutineContext().ensureActive()

            isToolCallInFlight = true
            continuationNudgeJob?.cancel()
            continuationNudgeJob = null
            cancelMicSilenceTimeout()
            cancelOverlayAutoHideTimer()
            pauseMicForSilentTaskStep()

            try {
                markConversationActivity()
                val startsLongTask = calls.firstOrNull { it.name == "begin_long_task" }
                val hasActionTool = calls.any { it.name !in READ_ONLY_TOOLS }
                if (startsLongTask != null) {
                    val desc = startsLongTask.args.optString("task_description").ifBlank { "Long-running task" }
                    longTaskModeActive = true
                    taskContinuationNudgesSent = 0
                    taskProgressHistory.clear()
                    _uiState.update {
                        it.copy(
                            isTaskRunning = true,
                            activeTaskDescription = desc,
                            liveTaskStatusPill = it.liveTaskStatusPill.ifBlank { "टास्क शुरू कर रहा हूँ..." }
                        )
                    }
                } else if (hasActionTool) {
                    val firstAction = calls.first { it.name !in READ_ONLY_TOOLS }
                    if (!longTaskModeActive) {
                        taskContinuationNudgesSent = 0
                    }
                    longTaskModeActive = true
                    _uiState.update {
                        it.copy(
                            isTaskRunning = true,
                            activeTaskDescription = it.activeTaskDescription?.takeIf { d -> d.isNotBlank() }
                                ?: friendlyToolLabel(firstAction.name),
                            liveTaskStatusPill = it.liveTaskStatusPill.ifBlank { "टास्क चल रहा है..." }
                        )
                    }
                }

                val responses = mutableListOf<GeminiToolResponse>()
                val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

                for ((index, call) in calls.withIndex()) {
                    currentCoroutineContext().ensureActive()

                    if (call.name != "update_task_status") {
                        if (index > 0 && calls[index - 1].name != "update_task_status") {
                            delay(300L)
                        } else if (index == 0 && lastToolFinishedAtMs > 0L) {
                            val sinceLast = SystemClock.uptimeMillis() - lastToolFinishedAtMs
                            if (sinceLast in 0L until 300L) {
                                delay(300L - sinceLast)
                            }
                        }
                    }

                    if (call.name == "update_task_status") {
                        val statusText = call.args.optString("statusText").trim().ifBlank { "कार्य प्रगति पर है..." }
                        _uiState.update {
                            it.copy(
                                isTaskRunning = true,
                                liveTaskStatusPill = statusText
                            )
                        }
                    } else if (call.name == "wait_seconds") {
                        val note = call.args.optString("status_note").trim()
                        if (note.isNotBlank() && _uiState.value.liveTaskStatusPill.isBlank()) {
                            _uiState.update { it.copy(liveTaskStatusPill = note) }
                        }
                    } else if (call.name == "finish_long_task") {
                        longTaskModeActive = false
                        taskContinuationNudgesSent = 0
                        _uiState.update { it.copy(liveTaskStatusPill = "") }
                    }

                    _uiState.update {
                        it.copy(
                            sessionState = VoiceSessionState.ExecutingTool(friendlyToolLabel(call.name)),
                            lastActionSummary = "Running ${friendlyToolLabel(call.name)}…"
                        )
                    }

                    val isRetryableUiAction = call.name == "tap_element" ||
                        call.name == "tap_coordinates" ||
                        call.name == "tap_screen" ||
                        call.name == "type_text"

                    val result = if (isRetryableUiAction) {
                        val firstAttempt = toolExecutor.execute(call.name, call.args, settleAndObserve = false)
                        val finalAttempt = if (!firstAttempt.success) {
                            Log.i(TAG, "UI action '${call.name}' failed (${firstAttempt.summary}); waiting 1200ms, re-inspecting, and retrying once.")
                            delay(1200L)
                            JarvisAccessibilityService.instance?.getDetailedScreenElements(maxItems = 65)
                            toolExecutor.execute(call.name, call.args, settleAndObserve = false)
                        } else {
                            firstAttempt
                        }
                        toolExecutor.settleAndAttachScreenObservation(call.name, finalAttempt)
                    } else {
                        toolExecutor.execute(call.name, call.args, settleAndObserve = true)
                    }

                    lastToolFinishedAtMs = SystemClock.uptimeMillis()
                    taskProgressHistory.add("${call.name}: ${result.summary}")
                    if (taskProgressHistory.size > 30) {
                        taskProgressHistory.removeAt(0)
                    }

                    if (call.name == "save_memory" || call.name == "delete_memory") {
                        refreshMemories()
                    }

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

                currentCoroutineContext().ensureActive()
                refreshCapabilities()

                // Wait briefly if WebSocket is mid-silent-rotation
                var waitCount = 0
                while (isReconnectingTaskSession && waitCount < 75) {
                    delay(200L)
                    waitCount++
                }

                val targetSession = liveSession
                if (targetSession != null) {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            if (targetSession === originalSession) {
                                repository.sendToolResponses(targetSession, responses)
                            } else {
                                val summaryText = responses.joinToString("; ") {
                                    "${it.name}: ${it.response.optString("message")}"
                                }
                                repository.sendTextPrompt(
                                    session = targetSession,
                                    text = "[Resumed task '${_uiState.value.activeTaskDescription ?: "task"}'. Completed step(s): $summaryText. Continue or confirm completion.]",
                                    turnComplete = true
                                )
                            }
                        }.onFailure { e ->
                            Log.e(TAG, "Failed to send tool responses", e)
                        }
                    }
                }

                val finishedLongTask = calls.any { it.name == "finish_long_task" }
                _uiState.update { state ->
                    val keepRunning = longTaskModeActive && !finishedLongTask
                    val nextSessionState = if (state.sessionState is VoiceSessionState.ExecutingTool) {
                        VoiceSessionState.Thinking
                    } else {
                        state.sessionState
                    }
                    state.copy(
                        isTaskRunning = keepRunning,
                        activeTaskDescription = if (keepRunning) state.activeTaskDescription else null,
                        liveTaskStatusPill = if (keepRunning) state.liveTaskStatusPill else "",
                        sessionState = nextSessionState
                    )
                }
            } finally {
                isToolCallInFlight = false
            }
        }
    }

    private fun friendlyToolLabel(name: String): String = when (name) {
        "open_app" -> "Open App"
        "open_url" -> "Open URL"
        "make_phone_call" -> "Phone Call"
        "send_message" -> "Send Message"
        "control_device_setting" -> "Device Setting"
        "control_media" -> "Media Control"
        "get_device_status" -> "System Status"
        "search_web" -> "Web Search"
        "get_screen_elements", "read_screen_elements" -> "Inspect Screen"
        "get_full_screen_text" -> "Read Full Text"
        "copy_to_clipboard" -> "Copy Clipboard"
        "tap_element", "tap_screen" -> "Tap Element"
        "tap_coordinates" -> "Tap Coordinates"
        "type_text" -> "Type Text"
        "scroll_screen" -> "Scroll Screen"
        "system_navigation" -> "Navigation"
        "save_memory" -> "Save Memory"
        "delete_memory" -> "Delete Memory"
        "set_reminder" -> "Set Reminder"
        "begin_long_task" -> "Start Long Task"
        "update_task_status" -> "Task Status"
        "wait_seconds" -> "Task Wait"
        "finish_long_task" -> "Finish Task"
        else -> name
    }

    private fun finalizeStreamingTurns() {
        finalizeUserTurn()
        finalizeAssistantTurn()
    }

    private fun finalizeUserTurn() {
        if (currentUserTurnBuffer.isEmpty()) return
        val finalized = currentUserTurnBuffer.toString().trim()
        currentUserTurnBuffer.clear()
        if (finalized.isNotBlank()) {
            memoryStore.appendTurn("User", finalized)
        }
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
        val finalized = currentAssistantTurnBuffer.toString().trim()
        currentAssistantTurnBuffer.clear()
        if (finalized.isNotBlank()) {
            memoryStore.appendTurn("Jarvis", finalized)
        }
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
        userManuallyMuted = newMuted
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

        memoryStore.appendTurn("User", trimmed)
        lastUserUtterance = trimmed
        markConversationActivity()
        hasPendingUserTurn = true
        silentWatchdogAttempt = 0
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
        scheduleSilentResponseWatchdog()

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
                isMicPausedForTask = false,
                isTaskRunning = false,
                activeTaskDescription = null,
                liveTaskStatusPill = "",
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
        longTaskModeActive = false
        isReconnectingTaskSession = false
        isToolCallInFlight = false
        taskContinuationNudgesSent = 0
        hasPendingUserTurn = false
        silentWatchdogAttempt = 0
        lastUserUtterance = ""
        wasSpeechActiveLastFrame = false
        silentResponseWatchdogJob?.cancel()
        silentResponseWatchdogJob = null
        continuationNudgeJob?.cancel()
        continuationNudgeJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        activeToolJob?.cancel()
        activeToolJob = null
        taskProgressHistory.clear()
        connectJob?.cancel()
        connectJob = null
        micSendJob?.cancel()
        micSendJob = null
        micStreamChannel?.close()
        micStreamChannel = null
        timerJob?.cancel()
        timerJob = null
        receiveJob?.cancel()
        receiveJob = null
        outputDecayJob?.cancel()
        outputDecayJob = null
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
