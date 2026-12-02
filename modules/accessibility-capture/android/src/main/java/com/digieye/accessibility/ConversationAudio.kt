package com.digieye.accessibility

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** Shared by the Live screen, notification listener, and hands-free service in this process. */
internal object DigiEyeOutput {
    @Volatile var selectedType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    fun device(context: Context): AudioDeviceInfo? =
        context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == selectedType }
}

/** Own the communication route only for the lifetime of a DigiEye conversation. */
@Suppress("DEPRECATION")
internal class ConversationAudio(context: Context) {
    private val appContext = context.applicationContext
    private val audio = context.getSystemService(AudioManager::class.java)
    private var ownsRoute = false
    private var previousSpeaker = false
    private val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    private val earpiece = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE

    fun desiredOutput() = DigiEyeOutput.device(appContext)

    @Synchronized fun change(action: String): String {
        if (action == "end") {
            if (!ownsRoute) return "Voice audio released."
            if (Build.VERSION.SDK_INT >= 31) {
                audio.clearCommunicationDevice()
            } else if (audio.mode != AudioManager.MODE_IN_CALL) audio.isSpeakerphoneOn = previousSpeaker
            audio.mode = AudioManager.MODE_NORMAL
            DigiEyeOutput.selectedType = speaker
            ownsRoute = false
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
            if (audio.mode == AudioManager.MODE_IN_CALL) return "A phone call controls the audio route."
            if (!ownsRoute) {
                ownsRoute = true
                previousSpeaker = audio.isSpeakerphoneOn
            }
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
        } else if (!ownsRoute) return "Start a DigiEye conversation first."
        val requested = if (action == "earpiece") earpiece else speaker
        if (Build.VERSION.SDK_INT >= 31) {
            val target = audio.availableCommunicationDevices.firstOrNull { it.type == requested }
            if (target == null || !audio.setCommunicationDevice(target)) return "Android could not select that audio output."
            DigiEyeOutput.selectedType = requested
            return if (DigiEyeOutput.selectedType == speaker) "Selected speakerphone." else "Selected earpiece."
        }
        audio.isSpeakerphoneOn = requested == speaker
        DigiEyeOutput.selectedType = requested
        return change("status")
    }
}
