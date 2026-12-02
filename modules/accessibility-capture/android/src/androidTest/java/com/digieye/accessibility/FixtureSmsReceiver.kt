package com.digieye.accessibility

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.provider.Telephony

/** Posts a silent Android message notification so the speaker recording contains only DigiEye. */
class FixtureSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val message = Telephony.Sms.Intents.getMessagesFromIntent(intent).firstOrNull() ?: return
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel("fixture_sms_default", "Test SMS", NotificationManager.IMPORTANCE_DEFAULT)
        channel.setSound(null,null)
        manager.createNotificationChannel(channel)
        manager.notify(1, Notification.Builder(context, channel.id)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentTitle("Fixture sender").setContentText(message.messageBody).build())
    }
}

class FixtureMmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Unit
}

class FixtureReplyService : Service() {
    override fun onBind(intent: Intent): IBinder? = null
}
