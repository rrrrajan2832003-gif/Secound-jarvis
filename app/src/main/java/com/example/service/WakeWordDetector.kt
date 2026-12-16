package com.example.service

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.util.Locale

private const val TAG = "WakeWordDetector"

private val WAKE_KEYWORDS = listOf(
    "hey jarvis",
    "ok jarvis",
    "hi jarvis",
    "hello jarvis",
    "jarvis",
    "jarvish",
    "jarves",
    "jarwiz",
    "जार्विस",
    "हे जार्विस"
)

class WakeWordDetector(
    private val context: Context,
    private val onWakeDetected: (inlineCommand: String?) -> Unit,
    private val onListeningStateChanged: (Boolean) -> Unit
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var speechRecognizer: SpeechRecognizer? = null
    private var isEnabled = false
    private var isPaused = false
    private var wakeDispatchedForCurrentSession = false

    private val restartRunnable = Runnable {
        if (isEnabled && !isPaused) {
            beginListeningCycle()
        }
    }

    fun isAvailable(): Boolean {
        return SpeechRecognizer.isRecognitionAvailable(appContext)
    }

    fun start() {
        mainHandler.post {
            if (isEnabled && !isPaused) return@post
            isEnabled = true
            isPaused = false
            beginListeningCycle()
        }
    }

    fun pause() {
        mainHandler.post {
            isPaused = true
            mainHandler.removeCallbacks(restartRunnable)
            destroyRecognizer()
            onListeningStateChanged(false)
        }
    }

    fun resume() {
        mainHandler.post {
            if (!isEnabled) return@post
            isPaused = false
            scheduleRestart(450L)
        }
    }

    fun stop() {
        mainHandler.post {
            isEnabled = false
            isPaused = false
            mainHandler.removeCallbacks(restartRunnable)
            destroyRecognizer()
            onListeningStateChanged(false)
        }
    }

    private fun beginListeningCycle() {
        if (!isEnabled || isPaused) return
        if (!isAvailable()) {
            Log.w(TAG, "SpeechRecognizer is unavailable on this device.")
            onListeningStateChanged(false)
            return
        }

        destroyRecognizer()
        wakeDispatchedForCurrentSession = false

        val recognizer = runCatching {
            SpeechRecognizer.createSpeechRecognizer(appContext)
        }.getOrNull()

        if (recognizer == null) {
            Log.w(TAG, "Failed to create SpeechRecognizer.")
            scheduleRestart(2000L)
            return
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                onListeningStateChanged(true)
            }

            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onPartialResults(partialResults: Bundle?) {
                if (wakeDispatchedForCurrentSession || isPaused || !isEnabled) return
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val match = findWakeMatch(matches)
                if (match != null) {
                    // If the user only said the wake word on partial, wait briefly or trigger immediately
                    // if there's already an inline command or clean wake word.
                    triggerWake(match.second)
                }
            }

            override fun onResults(results: Bundle?) {
                if (wakeDispatchedForCurrentSession || isPaused || !isEnabled) return
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val match = findWakeMatch(matches)
                if (match != null) {
                    triggerWake(match.second)
                } else {
                    scheduleRestart(250L)
                }
            }

            override fun onError(error: Int) {
                onListeningStateChanged(false)
                if (!isEnabled || isPaused || wakeDispatchedForCurrentSession) return
                val backoffMs = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 250L
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1400L
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        Log.w(TAG, "Microphone permission missing for wake-word detector.")
                        isEnabled = false
                        return
                    }
                    else -> 1200L
                }
                scheduleRestart(backoffMs)
            }
        })

        speechRecognizer = recognizer

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
        }

        runCatching {
            recognizer.startListening(intent)
        }.onFailure { err ->
            Log.w(TAG, "SpeechRecognizer startListening failed", err)
            scheduleRestart(1800L)
        }
    }

    private fun triggerWake(inlineCommand: String?) {
        if (wakeDispatchedForCurrentSession) return
        wakeDispatchedForCurrentSession = true
        isPaused = true
        mainHandler.removeCallbacks(restartRunnable)
        destroyRecognizer()
        onListeningStateChanged(false)
        Log.i(TAG, "Wake word detected! inlineCommand=${inlineCommand ?: "<none>"}")
        onWakeDetected(inlineCommand)
    }

    private fun findWakeMatch(candidates: List<String>): Pair<String, String?>? {
        for (raw in candidates) {
            val lower = raw.lowercase(Locale.ROOT).trim()
            for (keyword in WAKE_KEYWORDS) {
                val idx = lower.indexOf(keyword)
                if (idx >= 0) {
                    val after = raw.substring((idx + keyword.length).coerceAtMost(raw.length))
                        .trim(' ', ',', '.', '!', '?')
                    val command = after.takeIf { it.length >= 3 }
                    return keyword to command
                }
            }
        }
        return null
    }

    private fun scheduleRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartRunnable)
        if (isEnabled && !isPaused) {
            mainHandler.postDelayed(restartRunnable, delayMs)
        }
    }

    private fun destroyRecognizer() {
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }
}
