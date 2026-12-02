package com.digieye.accessibility

import android.os.SystemClock

/** The activity and accessibility service share one process. Never replay a shortcut after a restart. */
internal object QuickVoiceControls {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    fun changed() { main.post { DigiEyeAccessibilityService.instance?.refreshVoiceWidget() } }
    @Volatile var state = "idle"
        set(value) {
            if (field == value) return
            field = value
            changed()
        }
    private var startUntil = 0L

    @Synchronized fun requestStart() {
        startUntil = SystemClock.elapsedRealtime() + 15_000
    }

    @Synchronized fun takeStart(): Boolean {
        val pending = startUntil > SystemClock.elapsedRealtime()
        startUntil = 0
        return pending
    }
}
