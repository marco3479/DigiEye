package com.digieye.accessibility

import expo.modules.kotlin.functions.Coroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.kotlin.exception.CodedException

class AccessibilityCaptureModule : Module() {

    private val routeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                output.stop()
                sendEvent("onPrivateAudioLost", emptyMap<String, Any>())
            }
        }
    }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val handsFreeEvents: (String, String) -> Unit = { kind, detail ->
        sendEvent("onHandsFree", mapOf("kind" to kind, "detail" to detail))
    }
    private val output by lazy { VoiceOutput(requireNotNull(appContext.reactContext).applicationContext) }
    private val greeting = VoiceGreeting()
    private val cues by lazy { com.digieye.voice.AudioCues().apply { context = appContext.reactContext } }
    private val voiceAudio by lazy { ConversationAudio(requireNotNull(appContext.reactContext).applicationContext) }
    private val phone by lazy { LivePhone(requireNotNull(appContext.reactContext).applicationContext) }

    private val script = lazy { LocalScript(requireNotNull(appContext.reactContext).applicationContext) }

    override fun definition() = ModuleDefinition {
        Name("AccessibilityCapture")
        Function("trackDiagnosticSession") { session: String, active: Boolean ->
            DebugErrors.get(requireNotNull(appContext.reactContext)).track(session,active)
        }
        Function("saveRuntimeError") { detail: String ->
            val log = DebugErrors.get(requireNotNull(appContext.reactContext))
            log.append(log.currentSession,detail)
        }
        AsyncFunction("saveErrorDetail") { session: String, detail: String ->
            DebugErrors.get(requireNotNull(appContext.reactContext)).append(session,detail)
        }
        AsyncFunction("readErrorDetails") { before: Double ->
            DebugErrors.get(requireNotNull(appContext.reactContext)).recent(before.toLong())
        }
        Function("isPlayEdition") { appContext.reactContext?.packageName == "com.digieye.family" }
        AsyncFunction("transferToPlay") { beginPlayTransfer(requireNotNull(appContext.currentActivity)) }

        Events("onTriggerCapture", "onPrivateAudioLost", "onHandsFree", "onMemoFinished", "onVoiceGreeting")
        AsyncFunction("enableHandsFree") {
            val activity = checkNotNull(appContext.currentActivity) { "Open DigiEye to enable hands-free." }
            if (HandsFreeService.instance?.waitingForWake == true) {
                sendEvent("onHandsFree", mapOf("kind" to "ready", "detail" to ""))
            } else androidx.core.content.ContextCompat.startForegroundService(activity, Intent(activity, HandsFreeService::class.java))
        }
        Function("handsFreeWanted") {
            checkNotNull(appContext.reactContext).getSharedPreferences("live_workspace", Context.MODE_PRIVATE).getBoolean("wakeWanted", false)
        }
        Function("rememberHandsFree") { enabled: Boolean ->
            checkNotNull(appContext.reactContext).getSharedPreferences("live_workspace", Context.MODE_PRIVATE).edit().putBoolean("wakeWanted", enabled).apply()
        }
        Function("assistantName") { OfflineWake.name(requireNotNull(appContext.reactContext)) }
        AsyncFunction("applyAssistantName") Coroutine { name: String ->
            val context=requireNotNull(appContext.reactContext)
            require(Regex("[\\p{L}]{2,24}").matches(name)) { "Choose a name with 2 to 24 letters." }
            if (name!=OfflineWake.name(context)) {
                require(withContext(Dispatchers.IO) { OfflineWake.supports(context,name) }) {
                    "The offline listener does not recognize that name. Try another name."
                }
                withContext(Dispatchers.Main) {
                    check(context.getSharedPreferences("live_workspace",Context.MODE_PRIVATE).edit().putString("assistantName",name).commit())
                    HandsFreeService.instance?.takeIf { it.waitingForWake }?.change("wake",refreshWake=true)
                }
            }
            name
        }
        Function("wakeProfileRevision") {
            WakeProfileStore.read(requireNotNull(appContext.reactContext)).optInt("revision")
        }
        AsyncFunction("applyWakeProfile") Coroutine { revision: Int, raw: String ->
            val context=requireNotNull(appContext.reactContext)
            if (withContext(Dispatchers.IO) { WakeProfileStore.apply(context,revision,raw) }) {
                withContext(Dispatchers.Main) {
                    HandsFreeService.instance?.takeIf { it.waitingForWake }?.change("wake",refreshWake=true)
                    Unit
                }
            }
        }
        Function("appearanceMode") {
            checkNotNull(appContext.reactContext).getSharedPreferences("live_workspace", Context.MODE_PRIVATE)
                .getString("appearanceMode", "System")
        }
        Function("setAppearanceMode") { mode: String ->
            require(mode in setOf("System", "Light", "Dark"))
            checkNotNull(appContext.reactContext).getSharedPreferences("live_workspace", Context.MODE_PRIVATE)
                .edit().putString("appearanceMode", mode).apply()
        }
        Function("batchReviews") {
            requireNotNull(appContext.reactContext).getSharedPreferences("live_workspace",Context.MODE_PRIVATE).getBoolean("batchReviews",true)
        }
        Function("setBatchReviews") { enabled: Boolean ->
            requireNotNull(appContext.reactContext).getSharedPreferences("live_workspace",Context.MODE_PRIVATE).edit().putBoolean("batchReviews",enabled).apply()
        }
        Function("autoTranscribe") {
            checkNotNull(appContext.reactContext).getSharedPreferences("live_workspace", Context.MODE_PRIVATE).getBoolean("autoTranscribe", true)
        }
        Function("setAutoTranscribe") { enabled: Boolean ->
            checkNotNull(appContext.reactContext).getSharedPreferences("live_workspace", Context.MODE_PRIVATE).edit().putBoolean("autoTranscribe",enabled).apply()
        }
        Function("callerVoiceNames") {
            checkNotNull(appContext.reactContext).getSharedPreferences("live_workspace", Context.MODE_PRIVATE).getBoolean("callerVoiceNames", false)
        }
        Function("setCallerVoiceNames") { enabled: Boolean ->
            checkNotNull(appContext.reactContext).getSharedPreferences("live_workspace", Context.MODE_PRIVATE).edit().putBoolean("callerVoiceNames", enabled).apply()
        }
        Function("messageAlerts") { MessageAnnouncements.enabled(requireNotNull(appContext.reactContext)) }
        Function("messageAlertsPausedUntil") { MessageAnnouncements.pausedUntil(requireNotNull(appContext.reactContext)).toDouble() }
        Function("setMessageAlerts") { enabled: Boolean -> MessageAnnouncements.setEnabled(requireNotNull(appContext.reactContext), enabled) }
        Function("messageAnnouncementControl") { action: String, minutes: Int ->
            MessageAnnouncements.control(requireNotNull(appContext.reactContext), action, minutes)
        }
        Function("notificationAccess") {
            DigiEyeNotificationListener.isEnabled(checkNotNull(appContext.reactContext))
        }
        Function("refreshCallControls") { main.post { HandsFreeService.instance?.enableCallControls() }; Unit }
        AsyncFunction("handsFreeMode") { mode: String ->
            checkNotNull(HandsFreeService.instance) { "Hands-free is unavailable." }.claimMode(mode)
        }.runOnQueue(expo.modules.kotlin.functions.Queues.MAIN)
        Function("disableHandsFree") {
            appContext.reactContext?.let { it.stopService(Intent(it, HandsFreeService::class.java)) }
            Unit
        }
        AsyncFunction("waitForHandsFreeEnd") { generation: String, promise: expo.modules.kotlin.Promise ->
            val service = HandsFreeService.instance
            if (service?.generation == generation) service.onFinished = { promise.resolve(null) }
            else promise.resolve(null)
        }.runOnQueue(expo.modules.kotlin.functions.Queues.MAIN)
        AsyncFunction("screenAction") { op: String, args: String ->
            val service = checkNotNull(DigiEyeAccessibilityService.instance) { "Enable DigiEye in Android accessibility settings to work with this screen." }
            service.screen.perform(op, org.json.JSONObject(args))
        }.runOnQueue(expo.modules.kotlin.functions.Queues.MAIN)
        Function("attachHandsFree") {
            HandsFreeService.event = handsFreeEvents
            HandsFreeService.instance?.mode ?: "off"
        }
        Function("detachHandsFree") {
            if (HandsFreeService.event === handsFreeEvents) HandsFreeService.event = null
        }
        OnCreate {
            appContext.reactContext?.let { context ->
                androidx.core.content.ContextCompat.registerReceiver(context, routeReceiver,
                    android.content.IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            }
        }
        Function("setLivePrimary") { enabled: Boolean ->
            appContext.reactContext?.getSharedPreferences("live_workspace", Context.MODE_PRIVATE)?.edit()?.putBoolean("primary", enabled)?.apply()
            main.post { DigiEyeAccessibilityService.instance?.primaryChanged(enabled) }
            Unit
        }
        Function("voiceWidgetEnabled") {
            requireNotNull(appContext.reactContext).getSharedPreferences("live_workspace", Context.MODE_PRIVATE).getBoolean("voiceWidget", true)
        }
        Function("setVoiceWidgetEnabled") { enabled: Boolean ->
            requireNotNull(appContext.reactContext).getSharedPreferences("live_workspace", Context.MODE_PRIVATE)
                .edit().putBoolean("voiceWidget", enabled).apply()
            main.post { DigiEyeAccessibilityService.instance?.syncVoiceWidget() }
            Unit
        }
        Function("quickVoiceState") { state: String ->
            QuickVoiceControls.state = state
        }
        Function("takeQuickStart") { QuickVoiceControls.takeStart() }
        Function("takeLiveShortcut") {
            val prefs = appContext.reactContext?.getSharedPreferences("live_workspace", Context.MODE_PRIVATE)
            val pending = prefs?.getBoolean("shortcut", false) == true
            if (pending) prefs?.edit()?.remove("shortcut")?.apply()
            pending
        }
        Function("isPhoneLocked") {
            requireNotNull(appContext.reactContext).getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked
        }
        Function("voiceAudioRoute") { action: String -> voiceAudio.change(action) }
        Function("startVoiceGreeting") { id: String, kind: String ->
            val context = requireNotNull(appContext.reactContext)
            val resource = when (kind) {
                "memo-es" -> R.raw.memo_saved_es
                "memo" -> R.raw.memo_saved
                "welcome" -> R.raw.voice_welcome
                else -> error("Unknown greeting")
            }
            main.post {
                greeting.start(context, id, resource, voiceAudio.desiredOutput()) { phase, detail ->
                    sendEvent("onVoiceGreeting", mapOf("id" to id, "phase" to phase, "detail" to detail))
                }
            }
            Unit
        }
        Function("stopVoiceGreeting") { id: String -> main.post { greeting.stop(id) }; Unit }
        AsyncFunction("livePaired") { phone.paired() }
        AsyncFunction("liveRequest") Coroutine { path: String, input: String ->
            withContext(Dispatchers.IO) { phone.request(path, input) }
        }
        AsyncFunction("localScript") Coroutine { raw: String ->
            withContext(Dispatchers.IO) { script.value.run(org.json.JSONObject(raw)) }
        }
        AsyncFunction("phoneAction") { name: String, arguments: String -> phone.tool(name, org.json.JSONObject(arguments)) }
        AsyncFunction("readNotes") { phone.readNotes() }
        AsyncFunction("saveNotes") { value: String -> phone.saveNotes(value) }
        AsyncFunction("startMemo") { phone.startMemo { main.post { sendEvent("onMemoFinished", emptyMap<String, Any>()) } } }
        AsyncFunction("finishMemo") { phone.finishMemo() }
        AsyncFunction("stopMemo") { phone.stopMemo() }
        AsyncFunction("speakAndWait") { message: String, _: Boolean, promise: expo.modules.kotlin.Promise ->
            main.post { output.say(promise) { phone.speech(message) } }
        }
        AsyncFunction("playMemo") { id: String, _: Boolean, promise: expo.modules.kotlin.Promise ->
            try {
                val file = phone.memoForPlayback(id)
                output.memo(file, promise)
            } catch (error: Exception) { promise.reject("MEMO", error.message, error) }
        }.runOnQueue(expo.modules.kotlin.functions.Queues.MAIN)
        Function("stopOutput") { main.post { output.stop() }; Unit }
        AsyncFunction("voiceCue") { kind: String ->
            when (kind) {
                "welcome" -> cues.playStartTone()
                "bye" -> cues.playFarewellTone()
                "mute" -> cues.playMicTone(true)
                "unmute" -> cues.playMicTone(false)
                "thinking" -> cues.playThinkingTone()
                "working", "pulse", "returned" -> cues.playWorkFeedback(kind)
                "error" -> cues.playErrorTone()
            }
        }
        AsyncFunction("waitForVoiceTimer") { milliseconds: Int, promise: expo.modules.kotlin.Promise ->
            main.postDelayed({ promise.resolve(null) }, milliseconds.toLong())
            Unit
        }
        Function("speakStatus") { message: String ->
            main.post {
                if (message.startsWith("Could not connect.") || message.startsWith("Voice connection") || message.startsWith("Voice session ended")) {
                    appContext.reactContext?.let { output.clip(it, R.raw.voice_unavailable) }
                } else output.say(null) { phone.speech(message) }
            }
            Unit
        }
        OnDestroy {
            QuickVoiceControls.state = "idle"
            if (script.isInitialized()) script.value.close()
            if (HandsFreeService.event === handsFreeEvents) HandsFreeService.event = null
            runCatching { appContext.reactContext?.unregisterReceiver(routeReceiver) }
            runCatching { voiceAudio.change("end") }
            runCatching { phone.stopMemo() }
            phone.closeMemory()
            main.post {
                output.stop()
                greeting.stop()
                val service = HandsFreeService.instance
                if (service != null && HandsFreeService.event == null && service.mode in setOf("conversation","memo")) {
                    runCatching { service.change("wake") }
                }
            }
        }

        AsyncFunction("captureNodeTree") {
            // If there's a pre-captured tree (from volume trigger), use it
            val cached = DigiEyeAccessibilityService.cachedNodeTree
            if (cached != null) {
                DigiEyeAccessibilityService.cachedNodeTree = null
                return@AsyncFunction cached
            }

            val service = DigiEyeAccessibilityService.instance
                ?: throw CodedException("SERVICE_NOT_RUNNING", "Accessibility service is not enabled. Please enable DigiEye in Settings > Accessibility.", null)
            service.getNodeTree()
        }

        AsyncFunction("isServiceEnabled") {
            DigiEyeAccessibilityService.instance != null
        }

        Function("openAccessibilitySettings") {
            val context = appContext.reactContext ?: return@Function Unit
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        }

        Function("startListening") {
            DigiEyeAccessibilityService.onTriggerCapture = {
                sendEvent("onTriggerCapture", mapOf("triggered" to true))
            }
        }

        Function("stopListening") {
            DigiEyeAccessibilityService.onTriggerCapture = null
        }

        AsyncFunction("hasOverlayPermission") {
            val context = appContext.reactContext ?: return@AsyncFunction false
            Settings.canDrawOverlays(context)
        }

        Function("requestOverlayPermission") {
            val context = appContext.reactContext ?: return@Function Unit
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        }

        // Bridge: write API keys to SharedPreferences so the native agent can read them
        Function("setApiKey") { provider: String, key: String ->
            val context = appContext.reactContext ?: return@Function Unit
            val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
            prefs.edit().putString("${provider}_api_key", key).apply()
        }

        AsyncFunction("getApiKey") { provider: String ->
            val context = appContext.reactContext
                ?: return@AsyncFunction null as String?
            val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
            prefs.getString("${provider}_api_key", null)
        }

        Function("setAudioCueLevel") { level: String ->
            val context = appContext.reactContext ?: return@Function Unit
            val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
            prefs.edit().putString("audio_cue_level", level).apply()
        }

        AsyncFunction("getAudioCueLevel") {
            val context = appContext.reactContext ?: return@AsyncFunction "full"
            val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
            prefs.getString("audio_cue_level", "full") ?: "full"
        }

        Function("setWakeWordEnabled") { enabled: Boolean ->
            val context = appContext.reactContext ?: return@Function Unit
            val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("wake_word_enabled", enabled).apply()
            // Notify the accessibility service
            val service = DigiEyeAccessibilityService.instance
            service?.orchestrator?.onWakeWordSettingChanged?.invoke(enabled)
        }

        AsyncFunction("isWakeWordEnabled") {
            val context = appContext.reactContext ?: return@AsyncFunction false
            val prefs = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
            prefs.getBoolean("wake_word_enabled", false)
        }
    }
}
