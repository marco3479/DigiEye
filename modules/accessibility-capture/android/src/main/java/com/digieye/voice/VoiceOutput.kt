package com.digieye.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class VoiceOutput(private val context: Context) {

    companion object {
        private const val TAG = "VoiceOutput"
        private const val OPENAI_TTS_URL = "https://api.openai.com/v1/audio/speech"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private var currentPlayer: MediaPlayer? = null
    private var currentCompletable: CompletableDeferred<Unit>? = null

    suspend fun speak(apiKey: String, text: String) {
        val body = JSONObject().apply {
            put("model", "tts-1")
            put("input", text)
            put("voice", "onyx")
            put("response_format", "mp3")
        }

        val request = Request.Builder()
            .url(OPENAI_TTS_URL)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        withContext(Dispatchers.IO) {
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                Log.e(TAG, "TTS API error: ${response.code} ${response.body?.string()}")
                return@withContext
            }

            val audioBytes = response.body?.bytes() ?: return@withContext
            Log.i(TAG, "TTS audio received: ${audioBytes.size} bytes")
            val tempFile = File(context.cacheDir, "digieye_tts_${System.currentTimeMillis()}.mp3")
            FileOutputStream(tempFile).use { it.write(audioBytes) }

            withContext(Dispatchers.Main) {
                playAudioFile(tempFile)
            }
        }
    }

    private suspend fun playAudioFile(file: File) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val focusRequest = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
        audioManager.requestAudioFocus(focusRequest)

        val completable = CompletableDeferred<Unit>()

        val player = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            setDataSource(file.absolutePath)
            setOnPreparedListener { mp ->
                Log.i(TAG, "Starting TTS playback (duration: ${mp.duration}ms)")
                mp.start()
            }
            setOnCompletionListener {
                it.release()
                file.delete()
                currentPlayer = null
                audioManager.abandonAudioFocusRequest(focusRequest)
                completable.complete(Unit)
            }
            setOnErrorListener { mp, what, extra ->
                Log.e(TAG, "MediaPlayer error: $what / $extra")
                mp.release()
                file.delete()
                currentPlayer = null
                audioManager.abandonAudioFocusRequest(focusRequest)
                completable.complete(Unit)
                true
            }
        }

        currentPlayer = player
        currentCompletable = completable
        player.prepareAsync()
        completable.await()
    }

    fun stop() {
        try {
            currentPlayer?.apply {
                if (isPlaying) stop()
                release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping audio", e)
        }
        currentPlayer = null
        // Unblock any suspended speak() call
        currentCompletable?.complete(Unit)
        currentCompletable = null
    }
}
