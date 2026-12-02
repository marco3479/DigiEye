package com.digieye.accessibility

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.vosk.Recognizer
import kotlin.math.abs

/** The communication input lets the handset remove its own speaker playback while a call rings. */
internal class RingingMicrophone(
    private val decoder: Recognizer,
    private val onCommand: (CallDecision) -> Unit,
    private val onSummary: (String) -> Unit,
    private val onFailure: (String) -> Unit
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var recorder: AudioRecord? = null
    private var worker: Thread? = null

    fun start() {
        val rate = 16000
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(rate, channel, encoding)
        check(minimum > 0) { "Unsupported communication microphone format" }
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, channel, encoding, maxOf(minimum, 6400))
        recorder = mic
        check(mic.state == AudioRecord.STATE_INITIALIZED) { "Communication microphone unavailable" }
        mic.startRecording()
        check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Communication microphone did not start" }
        worker = Thread({ decode(mic) }, "DigiEye-call-input").also { it.start() }
    }

    private fun decode(mic: AudioRecord) {
        val buffer = ShortArray(1600)
        var peak = 0
        var rejected = 0
        var samples = 0L
        val command = RingingCommand()
        var matched = false
        try {
            while (!closed) {
                val count = mic.read(buffer, 0, buffer.size)
                if (closed) break
                check(count > 0) { "AudioRecord.read returned $count" }
                samples += count
                for (i in 0 until count) peak = maxOf(peak, abs(buffer[i].toInt()))
                if (samples >= 16000 && Build.VERSION.SDK_INT >= 29 && mic.activeRecordingConfiguration?.isClientSilenced == true)
                    error("Android silenced the communication microphone")
                val final = decoder.acceptWaveForm(buffer, count)
                val words = if (final) JSONObject(decoder.result).optString("text")
                    else JSONObject(decoder.partialResult).optString("partial")
                val decision = command.observe(words, final, samples / 16)
                if (decision != null) {
                    matched = true
                    main.post { if (!closed) onCommand(decision) }
                } else if (final && words.isNotEmpty() && words !in CallDecision.byPhrase) rejected++
            }
        } catch (e: Exception) {
            main.post { if (!closed) onFailure(e.message ?: e.javaClass.simpleName) }
        } finally {
            val summary = "Ringing microphone: ${samples / 16} ms, peak $peak, $rejected unmatched segments, command detected=$matched"
            Log.i("DigiEyeCall", summary)
            main.post { onSummary(summary) }
        }
    }

    override fun close() {
        closed = true
        recorder?.let { if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) runCatching { it.stop() } }
        worker?.join()
        recorder?.release()
        recorder = null
    }
}
