package com.digieye.accessibility

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.util.Log
import com.digieye.core.PipelineState
import com.digieye.voice.AudioCues
import java.util.Locale

class DigiEyeNotificationListener : NotificationListenerService() {

    companion object {
        private const val TAG = "DigiEyeNotifListener"
        private const val MAX_CACHED = 50

        // Packages considered high-priority for proactive announcements
        private val CALL_PACKAGES = setOf(
            "com.android.incallui",
            "com.android.server.telecom",
            "com.samsung.android.incallui",
            "com.google.android.dialer",
            "com.android.dialer"
        )
        private val MESSAGE_PACKAGES = setOf(
            "com.whatsapp",
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.samsung.android.messaging"
        )

        private val cachedNotifications = mutableListOf<CachedNotification>()
        @Volatile private var listenerInstance: DigiEyeNotificationListener? = null

        val apps = mapOf(
            "whatsapp" to setOf("com.whatsapp","com.whatsapp.w4b"), "facebook" to setOf("com.facebook.katana"),
            "messenger" to setOf("com.facebook.orca"), "instagram" to setOf("com.instagram.android"),
            "x" to setOf("com.twitter.android"), "gmail" to setOf("com.google.android.gm"))
        fun turnCallSpeakerOn(dialer: String): Boolean {
            val listener = listenerInstance ?: return false
            val labels = setOf("turn speaker on","activar altavoz","activar el altavoz")
            return runCatching {
                val action = listener.activeNotifications.orEmpty().asSequence()
                    .filter { it.packageName == dialer && it.notification.category == Notification.CATEGORY_CALL }
                    .flatMap { it.notification.actions.orEmpty().asSequence() }
                    .firstOrNull { it.title?.toString()?.trim()?.lowercase() in labels && it.actionIntent?.creatorPackage == dialer }
                action?.actionIntent?.send() ?: return false
                true
            }.getOrDefault(false)
        }

        private fun currentWhatsAppCalls(): List<StatusBarNotification> = try {
            listenerInstance?.activeNotifications.orEmpty().filter { WhatsAppCallActions.incoming(it.packageName, it.notification) }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Incoming notification lookup failed", e)
            emptyList()
        }

        internal fun incomingWhatsAppKey() = currentWhatsAppCalls().singleOrNull()?.key

        internal fun actOnWhatsAppCall(key: String, decision: CallDecision, openScreen: Boolean = false): Boolean {
            val listener = listenerInstance ?: return false
            val record = currentWhatsAppCalls().singleOrNull { it.key == key } ?: return false
            val notification = record.notification
            val action = if (openScreen) notification.fullScreenIntent?.takeIf { it.creatorPackage == record.packageName && (android.os.Build.VERSION.SDK_INT < 31 || it.isActivity) }
                else WhatsAppCallActions.find(record.packageName, notification, decision)
            if (action == null) return false
            return try {
                WhatsAppCallActions.send(listener, action)
                true
            } catch (e: Exception) {
                Log.w(TAG, "WhatsApp call control dispatch failed", e)
                false
            }
        }

        fun whatsAppPreviews() = previews("whatsapp")

        fun previews(app: String): String {
            val packages = requireNotNull(apps[app]) { "Unknown notification source." }
            val listener = listenerInstance ?: return "Notification access is unavailable. Open the installed app to read it."
            val previews = listener.activeNotifications.orEmpty().filter { it.packageName in packages &&
                it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
                .sortedByDescending { it.postTime }.take(8).mapNotNull {
                    val extras = it.notification.extras
                    val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                    val messages = if (android.os.Build.VERSION.SDK_INT >= 30) extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.let { bundle ->
                        Notification.MessagingStyle.Message.getMessagesFromBundleArray(bundle).takeLast(4).mapNotNull { msg ->
                            msg.text?.takeIf { it.isNotBlank() }?.let { text -> listOfNotNull(msg.senderPerson?.name,text).joinToString(": ") }
                        }.joinToString("\n")
                    } else null
                    val text = messages?.takeIf { it.isNotBlank() } ?: (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                        ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
                    listOf(title,text).filter(String::isNotBlank).joinToString(". ").take(1000).ifBlank { null }
                }
            return previews.joinToString("\n").ifEmpty { "No active $app previews. Open the app for older messages or feed items." }
        }

        fun getActiveNotifications(): List<CachedNotification> {
            return cachedNotifications.toList()
        }

        fun isEnabled(context: Context): Boolean {
            val flat = android.provider.Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val componentName = android.content.ComponentName(context, DigiEyeNotificationListener::class.java)
            return flat.split(':').any { android.content.ComponentName.unflattenFromString(it) == componentName }
        }

        fun cancelNotificationByKey(key: String) {
            listenerInstance?.cancelNotification(key)
        }

        fun cancelAll() {
            listenerInstance?.cancelAllNotifications()
        }
    }

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val audioCues = AudioCues()
    private val mainHandler = Handler(Looper.getMainLooper())

    data class CachedNotification(
        val appPackage: String,
        val appName: String,
        val title: String,
        val text: String,
        val time: Long,
        val key: String,
        val actions: List<String>
    )

    private val liveOutput by lazy { VoiceOutput(applicationContext, android.media.AudioAttributes.USAGE_NOTIFICATION) }

    private val lastMessage = mutableMapOf<String, Long>()
    private val lastCue = android.util.LruCache<String, Long>(64)

    override fun onListenerConnected() {
        super.onListenerConnected()
        listenerInstance = this
        audioCues.context = applicationContext
        Log.i(TAG, "Notification listener connected")

        // Initialize Android TTS for proactive announcements
        tts = TextToSpeech(applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.getDefault()
                Log.i(TAG, "TTS initialized for proactive announcements")
            } else {
                Log.w(TAG, "TTS initialization failed")
            }
        }

        // Populate cache with existing active notifications
        try {
            val active = activeNotifications ?: return
            for (sbn in active) {
                addToCache(sbn)
                lastMessage[sbn.key] = MessageAnnouncements.messageTime(sbn.notification)
            }
            Log.i(TAG, "Cached ${cachedNotifications.size} existing notifications")
        } catch (e: Exception) {
            Log.e(TAG, "Error caching existing notifications", e)
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        HandsFreeService.instance?.whatsAppListenerLost()
        listenerInstance = null
        liveOutput.stop()
        tts?.shutdown()
        tts = null
        ttsReady = false
        Log.i(TAG, "Notification listener disconnected")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        // Remove old entry with same key, then add updated one
        cachedNotifications.removeAll { it.key == sbn.key }
        addToCache(sbn)
        Log.d(TAG, "Notification posted: ${sbn.packageName}")

        if (sbn.packageName in apps.getValue("whatsapp")) {
            val incoming = WhatsAppCallActions.incoming(sbn.packageName, sbn.notification)
            val rank = Ranking()
            val audible = currentRanking.getRanking(sbn.key, rank) && rank.matchesInterruptionFilter()
            HandsFreeService.instance?.whatsAppNotification(sbn.key, incoming,
                WhatsAppCallActions.ongoing(sbn.packageName,sbn.notification), audible,
                if (incoming) WhatsAppCallActions.callerName(sbn.packageName, sbn.notification) else null)
        }
        // Proactive announcement
        maybeAnnounce(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        cachedNotifications.removeAll { it.key == sbn.key }
        if (sbn.packageName in apps.getValue("whatsapp")) HandsFreeService.instance?.whatsAppNotification(sbn.key, false, false)
        lastMessage.remove(sbn.key)
        Log.d(TAG, "Notification removed: ${sbn.packageName}")
    }

    // --- Proactive announcement logic ---

    private fun maybeAnnounce(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        val isCall = CALL_PACKAGES.contains(pkg)
        val whatsapp = pkg in apps.getValue("whatsapp")
        val isMessage = whatsapp || MESSAGE_PACKAGES.contains(pkg) || pkg == android.provider.Telephony.Sms.getDefaultSmsPackage(this)

        // Only announce calls and messages
        if (!isCall && !isMessage) return

        val live = getSharedPreferences("live_workspace", MODE_PRIVATE).getBoolean("primary", true)
        // The hands-free call listener owns cellular caller announcements in Live.
        if (live && isCall) return
        if (live) {
            if (!MessageAnnouncements.isMessage(sbn.notification, whatsapp)) return
            val stamp = MessageAnnouncements.messageTime(sbn.notification).takeIf { it > 0 } ?: sbn.postTime
            if (lastMessage.put(sbn.key, stamp) == stamp) return
            val rank = Ranking()
            val ranked = currentRanking.getRanking(sbn.key, rank)
            val reason = quietReason() ?: when {
                ranked && !rank.matchesInterruptionFilter() -> "system_filter"
                ranked && rank.importance in 0 until NotificationManager.IMPORTANCE_DEFAULT -> "quiet_channel"
                else -> null
            }
            if (reason != null) {
                Log.d(TAG, "Message cue skipped: $reason")
                return
            }
            val group = if (sbn.isGroup) sbn.groupKey else sbn.key
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastCue.get(group)?.let { now - it < 1800 } == true) return
            lastCue.put(group, now)
            mainHandler.post {
                val blocked = quietReason()
                if (blocked == null && listenerInstance === this) {
                    Log.d(TAG, "Playing message cue: " + if (whatsapp) "WhatsApp" else "SMS")
                    liveOutput.clip(this, if (whatsapp) R.raw.new_whatsapp else R.raw.new_sms)
                } else Log.d(TAG, "Queued message cue skipped: ${blocked ?: "disconnected"}")
            }
            return
        }

        // Incoming calls are always announced (highest priority)
        // Messages are only announced if proactive setting is enabled
        if (!isCall && !isProactiveEnabled()) return

        // Check DND mode — respect user's do-not-disturb setting
        if (isDndActive()) {
            Log.d(TAG, "Skipping proactive announcement — DND active")
            return
        }

        // Only announce when orchestrator is IDLE (not during active conversation)
        if (!isOrchestratorIdle()) {
            Log.d(TAG, "Skipping proactive announcement — orchestrator busy")
            return
        }

        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

        if (title.isEmpty() && text.isEmpty()) return

        val announcement = if (isCall) {
            val caller = title.ifEmpty { text }
            "Incoming call from $caller"
        } else {
            val appName = resolveAppLabel(sbn.packageName)
            when {
                title.isNotEmpty() && text.isNotEmpty() -> "New message from $title: $text"
                title.isNotEmpty() -> "New message from $title"
                else -> "New message on $appName: $text"
            }
        }

        Log.d(TAG, "Announcing a communication notification")

        // Play audio cue then speak on main thread
        Thread {
            try {
                audioCues.playListeningTone()
                Thread.sleep(100)
                mainHandler.post { speakAnnouncement(announcement, isCall) }
            } catch (e: Exception) {
                Log.e(TAG, "Error playing announcement cue", e)
            }
        }.start()
    }

    private fun speakAnnouncement(text: String, isCall: Boolean) {
        if (!ttsReady || tts == null) {
            Log.w(TAG, "TTS not ready for an announcement")
            return
        }
        tts?.setAudioAttributes(android.media.AudioAttributes.Builder().setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
            .setUsage(if (isCall) android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE else android.media.AudioAttributes.USAGE_NOTIFICATION).build())
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "digieye_proactive_${System.currentTimeMillis()}")
    }

    private fun quietReason(): String? = when {
        !MessageAnnouncements.enabled(this) -> "disabled"
        MessageAnnouncements.pausedUntil(this) > 0 -> "paused"
        MessageAnnouncements.quietMode(this) -> "do_not_disturb"
        HandsFreeService.instance?.waitingForWake != true || !isOrchestratorIdle() -> "hands_free_not_idle"
        else -> null
    }

    private fun isProactiveEnabled(): Boolean {
        return MessageAnnouncements.enabled(this) && MessageAnnouncements.pausedUntil(this) == 0L
    }

    private fun isDndActive(): Boolean {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false
        return nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    }

    private fun isOrchestratorIdle(): Boolean {
        val orchestrator = DigiEyeAccessibilityService.instance?.orchestrator ?: return true
        return orchestrator.conversationState.pipelineState == PipelineState.IDLE
    }

    private fun resolveAppLabel(packageName: String): String {
        return try {
            val appInfo = applicationContext.packageManager.getApplicationInfo(packageName, 0)
            applicationContext.packageManager.getApplicationLabel(appInfo).toString()
        } catch (e: Exception) {
            packageName
        }
    }

    private fun addToCache(sbn: StatusBarNotification) {
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

        // Skip empty notifications
        if (title.isEmpty() && text.isEmpty()) return

        val appName = try {
            val pm = applicationContext.packageManager
            val appInfo = pm.getApplicationInfo(sbn.packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (e: Exception) {
            sbn.packageName
        }

        val actions = mutableListOf<String>()
        notification.actions?.forEach { action ->
            action.title?.toString()?.let { actions.add(it) }
        }

        val cached = CachedNotification(
            appPackage = sbn.packageName,
            appName = appName,
            title = title,
            text = text,
            time = sbn.postTime,
            key = sbn.key,
            actions = actions
        )

        cachedNotifications.add(0, cached)

        // Trim cache
        while (cachedNotifications.size > MAX_CACHED) {
            cachedNotifications.removeAt(cachedNotifications.size - 1)
        }
    }
}
