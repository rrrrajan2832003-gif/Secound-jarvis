package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

private const val TAG = "LiveAudioEngine"
private const val INPUT_SAMPLE_RATE = 16000
private const val OUTPUT_SAMPLE_RATE = 24000
private const val READ_CHUNK_BYTES = 640 // 20ms at 16kHz, 16-bit PCM, mono
private const val VOICE_RMS_THRESHOLD = 0.032f
private const val BARGE_IN_THRESHOLD_WITH_AEC = 0.052f
private const val BARGE_IN_THRESHOLD_NO_AEC = 0.145f
private const val SPECTRUM_BANDS = 24

data class AudioTelemetry(
    val level: Float = 0f,
    val bands: List<Float> = List(SPECTRUM_BANDS) { 0f },
    val isSpeechActive: Boolean = false,
    val bargeInDetected: Boolean = false
)

class LiveAudioEngine(@Suppress("UNUSED_PARAMETER") context: Context? = null) {

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var automaticGainControl: AutomaticGainControl? = null
    private var captureJob: Job? = null

    private val playbackLock = Any()
    private val playbackQueue = LinkedBlockingQueue<ByteArray>()
    private val poisonPill = ByteArray(0)
    private val isPlaybackWorkerRunning = AtomicBoolean(false)

    @Volatile
    private var playbackWorkerThread: Thread? = null

    @Volatile
    private var latestDrainCallback: ((Boolean) -> Unit)? = null

    @Volatile
    private var latestTelemetryCallback: ((AudioTelemetry) -> Unit)? = null

    @Volatile
    var isMuted: Boolean = false

    @Volatile
    private var isSpeakingOutput: Boolean = false

    @Volatile
    var isHardwareAecActive: Boolean = false
        private set

    private var consecutiveBargeInFrames = 0

    fun setSpeakingOutput(speaking: Boolean) {
        isSpeakingOutput = speaking
        if (!speaking) {
            consecutiveBargeInFrames = 0
        }
    }

    fun startPlayback() {
        synchronized(playbackLock) {
            if (audioTrack == null) {
                val minBuffer = AudioTrack.getMinBufferSize(
                    OUTPUT_SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(1920)

                val builder = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(OUTPUT_SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuffer)
                    .setTransferMode(AudioTrack.MODE_STREAM)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                }

                val track = builder.build()

                runCatching { track.play() }
                    .onFailure { Log.w(TAG, "Failed to start AudioTrack playback", it) }
                audioTrack = track
            }
        }
        ensurePlaybackWorkerStarted()
    }

    private fun ensurePlaybackWorkerStarted() {
        if (isPlaybackWorkerRunning.compareAndSet(false, true)) {
            playbackQueue.clear()
            val worker = Thread({
                Log.i(TAG, "Started 24kHz BlockingQueue playback worker")
                try {
                    while (isPlaybackWorkerRunning.get()) {
                        val firstChunk = playbackQueue.take()
                        if (firstChunk === poisonPill || !isPlaybackWorkerRunning.get()) break

                        latestDrainCallback?.invoke(true)
                        var currentChunk: ByteArray? = firstChunk
                        while (currentChunk != null && currentChunk !== poisonPill && isPlaybackWorkerRunning.get()) {
                            writePcmBlocking(currentChunk)
                            latestTelemetryCallback?.invoke(computeTelemetry(currentChunk, threshold = 0.02f))
                            currentChunk = playbackQueue.poll(180L, TimeUnit.MILLISECONDS)
                        }
                        if (currentChunk === poisonPill) break
                        if (playbackQueue.isEmpty()) {
                            latestDrainCallback?.invoke(false)
                        }
                    }
                } catch (_: InterruptedException) {
                    // Clean shutdown
                } catch (e: Exception) {
                    Log.e(TAG, "Playback worker exited with error", e)
                } finally {
                    isPlaybackWorkerRunning.set(false)
                    latestDrainCallback?.invoke(false)
                }
            }, "JarvisAudioPlaybackWorker")
            worker.isDaemon = true
            worker.start()
            playbackWorkerThread = worker
        }
    }

    fun enqueuePlaybackPcm(
        pcmData: ByteArray,
        onDrainStateChanged: (isBusy: Boolean) -> Unit,
        onOutputTelemetry: ((AudioTelemetry) -> Unit)? = null
    ) {
        if (pcmData.isEmpty()) return
        startPlayback()
        latestDrainCallback = onDrainStateChanged
        latestTelemetryCallback = onOutputTelemetry
        onDrainStateChanged(true)
        playbackQueue.offer(pcmData)
    }

    private fun writePcmBlocking(pcmData: ByteArray) {
        if (pcmData.isEmpty()) return
        synchronized(playbackLock) {
            val track = audioTrack ?: return
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching { track.play() }
                }
                var offset = 0
                while (offset < pcmData.size && isPlaybackWorkerRunning.get()) {
                    val written = track.write(
                        pcmData,
                        offset,
                        pcmData.size - offset,
                        AudioTrack.WRITE_BLOCKING
                    )
                    if (written <= 0) break
                    offset += written
                }
            }
        }
    }

    fun playPcmChunk(
        pcmData: ByteArray,
        onOutputTelemetry: ((AudioTelemetry) -> Unit)? = null
    ) {
        if (pcmData.isEmpty()) return
        startPlayback()
        writePcmBlocking(pcmData)
        onOutputTelemetry?.invoke(computeTelemetry(pcmData, threshold = 0.02f))
    }

    fun clearPlaybackBuffer() {
        playbackQueue.clear()
        synchronized(playbackLock) {
            val track = audioTrack
            if (track != null) {
                runCatching {
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        track.pause()
                        track.flush()
                        track.play()
                    }
                }.onFailure {
                    Log.w(TAG, "Failed to flush AudioTrack", it)
                }
            }
        }
        setSpeakingOutput(false)
        latestDrainCallback?.invoke(false)
    }

    @SuppressLint("MissingPermission")
    fun startCapture(
        scope: CoroutineScope,
        onAudioChunk: suspend (ByteArray) -> Unit,
        onAudioTelemetry: (AudioTelemetry) -> Unit,
        onCaptureError: (String) -> Unit
    ) {
        stopCapture()

        val minBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(READ_CHUNK_BYTES * 4)

        val record = createAudioRecord(minBuf)
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record?.release() }
            onCaptureError("Unable to initialize 16kHz microphone stream.")
            return
        }

        attachAudioEffects(record.audioSessionId)
        audioRecord = record

        captureJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(READ_CHUNK_BYTES)
            try {
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    onCaptureError("Microphone failed to start recording.")
                    return@launch
                }

                while (isActive) {
                    val readCount = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (readCount > 0) {
                        val evenCount = readCount and 1.inv()
                        if (evenCount <= 0) continue

                        if (isMuted) {
                            consecutiveBargeInFrames = 0
                            onAudioTelemetry(AudioTelemetry())
                            continue
                        }

                        val chunk = if (evenCount == buffer.size) {
                            buffer.copyOf()
                        } else {
                            buffer.copyOf(evenCount)
                        }

                        val rawTelemetry = computeTelemetry(chunk, threshold = VOICE_RMS_THRESHOLD)
                        val speakingNow = isSpeakingOutput
                        val bargeInTriggered = if (speakingNow) {
                            val threshold = if (isHardwareAecActive) {
                                BARGE_IN_THRESHOLD_WITH_AEC
                            } else {
                                BARGE_IN_THRESHOLD_NO_AEC
                            }
                            if (rawTelemetry.level >= threshold) {
                                consecutiveBargeInFrames++
                            } else {
                                consecutiveBargeInFrames = 0
                            }
                            val requiredFrames = if (isHardwareAecActive) 2 else 3
                            consecutiveBargeInFrames >= requiredFrames
                        } else {
                            consecutiveBargeInFrames = 0
                            false
                        }

                        val telemetry = if (bargeInTriggered) {
                            consecutiveBargeInFrames = 0
                            rawTelemetry.copy(isSpeechActive = true, bargeInDetected = true)
                        } else if (speakingNow && !isHardwareAecActive) {
                            // Without hardware AEC, avoid self-echo resetting speech state unless barge-in passes threshold
                            rawTelemetry.copy(isSpeechActive = false, bargeInDetected = false)
                        } else {
                            rawTelemetry
                        }

                        onAudioTelemetry(telemetry)

                        // Full-duplex streaming: always forward mic when hardware AEC is active;
                        // when AEC is unavailable and speaker is playing, only forward once user barges in.
                        if (!speakingNow || isHardwareAecActive || bargeInTriggered) {
                            onAudioChunk(chunk)
                        }
                    } else if (readCount < 0) {
                        Log.w(TAG, "AudioRecord read returned error $readCount")
                        break
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Microphone capture loop stopped", e)
            } finally {
                onAudioTelemetry(AudioTelemetry())
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferSize: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(INPUT_SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSize)
                    .build()
            }.getOrNull()

            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                Log.i(TAG, "Initialized AudioRecord with source=$source at ${INPUT_SAMPLE_RATE}Hz")
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    private fun attachAudioEffects(sessionId: Int) {
        isHardwareAecActive = false
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply {
                    enabled = true
                    isHardwareAecActive = enabled
                    Log.i(TAG, "AcousticEchoCanceler enabled=$enabled")
                }
            } else {
                Log.w(TAG, "AcousticEchoCanceler not available on this device; using barge-in threshold fallback")
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply {
                    enabled = true
                    Log.i(TAG, "NoiseSuppressor enabled=${enabled}")
                }
            } else {
                Log.w(TAG, "NoiseSuppressor not available on this device")
            }
        }
        runCatching {
            if (AutomaticGainControl.isAvailable()) {
                automaticGainControl = AutomaticGainControl.create(sessionId)?.apply {
                    enabled = true
                }
            }
        }
    }

    private fun computeTelemetry(pcmBytes: ByteArray, threshold: Float): AudioTelemetry {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount <= 0) return AudioTelemetry()

        val bandBuckets = DoubleArray(SPECTRUM_BANDS)
        val bandCounts = IntArray(SPECTRUM_BANDS)
        var sumSquares = 0.0

        var sampleIndex = 0
        var byteIndex = 0
        while (byteIndex + 1 < pcmBytes.size) {
            val lo = pcmBytes[byteIndex].toInt() and 0xFF
            val hi = pcmBytes[byteIndex + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSquares += sample * sample

            val band = ((sampleIndex * SPECTRUM_BANDS) / sampleCount).coerceIn(0, SPECTRUM_BANDS - 1)
            bandBuckets[band] += abs(sample)
            bandCounts[band]++

            sampleIndex++
            byteIndex += 2
        }

        val rms = sqrt(sumSquares / sampleCount).toFloat()
        val normalizedLevel = (rms * 5.2f).coerceIn(0f, 1f)
        val bands = List(SPECTRUM_BANDS) { idx ->
            val avg = if (bandCounts[idx] > 0) (bandBuckets[idx] / bandCounts[idx]).toFloat() else 0f
            (avg * 6.5f).coerceIn(0f, 1f)
        }
        return AudioTelemetry(
            level = normalizedLevel,
            bands = bands,
            isSpeechActive = normalizedLevel > threshold
        )
    }

    fun stopCapture() {
        captureJob?.cancel()
        captureJob = null
        runCatching { echoCanceler?.release() }
        echoCanceler = null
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

    fun stopAll() {
        stopCapture()
        isPlaybackWorkerRunning.set(false)
        playbackQueue.clear()
        playbackQueue.offer(poisonPill)
        playbackWorkerThread?.interrupt()
        playbackWorkerThread = null
        latestDrainCallback = null
        latestTelemetryCallback = null
        isSpeakingOutput = false
        isHardwareAecActive = false
        consecutiveBargeInFrames = 0
        synchronized(playbackLock) {
            runCatching {
                audioTrack?.let {
                    if (it.state == AudioTrack.STATE_INITIALIZED) {
                        it.pause()
                        it.flush()
                        it.stop()
                    }
                    it.release()
                }
            }
            audioTrack = null
        }
    }
}
