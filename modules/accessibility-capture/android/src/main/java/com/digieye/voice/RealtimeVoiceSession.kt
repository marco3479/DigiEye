package com.digieye.voice

import android.util.Base64
import android.util.Log
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import com.digieye.core.ToolDefinitions
import java.util.concurrent.TimeUnit

/**
 * WebSocket client for OpenAI's Realtime API.
 *
 * Handles the full voice session lifecycle:
 * - Connects to wss://api.openai.com/v1/realtime
 * - Configures session with tools, VAD, and audio formats
 * - Streams mic audio via input_audio_buffer.append
 * - Receives and routes audio deltas to RealtimeAudioStream
 * - Handles function calls by delegating to the orchestrator and sending results back
 */
class RealtimeVoiceSession(
    private val apiKey: String,
    private val audioStream: RealtimeAudioStream
) {

    companion object {
        private const val TAG = "RealtimeVoiceSession"
        private const val REALTIME_URL = "wss://api.openai.com/v1/realtime?model=gpt-4o-mini-realtime-preview"
        private const val RECONNECT_DELAY_MS = 2000L
        private const val MAX_RECONNECT_ATTEMPTS = 3
    }

    /** Callback for function calls — orchestrator executes and returns text result */
    var onFunctionCall: ((name: String, callId: String, arguments: String) -> Unit)? = null

    /** Called when the session is fully connected and configured */
    var onSessionReady: (() -> Unit)? = null

    /** Called when the server detects speech start (VAD) */
    var onSpeechStarted: (() -> Unit)? = null

    /** Called when the server detects speech end (VAD) */
    var onSpeechStopped: (() -> Unit)? = null

    /** Called when response audio starts playing */
    var onResponseStarted: (() -> Unit)? = null

    /** Called when the full response (audio + function calls) is done */
    var onResponseDone: (() -> Unit)? = null

    /** Called on unrecoverable error or disconnect */
    var onError: ((message: String) -> Unit)? = null

    /** Called when user's speech is transcribed (for logging/context) */
    var onTranscript: ((text: String) -> Unit)? = null

    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS) // no timeout for WebSocket
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null

    @Volatile
    var isConnected = false
        private set

    @Volatile
    var isResponseActive = false
        private set

    private var reconnectAttempts = 0

    // --- Connection lifecycle ---

    fun connect() {
        if (isConnected) {
            Log.w(TAG, "Already connected")
            return
        }

        Log.i(TAG, "Connecting to Realtime API...")

        val request = Request.Builder()
            .url(REALTIME_URL)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("OpenAI-Beta", "realtime=v1")
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {

            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "WebSocket connected")
                isConnected = true
                reconnectAttempts = 0
                configureSession()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerEvent(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "WebSocket failure: ${t.message}", t)
                isConnected = false
                isResponseActive = false

                if (reconnectAttempts < MAX_RECONNECT_ATTEMPTS) {
                    reconnectAttempts++
                    Log.i(TAG, "Reconnecting (attempt $reconnectAttempts/$MAX_RECONNECT_ATTEMPTS)...")
                    Thread.sleep(RECONNECT_DELAY_MS)
                    connect()
                } else {
                    onError?.invoke("Connection failed after $MAX_RECONNECT_ATTEMPTS attempts: ${t.message}")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.i(TAG, "WebSocket closing: $code $reason")
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.i(TAG, "WebSocket closed: $code $reason")
                isConnected = false
                isResponseActive = false
            }
        })
    }

    fun disconnect() {
        Log.i(TAG, "Disconnecting...")
        isConnected = false
        isResponseActive = false
        audioStream.stopCapture()
        audioStream.stopPlayback()
        webSocket?.close(1000, "Client disconnect")
        webSocket = null
    }

    // --- Session configuration ---

    private fun configureSession() {
        val sessionConfig = JSONObject().apply {
            put("type", "session.update")
            put("session", JSONObject().apply {
                put("modalities", JSONArray().apply {
                    put("text")
                    put("audio")
                })
                put("voice", "echo")
                put("instructions", ToolDefinitions.SYSTEM_INSTRUCTIONS)
                put("input_audio_format", "pcm16")
                put("output_audio_format", "pcm16")
                put("input_audio_transcription", JSONObject().apply {
                    put("model", "whisper-1")
                })
                put("turn_detection", JSONObject().apply {
                    put("type", "server_vad")
                    put("threshold", 0.5)
                    put("prefix_padding_ms", 300)
                    put("silence_duration_ms", 700)
                })
                put("tools", ToolDefinitions.buildRealtimeTools())
            })
        }

        send(sessionConfig)
        Log.i(TAG, "Session configuration sent")
    }

    // --- Audio streaming ---

    /** Start streaming mic audio to the server */
    fun startStreaming() {
        if (!isConnected) {
            Log.w(TAG, "Cannot stream — not connected")
            return
        }

        audioStream.onAudioChunk = { base64Audio ->
            sendAudioChunk(base64Audio)
        }
        audioStream.startCapture()
        Log.i(TAG, "Mic streaming started")
    }

    /** Stop streaming mic audio */
    fun stopStreaming() {
        audioStream.stopCapture()
        audioStream.onAudioChunk = null
        Log.i(TAG, "Mic streaming stopped")
    }

    private fun sendAudioChunk(base64Audio: String) {
        if (!isConnected) return
        val event = JSONObject().apply {
            put("type", "input_audio_buffer.append")
            put("audio", base64Audio)
        }
        send(event)
    }

    /** Manually commit the audio buffer (useful if VAD is off) */
    fun commitAudioBuffer() {
        send(JSONObject().apply { put("type", "input_audio_buffer.commit") })
    }

    /** Clear the audio input buffer */
    fun clearAudioBuffer() {
        send(JSONObject().apply { put("type", "input_audio_buffer.clear") })
    }

    // --- Interruption ---

    /** Cancel the current response (e.g., user started speaking during playback) */
    fun cancelResponse() {
        if (!isResponseActive) return
        send(JSONObject().apply { put("type", "response.cancel") })
        audioStream.stopPlayback()
        isResponseActive = false
        Log.i(TAG, "Response cancelled")
    }

    // --- Function call results ---

    /** Send the result of a function call back to the server */
    fun sendFunctionCallResult(callId: String, result: String) {
        if (!isConnected) return

        // Add the function call output to the conversation
        val outputEvent = JSONObject().apply {
            put("type", "conversation.item.create")
            put("item", JSONObject().apply {
                put("type", "function_call_output")
                put("call_id", callId)
                put("output", result)
            })
        }
        send(outputEvent)

        // Trigger a new response now that the function result is available
        val responseEvent = JSONObject().apply {
            put("type", "response.create")
        }
        send(responseEvent)

        Log.i(TAG, "Function call result sent for $callId")
    }

    // --- Server event handling ---

    private fun handleServerEvent(text: String) {
        try {
            val event = JSONObject(text)
            val type = event.optString("type", "")

            when (type) {
                "session.created" -> {
                    Log.i(TAG, "Session created: ${event.optJSONObject("session")?.optString("id")}")
                }
                "session.updated" -> {
                    Log.i(TAG, "Session configured successfully")
                    onSessionReady?.invoke()
                }
                "error" -> {
                    val error = event.optJSONObject("error")
                    val message = error?.optString("message") ?: "Unknown error"
                    val code = error?.optString("code") ?: ""
                    Log.e(TAG, "Server error [$code]: $message")
                    onError?.invoke(message)
                }

                // --- Input speech events (server VAD) ---
                "input_audio_buffer.speech_started" -> {
                    Log.d(TAG, "Speech started (VAD)")
                    // If the model is currently speaking, interrupt it
                    if (isResponseActive) {
                        cancelResponse()
                    }
                    onSpeechStarted?.invoke()
                }
                "input_audio_buffer.speech_stopped" -> {
                    Log.d(TAG, "Speech stopped (VAD)")
                    onSpeechStopped?.invoke()
                }
                "input_audio_buffer.committed" -> {
                    Log.d(TAG, "Audio buffer committed")
                }

                // --- Transcription ---
                "conversation.item.input_audio_transcription.completed" -> {
                    val transcript = event.optString("transcript", "").trim()
                    if (transcript.isNotEmpty()) {
                        Log.i(TAG, "User said: $transcript")
                        onTranscript?.invoke(transcript)
                    }
                }

                // --- Response lifecycle ---
                "response.created" -> {
                    isResponseActive = true
                    Log.d(TAG, "Response created")
                }
                "response.done" -> {
                    isResponseActive = false
                    Log.d(TAG, "Response done")
                    onResponseDone?.invoke()
                }

                // --- Audio output ---
                "response.audio.delta" -> {
                    val delta = event.optString("delta", "")
                    if (delta.isNotEmpty()) {
                        if (!audioStream.isPlaying) {
                            onResponseStarted?.invoke()
                        }
                        audioStream.writeAudioChunk(delta)
                    }
                }
                "response.audio.done" -> {
                    Log.d(TAG, "Response audio complete")
                    // Don't stop playback — let AudioTrack drain naturally
                }

                // --- Text output (for logging) ---
                "response.audio_transcript.delta" -> {
                    // Assistant's speech transcript, useful for logging
                    val delta = event.optString("delta", "")
                    Log.v(TAG, "Assistant transcript delta: $delta")
                }
                "response.audio_transcript.done" -> {
                    val transcript = event.optString("transcript", "")
                    Log.i(TAG, "Assistant said: $transcript")
                }

                // --- Function calls ---
                "response.function_call_arguments.done" -> {
                    val name = event.optString("name", "")
                    val callId = event.optString("call_id", "")
                    val arguments = event.optString("arguments", "{}")
                    Log.i(TAG, "Function call: $name($arguments) [callId=$callId]")
                    onFunctionCall?.invoke(name, callId, arguments)
                }

                // --- Rate limits (informational) ---
                "rate_limits.updated" -> {
                    Log.v(TAG, "Rate limits updated")
                }

                else -> {
                    Log.v(TAG, "Unhandled event: $type")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling server event", e)
        }
    }

    // --- Utility ---

    private fun send(event: JSONObject) {
        val text = event.toString()
        val sent = webSocket?.send(text) ?: false
        if (!sent) {
            Log.w(TAG, "Failed to send event: ${event.optString("type")}")
        }
    }
}
