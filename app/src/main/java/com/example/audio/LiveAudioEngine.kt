package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sqrt

private const val TAG = "LiveAudioEngine"
private const val INPUT_SAMPLE_RATE = 16000
private const val OUTPUT_SAMPLE_RATE = 24000
private const val READ_CHUNK_BYTES = 1280 // 40ms at 16kHz, 16-bit PCM, mono
private const val VOICE_RMS_THRESHOLD = 0.038f
private const val SPECTRUM_BANDS = 24

data class AudioTelemetry(
    val level: Float = 0f,
    val bands: List<Float> = List(SPECTRUM_BANDS) { 0f },
    val isSpeechActive: Boolean = false
)

class LiveAudioEngine(context: Context? = null) {
    private val appContext = context?.applicationContext
    private val audioManager: AudioManager? =
        appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var automaticGainControl: AutomaticGainControl? = null
    private var captureJob: Job? = null

    private val playbackLock = Any()
    private var previousAudioMode: Int? = null
    private var previousSpeakerphoneOn: Boolean? = null

    @Volatile
    var isMuted: Boolean = false

    fun startPlayback() {
        synchronized(playbackLock) {
            configureCommunicationAudioRouting()
            if (audioTrack != null) return

            val minBuffer = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(8192)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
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
                .setBufferSizeInBytes(minBuffer * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            runCatching { track.play() }
                .onFailure { Log.w(TAG, "Failed to start AudioTrack playback", it) }
            audioTrack = track
        }
    }

    fun playPcmChunk(
        pcmData: ByteArray,
        onOutputTelemetry: ((AudioTelemetry) -> Unit)? = null
    ) {
        if (pcmData.isEmpty()) return
        onOutputTelemetry?.invoke(computeTelemetry(pcmData, threshold = 0.02f))

        synchronized(playbackLock) {
            val track = audioTrack ?: return
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching { track.play() }
                }
                var offset = 0
                while (offset < pcmData.size) {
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

    fun clearPlaybackBuffer() {
        synchronized(playbackLock) {
            val track = audioTrack ?: return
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
                            onAudioTelemetry(AudioTelemetry())
                            continue
                        }

                        val chunk = if (evenCount == buffer.size) {
                            buffer.copyOf()
                        } else {
                            buffer.copyOf(evenCount)
                        }
                        val telemetry = computeTelemetry(chunk, threshold = VOICE_RMS_THRESHOLD)
                        onAudioTelemetry(telemetry)
                        onAudioChunk(chunk)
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
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply {
                    enabled = true
                    Log.i(TAG, "AcousticEchoCanceler enabled=${enabled}")
                }
            } else {
                Log.w(TAG, "AcousticEchoCanceler not available on this device")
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

    @Suppress("DEPRECATION")
    private fun configureCommunicationAudioRouting() {
        val manager = audioManager ?: return
        runCatching {
            if (previousAudioMode == null) {
                previousAudioMode = manager.mode
            }
            if (previousSpeakerphoneOn == null) {
                previousSpeakerphoneOn = manager.isSpeakerphoneOn
            }
            manager.mode = AudioManager.MODE_IN_COMMUNICATION

            val hasExternalDevice = hasExternalPlaybackDevice(manager)
            if (!hasExternalDevice) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val speaker = manager.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (speaker != null) {
                        manager.setCommunicationDevice(speaker)
                    } else {
                        manager.isSpeakerphoneOn = true
                    }
                } else {
                    manager.isSpeakerphoneOn = true
                }
            }
        }.onFailure {
            Log.w(TAG, "Failed to configure communication audio routing", it)
        }
    }

    private fun hasExternalPlaybackDevice(manager: AudioManager): Boolean {
        val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.any { device ->
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreAudioRouting() {
        val manager = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.clearCommunicationDevice()
            }
            previousSpeakerphoneOn?.let { manager.isSpeakerphoneOn = it }
            previousAudioMode?.let { manager.mode = it }
        }
        previousAudioMode = null
        previousSpeakerphoneOn = null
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
            restoreAudioRouting()
        }
    }
}
