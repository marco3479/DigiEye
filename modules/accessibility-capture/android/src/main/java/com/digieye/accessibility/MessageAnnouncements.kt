package com.digieye.accessibility

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import org.json.JSONObject

internal object MessageAnnouncements {
    private const val enabledKey = "proactive_notifications_enabled"
    private const val untilKey = "message_alerts_pause_until"
    private fun prefs(context: Context) = context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)

    fun enabled(context: Context) = prefs(context).getBoolean(enabledKey, false)
    fun pausedUntil(context: Context): Long = prefs(context).getLong(untilKey, 0L).takeIf { it > System.currentTimeMillis() } ?: 0L
    fun setEnabled(context: Context, value: Boolean) = prefs(context).edit().putBoolean(enabledKey, value).remove(untilKey).apply()
    fun quietMode(context: Context) = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL

    fun control(context: Context, action: String, minutes: Int): String {
        when (action) {
            "on", "resume" -> setEnabled(context, true)
            "off" -> setEnabled(context, false)
            "pause" -> {
                require(minutes > 0) { "Specify a positive number of minutes to pause." }
                if (enabled(context)) prefs(context).edit().putLong(untilKey, System.currentTimeMillis() + minutes * 60_000L).apply()
            }
            "status" -> Unit
            else -> throw IllegalArgumentException("Unknown message announcement action.")
        }
        val until = pausedUntil(context)
        val state = when { !enabled(context) -> "off"; until > 0L -> "paused"; else -> "on" }
        return JSONObject().put("messageAnnouncements", state)
            .put("resumeAt", if (state == "paused") java.text.DateFormat.getDateTimeInstance().format(java.util.Date(until)) else JSONObject.NULL)
            .put("doNotDisturb", quietMode(context)).put("notificationAccess", DigiEyeNotificationListener.isEnabled(context))
            .put("handsFreeEnabled", HandsFreeService.instance != null).toString()
    }

    fun isMessage(notification: Notification, whatsapp: Boolean): Boolean {
        if (notification.flags and Notification.FLAG_ONGOING_EVENT != 0) return false
        val summary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0
        if (notification.category == Notification.CATEGORY_MESSAGE) return !summary || whatsapp
        return whatsapp && !summary && notification.category == null && notification.extras.containsKey(Notification.EXTRA_MESSAGES)
    }

    fun messageTime(notification: Notification): Long {
        if (Build.VERSION.SDK_INT >= 30) {
            notification.extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.let {
                Notification.MessagingStyle.Message.getMessagesFromBundleArray(it).maxOfOrNull { msg -> msg.timestamp }?.let { time -> return time }
            }
        }
        return notification.`when`
    }
}
