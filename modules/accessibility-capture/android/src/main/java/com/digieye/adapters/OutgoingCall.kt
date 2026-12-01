package com.digieye.adapters

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.telecom.TelecomManager

internal fun hasPrivateCallOutput(context: Context): Boolean {
    val privateTypes = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER)
    return context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .any { it.type in privateTypes }
}

internal fun outgoingCall(context: Context, number: String, route: String = "auto"): Intent {
    val speaker = when (route) {
        "speaker" -> true
        "earpiece" -> false
        "auto" -> !hasPrivateCallOutput(context)
        else -> error("Unknown call output.")
    }
    return Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null))
        .putExtra(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE,speaker)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
