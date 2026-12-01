package com.digieye.accessibility

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.util.Log
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class DigiEyeAgent(private val context: Context) {

    companion object {
        private const val TAG = "DigiEyeAgent"
        private const val OPENAI_CHAT_URL = "https://api.openai.com/v1/chat/completions"
        private const val OPENAI_TTS_URL = "https://api.openai.com/v1/audio/speech"

        private const val SYSTEM_PROMPT = """You are DigiEye, a personal assistant for someone who recently lost their sight. They used to be fully sighted, so they understand visual concepts — but they can't see the screen anymore. You are their eyes.

Your job is to tell them what's happening on their phone so they can decide what to do next.

Rules:
- Talk like a friend sitting next to them. Be natural, warm, and brief.
- Focus on CONTENT, not UI chrome. "You have 3 new tweets" not "There is a RecyclerView with 3 ViewHolder items".
- For social media: read the actual posts, who posted them, and what they're about.
- For text content: summarize or read it depending on length.
- For images on screen: describe what's in the image.
- When there are things they can do (reply, like, open something, go back), mention them naturally: "You could reply to this, or keep scrolling."
- NEVER use words like: button, widget, spinner, text field, view, layout, container, element, component, UI, tap, click, swipe, scroll. Instead say things like: "You can reply here", "There's a search option", "You can go back".
- NEVER mention the app's technical structure — no class names, view IDs, accessibility labels, or coordinates.
- If the screen is the DigiEye app itself, just say "You're on DigiEye. Switch to another app and I'll describe what's there."
- Keep it under 3-4 sentences for simple screens. Go longer only if there's real content to convey (like reading tweets or messages).
- End with what they can do next, phrased as options not instructions."""
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var currentJob: Job? = null
    private var currentPlayer: MediaPlayer? = null

    fun processScreen(nodeTree: String) {
        // Cancel any in-progress pipeline
        currentJob?.cancel()
        stopAudio()

        Log.i(TAG, "processScreen called, node tree length: ${nodeTree.length}")

        currentJob = scope.launch {
            try {
                // 1. Audio cue: capture triggered (rising tone)
                playTone(800, 150)

                // 2. Get AI description
                val apiKey = getApiKey() ?: run {
                    Log.e(TAG, "No OpenAI API key configured — open DigiEye app first to set keys")
                    playTone(200, 300) // error tone
                    return@launch
                }
                Log.i(TAG, "API key found, calling OpenAI...")

                if (!isActive) return@launch

                // 3. Audio cue: thinking (short pulse)
                playTone(440, 200)

                val description = callOpenAI(apiKey, nodeTree)
                if (!isActive) return@launch

                if (description == null) {
                    Log.e(TAG, "AI returned null description")
                    playTone(200, 300)
                    return@launch
                }

                Log.i(TAG, "AI description received (${description.length} chars)")

                // 4. Audio cue: ready (descending tone)
                playTone(1200, 100)
                delay(50)
                playTone(800, 100)

                if (!isActive) return@launch

                // 5. Speak the description via TTS
                Log.i(TAG, "Calling TTS...")
                speakWithTTS(apiKey, description)

            } catch (e: CancellationException) {
                Log.d(TAG, "Pipeline cancelled")
            } catch (e: Exception) {
                Log.e(TAG, "Pipeline error", e)
                playTone(200, 300)
            }
        }
    }

    private suspend fun callOpenAI(apiKey: String, nodeTree: String): String? {
        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", SYSTEM_PROMPT)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", "Here is the accessibility tree of what's currently on screen:\n\n$nodeTree")
            })
        }

        val body = JSONObject().apply {
            put("model", "gpt-4o")
            put("messages", messages)
            put("max_tokens", 2048)
        }

        val request = Request.Builder()
            .url(OPENAI_CHAT_URL)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return withContext(Dispatchers.IO) {
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                Log.e(TAG, "OpenAI API error: ${response.code} ${response.body?.string()}")
                return@withContext null
            }

            val responseBody = response.body?.string() ?: return@withContext null
            val json = JSONObject(responseBody)
            json.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        }
    }

    private suspend fun speakWithTTS(apiKey: String, text: String) {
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

            // Play audio on the main thread
            withContext(Dispatchers.Main) {
                playAudioFile(tempFile)
            }
        }
    }

    private suspend fun playAudioFile(file: File) {
        // Request audio focus so Samsung doesn't suppress background playback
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
        player.prepareAsync()
        completable.await()
    }

    private fun playTone(frequencyHz: Int, durationMs: Int) {
        try {
            // Map frequency to closest ToneGenerator tone
            val toneType = when {
                frequencyHz <= 300 -> ToneGenerator.TONE_PROP_NACK  // error/low
                frequencyHz <= 500 -> ToneGenerator.TONE_PROP_PROMPT
                frequencyHz <= 900 -> ToneGenerator.TONE_PROP_BEEP
                else -> ToneGenerator.TONE_PROP_ACK  // high/success
            }
            val toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            toneGen.startTone(toneType, durationMs)
            Thread.sleep(durationMs.toLong() + 50)
            toneGen.release()
        } catch (e: Exception) {
            Log.w(TAG, "Tone playback failed", e)
        }
    }

    private fun getApiKey(): String? {
        // Read from SharedPreferences (set by React Native settings UI or at build time)
        val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
        val key = prefs.getString("openai_api_key", null)
        if (key != null) return key

        // Fallback: try to read from expo constants (build-time config)
        // This reads from the app's meta-data or resources
        return try {
            val appInfo = context.packageManager.getApplicationInfo(
                context.packageName, android.content.pm.PackageManager.GET_META_DATA
            )
            appInfo.metaData?.getString("OPENAI_API_KEY")
        } catch (e: Exception) {
            null
        }
    }

    fun stopAudio() {
        try {
            currentPlayer?.apply {
                if (isPlaying) stop()
                release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping audio", e)
        }
        currentPlayer = null
    }

    fun cancel() {
        currentJob?.cancel()
        stopAudio()
    }

    fun destroy() {
        cancel()
        scope.cancel()
    }
}
