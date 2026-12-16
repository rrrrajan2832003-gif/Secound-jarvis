package com.example.ai

import android.util.Log
import com.example.model.CoachVoice
import com.example.model.InterviewRole
import com.example.model.PacingClarityNotes
import com.example.model.PacingMetrics
import com.example.model.PracticeStyle
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AudioTranscriptionConfig
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.LiveServerContent
import com.google.firebase.ai.type.LiveServerGoAway
import com.google.firebase.ai.type.LiveServerMessage
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.TextPart
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.liveGenerationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "CoachAiRepository"
private const val LIVE_MODEL_NAME = "gemini-4-live"
private const val PRIMARY_EVAL_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_EVAL_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

sealed interface LiveCoachEvent {
    data class AudioOutput(val pcmBytes: ByteArray) : LiveCoachEvent
    data class UserTranscriptDelta(val text: String) : LiveCoachEvent
    data class CoachTranscriptDelta(val text: String) : LiveCoachEvent
    data class CoachTextDelta(val text: String) : LiveCoachEvent
    data object TurnComplete : LiveCoachEvent
    data object Interrupted : LiveCoachEvent
    data object SessionGoingAway : LiveCoachEvent
}

@OptIn(PublicPreviewAPI::class)
class CoachAiRepository {

    private val notesSchema = Schema.obj(
        properties = mapOf(
            "questionAsked" to Schema.string(description = "Brief 1-line summary of the question answered"),
            "pacingRating" to Schema.enumeration(
                values = listOf("Balanced", "Measured", "Brisk", "Too Fast", "Too Slow"),
                description = "Overall speaking pace rating"
            ),
            "clarityScore" to Schema.integer(description = "Clarity score from 1 to 10"),
            "concisenessScore" to Schema.integer(description = "Conciseness score from 1 to 10"),
            "pacingNote" to Schema.string(description = "1 concise, friendly sentence coaching their pacing"),
            "clarityNote" to Schema.string(description = "1 concise, friendly sentence coaching structure and clarity"),
            "standoutStrength" to Schema.string(description = "1 concise strength from what they said"),
            "trimTip" to Schema.string(description = "1 concrete phrase or habit to tighten next time")
        )
    )

    private val evalSystemInstruction = content {
        text(
            "You are a warm, practical interview communication coach. " +
                "Given an interview question, the candidate's spoken answer transcript, and measured speaking metrics, " +
                "return concise, specific pacing and clarity notes. Never invent details they did not say."
        )
    }

    private fun evalGenerationConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = notesSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryEvalModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_EVAL_MODEL,
            generationConfig = evalGenerationConfig(ThinkingLevel.LOW),
            systemInstruction = evalSystemInstruction
        )
    }

    private val fallbackEvalModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_EVAL_MODEL,
            generationConfig = evalGenerationConfig(ThinkingLevel.MINIMAL),
            systemInstruction = evalSystemInstruction
        )
    }

    suspend fun connectLiveSession(
        role: InterviewRole,
        style: PracticeStyle,
        voice: CoachVoice
    ): LiveSession {
        val systemPrompt = buildLiveCoachInstruction(role, style)
        val liveModel = Firebase.ai(backend = GenerativeBackend.googleAI()).liveModel(
            modelName = LIVE_MODEL_NAME,
            generationConfig = liveGenerationConfig {
                responseModality = ResponseModality.AUDIO
                speechConfig = SpeechConfig(voice = Voice(voice.apiName))
                inputAudioTranscription = AudioTranscriptionConfig()
                outputAudioTranscription = AudioTranscriptionConfig()
            },
            systemInstruction = content { text(systemPrompt) }
        )
        return liveModel.connect()
    }

    fun observeLiveEvents(session: LiveSession): Flow<LiveCoachEvent?> {
        return session.receive().mapNotNull { message: LiveServerMessage ->
            when (message) {
                is LiveServerContent -> {
                    when {
                        message.interrupted -> LiveCoachEvent.Interrupted
                        else -> null
                    }
                }
                is LiveServerGoAway -> LiveCoachEvent.SessionGoingAway
                else -> null
            }
        }
    }

    suspend fun collectLiveEvents(
        session: LiveSession,
        onEvent: (LiveCoachEvent) -> Unit
    ) {
        session.receive().collect { message: LiveServerMessage ->
            when (message) {
                is LiveServerContent -> {
                    if (message.interrupted) {
                        onEvent(LiveCoachEvent.Interrupted)
                    }
                    message.inputTranscription?.text?.takeIf { it.isNotEmpty() }?.let { text ->
                        onEvent(LiveCoachEvent.UserTranscriptDelta(text))
                    }
                    message.outputTranscription?.text?.takeIf { it.isNotEmpty() }?.let { text ->
                        onEvent(LiveCoachEvent.CoachTranscriptDelta(text))
                    }
                    message.content?.parts?.forEach { part ->
                        when (part) {
                            is InlineDataPart -> {
                                if (part.mimeType.startsWith("audio/pcm")) {
                                    onEvent(LiveCoachEvent.AudioOutput(part.inlineData))
                                }
                            }
                            is TextPart -> {
                                if (part.text.isNotBlank() && !part.isThought) {
                                    onEvent(LiveCoachEvent.CoachTextDelta(part.text))
                                }
                            }
                            else -> Unit
                        }
                    }
                    if (message.turnComplete) {
                        onEvent(LiveCoachEvent.TurnComplete)
                    }
                }
                is LiveServerGoAway -> {
                    onEvent(LiveCoachEvent.SessionGoingAway)
                }
                else -> Unit
            }
        }
    }

    suspend fun sendRealtimeAudio(session: LiveSession, pcmBytes: ByteArray) {
        session.sendAudioRealtime(InlineData(pcmBytes, "audio/pcm;rate=16000"))
    }

    suspend fun sendTextPrompt(session: LiveSession, text: String) {
        session.send(text = text, turnComplete = true)
    }

    suspend fun generatePacingAndClarityNotes(
        role: InterviewRole,
        style: PracticeStyle,
        questionAsked: String,
        userAnswer: String,
        metrics: PacingMetrics
    ): PacingClarityNotes {
        val prompt = """
            Target role: ${role.title} (${role.focusAreas})
            Session focus: ${style.label}
            Question asked: ${questionAsked.ifBlank { "General role interview prompt" }}
            Candidate spoken answer:
            "$userAnswer"
            
            Measured speech telemetry:
            - Active speaking seconds: ${metrics.speakingSeconds}s
            - Word count: ${metrics.wordCount} words
            - Estimated pace: ${metrics.estimatedWpm} WPM (${metrics.paceBand})
            
            Provide concise, friendly, actionable pacing and clarity notes. Keep every note to 1 short sentence.
        """.trimIndent()

        val jsonString = runWithFallback(primaryEvalModel, fallbackEvalModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }

        if (jsonString.isBlank()) {
            throw IllegalStateException("Coach returned an empty evaluation.")
        }

        val json = JSONObject(jsonString)
        return PacingClarityNotes(
            questionAsked = json.optString("questionAsked", questionAsked.ifBlank { "Interview Answer" }),
            pacingRating = json.optString("pacingRating", metrics.paceBand),
            clarityScore = json.optInt("clarityScore", 7).coerceIn(1, 10),
            concisenessScore = json.optInt("concisenessScore", 7).coerceIn(1, 10),
            pacingNote = json.optString("pacingNote", "Keep a steady conversational cadence with brief pauses between ideas."),
            clarityNote = json.optString("clarityNote", "Lead with your main point first, then share one concrete example."),
            standoutStrength = json.optString("standoutStrength", "Clear, authentic tone throughout your response."),
            trimTip = json.optString("trimTip", "Wrap up right after stating the measurable outcome.")
        )
    }

    private fun buildLiveCoachInstruction(role: InterviewRole, style: PracticeStyle): String {
        return """
            You are Cadence, a warm, encouraging live-voice interview practice coach.
            The user is practicing for: ${role.title} (focus areas: ${role.focusAreas}).
            Session style: ${style.label} — ${style.coachDirective}

            Guidelines for real-time voice conversation:
            1. Speak naturally, warmly, and concisely (2-4 short sentences per turn).
            2. Ask ONE realistic interview question at a time tailored to ${role.title}.
            3. When the candidate answers, listen attentively. After they finish, give 1 quick encouraging observation plus 1 brief pacing or clarity note, then either invite a sharper re-try or move to the next question.
            4. Never lecture or give long monologues—keep the focus on letting the candidate practice speaking out loud.
        """.trimIndent()
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }
}
