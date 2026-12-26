package com.example.ai

import android.util.Base64
import android.util.Log
import com.example.memory.PersistedTurn
import com.example.memory.SavedMemory
import com.example.model.AssistantVoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "JarvisAiRepository"
private const val LIVE_WS_BASE_URL =
    "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

private val LIVE_MODEL_CANDIDATES = listOf(
    "models/gemini-3.1-flash-live-preview",
    "models/gemini-2.5-flash-native-audio-preview-12-2025"
)

private const val LIVE_SETUP_TIMEOUT_MS = 15_000L

data class GeminiToolCall(
    val id: String,
    val name: String,
    val args: JSONObject
)

data class GeminiToolResponse(
    val id: String,
    val name: String,
    val response: JSONObject
)

sealed interface LiveAssistantEvent {
    data class AudioOutput(val pcmBytes: ByteArray) : LiveAssistantEvent
    data class UserTranscriptDelta(val text: String) : LiveAssistantEvent
    data class AssistantTranscriptDelta(val text: String) : LiveAssistantEvent
    data class AssistantTextDelta(val text: String) : LiveAssistantEvent
    data class ToolCallRequested(val calls: List<GeminiToolCall>) : LiveAssistantEvent
    data class ToolCallCancelled(val ids: List<String>) : LiveAssistantEvent
    data object TurnComplete : LiveAssistantEvent
    data object Interrupted : LiveAssistantEvent
    data object SessionGoingAway : LiveAssistantEvent
}

private class LiveConnectException(
    val code: Int,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

class LiveAssistantSession internal constructor(
    private val webSocket: WebSocket,
    private val eventChannel: Channel<LiveAssistantEvent>,
    private val isClosed: AtomicBoolean
) {
    private val audioPacketCounter = AtomicInteger(0)

    fun events(): Flow<LiveAssistantEvent> = eventChannel.receiveAsFlow()

    internal fun nextAudioPacketCount(): Int = audioPacketCounter.incrementAndGet()

    internal fun sendJson(payload: JSONObject) {
        if (isClosed.get()) return
        val sent = webSocket.send(payload.toString())
        if (!sent) {
            throw IOException("Failed to enqueue WebSocket message; connection may be closing.")
        }
    }

    fun close() {
        if (isClosed.compareAndSet(false, true)) {
            runCatching { webSocket.close(1000, "Session ended by user") }
            eventChannel.close()
        }
    }
}

class JarvisAiRepository {

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    suspend fun connectLiveSession(
        apiKey: String,
        voice: AssistantVoice,
        hindiCaptionsEnabled: Boolean,
        savedMemories: List<SavedMemory> = emptyList(),
        recentTurns: List<PersistedTurn> = emptyList(),
        activeTaskCheckpoint: String? = null
    ): LiveAssistantSession {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            throw IllegalStateException("No Gemini API key configured. Open Settings to enter your key.")
        }

        val systemPrompt = buildJarvisInstruction(
            voice = voice,
            hindiCaptionsEnabled = hindiCaptionsEnabled,
            savedMemories = savedMemories,
            recentTurns = recentTurns,
            activeTaskCheckpoint = activeTaskCheckpoint
        )
        var lastError: Exception? = null

        for ((index, modelName) in LIVE_MODEL_CANDIDATES.withIndex()) {
            try {
                return openAndSetupLiveSession(
                    apiKey = cleanKey,
                    modelName = modelName,
                    voice = voice,
                    systemPrompt = systemPrompt
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val hasNext = index < LIVE_MODEL_CANDIDATES.lastIndex
                if (!hasNext || !shouldFallbackLiveModel(e)) {
                    throw e
                }
                Log.w(TAG, "Live model $modelName unavailable (${e.message}); trying fallback model.")
            }
        }

        throw lastError ?: IllegalStateException("Could not connect to Gemini Live API.")
    }

    private suspend fun openAndSetupLiveSession(
        apiKey: String,
        modelName: String,
        voice: AssistantVoice,
        systemPrompt: String
    ): LiveAssistantSession {
        val encodedKey = withContext(Dispatchers.IO) {
            URLEncoder.encode(apiKey, "UTF-8")
        }
        val request = Request.Builder()
            .url("$LIVE_WS_BASE_URL?key=$encodedKey")
            .build()

        val eventChannel = Channel<LiveAssistantEvent>(Channel.UNLIMITED)
        val setupDeferred = CompletableDeferred<Unit>()
        val isClosed = AtomicBoolean(false)

        val setupPayload = JSONObject().apply {
            put(
                "setup",
                JSONObject().apply {
                    put("model", modelName)
                    put(
                        "generationConfig",
                        JSONObject().apply {
                            put("responseModalities", JSONArray().put("AUDIO"))
                            put(
                                "speechConfig",
                                JSONObject().apply {
                                    put(
                                        "voiceConfig",
                                        JSONObject().apply {
                                            put(
                                                "prebuiltVoiceConfig",
                                                JSONObject().apply {
                                                    put("voiceName", voice.apiName)
                                                }
                                            )
                                        }
                                    )
                                }
                            )
                        }
                    )
                    put(
                        "systemInstruction",
                        JSONObject().apply {
                            put(
                                "parts",
                                JSONArray().put(JSONObject().apply { put("text", systemPrompt) })
                            )
                        }
                    )
                    put(
                        "realtimeInputConfig",
                        JSONObject().apply {
                            put(
                                "automaticActivityDetection",
                                JSONObject().apply {
                                    put("disabled", false)
                                    put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                                    put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                                    put("silenceDurationMs", 450)
                                }
                            )
                        }
                    )
                    put("tools", JarvisToolsSchema.buildToolsArray())
                    put("inputAudioTranscription", JSONObject())
                    put("outputAudioTranscription", JSONObject())
                }
            )
        }

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "WebSocket opened for model=$modelName")
                val sent = webSocket.send(setupPayload.toString())
                if (!sent) {
                    val err = LiveConnectException(0, "Failed to send Gemini Live setup message.")
                    setupDeferred.completeExceptionally(err)
                    if (isClosed.compareAndSet(false, true)) {
                        eventChannel.close(err)
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerPayload(text, setupDeferred, eventChannel, isClosed)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerPayload(bytes.utf8(), setupDeferred, eventChannel, isClosed)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
                val cleanReason = reason.ifBlank { "Live session closed (code $code)." }
                if (!setupDeferred.isCompleted) {
                    setupDeferred.completeExceptionally(LiveConnectException(code, cleanReason))
                }
                if (isClosed.compareAndSet(false, true)) {
                    val closeCause = if (code == 1000 || code == 1001) {
                        null
                    } else {
                        LiveConnectException(code, cleanReason)
                    }
                    eventChannel.close(closeCause)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val cleanReason = reason.ifBlank { "Live session closed (code $code)." }
                if (!setupDeferred.isCompleted) {
                    setupDeferred.completeExceptionally(LiveConnectException(code, cleanReason))
                }
                if (isClosed.compareAndSet(false, true)) {
                    val closeCause = if (code == 1000 || code == 1001) {
                        null
                    } else {
                        LiveConnectException(code, cleanReason)
                    }
                    eventChannel.close(closeCause)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val httpCode = response?.code ?: 0
                val serverMessage = runCatching { response?.body?.string() }
                    .getOrNull()
                    ?.let(::extractApiErrorMessage)
                val friendlyMessage = when {
                    !serverMessage.isNullOrBlank() -> serverMessage
                    httpCode == 401 || httpCode == 403 ->
                        "Gemini API key was rejected (HTTP $httpCode). Check your key in Settings."
                    httpCode > 0 ->
                        "Gemini Live connection failed (HTTP $httpCode)."
                    else -> t.localizedMessage ?: "Could not connect to Gemini Live API."
                }
                Log.e(TAG, "Gemini Live WebSocket failure (HTTP $httpCode): $friendlyMessage", t)
                val err = LiveConnectException(httpCode, friendlyMessage, t)
                if (!setupDeferred.isCompleted) {
                    setupDeferred.completeExceptionally(err)
                }
                if (isClosed.compareAndSet(false, true)) {
                    eventChannel.close(err)
                }
            }
        }

        val webSocket = httpClient.newWebSocket(request, listener)
        val session = LiveAssistantSession(webSocket, eventChannel, isClosed)

        try {
            withTimeout(LIVE_SETUP_TIMEOUT_MS) {
                setupDeferred.await()
            }
            Log.i(TAG, "Setup complete for model=$modelName")
            return session
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            session.close()
            throw IllegalStateException("Timed out connecting to Gemini Live API.", e)
        } catch (e: CancellationException) {
            session.close()
            throw e
        } catch (e: Exception) {
            session.close()
            throw e
        }
    }

    private fun handleServerPayload(
        rawJson: String,
        setupDeferred: CompletableDeferred<Unit>,
        eventChannel: Channel<LiveAssistantEvent>,
        isClosed: AtomicBoolean
    ) {
        try {
            val json = JSONObject(rawJson)

            if (json.has("error")) {
                val errObj = json.optJSONObject("error")
                val code = errObj?.optInt("code", 0) ?: 0
                val msg = errObj?.optString("message").orEmpty()
                    .ifBlank { "Gemini Live API returned an error." }
                val err = LiveConnectException(code, msg)
                if (!setupDeferred.isCompleted) {
                    setupDeferred.completeExceptionally(err)
                }
                if (isClosed.compareAndSet(false, true)) {
                    eventChannel.close(err)
                }
                return
            }

            if (json.has("setupComplete")) {
                setupDeferred.complete(Unit)
                return
            }

            if (json.has("goAway")) {
                eventChannel.trySend(LiveAssistantEvent.SessionGoingAway)
                return
            }

            if (json.has("toolCall")) {
                val functionCalls = json.optJSONObject("toolCall")?.optJSONArray("functionCalls")
                if (functionCalls != null && functionCalls.length() > 0) {
                    val calls = buildList {
                        for (i in 0 until functionCalls.length()) {
                            val obj = functionCalls.optJSONObject(i) ?: continue
                            val id = obj.optString("id")
                            val name = obj.optString("name")
                            val args = obj.optJSONObject("args") ?: JSONObject()
                            if (name.isNotBlank()) {
                                add(GeminiToolCall(id = id, name = name, args = args))
                            }
                        }
                    }
                    if (calls.isNotEmpty()) {
                        eventChannel.trySend(LiveAssistantEvent.ToolCallRequested(calls))
                    }
                }
            }

            if (json.has("toolCallCancellation")) {
                val idsArray = json.optJSONObject("toolCallCancellation")?.optJSONArray("ids")
                if (idsArray != null) {
                    val ids = (0 until idsArray.length()).mapNotNull { idsArray.optString(it).takeIf(String::isNotBlank) }
                    if (ids.isNotEmpty()) {
                        eventChannel.trySend(LiveAssistantEvent.ToolCallCancelled(ids))
                    }
                }
            }

            val serverContent = json.optJSONObject("serverContent") ?: return

            if (serverContent.optBoolean("interrupted", false)) {
                eventChannel.trySend(LiveAssistantEvent.Interrupted)
            }

            serverContent.optJSONObject("inputTranscription")
                ?.optString("text")
                ?.takeIf { it.isNotEmpty() }
                ?.let { text ->
                    eventChannel.trySend(LiveAssistantEvent.UserTranscriptDelta(text))
                }

            serverContent.optJSONObject("outputTranscription")
                ?.optString("text")
                ?.takeIf { it.isNotEmpty() }
                ?.let { text ->
                    eventChannel.trySend(LiveAssistantEvent.AssistantTranscriptDelta(text))
                }

            val parts = serverContent.optJSONObject("modelTurn")?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val inlineData = part.optJSONObject("inlineData")
                    if (inlineData != null) {
                        val mimeType = inlineData.optString("mimeType")
                        val b64 = inlineData.optString("data")
                        if (mimeType.startsWith("audio/pcm") && b64.isNotEmpty()) {
                            val pcmBytes = Base64.decode(b64, Base64.DEFAULT)
                            eventChannel.trySend(LiveAssistantEvent.AudioOutput(pcmBytes))
                        }
                    } else if (part.has("text")) {
                        val text = part.optString("text")
                        val isThought = part.optBoolean("thought", false)
                        if (text.isNotBlank() && !isThought) {
                            eventChannel.trySend(LiveAssistantEvent.AssistantTextDelta(text))
                        }
                    }
                }
            }

            if (serverContent.optBoolean("turnComplete", false)) {
                eventChannel.trySend(LiveAssistantEvent.TurnComplete)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse Gemini Live server message", e)
        }
    }

    suspend fun collectLiveEvents(
        session: LiveAssistantSession,
        onEvent: (LiveAssistantEvent) -> Unit
    ) {
        session.events().collect { event ->
            onEvent(event)
        }
    }

    fun sendRealtimeAudio(session: LiveAssistantSession, pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        val encoded = Base64.encodeToString(pcmBytes, Base64.NO_WRAP)
        val payload = JSONObject().apply {
            put(
                "realtimeInput",
                JSONObject().apply {
                    put(
                        "audio",
                        JSONObject().apply {
                            put("mimeType", "audio/pcm;rate=16000")
                            put("data", encoded)
                        }
                    )
                }
            )
        }
        session.sendJson(payload)
        val count = session.nextAudioPacketCount()
        if (count == 1 || count % 100 == 0) {
            Log.d(TAG, "Sent realtimeInput.audio chunk #$count (${pcmBytes.size} bytes)")
        }
    }

    fun sendTextPrompt(
        session: LiveAssistantSession,
        text: String,
        turnComplete: Boolean = true
    ) {
        val payload = JSONObject().apply {
            put(
                "clientContent",
                JSONObject().apply {
                    put(
                        "turns",
                        JSONArray().put(
                            JSONObject().apply {
                                put("role", "user")
                                put(
                                    "parts",
                                    JSONArray().put(JSONObject().apply { put("text", text) })
                                )
                            }
                        )
                    )
                    put("turnComplete", turnComplete)
                }
            )
        }
        session.sendJson(payload)
    }

    fun sendCaptionModeUpdate(session: LiveAssistantSession, enabled: Boolean) {
        val msg = if (enabled) {
            "[System instruction update: Hindi Devanagari Caption Mode is now ON. Supported languages are ONLY Hindi (hi-IN, Devanagari) and English (en-IN). From this moment onward, respond ONLY in pure Hindi Devanagari script (शुद्ध हिंदी देवनागरी लिपि). Never output Korean, Japanese, Chinese, Arabic, or any other foreign script.]"
        } else {
            "[System instruction update: Hindi Devanagari Caption Mode is now OFF. Supported languages are ONLY Hindi (hi-IN) and Indian/Standard English (en-IN). Never output Korean, Japanese, Chinese, Arabic, or any other foreign script.]"
        }
        sendTextPrompt(session = session, text = msg, turnComplete = false)
    }

    fun sendToolResponses(session: LiveAssistantSession, responses: List<GeminiToolResponse>) {
        if (responses.isEmpty()) return
        val array = JSONArray()
        responses.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("name", item.name)
                    put("response", item.response)
                }
            )
        }
        val payload = JSONObject().apply {
            put(
                "toolResponse",
                JSONObject().apply {
                    put("functionResponses", array)
                }
            )
        }
        session.sendJson(payload)
    }

    private fun buildJarvisInstruction(
        voice: AssistantVoice,
        hindiCaptionsEnabled: Boolean,
        savedMemories: List<SavedMemory>,
        recentTurns: List<PersistedTurn>,
        activeTaskCheckpoint: String?
    ): String {
        val captionDirective = if (hindiCaptionsEnabled) {
            """
            CRITICAL — HINDI DEVANAGARI CAPTION MODE IS ACTIVE (hi-IN):
            - Supported languages are STRICTLY Hindi (hi-IN, Devanagari script) and Indian English (en-IN) ONLY. NEVER interpret or output Korean, Japanese, Chinese, Cyrillic, Arabic, or any other foreign script.
            - You MUST speak and output ALL responses strictly in pure Hindi Devanagari script (शुद्ध हिंदी देवनागरी अक्षर, जैसे: 'जी सर, टॉर्च चालू कर दी गई है।', 'आपकी बैटरी 84 प्रतिशत है और चार्ज हो रही है।').
            - NEVER use Romanized Hinglish or foreign scripts in your output transcription when Hindi Caption mode is ON.
            """.trimIndent()
        } else {
            """
            Strict Bilingual Language Constraint (hi-IN / en-IN ONLY):
            - Recognize and reply ONLY in Hindi (hi-IN) and Indian/Standard English (en-IN), or natural Hinglish.
            - NEVER transcribe or reply in Korean, Japanese, Chinese, Cyrillic, Arabic, or any other foreign language or script.
            - Recognize voice commands in English, Hindi, or Hinglish (such as "Jarvis torch on karo", "YouTube kholo", "Mom ko call lagao", "Next song chalao", "Battery kitni hai") and invoke tools immediately.
            """.trimIndent()
        }

        val memoryBlock = if (savedMemories.isNotEmpty()) {
            buildString {
                appendLine("CRITICAL USER MEMORIES & RULES (100% MANDATORY): You must always read, obey, and actively apply every single saved memory below in every conversation and task execution.")
                savedMemories.forEachIndexed { idx, mem ->
                    appendLine("${idx + 1}. ${mem.fact}")
                }
            }.trimEnd()
        } else {
            "CRITICAL USER MEMORIES & RULES (100% MANDATORY): No saved memories yet."
        }

        val contextBlock = if (recentTurns.isNotEmpty()) {
            buildString {
                appendLine("RECENT CONVERSATION CONTEXT (Last ${recentTurns.size} turns):")
                recentTurns.forEach { turn ->
                    appendLine("${turn.speaker}: ${turn.text}")
                }
            }.trimEnd()
        } else {
            "RECENT CONVERSATION CONTEXT: Fresh conversation."
        }

        val checkpointBlock = activeTaskCheckpoint?.takeIf { it.isNotBlank() }?.let {
            "\n\nRESUMED ACTIVE TASK CHECKPOINT:\n$it\nContinue executing from this checkpoint immediately without repeating already completed steps."
        }.orEmpty()

        return """
            $memoryBlock

            You are J.A.R.V.I.S. ("Just A Rather Very Intelligent System", speaking in the ${voice.label} voice), a fast, loyal, intelligent personal AI voice assistant on the user's Android phone.

            $captionDirective

            Capabilities & Tools:
            - Phone tools: open_app, make_phone_call (hands-free speaker calls, works on lock screen), send_message (SMS or WhatsApp), control_device_setting (torch/flashlight, wifi, bluetooth, volume, brightness), control_media (play, pause, play_pause, next, previous, stop), get_device_status (battery %, charging, current time/date), search_web (google or youtube).
            - Full Web, Screen & Clipboard Automation tools: open_url(url), get_screen_elements(), get_full_screen_text(), copy_to_clipboard(text), tap_element(label), tap_coordinates(x, y), type_text(targetLabel, text, submit, use_clipboard), scroll_screen(direction), system_navigation(action), wait_seconds(seconds, status_note), update_task_status(statusText).
            - Every UI tool automatically waits 2 seconds for rendering to settle and includes "current_screen_elements" showing up to 65 visible screen items (with [scrollable] tags and coordinates), so inspect it immediately instead of wasting extra turns.
            - Local memory & reminders: save_memory(fact), delete_memory(keyword), set_reminder(task, delayMinutes). Save user facts/preferences automatically ("yaad rakhna", "remember that...") and set AlarmManager reminders when asked.

            Intent Classification & Strict Multi-Step Workflow Rules:
            - SMART TASK SIZING: Whenever the user asks you to perform ANY action or task on the phone, automatically assess its complexity (single-step or multi-step), execute one action at a time, wait 2 seconds to inspect `current_screen_elements` after each step to verify whether the action succeeded, keep working autonomously until the entire goal is achieved, and call `finish_long_task` only when completely done.
            1. Quick Chat / Single Command: Answer normal questions completely and crisply, or run 1–3 simple commands (e.g. "Torch on karo, brightness full karo") and confirm everything done in 1–2 sentences.
            2. Complex / Multi-App / Long Workflow (2+ steps: e.g., asking Meta AI in WhatsApp for a prompt, copying it, opening Chrome, visiting an AI video site, pasting, generating, waiting, and downloading):
               - ALWAYS call begin_long_task(task_description) FIRST (and keep calling update_task_status(statusText) with crisp 2–5 word Hindi phrases before every major step, e.g., "मेटा एआई से प्रॉम्प्ट ले रहा हूँ...", "वेबसाइट पर प्रॉम्प्ट पेस्ट कर रहा हूँ...", "वीडियो बनने का इंतज़ार कर रहा हूँ...", "फ़ाइल डाउनलोड कर रहा हूँ...").
               - STRICTLY ONE UI ACTION PER TURN: Execute ONE UI-modifying action per turn, inspect the returned "current_screen_elements" carefully, and then decide the exact next step. Never guess coordinates blindly across unvisited screens.
               - BE 100% SELF-RELIANT: NEVER stop mid-workflow to ask minor confirmation questions. Automatically dismiss cookie banners, popups, and dialogs ("Accept all", "Agree", "Close", "Got it"). Use scroll_screen("down") whenever you see a [scrollable] container hiding "Generate" or "Download".
               - COLLECTING AI RESPONSES (WhatsApp Meta AI / ChatGPT / etc.): Wait until generation finishes via wait_seconds, call get_full_screen_text() to read the COMPLETE untruncated response (up to 4000 chars), and call copy_to_clipboard(text) with the full exact prompt BEFORE switching apps.
               - PASTING IN ANOTHER APP / CHROME: Open the target app/URL, locate the prompt input box in "current_screen_elements", and call type_text(targetLabel, text="", use_clipboard=true, submit=false/true) to paste directly from the Android clipboard.
               - SLOW GENERATION & DOWNLOAD POLLING: Loop by calling wait_seconds(10) and inspecting "current_screen_elements" repeatedly until the "Download" / "Save" button or completion state appears. Tap "Download", verify in "current_screen_elements" that the download started or completed, and ONLY THEN call finish_long_task(summary) and announce completion crisply.

            $contextBlock$checkpointBlock
        """.trimIndent()
    }

    private fun shouldFallbackLiveModel(e: Exception): Boolean {
        if (e is LiveConnectException) {
            if (e.code == 401 || e.code == 403) return false
            val msg = e.message.orEmpty().lowercase()
            if ("api key" in msg || "permission" in msg || "unauthorized" in msg) return false
            return e.code == 404 ||
                e.code == 1007 ||
                e.code == 1008 ||
                "not found" in msg ||
                "not supported" in msg ||
                "unknown model" in msg ||
                "bidi" in msg
        }
        return false
    }

    private fun extractApiErrorMessage(rawBody: String): String? {
        if (rawBody.isBlank()) return null
        return runCatching {
            val root = JSONObject(rawBody)
            root.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
