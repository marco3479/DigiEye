package com.digieye.core

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

class PermissionRequestActivity : Activity() {

    companion object {
        private const val TAG = "PermissionRequest"
        const val EXTRA_PERMISSIONS = "permissions"
        const val EXTRA_EXPLANATION = "explanation"
        private const val REQUEST_CODE = 4201
        private const val FALLBACK_DELAY_MS = 2200L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile
    private var flowStarted = false
    private var permissions: List<String> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        permissions = intent.getStringArrayListExtra(EXTRA_PERMISSIONS)?.filter { it.isNotBlank() } ?: emptyList()
        if (permissions.isEmpty()) {
            finish()
            return
        }

        val explanation = intent.getStringExtra(EXTRA_EXPLANATION)?.trim().orEmpty()
        mainHandler.postDelayed({ startPermissionFlow() }, FALLBACK_DELAY_MS)

        if (explanation.isBlank()) {
            startPermissionFlow()
            return
        }

        tts = TextToSpeech(applicationContext) { status ->
            if (status != TextToSpeech.SUCCESS) {
                Log.w(TAG, "TTS init failed; requesting permission without speech")
                startPermissionFlow()
                return@TextToSpeech
            }

            tts?.language = Locale.getDefault()
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    mainHandler.post { startPermissionFlow() }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post { startPermissionFlow() }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    mainHandler.post { startPermissionFlow() }
                }
            })
            tts?.speak(explanation, TextToSpeech.QUEUE_FLUSH, null, "permission_explanation")
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        finish()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    private fun startPermissionFlow() {
        if (flowStarted) return
        flowStarted = true
        mainHandler.removeCallbacksAndMessages(null)

        val writeSettingsRequested = permissions.contains(Manifest.permission.WRITE_SETTINGS)
        if (writeSettingsRequested) {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:$packageName")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
            finish()
            return
        }

        requestPermissions(permissions.toTypedArray(), REQUEST_CODE)
    }
}
