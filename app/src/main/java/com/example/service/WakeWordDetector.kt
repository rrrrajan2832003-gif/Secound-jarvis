package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

private const val TAG = "WakeWordDetector"
private const val SAMPLE_RATE = 16000
private const val FRAME_SAMPLES = 320 // 20ms at 16kHz
private const val FRAME_BYTES = FRAME_SAMPLES * 2
private const val RING_BUFFER_FRAMES = 110 // ~2.2 seconds
private const val MIN_WAKE_FRAMES = 13 // ~260ms
private const val MAX_WAKE_FRAMES = 78 // ~1.56s
private const val HANGOVER_SILENCE_FRAMES = 7 // ~140ms pause closes utterance

/**
 * 100% silent offline AudioRecord ring-buffer wake-word spotter for "Jarvis" / "Hey Jarvis".
 * Uses zero SpeechRecognizer calls and zero system beep/chime sounds.
 */
class WakeWordDetector(
    private val context: Context,
    private val onWakeDetected: () -> Unit,
    private val onListeningStateChanged: (Boolean) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var listenJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var automaticGainControl: AutomaticGainControl? = null

    @Volatile
    private var isEnabled = false

    @Volatile
    private var isPaused = false

    private data class FrameFeatures(
        val rms: Float,
        val zcr: Float,
        val lowBand: Float,   // ~300Hz fundamental
        val vowelBand: Float, // ~750Hz "aa" in "Jar"
        val midBand: Float,   // ~1700Hz "ih/v" in "vis"
        val highBand: Float   // ~3800Hz fricative "-s" tail
    )

    // Precomputed Goertzel coefficients for 16kHz, N=320
    private val coeff300 = 2.0 * cos(2.0 * PI * 300.0 / SAMPLE_RATE)
    private val coeff750 = 2.0 * cos(2.0 * PI * 750.0 / SAMPLE_RATE)
    private val coeff1700 = 2.0 * cos(2.0 * PI * 1700.0 / SAMPLE_RATE)
    private val coeff3800 = 2.0 * cos(2.0 * PI * 3800.0 / SAMPLE_RATE)

    fun start() {
        if (isEnabled && !isPaused && listenJob?.isActive == true) return
        isEnabled = true
        isPaused = false
        launchAudioLoop()
    }

    fun pause() {
        isPaused = true
        stopAudioLoop()
        onListeningStateChanged(false)
    }

    fun resume() {
        if (!isEnabled) return
        isPaused = false
        launchAudioLoop()
    }

    fun stop() {
        isEnabled = false
        isPaused = false
        stopAudioLoop()
        onListeningStateChanged(false)
    }

    fun destroy() {
        stop()
        scope.cancel()
    }

    @SuppressLint("MissingPermission")
    private fun launchAudioLoop() {
        if (listenJob?.isActive == true) return
        listenJob = scope.launch {
            // Brief settle delay when resuming after LiveAudioEngine stops
            delay(140L)
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(FRAME_BYTES * 8)

            var record = createSilentAudioRecord(minBuf)
            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { record?.release() }
                delay(280L)
                record = createSilentAudioRecord(minBuf)
            }
            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { record?.release() }
                onListeningStateChanged(false)
                Log.w(TAG, "Unable to initialize silent wake AudioRecord.")
                return@launch
            }

            attachEffects(record.audioSessionId)
            audioRecord = record

            val ringBuffer = ArrayDeque<FrameFeatures>(RING_BUFFER_FRAMES)
            val pcmBytes = ByteArray(FRAME_BYTES)
            val samples = DoubleArray(FRAME_SAMPLES)

            var noiseFloor = 0.008f
            var inSpeech = false
            var silenceFrames = 0
            val activeSegment = mutableListOf<FrameFeatures>()
            var lastTriggerTimeMs = 0L

            try {
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    onListeningStateChanged(false)
                    return@launch
                }

                onListeningStateChanged(true)
                Log.i(TAG, "Silent offline AudioRecord wake-word ring-buffer active.")

                while (isActive && isEnabled && !isPaused) {
                    val read = record.read(pcmBytes, 0, pcmBytes.size, AudioRecord.READ_BLOCKING)
                    if (read <= 0) {
                        delay(20L)
                        continue
                    }
                    if (read < FRAME_BYTES) continue

                    val features = analyzeFrame(pcmBytes, samples)
                    if (ringBuffer.size >= RING_BUFFER_FRAMES) {
                        ringBuffer.removeFirst()
                    }
                    ringBuffer.addLast(features)

                    val threshold = max(noiseFloor * 2.65f, 0.016f)
                    val isSpeechFrame = features.rms > threshold

                    if (!inSpeech) {
                        // Update adaptive ambient noise floor smoothly during silence
                        noiseFloor = (noiseFloor * 0.96f + features.rms * 0.04f).coerceIn(0.003f, 0.038f)
                        if (isSpeechFrame) {
                            inSpeech = true
                            silenceFrames = 0
                            activeSegment.clear()
                            // Include 2 pre-roll frames for initial "J"/"H" consonant onset
                            val preRoll = ringBuffer.takeLast(3)
                            activeSegment.addAll(preRoll)
                        }
                    } else {
                        activeSegment.add(features)
                        if (isSpeechFrame) {
                            silenceFrames = 0
                        } else {
                            silenceFrames++
                        }

                        val endedByPause = silenceFrames >= HANGOVER_SILENCE_FRAMES
                        val endedByLength = activeSegment.size >= MAX_WAKE_FRAMES

                        if (endedByPause || endedByLength) {
                            val trimmed = activeSegment.dropLast(silenceFrames.coerceAtMost(activeSegment.size))
                            inSpeech = false
                            silenceFrames = 0
                            activeSegment.clear()

                            val now = System.currentTimeMillis()
                            if (now - lastTriggerTimeMs > 1800L && matchesJarvisContour(trimmed, noiseFloor)) {
                                lastTriggerTimeMs = now
                                Log.i(TAG, "Offline ring-buffer detected 'Jarvis' (${trimmed.size * 20}ms)")
                                isPaused = true
                                break
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Silent wake-word loop stopped", e)
            } finally {
                releaseRecordInternal()
                onListeningStateChanged(false)
            }

            if (isEnabled && isPaused) {
                onWakeDetected()
            }
        }
    }

    private fun analyzeFrame(pcmBytes: ByteArray, samples: DoubleArray): FrameFeatures {
        var sumSq = 0.0
        var zeroCrossings = 0
        var prevSample = 0.0

        for (i in 0 until FRAME_SAMPLES) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            val s = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            samples[i] = s
            sumSq += s * s
            if (i > 0 && ((s >= 0 && prevSample < 0) || (s < 0 && prevSample >= 0))) {
                zeroCrossings++
            }
            prevSample = s
        }

        val rms = sqrt(sumSq / FRAME_SAMPLES).toFloat()
        val zcr = zeroCrossings.toFloat() / FRAME_SAMPLES

        val bLow = goertzelPower(samples, coeff300)
        val bVowel = goertzelPower(samples, coeff750)
        val bMid = goertzelPower(samples, coeff1700)
        val bHigh = goertzelPower(samples, coeff3800)

        return FrameFeatures(
            rms = rms,
            zcr = zcr,
            lowBand = bLow,
            vowelBand = bVowel,
            midBand = bMid,
            highBand = bHigh
        )
    }

    private fun goertzelPower(samples: DoubleArray, coeff: Double): Float {
        var q0: Double
        var q1 = 0.0
        var q2 = 0.0
        for (s in samples) {
            q0 = coeff * q1 - q2 + s
            q2 = q1
            q1 = q0
        }
        val magSq = (q1 * q1 + q2 * q2 - q1 * q2 * coeff).coerceAtLeast(0.0)
        return sqrt(magSq).toFloat() / FRAME_SAMPLES
    }

    /**
     * Scores the phonetic contour of "Jar-vis" / "Hey Jar-vis":
     * 1) Speech duration 260ms..1560ms (rejects brief clicks/coughs)
     * 2) Sustained voiced vowel resonance ("Jar" / "a")
     * 3) Multi-syllable modulation or consonant dip between "Jar" and "vis"
     * 4) Trailing high-frequency / ZCR fricative tail ("-s" in "Jarvis")
     */
    private fun matchesJarvisContour(
        frames: List<FrameFeatures>,
        noiseFloor: Float
    ): Boolean {
        if (frames.size < MIN_WAKE_FRAMES || frames.size > MAX_WAKE_FRAMES) return false

        val speechFrames = frames.count { it.rms > max(noiseFloor * 2.1f, 0.014f) }
        if (speechFrames < 10) return false

        // Reject percussive single taps/claps
        val maxRms = frames.maxOf { it.rms }
        val avgRms = frames.map { it.rms }.average().toFloat()
        if (maxRms > avgRms * 5.2f && speechFrames < 12) return false

        val voicedFrames = frames.count { (it.lowBand + it.vowelBand) > it.highBand * 0.75f }
        val voicedRatio = voicedFrames.toFloat() / frames.size
        if (voicedRatio < 0.35f) return false

        // First 60% contains strong open-vowel "Jar" peak
        val coreEnd = (frames.size * 0.65f).toInt().coerceAtLeast(4)
        val coreSlice = frames.subList(0, coreEnd)
        val peakVowel = coreSlice.maxOf { it.vowelBand + it.lowBand * 0.6f }
        if (peakVowel < 0.015f) return false

        // Two-syllable energy dip or transition ("Jar" -> "v" -> "is")
        var peaks = 0
        for (i in 2 until frames.size - 2) {
            val cur = frames[i].rms
            if (cur > frames[i - 1].rms && cur >= frames[i + 1].rms && cur > avgRms * 0.9f) {
                peaks++
            }
        }

        // Trailing 40% contains "-s" fricative signature (elevated ZCR or highBand relative to vowel)
        val tailStart = (frames.size * 0.55f).toInt().coerceAtMost(frames.size - 3)
        val tailSlice = frames.subList(tailStart, frames.size)
        val hasTrailingFricative = tailSlice.any { f ->
            (f.zcr > 0.14f || f.highBand > f.vowelBand * 0.45f) && f.rms > noiseFloor * 1.4f
        }

        var score = 0f
        if (voicedRatio >= 0.45f) score += 0.32f
        if (peakVowel > 0.025f) score += 0.25f
        if (peaks >= 2) score += 0.23f
        if (hasTrailingFricative) score += 0.28f

        Log.d(
            TAG,
            "Contour frames=${frames.size}, voiced=%.2f, peaks=$peaks, tailFric=$hasTrailingFricative, score=%.2f"
                .format(voicedRatio, score)
        )
        return score >= 0.65f
    }

    @SuppressLint("MissingPermission")
    private fun createSilentAudioRecord(bufferSize: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            val candidate = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSize)
                    .build()
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    private fun attachEffects(sessionId: Int) {
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (AutomaticGainControl.isAvailable()) {
                automaticGainControl = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            }
        }
    }

    private fun stopAudioLoop() {
        listenJob?.cancel()
        listenJob = null
        releaseRecordInternal()
    }

    private fun releaseRecordInternal() {
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { automaticGainControl?.release() }
        automaticGainControl = null
        runCatching {
            audioRecord?.let {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    it.stop()
                }
                it.release()
            }
        }
        audioRecord = null
    }
}
