package com.digieye.adapters

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.telecom.TelecomManager
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.digieye.accessibility.DigiEyeAccessibilityService
import com.digieye.accessibility.DigiEyeNotificationListener

internal enum class CallSpeakerStep { WAIT_FOR_CALL_AUDIO, SELECT_SPEAKER, FINISHED }

internal fun callSpeakerStep(inCallAudio: Boolean, currentDevice: Int?, privateOutput: Boolean): CallSpeakerStep = when {
    privateOutput -> CallSpeakerStep.FINISHED
    !inCallAudio || currentDevice == null || currentDevice == AudioDeviceInfo.TYPE_UNKNOWN -> CallSpeakerStep.WAIT_FOR_CALL_AUDIO
    currentDevice == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> CallSpeakerStep.SELECT_SPEAKER
    else -> CallSpeakerStep.FINISHED
}

/** Telecom owns cellular audio. Use the active dialer's call control once it has the call. */
internal class IncomingCallSpeaker(private val context: Context, private val handler: Handler) : Runnable {
    private val telecom = context.getSystemService(TelecomManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private var started = 0L
    private var openedControls = false
    private var requested = false
    private var selectedRow = false

    fun start() {
        cancel()
        if (hasPrivateCallOutput(context)) return
        started = SystemClock.elapsedRealtime()
        openedControls = false
        requested = false
        selectedRow = false
        handler.postDelayed(this, 250)
    }

    fun cancel() = handler.removeCallbacks(this)

    @Suppress("DEPRECATION")
    override fun run() {
        val elapsed = SystemClock.elapsedRealtime() - started
        if (elapsed > 6500) {
            Log.w("IncomingCallSpeaker","Could not verify the incoming call's speaker route.")
            return
        }
        if (!telecom.isInCall) return
        val current = if (Build.VERSION.SDK_INT >= 31) audio.communicationDevice?.type
            else if (audio.isSpeakerphoneOn) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        val step = callSpeakerStep(audio.mode == AudioManager.MODE_IN_CALL, current, hasPrivateCallOutput(context))
        if (step == CallSpeakerStep.FINISHED) return
        if (step == CallSpeakerStep.SELECT_SPEAKER) {
            val dialer = telecom.defaultDialerPackage ?: return
            if (!requested && DigiEyeNotificationListener.turnCallSpeakerOn(dialer)) {
                requested = true
            } else {
                val root = DigiEyeAccessibilityService.instance?.rootInActiveWindow
                if (root?.packageName?.toString() == dialer) {
                    // Some dialers expose a toggle, others open a chooser. Never tap the toggle twice.
                    if (!selectedRow && clickSpeaker(root,dialer,chooser=true)) {
                        selectedRow = true
                        requested = true
                    } else if (!requested && clickSpeaker(root,dialer,chooser=false)) {
                        requested = true
                    }
                } else if (!openedControls && !requested && elapsed >= 750 && DigiEyeAccessibilityService.instance != null) {
                    openedControls = true
                    runCatching { telecom.showInCallScreen(false) }
                }
            }
        }
        handler.postDelayed(this,250)
    }

    private fun clickSpeaker(root: AccessibilityNodeInfo, pkg: String, chooser: Boolean): Boolean {
        val ids = if (chooser) listOf("audioroute_speaker","menu_speaker")
            else listOf("speaker_button","speaker_phone_button","audioButton","btn_audio_route")
        val targets = ids.flatMap { root.findAccessibilityNodeInfosByViewId("$pkg:id/$it") }.toMutableList()
        // An accessible caption can also be nested in a route row or call-button grid.
        val speakerLabels = setOf("speaker","speakerphone","turn speaker on","speaker, off","altavoz","activar altavoz","activar el altavoz")
        fun visibleId(id: String) = root.findAccessibilityNodeInfosByViewId("$pkg:id/$id").any { it.isVisibleToUser }
        val inControls = if (chooser) {
            listOf("audio_device_container","audio_device_name","audioroute_earpiece").any(::visibleId)
        } else {
            listOf("end_call_button","incall_end_call","btn_end_call","endCallButton","floating_end_call_action_button").any(::visibleId)
                || listOf("End call","Finalizar llamada","Colgar").any { caption ->
                    root.findAccessibilityNodeInfosByText(caption).any { it.isVisibleToUser &&
                        (it.contentDescription ?: it.text)?.toString()?.equals(caption,true) == true }
                }
        }
        if (targets.isEmpty() && inControls) {
            for (term in listOf("speaker","altavoz")) {
                targets += root.findAccessibilityNodeInfosByText(term).filter {
                    listOf(it.text,it.contentDescription).any { label -> label?.toString()?.trim()?.lowercase() in speakerLabels }
                }
            }
        }
        for (target in targets) {
            var node: AccessibilityNodeInfo? = target
            for (depth in 0..3) {
                val control = node ?: break
                if (!control.isEnabled || !control.isVisibleToUser) break
                if (control.isChecked || control.isSelected) return false
                if (control.isClickable) {
                    if (control.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    break
                }
                node = control.parent
            }
        }
        return false
    }
}
