package com.digieye.core

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.speech.SpeechRecognizer
import android.util.Log
import com.digieye.adapters.AudioRecorder
import com.digieye.adapters.ContactsAdapter
import com.digieye.adapters.FileAdapter
import com.digieye.adapters.NotificationAdapter
import com.digieye.adapters.PhoneAdapter
import com.digieye.adapters.SmsAdapter
import com.digieye.adapters.WhatsAppAdapter
import com.digieye.adapters.XAdapter
import com.digieye.adapters.AppLauncherAdapter
import com.digieye.adapters.NavigationAdapter
import com.digieye.adapters.SystemControlsAdapter
import com.digieye.adapters.CalendarAdapter
import com.digieye.adapters.GmailAdapter
import com.digieye.adapters.MapsAdapter
import com.digieye.adapters.WebBrowserAdapter
import com.digieye.accessibility.DigiEyeAccessibilityService
import com.digieye.voice.AudioCues
import com.digieye.voice.RealtimeAudioStream
import com.digieye.voice.RealtimeVoiceSession
import com.digieye.voice.VoiceInput
import com.digieye.voice.VoiceOutput
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONArray
import org.json.JSONObject

class DigiEyeOrchestrator(private val context: Context) : VoiceInput.Listener {

    companion object {
        private const val TAG = "DigiEyeOrchestrator"
        private const val OPENAI_CHAT_URL = "https://api.openai.com/v1/chat/completions"

        private const val SCREEN_DESCRIBE_PROMPT = """You are DigiEye, a personal assistant for someone who recently lost their sight. They used to be fully sighted, so they understand visual concepts — but they can't see the screen anymore. You are their eyes.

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

        private val EXIT_PHRASES = setOf(
            "that's all", "thats all", "i'm done", "im done",
            "goodbye", "good bye", "bye", "see you", "nevermind",
            "never mind", "stop listening", "go to sleep"
        )

        private val CONFIRM_PHRASES = setOf(
            "confirm", "confirmed", "yes", "yeah", "yep", "sure", "okay", "ok",
            "do it", "send it", "call them", "call him", "call her", "place the call"
        )
    }

    val audioCues = AudioCues().apply { this.context = this@DigiEyeOrchestrator.context }
    val voiceInput = VoiceInput(context)
    val voiceOutput = VoiceOutput(context)
    val conversationState = ConversationState()
    val intentParser = IntentParser()
    val fileAdapter = FileAdapter(context)
    val contactsAdapter = ContactsAdapter(context)
    val phoneAdapter = PhoneAdapter(context, contactsAdapter)
    val smsAdapter = SmsAdapter(context, contactsAdapter)
    val whatsAppAdapter = WhatsAppAdapter(context)
    val notificationAdapter = NotificationAdapter(context)
    val appLauncherAdapter = AppLauncherAdapter(context)
    val navigationAdapter = NavigationAdapter()
    val systemControlsAdapter = SystemControlsAdapter(context)
    val audioRecorder = AudioRecorder(context)
    val calendarAdapter = CalendarAdapter(context)
    val gmailAdapter = GmailAdapter(context)
    val mapsAdapter = MapsAdapter(context)
    val webBrowserAdapter = WebBrowserAdapter(context)
    val xAdapter = XAdapter()
    private val mainHandler = Handler(Looper.getMainLooper())

    // Callback to get current node tree from AccessibilityService
    var nodeTreeProvider: (() -> String)? = null

    // Callback for wake word state changes (start/stop detector)
    var onWakeWordSettingChanged: ((enabled: Boolean) -> Unit)? = null
    // Callback when going idle (so service can restart wake word detector)
    var onBecameIdle: (() -> Unit)? = null

    // Realtime API session (primary voice path)
    private var realtimeSession: RealtimeVoiceSession? = null
    private val realtimeAudioStream = RealtimeAudioStream()
    private var idleTimeoutJob: Job? = null
    private val idleTimeoutMs = 30_000L  // 30 seconds of silence → auto-disconnect
    @Volatile
    var useRealtimeApi = true  // Toggle between realtime and legacy pipeline

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var currentJob: Job? = null
    @Volatile
    private var incomingCallCommandActive = false
    @Volatile
    private var resumeRealtimeAfterCall = false
    @Volatile
    private var resumeLegacyAfterCall = false
    @Volatile
    private var incomingCallInterruptionActive = false

    init {
        voiceInput.setListener(this)
    }

    // --- Realtime API ---

    /**
     * Start a Realtime API voice session. This replaces the entire
     * SpeechRecognizer → IntentParser → TTS pipeline with a single
     * WebSocket that handles audio-in, reasoning, and audio-out.
     */
    fun startRealtimeSession() {
        val apiKey = getApiKey()
        if (apiKey == null) {
            Log.e(TAG, "No API key for Realtime session")
            scope.launch { audioCues.playErrorTone() }
            onBecameIdle?.invoke()
            return
        }

        // If already connected, just start streaming
        realtimeSession?.let { session ->
            if (session.isConnected) {
                Log.i(TAG, "Realtime session already active, starting mic stream")
                session.startStreaming()
                return
            }
        }

        Log.i(TAG, "Starting Realtime API session")
        conversationState.transitionTo(PipelineState.PROCESSING)

        val session = RealtimeVoiceSession(apiKey, realtimeAudioStream)

        session.onSessionReady = {
            Log.i(TAG, "Realtime session ready, starting mic stream")
            conversationState.transitionTo(PipelineState.LISTENING)
            session.startStreaming()
            // Brief subtle cue — the voice itself will greet naturally
            scope.launch { audioCues.playListeningTone() }
            resetIdleTimeout()
        }

        session.onSpeechStarted = {
            Log.d(TAG, "User started speaking (VAD)")
            cancelIdleTimeout()
            conversationState.transitionTo(PipelineState.LISTENING)
        }

        session.onSpeechStopped = {
            Log.d(TAG, "User stopped speaking (VAD)")
            conversationState.transitionTo(PipelineState.PROCESSING)
            // No thinking tone — the Realtime API responds near-instantly
        }

        session.onResponseStarted = {
            Log.d(TAG, "Response audio started")
            cancelIdleTimeout()
            conversationState.transitionTo(PipelineState.PRESENTING)
        }

        session.onResponseDone = {
            Log.d(TAG, "Response complete")
            conversationState.transitionTo(PipelineState.LISTENING)
            // No waiting loop beeps — the realtime session is naturally listening
            resetIdleTimeout()
        }

        session.onFunctionCall = { name, callId, arguments ->
            Log.i(TAG, "Realtime function call: $name")
            cancelIdleTimeout()
            scope.launch {
                val result = executeRealtimeFunctionCall(name, arguments)
                session.sendFunctionCallResult(callId, result)
            }
        }

        session.onTranscript = { text ->
            Log.i(TAG, "User transcript: $text")
            // Check for exit phrases — normalize Whisper output (strips punctuation, lowercases)
            val normalized = text.lowercase().trim().replace(Regex("[.!?,;:'\"]+"), "").trim()
            if (normalized in EXIT_PHRASES || EXIT_PHRASES.any { normalized.endsWith(it) }) {
                Log.i(TAG, "Exit phrase detected in realtime session: $normalized")
                disconnectRealtimeSession()
                scope.launch {
                    audioCues.playTone(800, 100)
                    delay(50)
                    audioCues.playTone(400, 150)
                }
                onBecameIdle?.invoke()
            }
        }

        session.onError = { message ->
            Log.e(TAG, "Realtime session error: $message")
            cancelIdleTimeout()
            realtimeSession = null
            conversationState.transitionTo(PipelineState.IDLE)
            scope.launch { audioCues.playErrorTone() }

            // Fall back to legacy pipeline
            if (useRealtimeApi) {
                Log.w(TAG, "Realtime API failed, falling back to legacy pipeline")
                useRealtimeApi = false
            }
            onBecameIdle?.invoke()
        }

        realtimeSession = session
        session.connect()
    }

    fun disconnectRealtimeSession() {
        cancelIdleTimeout()
        audioCues.stopWaitingLoop()
        realtimeSession?.disconnect()
        realtimeSession = null
        conversationState.transitionTo(PipelineState.IDLE)
    }

    private fun resetIdleTimeout() {
        cancelIdleTimeout()
        idleTimeoutJob = scope.launch {
            delay(idleTimeoutMs)
            Log.i(TAG, "Idle timeout reached (${idleTimeoutMs / 1000}s), disconnecting realtime session")
            disconnectRealtimeSession()
            mainHandler.post {
                audioCues.playTone(600, 100)
            }
            onBecameIdle?.invoke()
        }
    }

    private fun cancelIdleTimeout() {
        idleTimeoutJob?.cancel()
        idleTimeoutJob = null
    }

    /**
     * Execute a function call from the Realtime API and return the text result.
     * This reuses the existing routeIntent() logic.
     */
    private suspend fun executeRealtimeFunctionCall(name: String, argumentsJson: String): String {
        return try {
            // Special handling: for describe_screen, return raw node tree
            // so the Realtime model can describe it directly (avoids double GPT call)
            if (name == "describe_screen") {
                val nodeTree = nodeTreeProvider?.invoke()
                return nodeTree ?: "I can't access the screen right now."
            }
            // general_question: the Realtime model can answer directly — just return
            // a hint to answer conversationally (no separate GPT call needed)
            if (name == "general_question") {
                val args = try { JSONObject(argumentsJson) } catch (e: Exception) { JSONObject() }
                return "Please answer this question directly: ${args.optString("query", "")}"
            }

            val args = try { JSONObject(argumentsJson) } catch (e: Exception) { JSONObject() }
            val intent = mapFunctionToIntent(name, args)
            val apiKey = getApiKey() ?: return "Error: No API key available"
            routeIntent(apiKey, intent)
        } catch (e: Exception) {
            Log.e(TAG, "Error executing function call $name", e)
            "Sorry, I encountered an error: ${e.message}"
        }
    }

    /**
     * Map a function name + args to a DigiEyeIntent.
     * Shared between Realtime API function calls and legacy IntentParser.
     */
    private fun mapFunctionToIntent(functionName: String, args: JSONObject): DigiEyeIntent {
        return when (functionName) {
            "x_check_mentions" -> DigiEyeIntent.XCheckMentions()
            "x_read_post" -> DigiEyeIntent.XReadPost(index = args.optInt("index", 0).takeIf { it > 0 })
            "x_draft_reply" -> DigiEyeIntent.XDraftReply(text = args.optString("text", ""))
            "x_confirm_post" -> DigiEyeIntent.XConfirmPost
            "x_search" -> DigiEyeIntent.XSearch(query = args.optString("query", ""))
            "x_read_timeline" -> DigiEyeIntent.XReadTimeline
            "file_list_recent" -> DigiEyeIntent.FileListRecent
            "file_search" -> DigiEyeIntent.FileSearch(query = args.optString("query", ""))
            "file_open" -> DigiEyeIntent.FileOpen(
                index = args.optInt("index", 0).takeIf { it > 0 },
                name = args.optString("name", "").takeIf { it.isNotEmpty() }
            )
            "file_summarize" -> DigiEyeIntent.FileSummarize
            "file_navigate" -> DigiEyeIntent.FileNavigate(
                direction = if (args.optString("direction") == "previous")
                    DigiEyeIntent.Direction.PREVIOUS else DigiEyeIntent.Direction.NEXT
            )
            "file_create" -> DigiEyeIntent.FileCreate(
                name = args.optString("name", "untitled"),
                content = args.optString("content", "")
            )
            "file_append" -> DigiEyeIntent.FileAppend(content = args.optString("content", ""))
            "file_edit" -> DigiEyeIntent.FileEdit(content = args.optString("content", ""))
            "file_play" -> DigiEyeIntent.FilePlay
            "file_rename" -> DigiEyeIntent.FileRename(newName = args.optString("new_name", ""))
            "file_move" -> DigiEyeIntent.FileMove(destination = args.optString("destination", ""))
            "dir_rename" -> DigiEyeIntent.DirectoryRename(newName = args.optString("new_name", ""))
            "dir_create" -> DigiEyeIntent.DirectoryCreate(name = args.optString("name", "new folder"))
            "dir_navigate" -> DigiEyeIntent.DirectoryNavigate(name = args.optString("name", ""))
            "dir_up" -> DigiEyeIntent.DirectoryUp
            "dir_list" -> DigiEyeIntent.DirectoryList
            "audio_start_recording" -> DigiEyeIntent.AudioStartRecording(
                name = args.optString("name", "").takeIf { it.isNotEmpty() }
            )
            "audio_stop_recording" -> DigiEyeIntent.AudioStopRecording
            "audio_transcribe" -> DigiEyeIntent.AudioTranscribe
            // --- Phone domain ---
            "phone_call" -> DigiEyeIntent.PhoneCall(
                contact = args.optString("contact", "").takeIf { it.isNotEmpty() },
                number = args.optString("number", "").takeIf { it.isNotEmpty() }
            )
            "phone_answer" -> DigiEyeIntent.PhoneAnswer
            "phone_reject" -> DigiEyeIntent.PhoneReject
            "phone_reject_with_message" -> DigiEyeIntent.PhoneRejectWithMessage(
                message = args.optString("message", "I can't talk right now")
            )
            "phone_speaker_toggle" -> DigiEyeIntent.PhoneSpeakerToggle(
                enabled = args.optBoolean("enabled", true)
            )
            "phone_recent_calls" -> DigiEyeIntent.PhoneRecentCalls
            "phone_call_back" -> DigiEyeIntent.PhoneCallBack(
                index = args.optInt("index", 1)
            )
            // --- Contact domain ---
            "contact_search" -> DigiEyeIntent.ContactSearch(
                name = args.optString("name", "")
            )
            "contact_add" -> DigiEyeIntent.ContactAdd
            "contact_details" -> DigiEyeIntent.ContactDetails(
                name = args.optString("name", "")
            )
            // --- SMS domain ---
            "sms_send" -> DigiEyeIntent.SmsSend(
                contact = args.optString("contact", ""),
                message = args.optString("message", "")
            )
            "sms_read" -> DigiEyeIntent.SmsRead
            "sms_read_more" -> DigiEyeIntent.SmsReadMore
            "sms_reply" -> DigiEyeIntent.SmsReply(
                message = args.optString("message", "")
            )
            // --- WhatsApp domain ---
            "whatsapp_check" -> DigiEyeIntent.WhatsAppCheck
            "whatsapp_open_chat" -> DigiEyeIntent.WhatsAppOpenChat(
                contact = args.optString("contact", "")
            )
            "whatsapp_read_chat" -> DigiEyeIntent.WhatsAppReadChat
            "whatsapp_read_more" -> DigiEyeIntent.WhatsAppReadMore
            "whatsapp_send" -> DigiEyeIntent.WhatsAppSend(
                contact = args.optString("contact", ""),
                message = args.optString("message", "")
            )
            "whatsapp_play_voice" -> DigiEyeIntent.WhatsAppPlayVoice
            "whatsapp_reply" -> DigiEyeIntent.WhatsAppReply(
                message = args.optString("message", "")
            )
            // --- Notification domain ---
            "notification_read" -> DigiEyeIntent.NotificationRead
            "notification_read_app" -> DigiEyeIntent.NotificationReadApp(
                app = args.optString("app", "")
            )
            "notification_open" -> DigiEyeIntent.NotificationOpen(
                index = args.optInt("index", 1)
            )
            "notification_dismiss" -> DigiEyeIntent.NotificationDismiss(
                index = args.optInt("index", 1)
            )
            "notification_dismiss_all" -> DigiEyeIntent.NotificationDismissAll
            "notification_toggle_proactive" -> DigiEyeIntent.NotificationToggleProactive(
                enabled = args.optBoolean("enabled", true)
            )
            // --- App domain ---
            "app_launch" -> DigiEyeIntent.AppLaunch(
                name = args.optString("name", "")
            )
            "app_list" -> DigiEyeIntent.AppList
            "app_search" -> DigiEyeIntent.AppSearch(
                name = args.optString("name", "")
            )
            "app_switch_back" -> DigiEyeIntent.AppSwitchBack
            "app_go_home" -> DigiEyeIntent.AppGoHome
            // --- Navigation domain ---
            "nav_tap" -> DigiEyeIntent.NavTap(
                label = args.optString("label", "")
            )
            "nav_scroll" -> DigiEyeIntent.NavScroll(
                direction = args.optString("direction", "down")
            )
            "nav_type" -> DigiEyeIntent.NavType(
                text = args.optString("text", "")
            )
            "nav_select" -> DigiEyeIntent.NavSelect(
                item = args.optString("item", "")
            )
            "nav_back" -> DigiEyeIntent.NavBack
            // --- System domain ---
            "system_volume" -> DigiEyeIntent.SystemVolume(
                stream = args.optString("stream", "").takeIf { it.isNotEmpty() },
                level = args.optString("level", "").takeIf { it.isNotEmpty() }
            )
            "system_wifi" -> DigiEyeIntent.SystemWifi(
                action = args.optString("action", "status")
            )
            "system_bluetooth" -> DigiEyeIntent.SystemBluetooth(
                action = args.optString("action", "status")
            )
            "system_bluetooth_devices" -> DigiEyeIntent.SystemBluetoothDevices
            "system_battery" -> DigiEyeIntent.SystemBattery
            "system_phone_status" -> DigiEyeIntent.SystemPhoneStatus
            "system_brightness" -> DigiEyeIntent.SystemBrightness(
                level = args.optString("level", "medium")
            )
            "system_dnd" -> DigiEyeIntent.SystemDnd(
                enabled = args.optBoolean("enabled", true)
            )
            "system_flashlight" -> DigiEyeIntent.SystemFlashlight(
                enabled = args.optBoolean("enabled", true)
            )
            "system_time" -> DigiEyeIntent.SystemTime
            // --- Calendar domain ---
            "calendar_today" -> DigiEyeIntent.CalendarToday
            "calendar_tomorrow" -> DigiEyeIntent.CalendarTomorrow
            "calendar_week" -> DigiEyeIntent.CalendarWeek
            "calendar_add_event" -> DigiEyeIntent.CalendarAddEvent(
                title = args.optString("title", ""),
                datetime = args.optString("datetime", ""),
                location = args.optString("location", "").takeIf { it.isNotEmpty() }
            )
            // --- Alarm / Timer / Reminder domain ---
            "alarm_set" -> DigiEyeIntent.AlarmSet(
                time = args.optString("time", "")
            )
            "alarm_cancel" -> DigiEyeIntent.AlarmCancel
            "timer_set" -> DigiEyeIntent.TimerSet(
                duration = args.optString("duration", "")
            )
            "reminder_set" -> DigiEyeIntent.ReminderSet(
                text = args.optString("text", ""),
                datetime = args.optString("datetime", "")
            )
            // --- Gmail domain ---
            "gmail_check" -> DigiEyeIntent.GmailCheck
            "gmail_read" -> DigiEyeIntent.GmailRead(
                index = args.optInt("index", 1)
            )
            "gmail_read_more" -> DigiEyeIntent.GmailReadMore
            "gmail_reply" -> DigiEyeIntent.GmailReply(
                message = args.optString("message", "")
            )
            "gmail_compose" -> DigiEyeIntent.GmailCompose(
                to = args.optString("to", ""),
                subject = args.optString("subject", "").takeIf { it.isNotEmpty() },
                body = args.optString("body", "").takeIf { it.isNotEmpty() }
            )
            "gmail_delete" -> DigiEyeIntent.GmailDelete
            "gmail_archive" -> DigiEyeIntent.GmailArchive
            // --- Maps domain ---
            "maps_directions" -> DigiEyeIntent.MapsDirections(
                destination = args.optString("destination", ""),
                mode = args.optString("mode", "").takeIf { it.isNotEmpty() }
            )
            "maps_nearby" -> DigiEyeIntent.MapsNearby(
                category = args.optString("category", "")
            )
            "maps_where_am_i" -> DigiEyeIntent.MapsWhereAmI
            // --- Web domain ---
            "web_search" -> DigiEyeIntent.WebSearch(
                query = args.optString("query", "")
            )
            "web_open_result" -> DigiEyeIntent.WebOpenResult(
                index = args.optInt("index", 1)
            )
            "web_read_page" -> DigiEyeIntent.WebReadPage
            "web_summarize_page" -> DigiEyeIntent.WebSummarizePage
            // --- Settings ---
            "settings_set_audio" -> DigiEyeIntent.SettingsSetAudioLevel(level = args.optString("level", "full"))
            "settings_toggle_wake_word" -> DigiEyeIntent.SettingsToggleWakeWord(enabled = args.optBoolean("enabled", true))
            "settings_show" -> DigiEyeIntent.SettingsShow
            "where_am_i" -> DigiEyeIntent.WhereAmI
            "cancel" -> DigiEyeIntent.Cancel
            "go_back" -> DigiEyeIntent.GoBack
            "repeat" -> DigiEyeIntent.Repeat
            "describe_screen" -> DigiEyeIntent.DescribeScreen
            "general_question" -> DigiEyeIntent.GeneralQuestion(query = args.optString("query", ""))
            "unsupported" -> DigiEyeIntent.Unsupported(description = args.optString("description", "that"))
            else -> DigiEyeIntent.Help
        }
    }

    // --- VoiceInput.Listener ---

    override fun onListeningStarted() {
        Log.i(TAG, "Listening started")
    }

    override fun onPartialResult(text: String) {
        Log.d(TAG, "Partial: $text")
    }

    override fun onResult(text: String) {
        Log.i(TAG, "Voice result: $text")
        audioCues.stopWaitingLoop()
        incomingCallCommandActive = false
        handleVoiceInput(text)
    }

    override fun onError(errorCode: Int) {
        Log.e(TAG, "Voice input error: $errorCode")
        audioCues.stopWaitingLoop()
        val wasAutoListening = conversationState.pipelineState == PipelineState.LISTENING
                && conversationState.history.isNotEmpty()
        conversationState.transitionTo(PipelineState.IDLE)

        // During auto-listen, timeout/no-match/busy are expected — go idle silently
        if (wasAutoListening && (errorCode == SpeechRecognizer.ERROR_NO_MATCH ||
                errorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                errorCode == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
            Log.i(TAG, "Auto-listen ended (error=$errorCode), going idle")
            onBecameIdle?.invoke()
            return
        }

        if (incomingCallCommandActive && (errorCode == SpeechRecognizer.ERROR_NO_MATCH ||
                errorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                errorCode == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                errorCode == SpeechRecognizer.ERROR_CLIENT)) {
            Log.i(TAG, "Incoming-call command listening ended (error=$errorCode)")
            incomingCallCommandActive = false
            return
        }

        scope.launch { audioCues.playErrorTone() }
        onBecameIdle?.invoke()
    }

    // --- Trigger ---

    fun onTriplePressTriggered() {
        realtimeSession?.let { session ->
            if (session.isConnected) {
                if (session.isResponseActive) {
                    // Interrupt current response
                    Log.i(TAG, "Trigger during realtime response — interrupting")
                    session.cancelResponse()
                } else {
                    // Session is idle/listening — disconnect (toggle off)
                    Log.i(TAG, "Trigger during active realtime session — disconnecting")
                    disconnectRealtimeSession()
                    scope.launch {
                        audioCues.playTone(800, 100)
                        delay(50)
                        audioCues.playTone(400, 150)
                    }
                    onBecameIdle?.invoke()
                }
                return
            }
        }

        currentJob?.cancel()
        voiceOutput.stop()

        if (useRealtimeApi) {
            Log.i(TAG, "Trigger activated, starting Realtime API session")
            startRealtimeSession()
        } else {
            Log.i(TAG, "Trigger activated, starting legacy voice input")
            conversationState.transitionTo(PipelineState.LISTENING)
            scope.launch { audioCues.playListeningTone() }
            mainHandler.post { voiceInput.startListening() }
        }
    }

    fun pauseForIncomingCall() {
        val realtimeWasActive = realtimeSession?.isConnected == true
        val legacyWasActive = !realtimeWasActive &&
            (voiceInput.isCurrentlyListening() || currentJob?.isActive == true ||
                conversationState.pipelineState != PipelineState.IDLE)

        resumeRealtimeAfterCall = realtimeWasActive
        resumeLegacyAfterCall = legacyWasActive
        incomingCallInterruptionActive = realtimeWasActive || legacyWasActive
        incomingCallCommandActive = false

        currentJob?.cancel()
        voiceInput.cancel()
        voiceOutput.stop()
        audioCues.stopWaitingLoop()

        if (realtimeWasActive) {
            disconnectRealtimeSession()
        } else {
            conversationState.transitionTo(PipelineState.IDLE)
        }
    }

    fun listenForIncomingCallCommand() {
        incomingCallCommandActive = true
        conversationState.currentDomain = "phone"
        conversationState.pendingDraft = null
        conversationState.transitionTo(PipelineState.LISTENING)
        mainHandler.post { voiceInput.startListening() }
    }

    fun resumeAfterIncomingCallIfNeeded() {
        if (incomingCallCommandActive) {
            voiceInput.cancel()
            incomingCallCommandActive = false
        }

        val shouldResumeRealtime = resumeRealtimeAfterCall
        val shouldResumeLegacy = resumeLegacyAfterCall
        val hadInterruptedSession = incomingCallInterruptionActive

        resumeRealtimeAfterCall = false
        resumeLegacyAfterCall = false
        incomingCallInterruptionActive = false

        if (shouldResumeRealtime && useRealtimeApi) {
            startRealtimeSession()
            return
        }

        if (shouldResumeLegacy) {
            conversationState.currentDomain = "phone"
            conversationState.transitionTo(PipelineState.LISTENING)
            scope.launch { audioCues.playListeningTone() }
            mainHandler.post { voiceInput.startListening() }
            return
        }

        conversationState.transitionTo(PipelineState.IDLE)
        if (!hadInterruptedSession) {
            onBecameIdle?.invoke()
        }
    }

    // --- Voice input handling ---

    private fun handleVoiceInput(spokenText: String) {
        // Check for exit phrases before processing
        val lower = spokenText.lowercase().trim()
        if (lower in EXIT_PHRASES) {
            Log.i(TAG, "Exit phrase detected: $lower")
            scope.launch {
                conversationState.reset()
                conversationState.transitionTo(PipelineState.IDLE)
                audioCues.playTone(800, 100)
                delay(50)
                audioCues.playTone(400, 150)
            }
            onBecameIdle?.invoke()
            return
        }

        // Check for "stop" — interrupt current speech
        if (lower == "stop") {
            cancel()
            return
        }

        currentJob?.cancel()
        voiceOutput.stop()

        currentJob = scope.launch {
            try {
                conversationState.transitionTo(PipelineState.PROCESSING)
                audioCues.playThinkingTone()

                val apiKey = getApiKey() ?: run {
                    Log.e(TAG, "No OpenAI API key configured")
                    audioCues.playErrorTone()
                    conversationState.transitionTo(PipelineState.IDLE)
                    return@launch
                }

                if (!isActive) return@launch

                val pendingConfirmation = tryHandlePendingConfirmation(spokenText)
                if (pendingConfirmation != null) {
                    val (confirmedIntent, response) = pendingConfirmation
                    audioCues.playReadyTone()
                    if (!isActive) return@launch

                    conversationState.transitionTo(PipelineState.PRESENTING)
                    voiceOutput.speak(apiKey, response)
                    conversationState.addTurn(ConversationTurn(spokenText, confirmedIntent, response))

                    if (isActive) {
                        autoListenForFollowUp()
                    }
                    return@launch
                }

                // Parse intent via GPT-4o function calling
                val intent = intentParser.parse(apiKey, spokenText, conversationState.recentTurnsForContext())
                if (!isActive) return@launch

                Log.i(TAG, "Intent: $intent")

                // Handle Cancel intent without speaking
                if (intent is DigiEyeIntent.Cancel) {
                    whatsAppAdapter.clearPending()
                    conversationState.reset()
                    audioCues.playTone(800, 100)
                    delay(50)
                    audioCues.playTone(400, 150)
                    return@launch
                }

                // Route the intent
                val response = routeIntent(apiKey, intent)

                audioCues.playReadyTone()
                if (!isActive) return@launch

                conversationState.transitionTo(PipelineState.PRESENTING)
                voiceOutput.speak(apiKey, response)

                conversationState.addTurn(ConversationTurn(spokenText, intent, response))

                // Auto-listen for follow-up (continuous conversation)
                if (isActive) {
                    autoListenForFollowUp()
                }

            } catch (e: CancellationException) {
                Log.d(TAG, "Pipeline cancelled")
                conversationState.transitionTo(PipelineState.IDLE)
            } catch (e: Exception) {
                Log.e(TAG, "Pipeline error", e)
                audioCues.playErrorTone()
                conversationState.transitionTo(PipelineState.IDLE)
            }
        }
    }

    private suspend fun tryHandlePendingConfirmation(spokenText: String): Pair<DigiEyeIntent, String>? {
        val normalized = spokenText.lowercase().trim()
        if (normalized !in CONFIRM_PHRASES) {
            return null
        }

        val pendingDraft = conversationState.pendingDraft ?: return null
        val pendingAction = try {
            JSONObject(pendingDraft)
        } catch (_: Exception) {
            return null
        }

        val type = pendingAction.optString("type")
        val contact = pendingAction.optString("contact", "").takeIf { it.isNotEmpty() }
        val number = pendingAction.optString("number", "").takeIf { it.isNotEmpty() }
        val message = pendingAction.optString("message", "").takeIf { it.isNotEmpty() }

        conversationState.pendingDraft = null

        return when (type) {
            "phone_call" -> {
                conversationState.currentDomain = "phone"
                val intent = DigiEyeIntent.PhoneCall(contact = contact, number = number)
                val response = when {
                    !contact.isNullOrBlank() -> phoneAdapter.callByName(contact)
                    !number.isNullOrBlank() -> phoneAdapter.callByNumber(number)
                    else -> "I lost track of who to call. Please try again."
                }
                intent to response
            }
            "sms_send" -> {
                conversationState.currentDomain = "sms"
                val resolvedContact = contact ?: return null
                val resolvedMessage = message ?: return null
                DigiEyeIntent.SmsSend(contact = resolvedContact, message = resolvedMessage) to
                    smsAdapter.sendSms(resolvedContact, resolvedMessage)
            }
            "sms_reply" -> {
                conversationState.currentDomain = "sms"
                val resolvedMessage = message ?: return null
                DigiEyeIntent.SmsReply(message = resolvedMessage) to smsAdapter.reply(resolvedMessage)
            }
            "whatsapp_send" -> {
                conversationState.currentDomain = "whatsapp"
                val resolvedContact = contact ?: return null
                val resolvedMessage = message ?: return null
                val accessibilityService = DigiEyeAccessibilityService.instance
                val response = if (accessibilityService != null) {
                    val openResult = whatsAppAdapter.openChat(resolvedContact, accessibilityService)
                    if (openResult.startsWith("Opened chat with")) {
                        whatsAppAdapter.sendMessage(resolvedMessage, accessibilityService)
                    } else {
                        whatsAppAdapter.sendViaIntent(resolvedContact, resolvedMessage)
                    }
                } else {
                    whatsAppAdapter.sendViaIntent(resolvedContact, resolvedMessage)
                }
                whatsAppAdapter.clearPending()
                DigiEyeIntent.WhatsAppSend(contact = resolvedContact, message = resolvedMessage) to response
            }
            "whatsapp_reply" -> {
                conversationState.currentDomain = "whatsapp"
                val resolvedMessage = message ?: return null
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return DigiEyeIntent.WhatsAppReply(message = resolvedMessage) to
                        "I can't interact with WhatsApp right now. Open the chat and try again."
                DigiEyeIntent.WhatsAppReply(message = resolvedMessage) to
                    whatsAppAdapter.sendMessage(resolvedMessage, accessibilityService)
            }
            "gmail_reply" -> {
                conversationState.currentDomain = "gmail"
                val resolvedMessage = message ?: return null
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return DigiEyeIntent.GmailReply(message = resolvedMessage) to
                        "I can't interact with Gmail right now."
                DigiEyeIntent.GmailReply(message = resolvedMessage) to
                    gmailAdapter.replyToEmail(resolvedMessage, accessibilityService)
            }
            "gmail_compose" -> {
                conversationState.currentDomain = "gmail"
                val to = pendingAction.optString("to", "").takeIf { it.isNotEmpty() } ?: return null
                val subject = pendingAction.optString("subject", "").takeIf { it.isNotEmpty() }
                val body = pendingAction.optString("body", "").takeIf { it.isNotEmpty() }
                DigiEyeIntent.GmailCompose(to = to, subject = subject, body = body) to
                    gmailAdapter.composeEmail(to, subject, body)
            }
            else -> null
        }
    }

    private fun stagePendingAction(domain: String, type: String, prompt: String, configure: JSONObject.() -> Unit = {}): String {
        val payload = JSONObject().apply {
            put("type", type)
            configure()
        }
        conversationState.currentDomain = domain
        conversationState.pendingDraft = payload.toString()
        conversationState.transitionTo(PipelineState.CONFIRMING)
        return prompt
    }

    private fun formatContactSearchResults(name: String): String {
        if (name.isBlank()) {
            return "Who should I look up in your contacts?"
        }

        contactsAdapter.getReadContactsPermissionMessageIfNeeded()?.let { return it }

        val matches = contactsAdapter.searchByName(name)
        if (matches.isEmpty()) {
            return "I didn't find any contacts matching '$name'."
        }

        val summary = matches.joinToString(". ") { it.displayName }
        return if (matches.size == 1) {
            "I found ${matches.first().displayName}."
        } else {
            "I found ${matches.size} contacts matching '$name'. $summary."
        }
    }

    private suspend fun autoListenForFollowUp() {
        Log.i(TAG, "Auto-listening for follow-up command")
        conversationState.transitionTo(PipelineState.LISTENING)

        // Short cue to indicate we're listening again
        audioCues.playListeningTone()

        // Start subtle ambient pulse so user knows we're still listening
        audioCues.startWaitingLoop()

        // Start listening on main thread
        withContext(Dispatchers.Main) {
            voiceInput.startListening()
        }

        // Wait for the auto-listen timeout — if no speech detected,
        // VoiceInput will fire onError(ERROR_SPEECH_TIMEOUT) or ERROR_NO_MATCH,
        // which transitions back to IDLE via the onError handler.
    }

    private suspend fun routeIntent(apiKey: String, intent: DigiEyeIntent): String {
        return when (intent) {
            // System intents — handled directly
            is DigiEyeIntent.Help -> {
                val domain = conversationState.currentDomain
                when (domain) {
                    "x" -> "You can check your mentions, read your timeline, search for posts, or draft a reply. You can also say 'where am I' or 'describe the screen'."
                    "phone" -> "You can call someone, answer or reject a call, turn speaker on or off, check recent calls, search contacts, add a contact, or hear contact details."
                    "sms" -> "You can read your latest messages, hear older ones, send a text, or reply to the most recent conversation I read."
                    "whatsapp" -> "You can check WhatsApp conversations, open a chat, read messages, hear older ones, send a WhatsApp message, reply in the current chat, or play a voice note."
                    "notifications" -> "You can read all notifications, filter them by app, open one by number, dismiss one, clear them all, or turn proactive notification announcements on or off."
                    "app" -> "You can open any app by name, list installed apps, search for an app, switch to the previous app, or go home."
                    "files" -> "You can list recent files, search for a file, open one, or have me summarize it. You can also create a new note or add content to the current file. Say 'go back' to return."
                    "calendar" -> "You can check today's events, tomorrow's, or the whole week. You can also add a calendar event, set an alarm, start a timer, or create a reminder."
                    "gmail" -> "You can check your inbox, read an email by number, hear more of the email, reply, compose a new email, or delete and archive the current email."
                    "maps" -> "You can get directions to a place, find nearby restaurants or shops, or ask where you are right now."
                    "web" -> "You can search the web, open a result by number, read the current web page, or have me summarize it."
                    else -> "I can help you with X — checking mentions, reading posts, and replying. I can also find, read, create, and edit your files. Just tell me what you'd like to do."
                }
            }
            is DigiEyeIntent.WhereAmI -> {
                val domain = conversationState.currentDomain
                val lastTurn = conversationState.lastResponse
                when {
                    domain == "x" -> "You're browsing X. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'check my mentions' or 'read my timeline' to get started." }"
                    domain == "phone" -> "You're in phone tools. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'call Mom' or 'search contacts for Sarah' to get started." }"
                    domain == "sms" -> "You're in messages. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'read my messages' or 'text Alex hello' to get started." }"
                    domain == "whatsapp" -> "You're in WhatsApp tools. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'check WhatsApp' or 'open chat with Sam' to get started." }"
                    domain == "notifications" -> "You're in notifications. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'read notifications' or 'read WhatsApp notifications' to get started." }"
                    domain == "app" -> "You're in app launcher. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'open Chrome' or 'list apps' to get started." }"
                    domain == "files" -> "You're in your files. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'show recent files' to get started." }"
                    domain == "calendar" -> "You're in calendar tools. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'what's on my calendar today' or 'add an event' to get started." }"
                    domain == "gmail" -> "You're in Gmail. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'check Gmail' or 'compose an email' to get started." }"
                    domain == "maps" -> "You're in maps. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'where am I' or 'find nearby coffee' to get started." }"
                    domain == "web" -> "You're browsing the web. ${ if (lastTurn != null) "Last thing I told you: $lastTurn" else "Say 'search the web for' something to get started." }"
                    else -> "You're on DigiEye. You can ask me to check your X mentions, read posts, search files, or describe what's on screen."
                }
            }
            is DigiEyeIntent.Cancel -> {
                whatsAppAdapter.clearPending()
                conversationState.reset()
                "Cancelled. I'm ready whenever you are."
            }
            is DigiEyeIntent.GoBack -> {
                conversationState.currentDomain = null
                conversationState.pendingDraft = null
                whatsAppAdapter.clearPending()
                "Going back. What would you like to do?"
            }
            is DigiEyeIntent.Repeat -> {
                conversationState.lastResponse ?: "I haven't said anything yet. What would you like to do?"
            }
            is DigiEyeIntent.DescribeScreen -> {
                val nodeTree = nodeTreeProvider?.invoke()
                if (nodeTree != null) {
                    describeScreen(apiKey, nodeTree) ?: "I couldn't read the screen. Try again."
                } else {
                    "I can't access the screen right now."
                }
            }

            is DigiEyeIntent.Unsupported -> {
                "I can't ${intent.description} yet. That feature is unavailable."
            }

            is DigiEyeIntent.GeneralQuestion -> {
                answerGeneralQuestion(apiKey, intent.query)
                    ?: "I couldn't find an answer to that right now. Try rephrasing your question."
            }

            // X domain
            is DigiEyeIntent.XCheckMentions -> {
                conversationState.currentDomain = "x"
                val nodeTree = nodeTreeProvider?.invoke() ?: return "I can't access the screen right now."
                xAdapter.checkMentions(nodeTree, apiKey)
            }
            is DigiEyeIntent.XReadPost -> {
                conversationState.currentDomain = "x"
                xAdapter.readPost(intent.index)
            }
            is DigiEyeIntent.XDraftReply -> {
                conversationState.currentDomain = "x"
                conversationState.pendingDraft = intent.text
                xAdapter.draftReply(intent.text)
            }
            is DigiEyeIntent.XConfirmPost -> {
                val result = xAdapter.confirmPost(apiKey)
                conversationState.pendingDraft = null
                result
            }
            is DigiEyeIntent.XSearch -> {
                conversationState.currentDomain = "x"
                val nodeTree = nodeTreeProvider?.invoke() ?: return "I can't access the screen right now."
                xAdapter.search(intent.query, nodeTree)
            }
            is DigiEyeIntent.XReadTimeline -> {
                conversationState.currentDomain = "x"
                val nodeTree = nodeTreeProvider?.invoke() ?: return "I can't access the screen right now."
                xAdapter.readTimeline(nodeTree)
            }

            // File domain
            is DigiEyeIntent.FileListRecent -> {
                conversationState.currentDomain = "files"
                fileAdapter.listRecent()
            }
            is DigiEyeIntent.FileSearch -> {
                conversationState.currentDomain = "files"
                fileAdapter.search(intent.query)
            }
            is DigiEyeIntent.FileOpen -> {
                conversationState.currentDomain = "files"
                fileAdapter.open(index = intent.index, name = intent.name)
            }
            is DigiEyeIntent.FileSummarize -> {
                fileAdapter.summarize(apiKey)
            }
            is DigiEyeIntent.FileNavigate -> {
                fileAdapter.navigate(forward = intent.direction == DigiEyeIntent.Direction.NEXT)
            }
            is DigiEyeIntent.FileCreate -> {
                conversationState.currentDomain = "files"
                fileAdapter.createFile(intent.name, intent.content)
            }
            is DigiEyeIntent.FileAppend -> {
                conversationState.currentDomain = "files"
                fileAdapter.appendToFile(intent.content)
            }
            is DigiEyeIntent.FileEdit -> {
                conversationState.currentDomain = "files"
                fileAdapter.editFile(intent.content)
            }

            is DigiEyeIntent.FilePlay -> {
                val file = fileAdapter.getCurrentFile()
                if (file == null) {
                    "No file is open. Open an audio file first."
                } else if (!file.mimeType.startsWith("audio/")) {
                    "This file is a ${file.mimeType.substringAfter('/')} file, not audio. I can only play audio files."
                } else {
                    playAudioFile(file.uri, file.name)
                }
            }
            is DigiEyeIntent.FileRename -> {
                conversationState.currentDomain = "files"
                fileAdapter.renameFile(intent.newName)
            }
            is DigiEyeIntent.FileMove -> {
                conversationState.currentDomain = "files"
                fileAdapter.moveFile(intent.destination)
            }
            is DigiEyeIntent.DirectoryRename -> {
                conversationState.currentDomain = "files"
                fileAdapter.renameDirectory(intent.newName)
            }

            // Directory domain
            is DigiEyeIntent.DirectoryCreate -> {
                conversationState.currentDomain = "files"
                fileAdapter.createDirectory(intent.name)
            }
            is DigiEyeIntent.DirectoryNavigate -> {
                conversationState.currentDomain = "files"
                fileAdapter.navigateToDirectory(intent.name)
            }
            is DigiEyeIntent.DirectoryUp -> {
                conversationState.currentDomain = "files"
                fileAdapter.navigateUp()
            }
            is DigiEyeIntent.DirectoryList -> {
                conversationState.currentDomain = "files"
                fileAdapter.listDirectory()
            }

            // Audio recording
            is DigiEyeIntent.AudioStartRecording -> {
                audioRecorder.currentPath = fileAdapter.getCurrentPath()
                audioRecorder.startRecording(intent.name)
            }
            is DigiEyeIntent.AudioStopRecording -> {
                audioRecorder.stopRecording()
            }
            is DigiEyeIntent.AudioTranscribe -> {
                audioRecorder.transcribe(apiKey)
            }

            // Phone and contacts
            is DigiEyeIntent.PhoneCall -> {
                when {
                    !intent.contact.isNullOrBlank() -> stagePendingAction(
                        domain = "phone",
                        type = "phone_call",
                        prompt = "Ready to call ${intent.contact}. Say 'confirm' to place the call, or 'cancel' to discard."
                    ) {
                        put("contact", intent.contact)
                    }
                    !intent.number.isNullOrBlank() -> stagePendingAction(
                        domain = "phone",
                        type = "phone_call",
                        prompt = "Ready to call ${intent.number}. Say 'confirm' to place the call, or 'cancel' to discard."
                    ) {
                        put("number", intent.number)
                    }
                    else -> "Who would you like to call?"
                }
            }
            is DigiEyeIntent.PhoneAnswer -> {
                conversationState.currentDomain = "phone"
                conversationState.pendingDraft = null
                phoneAdapter.answerCall()
            }
            is DigiEyeIntent.PhoneReject -> {
                conversationState.currentDomain = "phone"
                conversationState.pendingDraft = null
                phoneAdapter.rejectCall()
            }
            is DigiEyeIntent.PhoneRejectWithMessage -> {
                conversationState.currentDomain = "phone"
                conversationState.pendingDraft = null
                phoneAdapter.rejectCallWithMessage(intent.message)
            }
            is DigiEyeIntent.PhoneSpeakerToggle -> {
                conversationState.currentDomain = "phone"
                conversationState.pendingDraft = null
                phoneAdapter.toggleSpeaker(intent.enabled)
            }
            is DigiEyeIntent.PhoneRecentCalls -> {
                conversationState.currentDomain = "phone"
                conversationState.pendingDraft = null
                phoneAdapter.getRecentCalls()
            }
            is DigiEyeIntent.PhoneCallBack -> {
                conversationState.currentDomain = "phone"
                conversationState.pendingDraft = null
                phoneAdapter.callBack(intent.index)
            }
            is DigiEyeIntent.ContactSearch -> {
                conversationState.currentDomain = "phone"
                conversationState.pendingDraft = null
                formatContactSearchResults(intent.name)
            }
            is DigiEyeIntent.ContactAdd -> {
                conversationState.currentDomain = "phone"
                conversationState.pendingDraft = null
                contactsAdapter.addContact()
            }
            is DigiEyeIntent.ContactDetails -> {
                conversationState.currentDomain = "phone"
                conversationState.pendingDraft = null
                contactsAdapter.getContactDetails(intent.name)
            }

            // SMS
            is DigiEyeIntent.SmsSend -> {
                if (intent.contact.isBlank()) {
                    "Who should I text?"
                } else if (intent.message.isBlank()) {
                    "What should the message say?"
                } else {
                    stagePendingAction(
                        domain = "sms",
                        type = "sms_send",
                        prompt = "Ready to send to ${intent.contact}: '${intent.message}'. Say 'confirm' to send, or 'cancel' to discard."
                    ) {
                        put("contact", intent.contact)
                        put("message", intent.message)
                    }
                }
            }
            is DigiEyeIntent.SmsRead -> {
                conversationState.currentDomain = "sms"
                conversationState.pendingDraft = null
                smsAdapter.readInbox()
            }
            is DigiEyeIntent.SmsReadMore -> {
                conversationState.currentDomain = "sms"
                conversationState.pendingDraft = null
                smsAdapter.readMore()
            }
            is DigiEyeIntent.SmsReply -> {
                if (intent.message.isBlank()) {
                    "What should I say in the reply?"
                } else {
                    stagePendingAction(
                        domain = "sms",
                        type = "sms_reply",
                        prompt = "Ready to reply: '${intent.message}'. Say 'confirm' to send, or 'cancel' to discard."
                    ) {
                        put("message", intent.message)
                    }
                }
            }

            // WhatsApp
            is DigiEyeIntent.WhatsAppCheck -> {
                conversationState.currentDomain = "whatsapp"
                val nodeTree = nodeTreeProvider?.invoke()
                if (nodeTree != null && whatsAppAdapter.isWhatsAppVisible(nodeTree)) {
                    whatsAppAdapter.checkConversations(nodeTree)
                } else if (whatsAppAdapter.launchWhatsApp()) {
                    "Opening WhatsApp. Once the chat list is visible, ask me to check WhatsApp again."
                } else {
                    "WhatsApp doesn't seem to be installed on this phone."
                }
            }
            is DigiEyeIntent.WhatsAppOpenChat -> {
                conversationState.currentDomain = "whatsapp"
                conversationState.pendingDraft = null
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't interact with WhatsApp right now."
                val nodeTree = nodeTreeProvider?.invoke()
                if (nodeTree != null && !whatsAppAdapter.isWhatsAppVisible(nodeTree)) {
                    return if (whatsAppAdapter.launchWhatsApp()) {
                        "Opening WhatsApp. Once the chat list is visible, ask me to open ${intent.contact} again."
                    } else {
                        "WhatsApp doesn't seem to be installed on this phone."
                    }
                }
                whatsAppAdapter.openChat(intent.contact, accessibilityService)
            }
            is DigiEyeIntent.WhatsAppReadChat -> {
                conversationState.currentDomain = "whatsapp"
                conversationState.pendingDraft = null
                val nodeTree = nodeTreeProvider?.invoke() ?: return "I can't access the WhatsApp screen right now."
                if (!whatsAppAdapter.isWhatsAppVisible(nodeTree)) {
                    return "Open WhatsApp first, then ask me to read the chat."
                }
                whatsAppAdapter.readChat(nodeTree)
            }
            is DigiEyeIntent.WhatsAppReadMore -> {
                conversationState.currentDomain = "whatsapp"
                conversationState.pendingDraft = null
                whatsAppAdapter.readMore()
            }
            is DigiEyeIntent.WhatsAppSend -> {
                conversationState.currentDomain = "whatsapp"
                if (intent.contact.isBlank()) {
                    "Who should I message on WhatsApp?"
                } else if (intent.message.isBlank()) {
                    "What should the WhatsApp message say?"
                } else {
                    stagePendingAction(
                        domain = "whatsapp",
                        type = "whatsapp_send",
                        prompt = whatsAppAdapter.prepareSend(intent.contact, intent.message)
                    ) {
                        put("contact", intent.contact)
                        put("message", intent.message)
                    }
                }
            }
            is DigiEyeIntent.WhatsAppPlayVoice -> {
                conversationState.currentDomain = "whatsapp"
                conversationState.pendingDraft = null
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't interact with WhatsApp right now."
                whatsAppAdapter.playVoiceMessage(accessibilityService)
            }
            is DigiEyeIntent.WhatsAppReply -> {
                conversationState.currentDomain = "whatsapp"
                if (intent.message.isBlank()) {
                    "What should I say in WhatsApp?"
                } else {
                    stagePendingAction(
                        domain = "whatsapp",
                        type = "whatsapp_reply",
                        prompt = "Ready to reply in WhatsApp: '${intent.message}'. Say 'confirm' to send, or 'cancel' to discard."
                    ) {
                        put("message", intent.message)
                    }
                }
            }

            // Notifications
            is DigiEyeIntent.NotificationRead -> {
                conversationState.currentDomain = "notifications"
                conversationState.pendingDraft = null
                notificationAdapter.readAll()
            }
            is DigiEyeIntent.NotificationReadApp -> {
                conversationState.currentDomain = "notifications"
                conversationState.pendingDraft = null
                notificationAdapter.readByApp(intent.app)
            }
            is DigiEyeIntent.NotificationOpen -> {
                conversationState.currentDomain = "notifications"
                conversationState.pendingDraft = null
                notificationAdapter.openNotification(intent.index)
            }
            is DigiEyeIntent.NotificationDismiss -> {
                conversationState.currentDomain = "notifications"
                conversationState.pendingDraft = null
                notificationAdapter.dismissNotification(intent.index)
            }
            is DigiEyeIntent.NotificationDismissAll -> {
                conversationState.currentDomain = "notifications"
                conversationState.pendingDraft = null
                notificationAdapter.dismissAll()
            }
            is DigiEyeIntent.NotificationToggleProactive -> {
                conversationState.currentDomain = "notifications"
                conversationState.pendingDraft = null
                notificationAdapter.toggleProactive(intent.enabled)
            }

            // App launcher
            is DigiEyeIntent.AppLaunch -> {
                conversationState.currentDomain = "app"
                conversationState.pendingDraft = null
                appLauncherAdapter.launchApp(intent.name)
            }
            is DigiEyeIntent.AppList -> {
                conversationState.currentDomain = "app"
                conversationState.pendingDraft = null
                appLauncherAdapter.listApps()
            }
            is DigiEyeIntent.AppSearch -> {
                conversationState.currentDomain = "app"
                conversationState.pendingDraft = null
                appLauncherAdapter.searchApp(intent.name)
            }
            is DigiEyeIntent.AppSwitchBack -> {
                conversationState.currentDomain = "app"
                conversationState.pendingDraft = null
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't switch apps right now."
                appLauncherAdapter.switchBack(accessibilityService)
            }
            is DigiEyeIntent.AppGoHome -> {
                conversationState.currentDomain = "app"
                conversationState.pendingDraft = null
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't go home right now."
                appLauncherAdapter.goHome(accessibilityService)
            }

            // Navigation
            is DigiEyeIntent.NavTap -> {
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't interact with the screen right now."
                navigationAdapter.tapByLabel(intent.label, accessibilityService)
            }
            is DigiEyeIntent.NavScroll -> {
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't interact with the screen right now."
                navigationAdapter.scroll(intent.direction, accessibilityService)
            }
            is DigiEyeIntent.NavType -> {
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't interact with the screen right now."
                navigationAdapter.typeText(intent.text, accessibilityService)
            }
            is DigiEyeIntent.NavSelect -> {
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't interact with the screen right now."
                navigationAdapter.selectItem(intent.item, accessibilityService)
            }
            is DigiEyeIntent.NavBack -> {
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't interact with the screen right now."
                navigationAdapter.goBack(accessibilityService)
            }

            // System controls
            is DigiEyeIntent.SystemVolume -> {
                systemControlsAdapter.adjustVolume(intent.stream, intent.level)
            }
            is DigiEyeIntent.SystemWifi -> {
                systemControlsAdapter.toggleWifi(intent.action)
            }
            is DigiEyeIntent.SystemBluetooth -> {
                systemControlsAdapter.toggleBluetooth(intent.action)
            }
            is DigiEyeIntent.SystemBluetoothDevices -> {
                systemControlsAdapter.listBluetoothDevices()
            }
            is DigiEyeIntent.SystemBattery -> {
                systemControlsAdapter.getBattery()
            }
            is DigiEyeIntent.SystemPhoneStatus -> {
                systemControlsAdapter.getPhoneStatus()
            }
            is DigiEyeIntent.SystemBrightness -> {
                systemControlsAdapter.adjustBrightness(intent.level)
            }
            is DigiEyeIntent.SystemDnd -> {
                systemControlsAdapter.toggleDnd(intent.enabled)
            }
            is DigiEyeIntent.SystemFlashlight -> {
                systemControlsAdapter.toggleFlashlight(intent.enabled)
            }
            is DigiEyeIntent.SystemTime -> {
                systemControlsAdapter.getTime()
            }

            // Calendar
            is DigiEyeIntent.CalendarToday -> {
                conversationState.currentDomain = "calendar"
                conversationState.pendingDraft = null
                calendarAdapter.getEventsToday()
            }
            is DigiEyeIntent.CalendarTomorrow -> {
                conversationState.currentDomain = "calendar"
                conversationState.pendingDraft = null
                calendarAdapter.getEventsTomorrow()
            }
            is DigiEyeIntent.CalendarWeek -> {
                conversationState.currentDomain = "calendar"
                conversationState.pendingDraft = null
                calendarAdapter.getEventsThisWeek()
            }
            is DigiEyeIntent.CalendarAddEvent -> {
                conversationState.currentDomain = "calendar"
                conversationState.pendingDraft = null
                calendarAdapter.addEvent(intent.title, intent.datetime, intent.location)
            }

            // Alarm and Timer
            is DigiEyeIntent.AlarmSet -> {
                conversationState.currentDomain = "calendar"
                conversationState.pendingDraft = null
                calendarAdapter.setAlarm(intent.time)
            }
            is DigiEyeIntent.AlarmCancel -> {
                conversationState.currentDomain = "calendar"
                conversationState.pendingDraft = null
                calendarAdapter.cancelAlarm()
            }
            is DigiEyeIntent.TimerSet -> {
                conversationState.currentDomain = "calendar"
                conversationState.pendingDraft = null
                calendarAdapter.setTimer(intent.duration)
            }
            is DigiEyeIntent.ReminderSet -> {
                conversationState.currentDomain = "calendar"
                conversationState.pendingDraft = null
                calendarAdapter.setReminder(intent.text, intent.datetime)
            }

            // Gmail
            is DigiEyeIntent.GmailCheck -> {
                conversationState.currentDomain = "gmail"
                conversationState.pendingDraft = null
                val nodeTree = nodeTreeProvider?.invoke()
                if (nodeTree != null && gmailAdapter.isGmailVisible(nodeTree)) {
                    gmailAdapter.checkInbox(nodeTree)
                } else if (gmailAdapter.launchGmail()) {
                    "Opening Gmail. Once the inbox is visible, ask me to check Gmail again."
                } else {
                    "Gmail doesn't seem to be installed on this phone."
                }
            }
            is DigiEyeIntent.GmailRead -> {
                conversationState.currentDomain = "gmail"
                conversationState.pendingDraft = null
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't interact with Gmail right now."
                val nodeTree = nodeTreeProvider?.invoke() ?: return "I can't access the Gmail screen right now."
                gmailAdapter.readEmail(intent.index, nodeTree, accessibilityService)
            }
            is DigiEyeIntent.GmailReadMore -> {
                conversationState.currentDomain = "gmail"
                conversationState.pendingDraft = null
                gmailAdapter.readMore()
            }
            is DigiEyeIntent.GmailReply -> {
                conversationState.currentDomain = "gmail"
                if (intent.message.isBlank()) {
                    "What should I say in the reply?"
                } else {
                    stagePendingAction(
                        domain = "gmail",
                        type = "gmail_reply",
                        prompt = "Ready to reply: '${intent.message}'. Say 'confirm' to send, or 'cancel' to discard."
                    ) {
                        put("message", intent.message)
                    }
                }
            }
            is DigiEyeIntent.GmailCompose -> {
                conversationState.currentDomain = "gmail"
                if (intent.to.isBlank()) {
                    "Who should I send the email to?"
                } else {
                    stagePendingAction(
                        domain = "gmail",
                        type = "gmail_compose",
                        prompt = buildString {
                            append("Ready to compose an email to ${intent.to}")
                            if (!intent.subject.isNullOrBlank()) append(" with subject '${intent.subject}'")
                            append(". Say 'confirm' to open it, or 'cancel' to discard.")
                        }
                    ) {
                        put("to", intent.to)
                        intent.subject?.let { put("subject", it) }
                        intent.body?.let { put("body", it) }
                    }
                }
            }
            is DigiEyeIntent.GmailDelete -> {
                conversationState.currentDomain = "gmail"
                conversationState.pendingDraft = null
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't interact with Gmail right now."
                gmailAdapter.deleteEmail(accessibilityService)
            }
            is DigiEyeIntent.GmailArchive -> {
                conversationState.currentDomain = "gmail"
                conversationState.pendingDraft = null
                val accessibilityService = DigiEyeAccessibilityService.instance
                    ?: return "I can't interact with Gmail right now."
                gmailAdapter.archiveEmail(accessibilityService)
            }

            // Maps
            is DigiEyeIntent.MapsDirections -> {
                conversationState.currentDomain = "maps"
                conversationState.pendingDraft = null
                mapsAdapter.getDirections(intent.destination, intent.mode)
            }
            is DigiEyeIntent.MapsNearby -> {
                conversationState.currentDomain = "maps"
                conversationState.pendingDraft = null
                mapsAdapter.findNearby(intent.category)
            }
            is DigiEyeIntent.MapsWhereAmI -> {
                conversationState.currentDomain = "maps"
                conversationState.pendingDraft = null
                mapsAdapter.getLocation()
            }

            // Web
            is DigiEyeIntent.WebSearch -> {
                conversationState.currentDomain = "web"
                conversationState.pendingDraft = null
                webBrowserAdapter.webSearch(intent.query)
            }
            is DigiEyeIntent.WebOpenResult -> {
                conversationState.currentDomain = "web"
                conversationState.pendingDraft = null
                webBrowserAdapter.openResult(intent.index)
            }
            is DigiEyeIntent.WebReadPage -> {
                conversationState.currentDomain = "web"
                conversationState.pendingDraft = null
                val nodeTree = nodeTreeProvider?.invoke() ?: return "I can't access the screen right now."
                webBrowserAdapter.readPage(nodeTree)
            }
            is DigiEyeIntent.WebSummarizePage -> {
                conversationState.currentDomain = "web"
                conversationState.pendingDraft = null
                val nodeTree = nodeTreeProvider?.invoke() ?: return "I can't access the screen right now."
                webBrowserAdapter.summarizePage(nodeTree, apiKey)
            }

            // Settings
            is DigiEyeIntent.SettingsSetAudioLevel -> {
                val level = intent.level.lowercase()
                if (level !in listOf("full", "minimal", "off")) {
                    "I didn't understand that level. Say 'full', 'minimal', or 'off'."
                } else {
                    val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
                    prefs.edit().putString("audio_cue_level", level).apply()
                    when (level) {
                        "off" -> "Audio cues are now off. You won't hear any sounds from me."
                        "minimal" -> "Audio cues set to minimal. You'll only hear the listening and error sounds."
                        else -> "Audio cues set to full. You'll hear all sounds."
                    }
                }
            }
            is DigiEyeIntent.SettingsToggleWakeWord -> {
                val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
                prefs.edit().putBoolean("wake_word_enabled", intent.enabled).apply()
                onWakeWordSettingChanged?.invoke(intent.enabled)
                if (intent.enabled) {
                    "Wake word enabled. You can now say 'Hey Digi' to activate me without pressing anything."
                } else {
                    "Wake word disabled. Use the floating button or volume press to activate me."
                }
            }
            is DigiEyeIntent.SettingsShow -> {
                val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
                val audioLevel = prefs.getString("audio_cue_level", "full") ?: "full"
                val wakeWord = prefs.getBoolean("wake_word_enabled", false)
                val hasKey = prefs.getString("openai_api_key", null) != null
                "Here are your settings. " +
                "Audio cues: $audioLevel. " +
                "Wake word: ${if (wakeWord) "on" else "off"}. " +
                "API key: ${if (hasKey) "configured" else "not set"}. " +
                "You can say 'set audio to minimal', 'turn on wake word', or 'turn off sounds'."
            }
        }
    }

    /**
     * Legacy screen-describe entry point (kept for fallback/testing).
     */
    fun processScreen(nodeTree: String) {
        currentJob?.cancel()
        voiceOutput.stop()

        Log.i(TAG, "processScreen called, node tree length: ${nodeTree.length}")

        currentJob = scope.launch {
            try {
                conversationState.transitionTo(PipelineState.PROCESSING)

                audioCues.playCaptureTone()

                val apiKey = getApiKey() ?: run {
                    Log.e(TAG, "No OpenAI API key configured")
                    audioCues.playErrorTone()
                    conversationState.transitionTo(PipelineState.IDLE)
                    return@launch
                }

                if (!isActive) return@launch

                audioCues.playThinkingTone()

                val description = describeScreen(apiKey, nodeTree)
                if (!isActive) return@launch

                if (description == null) {
                    Log.e(TAG, "AI returned null description")
                    audioCues.playErrorTone()
                    conversationState.transitionTo(PipelineState.IDLE)
                    return@launch
                }

                Log.i(TAG, "AI description received (${description.length} chars)")

                audioCues.playReadyTone()
                if (!isActive) return@launch

                conversationState.transitionTo(PipelineState.PRESENTING)
                voiceOutput.speak(apiKey, description)

                conversationState.addTurn(
                    ConversationTurn(
                        userText = "[screen capture]",
                        intent = DigiEyeIntent.DescribeScreen,
                        response = description
                    )
                )
                conversationState.transitionTo(PipelineState.IDLE)

            } catch (e: CancellationException) {
                Log.d(TAG, "Pipeline cancelled")
                conversationState.transitionTo(PipelineState.IDLE)
            } catch (e: Exception) {
                Log.e(TAG, "Pipeline error", e)
                audioCues.playErrorTone()
                conversationState.transitionTo(PipelineState.IDLE)
            }
        }
    }

    private var audioPlayer: MediaPlayer? = null

    private suspend fun playAudioFile(uri: Uri, name: String): String {
        // Stop any existing playback
        audioPlayer?.release()
        audioPlayer = null

        return try {
            val completable = kotlinx.coroutines.CompletableDeferred<Unit>()

            withContext(Dispatchers.Main) {
                audioPlayer = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    setDataSource(context, uri)
                    setOnPreparedListener { mp ->
                        Log.i(TAG, "Playing audio: $name (${mp.duration}ms)")
                        mp.start()
                    }
                    setOnCompletionListener {
                        it.release()
                        audioPlayer = null
                        completable.complete(Unit)
                    }
                    setOnErrorListener { mp, what, extra ->
                        Log.e(TAG, "Audio playback error: $what/$extra")
                        mp.release()
                        audioPlayer = null
                        completable.complete(Unit)
                        true
                    }
                    prepareAsync()
                }
            }

            // Wait for playback to complete (or be interrupted)
            completable.await()
            "Finished playing $name."
        } catch (e: Exception) {
            Log.e(TAG, "Error playing audio", e)
            "I couldn't play $name: ${e.message}"
        }
    }

    private suspend fun answerGeneralQuestion(apiKey: String, question: String): String? {
        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", "You are DigiEye, a voice assistant for a blind user. " +
                    "Answer their question naturally and concisely, like a knowledgeable friend. " +
                    "Keep answers under 4 sentences unless the topic requires more detail. " +
                    "Be direct — no filler, no disclaimers about being an AI.")
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", question)
            })
        }

        val body = JSONObject().apply {
            put("model", "gpt-4o")
            put("messages", messages)
            put("max_tokens", 500)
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
                Log.e(TAG, "OpenAI API error: ${response.code}")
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

    private suspend fun describeScreen(apiKey: String, nodeTree: String): String? {
        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", SCREEN_DESCRIBE_PROMPT)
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

    private fun getApiKey(): String? {
        val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
        val key = prefs.getString("openai_api_key", null)
        if (key != null) return key

        return try {
            val appInfo = context.packageManager.getApplicationInfo(
                context.packageName, android.content.pm.PackageManager.GET_META_DATA
            )
            appInfo.metaData?.getString("OPENAI_API_KEY")
        } catch (e: Exception) {
            null
        }
    }

    fun cancel() {
        currentJob?.cancel()
        voiceInput.cancel()
        voiceOutput.stop()
        audioCues.stopWaitingLoop()
        disconnectRealtimeSession()
        incomingCallCommandActive = false
        resumeRealtimeAfterCall = false
        resumeLegacyAfterCall = false
        incomingCallInterruptionActive = false
        try { audioPlayer?.release() } catch (_: Exception) {}
        audioPlayer = null
        conversationState.transitionTo(PipelineState.IDLE)
        onBecameIdle?.invoke()
    }

    fun destroy() {
        cancel()
        phoneAdapter.destroy()
        voiceInput.destroy()
        realtimeAudioStream.release()
        scope.cancel()
    }
}
