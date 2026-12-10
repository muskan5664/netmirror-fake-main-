package com.example.util

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class LiveAudioPlayer {
    private var audioTrack: AudioTrack? = null
    private val audioQueue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var isPlaying = false
    private var playbackThread: Thread? = null

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_OUT_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    fun start() {
        if (isPlaying) return
        try {
            val minBufferSize = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT
            )
            // 4x minBufferSize ensures generous buffer to absorb network variations
            val bufferSize = (minBufferSize * 4).coerceAtLeast(8000)

            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AUDIO_FORMAT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(CHANNEL_CONFIG)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            audioTrack?.play()
            isPlaying = true

            playbackThread = Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                while (isPlaying) {
                    try {
                        val chunk = audioQueue.poll(100, TimeUnit.MILLISECONDS)
                        if (chunk != null && isPlaying) {
                            audioTrack?.write(chunk, 0, chunk.size)
                        }
                    } catch (e: InterruptedException) {
                        break
                    } catch (e: Exception) {
                        Log.e("LiveAudioPlayer", "Error during audio playback write", e)
                    }
                }
            }, "LiveAudioPlaybackThread").apply { start() }

        } catch (e: Exception) {
            Log.e("LiveAudioPlayer", "Failed to start AudioTrack", e)
        }
    }

    fun playChunk(base64Audio: String) {
        if (!isPlaying || base64Audio.isEmpty()) return
        try {
            val bytes = Base64.decode(base64Audio, Base64.NO_WRAP)
            audioQueue.offer(bytes)
        } catch (e: Exception) {
            Log.e("LiveAudioPlayer", "Error queuing audio chunk", e)
        }
    }

    fun stop() {
        isPlaying = false
        audioQueue.clear()
        try {
            playbackThread?.interrupt()
            playbackThread = null
            audioTrack?.stop()
            audioTrack?.release()
            audioTrack = null
        } catch (e: Exception) {
            Log.e("LiveAudioPlayer", "Error stopping AudioTrack", e)
        }
    }
}
