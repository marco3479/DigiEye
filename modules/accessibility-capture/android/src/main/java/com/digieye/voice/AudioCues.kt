package com.digieye.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Warm, organic audio cues using multi-harmonic synthesis with smooth envelopes.
 * Reads "audio_cue_level" from SharedPreferences: "full" (default), "minimal", "off".
 *
 * - Full: all cues play
 * - Minimal: only listening + error cues
 * - Off: silence
 */
class AudioCues {

    companion object {
        private const val TAG = "AudioCues"
        private const val SAMPLE_RATE = 44100
        private const val WAITING_INTERVAL_MS = 3500L
    }

    var context: Context? = null

    @Volatile
    private var waitingLoopActive = false
    private var waitingThread: Thread? = null

    private fun getLevel(): String {
        val ctx = context ?: return "full"
        val prefs = ctx.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
        return prefs.getString("audio_cue_level", "full") ?: "full"
    }

    private fun shouldPlay(minLevel: String): Boolean {
        val level = getLevel()
        if (level == "off") return false
        if (level == "minimal" && minLevel == "full") return false
        return true
    }

    // --- Public cue methods ---

    /** Gentle rising warmth — "I'm listening" */
    fun playListeningTone() {
        if (!shouldPlay("minimal")) return
        // Soft rising chime with harmonics
        playWarm(baseFreq = 480.0, durationMs = 220, attackMs = 60, decayMs = 80,
            pitchRise = 40.0, amplitude = 0.45)
    }

    /** Soft double-pulse — "thinking..." */
    fun playThinkingTone() {
        if (!shouldPlay("full")) return
        playWarm(baseFreq = 360.0, durationMs = 90, attackMs = 20, decayMs = 40, amplitude = 0.3)
        Thread.sleep(70)
        playWarm(baseFreq = 380.0, durationMs = 90, attackMs = 20, decayMs = 40, amplitude = 0.3)
    }

    fun playWorkFeedback(phase:String) {
        if (!shouldPlay("full")) return
        when (phase) {
            "working" -> playWarm(430.0,120,30,65,pitchRise=56.0,amplitude=0.18)
            "pulse" -> playWarm(435.0,85,25,50,amplitude=0.13)
            "returned" -> playWarm(540.0,145,25,80,pitchRise=-85.0,amplitude=0.18)
        }
    }

    /** Pleasant descending two-note — "here's your answer" */
    fun playReadyTone() {
        if (!shouldPlay("full")) return
        playWarm(baseFreq = 640.0, durationMs = 100, attackMs = 15, decayMs = 50, amplitude = 0.35)
        Thread.sleep(40)
        playWarm(baseFreq = 480.0, durationMs = 130, attackMs = 15, decayMs = 60, amplitude = 0.35)
    }

    fun playMicTone(muted: Boolean) {
        if (!shouldPlay("minimal")) return
        val start = if (muted) 620.0 else 400.0
        playWarm(start, 180, 15, 65, pitchRise = if (muted) -220.0 else 220.0,
            amplitude = 0.48)
    }

    fun playStartTone() {
        if (!shouldPlay("minimal")) return
        playWarm(392.0,145,12,55,amplitude=0.58)
        Thread.sleep(45)
        playWarm(659.25,215,15,85,amplitude=0.62)
    }

    fun playFarewellTone() {
        if (!shouldPlay("minimal")) return
        playWarm(587.33, 175, attackMs = 15, decayMs = 65, amplitude = 0.62)
        Thread.sleep(45)
        playWarm(392.0, 265, attackMs = 15, decayMs = 110, amplitude = 0.58)
    }

    /** Low warm wobble — something went wrong */
    fun playErrorTone() {
        if (!shouldPlay("minimal")) return
        playWarm(baseFreq = 220.0, durationMs = 320, attackMs = 40, decayMs = 100,
            vibratoHz = 5.0, vibratoDepth = 12.0, amplitude = 0.4)
    }

    /** Quick bright chirp for screen capture */
    fun playCaptureTone() {
        if (!shouldPlay("full")) return
        playWarm(baseFreq = 580.0, durationMs = 120, attackMs = 10, decayMs = 50, amplitude = 0.3)
    }

    /** Distinct urgent two-note cue for an incoming call */
    fun playIncomingCallTone() {
        if (!shouldPlay("minimal")) return
        playWarm(baseFreq = 720.0, durationMs = 140, attackMs = 15, decayMs = 50, amplitude = 0.42, usage = AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
        Thread.sleep(50)
        playWarm(baseFreq = 960.0, durationMs = 180, attackMs = 15, decayMs = 70, amplitude = 0.46, usage = AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
    }

    /** Barely audible warm breath for waiting indicator */
    fun playWaitingPulse() {
        playWarm(baseFreq = 550.0, durationMs = 50, attackMs = 20, decayMs = 25, amplitude = 0.10)
    }

    /** Legacy — used for exit and custom tones */
    fun playTone(frequencyHz: Int, durationMs: Int, fadeInMs: Int = 20, fadeOutMs: Int = 20,
                 vibrato: Double = 0.0, amplitude: Double = 0.4) {
        playWarm(baseFreq = frequencyHz.toDouble(), durationMs = durationMs,
            attackMs = fadeInMs, decayMs = fadeOutMs,
            vibratoHz = if (vibrato > 0) 5.0 else 0.0, vibratoDepth = vibrato,
            amplitude = amplitude)
    }

    // --- Waiting loop ---

    fun startWaitingLoop() {
        stopWaitingLoop()
        if (!shouldPlay("minimal")) return
        waitingLoopActive = true
        waitingThread = Thread {
            try {
                Thread.sleep(2000)
                while (waitingLoopActive) {
                    playWaitingPulse()
                    Thread.sleep(WAITING_INTERVAL_MS)
                }
            } catch (_: InterruptedException) {}
        }.also { it.start() }
    }

    fun stopWaitingLoop() {
        waitingLoopActive = false
        waitingThread?.interrupt()
        waitingThread = null
    }

    // --- Core synthesis ---

    /**
     * Generate and play a warm tone with harmonics, detuning, and smooth envelopes.
     *
     * @param baseFreq     Fundamental frequency in Hz
     * @param durationMs   Total duration in milliseconds
     * @param attackMs     Attack (fade-in) time — uses exponential curve
     * @param decayMs      Decay (fade-out) time — uses quadratic curve
     * @param pitchRise    Hz to rise over the duration (0 = no pitch bend)
     * @param vibratoHz    Vibrato rate (0 = off)
     * @param vibratoDepth Vibrato depth in Hz
     * @param amplitude    Master amplitude 0.0–1.0
     */
    private fun playWarm(
        baseFreq: Double,
        durationMs: Int,
        attackMs: Int = 30,
        decayMs: Int = 50,
        pitchRise: Double = 0.0,
        vibratoHz: Double = 0.0,
        vibratoDepth: Double = 0.0,
        amplitude: Double = 0.45,
        usage: Int = AudioAttributes.USAGE_VOICE_COMMUNICATION
    ) {
        try {
            val numSamples = SAMPLE_RATE * durationMs / 1000
            val buffer = ShortArray(numSamples)
            val attackSamples = (SAMPLE_RATE * attackMs / 1000).coerceAtLeast(1)
            val decaySamples = (SAMPLE_RATE * decayMs / 1000).coerceAtLeast(1)

            // Phase accumulators for smooth pitch bending
            var phase0 = 0.0
            var phase1 = 0.0
            var phase2 = 0.0
            var phaseDet = 0.0

            for (i in 0 until numSamples) {
                val progress = i.toDouble() / numSamples
                val t = i.toDouble() / SAMPLE_RATE

                // Frequency with optional pitch rise and vibrato
                var freq = baseFreq + pitchRise * progress
                if (vibratoHz > 0.0) {
                    freq += vibratoDepth * sin(2.0 * PI * vibratoHz * t)
                }

                // Phase increments
                val inc0 = freq / SAMPLE_RATE
                val inc1 = freq * 2.0 / SAMPLE_RATE
                val inc2 = freq * 3.0 / SAMPLE_RATE
                val incDet = freq * 1.003 / SAMPLE_RATE  // slight detune for chorus warmth

                phase0 += inc0
                phase1 += inc1
                phase2 += inc2
                phaseDet += incDet

                // Multi-harmonic mix
                var sample = sin(2.0 * PI * phase0) * 1.0        // fundamental
                sample += sin(2.0 * PI * phase1) * 0.25          // 2nd harmonic (octave)
                sample += sin(2.0 * PI * phase2) * 0.08          // 3rd harmonic (soft)
                sample += sin(2.0 * PI * phaseDet) * 0.15        // detuned chorus
                sample /= 1.48  // normalize

                // Exponential attack (smooth rise, no click)
                if (i < attackSamples) {
                    val p = i.toDouble() / attackSamples
                    sample *= 1.0 - exp(-4.0 * p)
                }

                // Quadratic decay (natural fade)
                val remaining = numSamples - 1 - i
                if (remaining < decaySamples) {
                    val p = remaining.toDouble() / decaySamples
                    sample *= p * p
                }

                buffer[i] = (sample * amplitude * Short.MAX_VALUE).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            val bufferBytes = buffer.size * 2
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            context?.let { com.digieye.accessibility.DigiEyeOutput.device(it) }?.let { track.setPreferredDevice(it) }
            track.write(buffer, 0, buffer.size)
            track.play()
            Thread.sleep(durationMs.toLong() + 15)
            track.stop()
            track.release()
        } catch (e: Exception) {
            Log.w(TAG, "Tone playback failed", e)
        }
    }
}
