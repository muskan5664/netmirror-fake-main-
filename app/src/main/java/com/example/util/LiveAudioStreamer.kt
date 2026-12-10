package com.example.util

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

class LiveAudioStreamer(
    private val onAudioChunkReady: (String) -> Unit
) {
    private val isRecording = AtomicBoolean(false)
    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null

    private val audioLock = Any()
    private val pendingAudio = ByteArrayOutputStream(8192)
    @Volatile private var lastFlushTime = 0L

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    @SuppressLint("MissingPermission")
    fun startStreaming() {
        if (isRecording.get()) return

        try {
            val minBufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT
            )
            val bufferSize = (minBufferSize * 2).coerceAtLeast(3200)

            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                Log.e("LiveAudioStreamer", "AudioRecord not initialized")
                return
            }

            audioRecord?.startRecording()
            isRecording.set(true)
            lastFlushTime = System.currentTimeMillis()

            recordingThread = Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
                // Read in 1600 bytes chunks (50ms of 16kHz 16-bit mono)
                val readBuffer = ByteArray(1600)

                while (isRecording.get()) {
                    val readBytes = audioRecord?.read(readBuffer, 0, readBuffer.size) ?: -1
                    if (readBytes > 0 && isRecording.get()) {
                        var chunkToEmit: String? = null
                        synchronized(audioLock) {
                            pendingAudio.write(readBuffer, 0, readBytes)
                            val now = System.currentTimeMillis()
                            // If not drained by camera within 150ms and has at least ~50ms of audio, emit directly
                            if (now - lastFlushTime >= 150L && pendingAudio.size() >= 1600) {
                                val bytes = pendingAudio.toByteArray()
                                pendingAudio.reset()
                                lastFlushTime = now
                                chunkToEmit = Base64.encodeToString(bytes, Base64.NO_WRAP)
                            }
                        }
                        if (chunkToEmit != null) {
                            onAudioChunkReady(chunkToEmit)
                        }
                    }
                }
            }, "LiveAudioStreamThread")

            recordingThread?.start()
        } catch (e: Exception) {
            Log.e("LiveAudioStreamer", "Failed to start audio recording", e)
            stopStreaming()
        }
    }

    /**
     * Drains and returns all audio captured since last flush as Base64.
     * Bundled with camera frames in a single network packet to eliminate write collisions.
     */
    fun getAndFlushBase64Audio(): String? {
        synchronized(audioLock) {
            if (pendingAudio.size() == 0) return null
            val bytes = pendingAudio.toByteArray()
            pendingAudio.reset()
            lastFlushTime = System.currentTimeMillis()
            return Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
    }

    fun stopStreaming() {
        isRecording.set(false)
        try {
            recordingThread?.interrupt()
            recordingThread = null
            audioRecord?.stop()
            audioRecord?.release()
            audioRecord = null
            synchronized(audioLock) {
                pendingAudio.reset()
            }
        } catch (e: Exception) {
            Log.e("LiveAudioStreamer", "Error stopping audio stream", e)
        }
    }
}
