package com.digieye.adapters

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.digieye.accessibility.DigiEyeNotificationListener

class NotificationAdapter(private val context: Context) {

    companion object {
        private const val TAG = "NotificationAdapter"
    }

    // Cached flat list for index-based reference
    private var cachedList: List<DigiEyeNotificationListener.CachedNotification> = emptyList()

    fun readAll(): String {
        if (!DigiEyeNotificationListener.isEnabled(context)) {
            return "Notification access is not enabled. Please go to Settings, then Notifications, then Notification access, and enable DigiEye."
        }

        val notifications = DigiEyeNotificationListener.getActiveNotifications()
        if (notifications.isEmpty()) {
            return "You have no notifications."
        }

        cachedList = notifications

        // Group by app name
        val grouped = notifications.groupBy { it.appName }
        val sb = StringBuilder("You have ${notifications.size} notification${if (notifications.size > 1) "s" else ""} from ${grouped.size} app${if (grouped.size > 1) "s" else ""}. ")

        var globalIndex = 1
        for ((appName, appNotifs) in grouped) {
            sb.append("$appName: ")
            for (notif in appNotifs) {
                val preview = if (notif.title.isNotEmpty() && notif.text.isNotEmpty()) {
                    "${notif.title}, ${notif.text}"
                } else {
                    notif.title.ifEmpty { notif.text }
                }
                sb.append("$globalIndex: $preview. ")
                globalIndex++
            }
        }

        sb.append("Say a number to open one, or 'dismiss' followed by a number to remove it.")
        return sb.toString()
    }

    fun readByApp(appName: String): String {
        if (!DigiEyeNotificationListener.isEnabled(context)) {
            return "Notification access is not enabled. Please go to Settings, then Notifications, then Notification access, and enable DigiEye."
        }

        val notifications = DigiEyeNotificationListener.getActiveNotifications()
        val filtered = notifications.filter {
            it.appName.contains(appName, ignoreCase = true) ||
            it.appPackage.contains(appName, ignoreCase = true)
        }

        if (filtered.isEmpty()) {
            // Try resolving the name to see if we just have no notifications from that app
            return "No notifications from $appName."
        }

        cachedList = filtered

        val sb = StringBuilder("${filtered.size} notification${if (filtered.size > 1) "s" else ""} from ${filtered.first().appName}. ")
        filtered.forEachIndexed { index, notif ->
            val preview = if (notif.title.isNotEmpty() && notif.text.isNotEmpty()) {
                "${notif.title}, ${notif.text}"
            } else {
                notif.title.ifEmpty { notif.text }
            }
            sb.append("${index + 1}: $preview. ")
        }
        sb.append("Say a number to open one, or 'dismiss' followed by a number to remove it.")
        return sb.toString()
    }

    fun openNotification(index: Int): String {
        if (!DigiEyeNotificationListener.isEnabled(context)) {
            return "Notification access is not enabled. Please go to Settings, then Notifications, then Notification access, and enable DigiEye."
        }

        if (cachedList.isEmpty()) {
            return "No notifications are listed. Say 'read notifications' first."
        }

        if (index < 1 || index > cachedList.size) {
            return "Invalid number. Say a number between 1 and ${cachedList.size}."
        }

        val notif = cachedList[index - 1]

        // Try to launch the app that sent the notification
        return try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(notif.appPackage)
            if (launchIntent != null) {
                launchIntent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                "Opening ${notif.appName}."
            } else {
                "I couldn't open ${notif.appName}."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error opening notification", e)
            "I couldn't open that notification: ${e.message}"
        }
    }

    fun dismissNotification(index: Int): String {
        if (!DigiEyeNotificationListener.isEnabled(context)) {
            return "Notification access is not enabled. Please go to Settings, then Notifications, then Notification access, and enable DigiEye."
        }

        if (cachedList.isEmpty()) {
            return "No notifications are listed. Say 'read notifications' first."
        }

        if (index < 1 || index > cachedList.size) {
            return "Invalid number. Say a number between 1 and ${cachedList.size}."
        }

        val notif = cachedList[index - 1]
        DigiEyeNotificationListener.cancelNotificationByKey(notif.key)

        // Remove from local cache too
        cachedList = cachedList.filterIndexed { i, _ -> i != index - 1 }

        return "Dismissed notification from ${notif.appName}: ${notif.title}."
    }

    fun dismissAll(): String {
        if (!DigiEyeNotificationListener.isEnabled(context)) {
            return "Notification access is not enabled. Please go to Settings, then Notifications, then Notification access, and enable DigiEye."
        }

        val count = DigiEyeNotificationListener.getActiveNotifications().size
        if (count == 0) {
            return "There are no notifications to dismiss."
        }

        DigiEyeNotificationListener.cancelAll()
        cachedList = emptyList()

        return "Dismissed all $count notification${if (count > 1) "s" else ""}."
    }

    fun toggleProactive(enabled: Boolean): String {
        context.getSharedPreferences("digieye_config", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("proactive_notifications_enabled", enabled)
            .apply()

        return if (enabled) {
            "Proactive notification announcements are now on."
        } else {
            "Proactive notification announcements are now off."
        }
    }

    private fun resolveAppLabel(packageName: String): String {
        return try {
            val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
            context.packageManager.getApplicationLabel(appInfo).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            packageName
        }
    }
}
