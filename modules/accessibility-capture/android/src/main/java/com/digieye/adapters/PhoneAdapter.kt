package com.digieye.adapters

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import android.util.Log
import com.digieye.core.PermissionHelper
import com.digieye.voice.AudioCues
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhoneAdapter(private val context: Context, private val contactsAdapter: ContactsAdapter,
    private val handsFreeOwner: Boolean = false) {

    companion object {
        private const val TAG = "PhoneAdapter"
        private const val MAX_RECENT_CALLS = 10
        private const val PHONE_CALL_REQUEST_KEY = "phone_call"
        private const val PHONE_CALL_LOG_REQUEST_KEY = "phone_call_log"
    }

    data class RecentCall(
        val name: String?,
        val number: String,
        val type: String,
        val time: String
    )

    data class IncomingCallInfo(
        val number: String?,
        val callerName: String?,
        val announcement: String
    )

    private var cachedRecentCalls: List<RecentCall> = emptyList()
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var ringingFromIdle = false
    private val incomingRoute = IncomingCallSpeaker(appContext, mainHandler)
    private val audioCues = AudioCues().apply { this.context = appContext }
    private val permissionHelper = PermissionHelper(context)
    private var telephonyManager: TelephonyManager? = null
    private var callStateListener: PhoneStateListener? = null
    private val liveOutput = com.digieye.accessibility.VoiceOutput(appContext, android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
    private val livePhone by lazy { com.digieye.accessibility.LivePhone(appContext) }
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false
    @Volatile
    private var lastCallState = TelephonyManager.CALL_STATE_IDLE
    @Volatile
    private var activeIncomingCallKey: String? = null
    @Volatile
    private var pendingAnnouncementId: String? = null
    @Volatile
    private var pendingAnnouncementCallback: (() -> Unit)? = null

    // Telecom also reports self-managed WhatsApp calls. Let their notification own the speech.
    internal var shouldAnnouncePhoneRing: () -> Boolean = { true }
    internal fun stopPhoneAnnouncement() = liveOutput.stop()

    var onIncomingCallWillAnnounce: ((IncomingCallInfo) -> Unit)? = null
    var onIncomingCallAnnouncementComplete: ((IncomingCallInfo) -> Unit)? = null
    var onOffHook: (() -> Unit)? = null
    var onCallEnded: (() -> Unit)? = null

    init {
        if (!handsFreeOwner) initializeTextToSpeech()
        registerIncomingCallListener()
    }

    fun callByName(name: String): String {
        val permissionMessage = ensureCallByNamePermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            val numbers = contactsAdapter.getPhoneNumbers(name)
            if (numbers.isEmpty()) {
                return "I didn't find any phone numbers for '$name'."
            }
            if (numbers.size > 1) {
                val sb = StringBuilder("I found multiple numbers for '$name'. Which one? ")
                numbers.forEachIndexed { index, phone ->
                    sb.append("${index + 1}: ${phone.label} ${phone.number}. ")
                }
                return sb.toString()
            }
            placeCall(numbers[0].number)
            "Calling $name at ${numbers[0].number}."
        } catch (e: Exception) {
            Log.e(TAG, "Error calling by name: ${e.message}", e)
            "Sorry, I couldn't place the call to $name."
        }
    }

    fun callByNumber(number: String): String {
        val permissionMessage = ensureCallByNumberPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            placeCall(number)
            "Calling $number."
        } catch (e: Exception) {
            Log.e(TAG, "Error calling by number: ${e.message}", e)
            "Sorry, I couldn't place the call to $number."
        }
    }

    private fun placeCall(number: String) {
        placeOutgoingCall(number, dial = carrierDialer(context))
    }

    fun destroy() {
        incomingRoute.cancel()
        unregisterIncomingCallListener()
        mainHandler.post { liveOutput.stop() }
        tts?.shutdown()
        tts = null
        ttsReady = false
        pendingAnnouncementCallback = null
        pendingAnnouncementId = null
    }

    fun answerCall(): String {
        return try {
            val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            @Suppress("DEPRECATION")
            telecomManager.acceptRingingCall()
            "Answering the call."
        } catch (e: Exception) {
            Log.e(TAG, "Error answering call: ${e.message}", e)
            "Sorry, I couldn't answer the call. You may need to answer it manually."
        }
    }

    fun rejectCall(): String {
        return try {
            val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            @Suppress("DEPRECATION")
            if (telecomManager.endCall()) "Call rejected." else "Sorry, Android did not decline the ringing call."
        } catch (e: Exception) {
            Log.e(TAG, "Error rejecting call: ${e.message}", e)
            "Sorry, I couldn't reject the call."
        }
    }

    fun rejectCallWithMessage(message: String): String {
        val rejectResult = rejectCall()
        return if (rejectResult == "Call rejected.") {
            "Call rejected. I can't send the follow-up text automatically yet. Your message was: \"$message\"."
        } else {
            rejectResult
        }
    }

    fun toggleSpeaker(on: Boolean): String {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = on
            if (on) "Speaker is now on." else "Speaker is now off."
        } catch (e: Exception) {
            Log.e(TAG, "Error toggling speaker: ${e.message}", e)
            "Sorry, I couldn't toggle the speaker."
        }
    }

    fun getRecentCalls(): String {
        val permissionMessage = ensureRecentCallsPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        return try {
            val calls = mutableListOf<RecentCall>()
            val uri = CallLog.Calls.CONTENT_URI
            val projection = arrayOf(
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.NUMBER,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE
            )
            val sortOrder = "${CallLog.Calls.DATE} DESC"

            context.contentResolver.query(uri, projection, null, null, sortOrder)?.use { cursor ->
                val nameIdx = cursor.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
                val numberIdx = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                val typeIdx = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                val dateIdx = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)

                var count = 0
                while (cursor.moveToNext() && count < MAX_RECENT_CALLS) {
                    val name = cursor.getString(nameIdx)
                    val number = cursor.getString(numberIdx) ?: "Unknown"
                    val type = when (cursor.getInt(typeIdx)) {
                        CallLog.Calls.INCOMING_TYPE -> "incoming"
                        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                        CallLog.Calls.MISSED_TYPE -> "missed"
                        CallLog.Calls.REJECTED_TYPE -> "rejected"
                        else -> "unknown"
                    }
                    val dateMs = cursor.getLong(dateIdx)
                    val dateFormat = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
                    val time = dateFormat.format(Date(dateMs))

                    calls.add(RecentCall(name = name, number = number, type = type, time = time))
                    count++
                }
            }

            cachedRecentCalls = calls

            if (calls.isEmpty()) {
                return "No recent calls found."
            }

            val sb = StringBuilder("Your last ${calls.size} calls. ")
            calls.forEachIndexed { index, call ->
                val displayName = call.name ?: call.number
                sb.append("${index + 1}: ${call.type} call, $displayName, ${ call.time}. ")
            }
            sb.append("Say a number to call back.")
            sb.toString()
        } catch (e: Exception) {
            Log.e(TAG, "Error reading call log: ${e.message}", e)
            "Sorry, I couldn't read the call history."
        }
    }

    fun callBack(index: Int): String {
        if (cachedRecentCalls.isEmpty()) {
            return "No recent calls loaded. Say 'recent calls' first."
        }

        val permissionMessage = ensureCallByNumberPermissionMessage()
        if (permissionMessage != null) return permissionMessage

        val idx = index - 1
        if (idx < 0 || idx >= cachedRecentCalls.size) {
            return "Invalid number. Say a number between 1 and ${cachedRecentCalls.size}."
        }

        val call = cachedRecentCalls[idx]
        val displayName = call.name ?: call.number
        return try {
            placeCall(call.number)
            "Calling back $displayName at ${call.number}."
        } catch (e: Exception) {
            Log.e(TAG, "Error calling back: ${e.message}", e)
            "Sorry, I couldn't call back $displayName."
        }
    }

    private fun initializeTextToSpeech() {
        tts = TextToSpeech(appContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (!ttsReady) {
                Log.w(TAG, "PhoneAdapter TTS initialization failed")
                return@TextToSpeech
            }

            tts?.language = Locale.getDefault()
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    completeAnnouncementIfNeeded(utteranceId)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    completeAnnouncementIfNeeded(utteranceId)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    completeAnnouncementIfNeeded(utteranceId)
                }
            })
        }
    }

    @Suppress("DEPRECATION")
    private fun registerIncomingCallListener() {
        val manager = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return

        telephonyManager = manager
        callStateListener = object : PhoneStateListener() {
            override fun onCallStateChanged(state: Int, incomingNumber: String?) {
                handleCallStateChanged(state, incomingNumber?.takeIf { it.isNotBlank() })
            }
        }

        try {
            manager.listen(callStateListener, PhoneStateListener.LISTEN_CALL_STATE)
            Log.i(TAG, "Registered incoming call listener")
        } catch (e: Exception) {
            Log.e(TAG, "Unable to register incoming call listener: ${e.message}", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun unregisterIncomingCallListener() {
        try {
            telephonyManager?.listen(callStateListener, PhoneStateListener.LISTEN_NONE)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to unregister incoming call listener", e)
        }
        callStateListener = null
        telephonyManager = null
    }

    private fun handleCallStateChanged(state: Int, incomingNumber: String?) {
        if (!handsFreeOwner && appContext.getSharedPreferences("live_workspace", Context.MODE_PRIVATE)
                .getBoolean("primary", true)) return
        when (state) {
            TelephonyManager.CALL_STATE_RINGING -> {
                if (lastCallState != TelephonyManager.CALL_STATE_RINGING) ringingFromIdle = lastCallState == TelephonyManager.CALL_STATE_IDLE
                incomingRoute.cancel()
                handleIncomingCall(incomingNumber)
            }
            TelephonyManager.CALL_STATE_OFFHOOK -> {
                cancelPendingAnnouncement()
                onOffHook?.invoke()
                if (lastCallState == TelephonyManager.CALL_STATE_RINGING && ringingFromIdle) incomingRoute.start()
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                incomingRoute.cancel()
                val wasActiveCall = lastCallState == TelephonyManager.CALL_STATE_RINGING ||
                    lastCallState == TelephonyManager.CALL_STATE_OFFHOOK
                cancelPendingAnnouncement()
                activeIncomingCallKey = null
                if (wasActiveCall) {
                    onCallEnded?.invoke()
                }
            }
        }
        lastCallState = state
    }

    private fun handleIncomingCall(incomingNumber: String?) {
        val normalizedNumber = incomingNumber?.trim()?.takeIf { it.isNotEmpty() }
        val callerName = normalizedNumber?.let { runCatching { contactsAdapter.findDisplayNameByNumber(it) }.getOrNull() }
        val callKey = listOfNotNull(callerName, normalizedNumber).joinToString("|").ifBlank { "unknown" }

        if (lastCallState == TelephonyManager.CALL_STATE_RINGING && activeIncomingCallKey == callKey) {
            return
        }
        activeIncomingCallKey = callKey

        val prompt = if (handsFreeOwner) "" else " Say answer or reject."
        val announcement = when {
            !callerName.isNullOrBlank() -> "Incoming call from $callerName.$prompt"
            !normalizedNumber.isNullOrBlank() -> "Incoming call from $normalizedNumber.$prompt"
            else -> "Incoming call.$prompt"
        }

        val info = IncomingCallInfo(
            number = normalizedNumber,
            callerName = callerName,
            announcement = announcement
        )

        onIncomingCallWillAnnounce?.invoke(info)
        if (!handsFreeOwner || shouldAnnouncePhoneRing()) announceIncomingCall(info)
    }

    private fun announceIncomingCall(info: IncomingCallInfo) {
        Thread {
            try {
                if (!handsFreeOwner) {
                    audioCues.playIncomingCallTone()
                    Thread.sleep(120)
                }
                if (handsFreeOwner) {
                    mainHandler.post {
                        if (lastCallState != TelephonyManager.CALL_STATE_RINGING || !shouldAnnouncePhoneRing()) return@post
                        val done = { if (lastCallState == TelephonyManager.CALL_STATE_RINGING) onIncomingCallAnnouncementComplete?.invoke(info); Unit }
                        val names = appContext.getSharedPreferences("live_workspace", Context.MODE_PRIVATE).getBoolean("callerVoiceNames", false)
                        if (names && info.callerName != null) {
                            val fallback = { liveOutput.clip(appContext, com.digieye.accessibility.R.raw.incoming_ring, done) }
                            liveOutput.say(null, done, fallback) { livePhone.speech(info.announcement) }
                        } else liveOutput.clip(appContext, com.digieye.accessibility.R.raw.incoming_ring, done)
                    }
                    return@Thread
                }
                if (!ttsReady || tts == null) {
                    Log.w(TAG, "Incoming call TTS not ready, skipping spoken announcement")
                    mainHandler.post { onIncomingCallAnnouncementComplete?.invoke(info) }
                    return@Thread
                }

                val utteranceId = "incoming_call_${System.currentTimeMillis()}"
                pendingAnnouncementId = utteranceId
                pendingAnnouncementCallback = { onIncomingCallAnnouncementComplete?.invoke(info) }
                mainHandler.post {
                    if (lastCallState != TelephonyManager.CALL_STATE_RINGING || pendingAnnouncementId != utteranceId) return@post
                    tts?.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    tts?.speak(info.announcement, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error announcing incoming call", e)
                mainHandler.post { onIncomingCallAnnouncementComplete?.invoke(info) }
            }
        }.start()
    }

    private fun completeAnnouncementIfNeeded(utteranceId: String?) {
        if (utteranceId == null || utteranceId != pendingAnnouncementId) return

        pendingAnnouncementId = null
        val callback = pendingAnnouncementCallback
        pendingAnnouncementCallback = null
        if (callback != null) {
            mainHandler.post { callback.invoke() }
        }
    }

    private fun cancelPendingAnnouncement() {
        pendingAnnouncementId = null
        pendingAnnouncementCallback = null
        mainHandler.post { liveOutput.stop(); tts?.stop() }
    }

    private fun ensureCallByNamePermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.CALL_PHONE
            ),
            explanation = "DigiEye needs contact and call permissions to place calls by name. The system will ask you now.",
            requestKey = PHONE_CALL_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs call permission to do that. The system should ask you now.",
            deniedMessage = "I need call permission to do that. You can enable it in Settings."
        )
    }

    private fun ensureCallByNumberPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(Manifest.permission.CALL_PHONE),
            explanation = "DigiEye needs permission to make calls. The system will ask you now.",
            requestKey = PHONE_CALL_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs call permission to do that. The system should ask you now.",
            deniedMessage = "I need call permission to do that. You can enable it in Settings."
        )
    }

    private fun ensureRecentCallsPermissionMessage(): String? {
        val status = permissionHelper.checkAndRequestPermissions(
            permissions = listOf(Manifest.permission.READ_CALL_LOG),
            explanation = "DigiEye needs permission to read your recent calls. The system will ask you now.",
            requestKey = PHONE_CALL_LOG_REQUEST_KEY
        )
        return permissionHelper.buildStatusMessage(
            status = status,
            requestedMessage = "DigiEye needs call log permission to do that. The system should ask you now.",
            deniedMessage = "I need call log permission to do that. You can enable it in Settings."
        )
    }
}
