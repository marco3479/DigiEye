package com.digieye.accessibility

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.facebook.react.HeadlessJsTaskService
import com.facebook.react.bridge.Arguments
import com.facebook.react.jstasks.HeadlessJsTaskConfig
import org.vosk.Model
import java.util.UUID

/** Started by an explicit action in the visible activity. Ordinary app switches keep its microphone grant. */
class HandsFreeService : HeadlessJsTaskService() {
    companion object {
        private const val SAVE = "com.digieye.SAVE_MEMO"
        const val STOP = "com.digieye.STOP_HANDS_FREE"
        @Volatile var instance: HandsFreeService? = null
            private set
        @Volatile var event: ((String, String) -> Unit)? = null
        private const val CHANNEL = "digieye_hands_free"
        private const val ID = 2012
    }
    val generation = UUID.randomUUID().toString()
    private val main = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var wake: OfflineWake? = null
    private var calls: com.digieye.adapters.PhoneAdapter? = null
    private var callState = "idle"

    fun enableCallControls() {
        if (calls != null || model == null ||
            listOf(android.Manifest.permission.READ_PHONE_STATE, android.Manifest.permission.ANSWER_PHONE_CALLS)
                .any { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }) return
        calls = com.digieye.adapters.PhoneAdapter(this, com.digieye.adapters.ContactsAdapter(this), true).apply {
            onIncomingCallWillAnnounce = { if (callState != "active" || whatsAppKey == null) beginRinging() }
            shouldAnnouncePhoneRing = { whatsAppKey == null && callState == "ringing" && requested == null }
            onOffHook = { activeCall() }
            onCallEnded = { if (whatsAppKey == null) finishCall() }

        }
    }
    private var whatsAppKey: String? = null
    private val appRing by lazy { VoiceOutput(applicationContext, android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE) }
    private val callSpeech by lazy { LivePhone(applicationContext) }
    private var announcedWhatsAppName: String? = null
    private var announcedWhatsAppRing = false
    private var ringGeneration = 0
    private var requested: CallDecision? = null
    private var recognized = false

    private fun callLog(message: String) = android.util.Log.i("DigiEyeCall", message)
    private fun callProblem(message: String) {
        android.util.Log.w("DigiEyeCall", message)
        DebugErrors.get(this).append("", message)
    }

    private fun beginRinging() {
        if (callState == "ringing") return
        callState = "ringing"
        recognized = false
        announcedWhatsAppName = null
        announcedWhatsAppRing = false
        requested = null
        val generation = ++ringGeneration
        mode = "call"
        event?.invoke("call", "")
        armCallListener(generation)
    }

    private fun armCallListener(generation: Int) {
        if (instance !== this || callState != "ringing" || generation != ringGeneration) return
        fun retry(reason: String) {
            if (generation != ringGeneration || callState != "ringing") return
            callProblem("Incoming call recognition unavailable · $reason")
            main.postDelayed({ armCallListener(generation) }, 650)
        }
        try {
            checkNotNull(wake).listenForCall({ handleCallCommand(it, generation) }, ::retry)
            callLog("Incoming call voice control listening")
        } catch (e: Exception) { retry(e.javaClass.simpleName) }
    }

    private fun handleCallCommand(decision: CallDecision, generation: Int) {
        if (generation != ringGeneration || callState != "ringing" || requested != null) return
        recognized = true
        // Telecom also signals self-managed WhatsApp calls as ringing. Resolve the owner again
        // when the caller speaks since the notification may arrive after the telephony callback.
        val key = DigiEyeNotificationListener.incomingWhatsAppKey() ?: whatsAppKey
        val button = WhatsAppCallActions.visibleControl(decision)
        val isWhatsApp = key != null || button != null
        val source = if (isWhatsApp) "WhatsApp" else "phone"
        if (key != null) whatsAppKey = key
        val sent = runCatching {
            when {
                key != null && DigiEyeNotificationListener.actOnWhatsAppCall(key, decision) -> {
                    callLog("WhatsApp · used notification action")
                    true
                }
                button?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true -> {
                    callLog("WhatsApp · used visible call control")
                    true
                }
                key != null && DigiEyeNotificationListener.actOnWhatsAppCall(key, decision, openScreen = true) -> {
                    requested = decision
                    callLog("WhatsApp · opened incoming call screen for $decision")
                    awaitWhatsAppControl(key, decision, generation, 8)
                    return
                }
                isWhatsApp -> false
                decision == CallDecision.ANSWER -> calls?.answerCall()?.let { !it.startsWith("Sorry") } == true
                else -> calls?.rejectCall()?.let { !it.startsWith("Sorry") } == true
            }
        }.onFailure { callProblem("$source call · $decision dispatch failed · ${it.javaClass.simpleName}") }.getOrDefault(false)
        if (!sent) {
            callProblem("$source call · $decision control unavailable")
            event?.invoke("callError", "Couldn’t complete that call action.")
            return
        }
        recordCallRequest(source, decision, generation)
    }

    private fun awaitWhatsAppControl(key: String, decision: CallDecision, generation: Int, attempts: Int) {
        main.postDelayed({
            if (generation != ringGeneration || callState != "ringing" || requested != decision) return@postDelayed
            if (DigiEyeNotificationListener.incomingWhatsAppKey() != key) {
                requested = null
                callProblem("WhatsApp · incoming notification changed before $decision")
                return@postDelayed
            }
            val clicked = WhatsAppCallActions.visibleControl(decision)
                ?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true
            if (clicked) recordCallRequest("WhatsApp", decision, generation)
            else if (attempts > 1) awaitWhatsAppControl(key, decision, generation, attempts - 1)
            else {
                requested = null
                callProblem("WhatsApp · incoming screen did not expose a $decision control")
                event?.invoke("callError", "Couldn’t complete that call action.")
            }
        }, 250)
    }

    private fun recordCallRequest(source: String, decision: CallDecision, generation: Int) {
        requested = decision
        appRing.stop()
        val receipt = "$source call · $decision requested"
        callLog(receipt)
        DebugErrors.get(this).append("", receipt)
        main.postDelayed({
            if (generation == ringGeneration && callState == "ringing" && requested == decision) {
                requested = null
                callProblem("$source call · $decision requested, still ringing after 3 seconds")
            }
        }, 3000)
    }

    internal fun outgoingCallDispatched() {
        main.post {
            if (instance !== this || callState != "idle") return@post
            callState = "dialing"
            mode = "call"
            wake?.close()
            event?.invoke("call", "")
            val generation = ++ringGeneration
            val started = android.os.SystemClock.elapsedRealtime()
            // Telecom can request a SIM selection, or the call-state listener can be unavailable.
            // Only rearm after Telecom and the Android audio mode both indicate the call is over.
            val check = object : Runnable {
                override fun run() {
                    if (instance !== this@HandsFreeService || callState != "dialing" || generation != ringGeneration) return
                    val telecom = getSystemService(android.telecom.TelecomManager::class.java)
                    val audio = getSystemService(android.media.AudioManager::class.java)
                    val busy = runCatching { telecom.isInCall }.getOrDefault(false) ||
                        audio.mode == android.media.AudioManager.MODE_IN_CALL
                    if (busy || android.os.SystemClock.elapsedRealtime() - started < 15000) main.postDelayed(this, 1500)
                    else finishCall()
                }
            }
            main.postDelayed(check, 1500)
        }
    }

    private fun activeCall() {
        if (callState == "active") return
        ringGeneration++
        callState = "active"
        appRing.stop()
        wake?.close()
        mode = "call"
        event?.invoke("call", "")
        callLog("Android reported an active call")
        val generation = ringGeneration
        main.postDelayed({
            if (instance === this && generation == ringGeneration && callState == "active") {
                val audio = getSystemService(android.media.AudioManager::class.java)
                val route = if (android.os.Build.VERSION.SDK_INT >= 31) audio.communicationDevice?.type else null
                val detail = "Call audio · Android mode=${audio.mode}, output type=$route, microphone muted=${audio.isMicrophoneMute}"
                callLog(detail)
                DebugErrors.get(this).append("",detail)
            }
        }, 1500)
    }

    private fun finishCall() {
        if (instance !== this || callState == "idle") return
        if (callState == "ringing" && !recognized) callProblem("Ringing ended without a recognized voice command")
        ringGeneration++
        callState = "idle"
        requested = null
        appRing.stop()
        event?.invoke("callEnded", "")
        runCatching { change("wake") }.onFailure { fail(it.javaClass.simpleName) }
    }

    private var appNotificationGeneration = 0
    internal fun whatsAppNotification(key: String, incoming: Boolean, ongoingCall: Boolean, audible: Boolean = false, callerName: String? = null) {
        if (wake == null) return
        if (incoming) {
            if (whatsAppKey != null && whatsAppKey != key) return
            if (callState == "active") return
            val firstNotification = whatsAppKey == null
            whatsAppKey = key
            appNotificationGeneration++
            beginRinging()
            if (firstNotification) calls?.stopPhoneAnnouncement()
            if (audible && requested == null) announceWhatsApp(callerName)
        } else if (key == whatsAppKey) {
            if (ongoingCall) {
                appNotificationGeneration++
                activeCall()
            } else {
                // WhatsApp can replace the incoming notification with an ongoing call under a new key.
                val generation = ++appNotificationGeneration
                main.postDelayed({
                    if (generation == appNotificationGeneration && whatsAppKey == key) {
                        whatsAppKey = null
                        finishCall()
                    }
                }, 400)
            }
        } else if (ongoingCall && whatsAppKey != null) {
            appNotificationGeneration++
            whatsAppKey = key
            activeCall()
        }
    }

    private fun announceWhatsApp(callerName: String?) {
        val named = callerName?.takeIf { getSharedPreferences("live_workspace", MODE_PRIVATE).getBoolean("callerVoiceNames", false) }
        if (announcedWhatsAppRing && (named == null || named == announcedWhatsAppName)) return
        announcedWhatsAppRing = true
        announcedWhatsAppName = named
        if (named == null) {
            callLog("WhatsApp · generic incoming announcement")
            appRing.clip(this, R.raw.incoming_ring)
            return
        }
        callLog("WhatsApp · named announcement requested")
        appRing.say(null, fallback = {
            callProblem("WhatsApp · named announcement unavailable")
            appRing.clip(this, R.raw.incoming_ring)
        }) { callSpeech.speech("WhatsApp call from $named.") }
    }

    internal fun whatsAppListenerLost() {
        if (whatsAppKey != null) {
            whatsAppKey = null
            appNotificationGeneration++
            finishCall()
        }
    }
    private val audio by lazy { getSystemService(android.media.AudioManager::class.java) }
    private var transition = 0L
    private var wakeFailures = 0
    private fun verifyWake(ticket: Long) {
        if (instance !== this || ticket != transition || mode != "wake" || callState != "idle") return
        val capturing = audio.activeRecordingConfigurations.any {
            it.clientAudioSource == android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION &&
                (android.os.Build.VERSION.SDK_INT < 29 || !it.isClientSilenced)
        }
        if (capturing) wakeFailures = 0 else retryWake("No active unsilenced microphone")
    }
    private val recordings = object : android.media.AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>) {
            if (mode == "wake") {
                val ticket = transition
                main.postDelayed({ verifyWake(ticket) }, 1800)
            }
        }
    }
    private var awaitingConversation = false
    fun claimMode(next: String) {
        awaitingConversation = false
        change(next)
    }
    @Volatile var mode = "loading"
        private set(value) {
            field = value
            QuickVoiceControls.changed()
        }
    val waitingForWake: Boolean get() = mode == "wake"
    val recordingMemo: Boolean get() = mode == "memo"
    var onFinished: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        audio.registerAudioRecordingCallback(recordings, main)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "DigiEye hands-free", NotificationManager.IMPORTANCE_LOW))
        startForeground(ID, notification("Preparing hands-free listening"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            getSharedPreferences("live_workspace", MODE_PRIVATE).edit().putBoolean("wakeWanted", false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == SAVE) {
            if (recordingMemo) event?.invoke("saveMemo", "")
            return START_NOT_STICKY
        }
        if (mode != "loading") return START_NOT_STICKY
        mode = "preparing"
        startTask(HeadlessJsTaskConfig("DigiEyeHandsFree", Arguments.createMap().apply {
            putString("generation", generation)
        }, 0, true))
        Thread {
            try {
                val loaded = OfflineWake.load(applicationContext)
                main.post {
                    if (instance !== this || mode == "stopping") { loaded.close(); return@post }
                    model = loaded
                    wake = OfflineWake(loaded,applicationContext)
                    runCatching { change("wake"); enableCallControls() }.onFailure { fail(it.javaClass.simpleName) }
                }
            } catch (e: Exception) { main.post { if (instance === this) fail(e.javaClass.simpleName) } }
        }.start()
        return START_NOT_STICKY
    }

    private fun notification(message: String): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(STOP), flags)
        val open = packageManager.getLaunchIntentForPackage(packageName)
        val builder = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("DigiEye hands-free").setContentText(message).setOngoing(true)
            .setContentIntent(open?.let { PendingIntent.getActivity(this, 0, it, flags) })

        if (recordingMemo) {
            val save = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(SAVE), flags)
            builder.addAction(Notification.Action.Builder(null, "Save recording", save).build())
        }
        return builder.addAction(Notification.Action.Builder(null, "Turn off hands-free", stop).build()).build()
    }

    private fun fail(reason: String) {
        DebugErrors.get(this).append("", "Hands-free stopped · $reason")
        mode = "stopping"
        event?.invoke("error", "Hands-free stopped. Check microphone access, then enable it again.")
        stopSelf()
    }

    fun change(next: String, refreshWake: Boolean = false) {
        require(next in setOf("wake", "conversation", "memo"))
        if (callState != "idle") {
            check(next == "wake") { "A phone call is in progress." }
            return
        }
        if (mode == next && !(refreshWake && next == "wake")) return
        val listener = checkNotNull(wake) { "Wait until hands-free is ready." }
        if (mode != "recovering") wakeFailures = 0
        val ticket = ++transition
        mode = next
        listener.close()
        if (next != "conversation") DigiEyeAccessibilityService.instance?.screen?.clear()
        if (next == "wake") {
            try {
                listener.start(OfflineWake.name(this), { detail ->
                    val receiver = event
                    if (mode == "wake" && receiver != null) {
                        change("conversation")
                        awaitingConversation = true
                        val handoff = transition
                        main.postDelayed({
                            if (instance === this && transition == handoff && mode == "conversation" && awaitingConversation) {
                                android.util.Log.w("DigiEyeWake", "Unclaimed voice handoff. Returning microphone to wake listener")
                                claimMode("wake")
                            }
                        }, 6500)
                        receiver("wake", detail)
                    }
                }, { reason -> main.post { retryWake(reason) } })
            } catch (e: Exception) { retryWake(e.javaClass.simpleName); return }
        }
        val status = when (next) {
            "wake" -> "Say “Hey ${OfflineWake.name(this)}” to talk"
            "memo" -> "Voice memo · use Save recording to finish"
            else -> "In conversation"
        }
        getSystemService(NotificationManager::class.java).notify(ID, notification(status))
        if (next == "wake") {
            main.postDelayed({ verifyWake(ticket) }, 1800)
            android.util.Log.i("DigiEyeWake", "Wake microphone armed")
            event?.invoke("ready", status)
        }
    }

    private fun retryWake(reason: String) {
        if (instance !== this || mode != "wake" || callState != "idle") return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            fail("Microphone permission unavailable")
            return
        }
        DebugErrors.get(this).append("", "Wake microphone recovery · $reason")
        android.util.Log.w("DigiEyeWake", "Recovering wake microphone")
        wakeFailures = minOf(wakeFailures + 1, 6)
        mode = "recovering"
        wake?.close()
        main.postDelayed({
            if (instance === this && mode == "recovering" && callState == "idle") {
                runCatching { change("wake") }.onFailure { fail(it.javaClass.simpleName) }
            }
        }, minOf(15000L, 350L shl (wakeFailures - 1)))
    }

    override fun onDestroy() {
        audio.unregisterAudioRecordingCallback(recordings)
        main.removeCallbacksAndMessages(null)
        instance = null
        DigiEyeAccessibilityService.instance?.screen?.clear()
        mode = "stopping"
        appRing.stop()
        calls?.destroy()
        calls = null
        wake?.close()
        model?.close()
        onFinished?.invoke()
        event?.invoke("off", "")
        super.onDestroy()
    }
}
