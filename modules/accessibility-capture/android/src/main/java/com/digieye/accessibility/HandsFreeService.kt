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
            onIncomingCallWillAnnounce = {
                callState = "ringing"
                wake?.close()
                mode = "call"
                event?.invoke("call", "")
            }
            onIncomingCallAnnouncementComplete = {
                if (callState == "ringing" && instance === this@HandsFreeService) {
                    runCatching {
                        wake?.listenForCall({ command ->
                            if (callState == "ringing") {
                                val result = if (command.startsWith("answer") || command == "pick up") answerCall() else rejectCall()
                                if (result.startsWith("Sorry")) event?.invoke("callError", "The phone couldn't complete that call action.")
                            }
                        }, { reason -> DebugErrors.get(this@HandsFreeService).append("", "Incoming call recognition · $reason"); event?.invoke("callError", "Call voice control is unavailable.") })
                    }.onFailure { DebugErrors.get(this@HandsFreeService).append("", "Incoming call listener · ${it.javaClass.simpleName}"); event?.invoke("callError", "Call voice control is unavailable.") }
                }
            }
            onOffHook = {
                callState = "active"
                wake?.close()
                mode = "call"
                event?.invoke("call", "")
            }
            onCallEnded = {
                callState = "idle"
                if (instance === this@HandsFreeService) {
                    event?.invoke("callEnded", "")
                    runCatching { change("wake") }.onFailure { fail(it.javaClass.simpleName) }
                }
            }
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
        private set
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
        calls?.destroy()
        calls = null
        wake?.close()
        model?.close()
        onFinished?.invoke()
        event?.invoke("off", "")
        super.onDestroy()
    }
}
