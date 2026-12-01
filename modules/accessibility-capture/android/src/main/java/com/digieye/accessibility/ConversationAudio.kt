package com.digieye.accessibility

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** Own the communication route only for the lifetime of a DigiEye conversation. */
@Suppress("DEPRECATION")
internal class ConversationAudio(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var previousMode: Int? = null
    private var previousSpeaker = false
    private val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    private val earpiece = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE

    @Synchronized fun change(action: String): String {
        if (action == "end") {
            val mode = previousMode ?: return "Voice audio released."
            if (Build.VERSION.SDK_INT >= 31) {
                audio.clearCommunicationDevice()
            } else audio.isSpeakerphoneOn = previousSpeaker
            audio.mode = mode
            previousMode = null
            return "Voice audio released."
        }
        if (action == "status") {
            val route = if (Build.VERSION.SDK_INT >= 31) audio.communicationDevice?.type else if (audio.isSpeakerphoneOn) speaker else null
            return when (route) {
                speaker -> "DigiEye is using the speakerphone."
                earpiece -> "DigiEye is using the earpiece."
                null -> "Android has not reported the current audio route."
                else -> "DigiEye is using a connected audio device."
            }
        }
        require(action in listOf("start", "speaker", "earpiece"))
        if (action == "start") {
            if (previousMode != null) return change("status")
            if (audio.mode == AudioManager.MODE_IN_CALL) return "A phone call controls the audio route."
            previousMode = audio.mode
            previousSpeaker = audio.isSpeakerphoneOn
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
        } else if (previousMode == null) return "Start a DigiEye conversation first."
        if (Build.VERSION.SDK_INT >= 31) {
            val devices = audio.availableCommunicationDevices
            val external = devices.firstOrNull { it.type != speaker && it.type != earpiece && it.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE }
            val target = if (action == "start" && external != null) external
                else devices.find { it.type == if (action == "earpiece") earpiece else speaker }
            if (target == null || !audio.setCommunicationDevice(target)) return "Android could not select that audio output."
            return when (target.type) {
                speaker -> "Selected speakerphone."
                earpiece -> "Selected earpiece."
                else -> "Selected connected audio device."
            }
        }
        val external = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET) }
        audio.isSpeakerphoneOn = action == "speaker" || (action == "start" && !external)
        return change("status")
    }
}
