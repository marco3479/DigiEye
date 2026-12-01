package com.digieye.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Base64
import android.util.Log

/**
 * Raw PCM audio I/O for the OpenAI Realtime API.
 * - Input: AudioRecord captures mic at 24kHz mono PCM16, delivers base64 chunks via callback
 * - Output: AudioTrack plays incoming PCM16 chunks at 24kHz in streaming mode
 */
class RealtimeAudioStream {

    companion object {
        private const val TAG = "RealtimeAudioStream"
        private const val SAMPLE_RATE = 24000
        private const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
        private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val CHUNK_DURATION_MS = 100 // send audio every 100ms
    }

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var captureThread: Thread? = null

    @Volatile
    var isCapturing = false
        private set

    @Volatile
    var isPlaying = false
        private set

    var onAudioChunk: ((base64Audio: String) -> Unit)? = null

    // --- Mic capture ---

    fun startCapture() {
        if (isCapturing) return

        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, ENCODING)
            .coerceAtLeast(SAMPLE_RATE * 2 * CHUNK_DURATION_MS / 1000) // at least one chunk

        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                CHANNEL_IN,
                ENCODING,
                bufferSize
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                audioRecord?.release()
                audioRecord = null
                return
            }

            audioRecord?.startRecording()
            isCapturing = true

            val chunkSamples = SAMPLE_RATE * CHUNK_DURATION_MS / 1000
            val chunkBuffer = ShortArray(chunkSamples)

            captureThread = Thread {
                Log.i(TAG, "Mic capture started (24kHz PCM16)")
                while (isCapturing) {
                    val read = audioRecord?.read(chunkBuffer, 0, chunkSamples) ?: -1
                    if (read > 0 && isCapturing) {
                        // Convert shorts to little-endian bytes
                        val bytes = ByteArray(read * 2)
                        for (i in 0 until read) {
                            bytes[i * 2] = (chunkBuffer[i].toInt() and 0xFF).toByte()
                            bytes[i * 2 + 1] = (chunkBuffer[i].toInt() shr 8 and 0xFF).toByte()
                        }
                        val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        onAudioChunk?.invoke(base64)
                    }
                }
                Log.i(TAG, "Mic capture stopped")
            }
            captureThread?.start()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start capture", e)
            stopCapture()
        }
    }

    fun stopCapture() {
        isCapturing = false
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioRecord", e)
        }
        audioRecord = null
        captureThread = null
    }

    // --- Audio output ---

    fun startPlayback() {
        if (isPlaying) return

        val bufferSize = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, ENCODING)
            .coerceAtLeast(SAMPLE_RATE * 2) // 1 second buffer

        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(ENCODING)
                    .setChannelMask(CHANNEL_OUT)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack?.play()
        isPlaying = true
        Log.i(TAG, "Audio playback started (24kHz PCM16 stream)")
    }

    /** Write a base64-encoded PCM16 chunk to the speaker */
    fun writeAudioChunk(base64Audio: String) {
        if (!isPlaying) startPlayback()

        try {
            val bytes = Base64.decode(base64Audio, Base64.DEFAULT)
            audioTrack?.write(bytes, 0, bytes.size)
        } catch (e: Exception) {
            Log.w(TAG, "Error writing audio chunk", e)
        }
    }

    fun stopPlayback() {
        isPlaying = false
        try {
            audioTrack?.stop()
            audioTrack?.flush()
            audioTrack?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioTrack", e)
        }
        audioTrack = null
    }

    fun release() {
        stopCapture()
        stopPlayback()
    }
}
