package com.digieye.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Continuously listens for the wake word "DigiEye" using Android's SpeechRecognizer.
 * When detected, fires onWakeWord with any trailing command text.
 *
 * Must be started/stopped on the main thread.
 */
class WakeWordDetector(
    private val context: Context,
    private val onWakeWord: (command: String?) -> Unit
) {

    companion object {
        private const val TAG = "WakeWordDetector"
        private const val RESTART_DELAY_MS = 600L

        private val WAKE_PATTERNS = listOf(
            "hey digi", "hey digit", "hey didgy", "hey diggy",
            "a digi", "ok digi",  // common misrecognitions of "hey digi"
            "digi eye", "digieye", "digi-eye",
            "did you eye", "digit eye", "digital eye"
        )
    }

    private var recognizer: SpeechRecognizer? = null
    @Volatile
    var isRunning = false
        private set
    private val mainHandler = Handler(Looper.getMainLooper())

    fun start() {
        if (isRunning) return
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            Log.w(TAG, "Speech recognition not available")
            return
        }
        isRunning = true
        Log.i(TAG, "Wake word detector starting")
        mainHandler.post { beginListening() }
    }

    fun stop() {
        if (!isRunning) return
        isRunning = false
        Log.i(TAG, "Wake word detector stopping")
        // Clean up immediately if on main thread (common case: called from wake word callback)
        // Otherwise post to main handler
        val cleanup = {
            try {
                recognizer?.cancel()
                recognizer?.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping recognizer", e)
            }
            recognizer = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            cleanup()
        } else {
            mainHandler.post { cleanup() }
        }
    }

    private fun beginListening() {
        if (!isRunning) return

        try {
            recognizer?.destroy()
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(WakeListener())
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }

            recognizer?.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start wake word listening", e)
            scheduleRestart()
        }
    }

    private fun scheduleRestart() {
        if (!isRunning) return
        mainHandler.postDelayed({ beginListening() }, RESTART_DELAY_MS)
    }

    private fun checkForWakeWord(text: String): String? {
        val lower = text.lowercase().trim()

        for (pattern in WAKE_PATTERNS) {
            val idx = lower.indexOf(pattern)
            if (idx >= 0) {
                val remainder = lower.substring(idx + pattern.length).trim()
                return remainder.ifEmpty { null }
            }
        }
        return null // sentinel: no wake word found
    }

    // Returns true if wake word was detected
    private fun processText(text: String): Boolean {
        val lower = text.lowercase().trim()

        for (pattern in WAKE_PATTERNS) {
            if (lower.contains(pattern)) {
                val idx = lower.indexOf(pattern)
                val remainder = lower.substring(idx + pattern.length).trim()
                Log.i(TAG, "Wake word detected! Remainder: '$remainder'")
                onWakeWord(remainder.ifEmpty { null })
                return true
            }
        }
        return false
    }

    private inner class WakeListener : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            if (matches != null) {
                for (text in matches) {
                    if (processText(text)) {
                        // Stop this session — orchestrator will take over
                        recognizer?.cancel()
                        return
                    }
                }
            }
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            if (matches != null) {
                for (text in matches) {
                    if (processText(text)) return
                }
            }
            // No wake word found — restart
            scheduleRestart()
        }

        override fun onError(error: Int) {
            // Timeout and no-match are expected — just restart
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    // Silent restart
                }
                else -> {
                    Log.d(TAG, "Wake word listener error: $error")
                }
            }
            scheduleRestart()
        }
    }
}
