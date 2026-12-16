package com.example.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

private const val TAG = "LiveAudioEngine"
private const val INPUT_SAMPLE_RATE = 16000
private const val OUTPUT_SAMPLE_RATE = 24000
private const val READ_CHUNK_BYTES = 2048 // ~64ms at 16kHz 16-bit mono
private const val VOICE_RMS_THRESHOLD = 0.045f

class LiveAudioEngine {
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var captureJob: Job? = null

    private val playbackLock = Any()

    @Volatile
    var isMuted: Boolean = false

    fun startPlayback() {
        synchronized(playbackLock) {
            if (audioTrack != null) return
            val minBuffer = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(8192)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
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

            track.play()
            audioTrack = track
        }
    }

    fun playPcmChunk(pcmData: ByteArray) {
        if (pcmData.isEmpty()) return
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
        onAudioLevel: (level: Float, isSpeechActive: Boolean) -> Unit,
        onCaptureError: (String) -> Unit
    ) {
        stopCapture()

        val minBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(READ_CHUNK_BYTES * 2)

        val record = createAudioRecord(minBuf)
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record?.release() }
            onCaptureError("Unable to initialize device microphone.")
            return
        }

        attachAudioEffects(record.audioSessionId)
        audioRecord = record

        captureJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(READ_CHUNK_BYTES)
            try {
                record.startRecording()
                while (isActive) {
                    val readCount = record.read(buffer, 0, buffer.size)
                    if (readCount > 0) {
                        if (isMuted) {
                            onAudioLevel(0f, false)
                            continue
                        }
                        val chunk = if (readCount == buffer.size) {
                            buffer.copyOf()
                        } else {
                            buffer.copyOf(readCount)
                        }
                        val level = computeNormalizedRms(chunk)
                        onAudioLevel(level, level > VOICE_RMS_THRESHOLD)
                        onAudioChunk(chunk)
                    } else if (readCount < 0) {
                        Log.w(TAG, "AudioRecord read returned $readCount")
                        break
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Microphone capture loop stopped", e)
            } finally {
                onAudioLevel(0f, false)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferSize: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    INPUT_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    private fun attachAudioEffects(sessionId: Int) {
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        }
    }

    private fun computeNormalizedRms(pcmBytes: ByteArray): Float {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount == 0) return 0f
        var sumSquares = 0.0
        var i = 0
        while (i + 1 < pcmBytes.size) {
            val lo = pcmBytes[i].toInt() and 0xFF
            val hi = pcmBytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSquares += sample * sample
            i += 2
        }
        val rms = sqrt(sumSquares / sampleCount).toFloat()
        return (rms * 4.5f).coerceIn(0f, 1f)
    }

    fun stopCapture() {
        captureJob?.cancel()
        captureJob = null
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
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
        }
    }
}
