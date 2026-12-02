package com.digieye.adapters

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager

internal fun carrierDialer(context: Context): (Uri, Bundle) -> Unit = { address, extras ->
    val telecom = checkNotNull(context.getSystemService(TelecomManager::class.java)) {
        "Carrier calling is unavailable on this device."
    }
    telecom.placeCall(address, extras)
}

internal fun placeOutgoingCall(number: String, route: String = "auto", dial: (Uri, Bundle) -> Unit): Boolean {
    val speaker = when (route) {
        "auto", "speaker" -> true
        "earpiece" -> false
        else -> error("Unknown call output.")
    }
    val extras = Bundle().apply { putBoolean(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, speaker) }
    dial(Uri.fromParts("tel", number, null), extras)
    return speaker
}
