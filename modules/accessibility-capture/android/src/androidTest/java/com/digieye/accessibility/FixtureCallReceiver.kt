package com.digieye.accessibility

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Person
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** No network or calls. The test owns both pending intents and observes which one DigiEye invokes. */
class FixtureCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val command = intent.action ?: return
        if (command in setOf("ANSWER", "DECLINE")) {
            Log.i("FixtureCall", "Received $command")
            manager.cancel(47)
            return
        }
        if (command == "CHAT") {
            val channel = NotificationChannel("individual_chat_defaults_1", "Fixture chats", NotificationManager.IMPORTANCE_DEFAULT)
            channel.setSound(null,null)
            manager.createNotificationChannel(channel)
            val now = System.currentTimeMillis()
            fun message() = Notification.Builder(context,channel.id).setSmallIcon(android.R.drawable.ic_dialog_email)
                .setGroup("fixture-inbox").setWhen(now)
            val summary = message().setCategory(Notification.CATEGORY_MESSAGE).setGroupSummary(true)
                .setStyle(Notification.InboxStyle().addLine("Synthetic envelope")).build()
            val child = message().setStyle(Notification.MessagingStyle(Person.Builder().setName("Tester").build())
                .addMessage("Fixture message",now,Person.Builder().setName("Fixture sender").build())).build()
            child.category = null
            when (intent.getStringExtra("style")) {
                "summary" -> manager.notify(51,summary)
                "child" -> manager.notify(52,child)
                "both" -> { manager.notify(51,summary); manager.notify(52,child); manager.notify(52,child) }
            }
            return
        }
        if (command != "RING") return
        val channel = NotificationChannel("voip_notification_4", "Fixture call", NotificationManager.IMPORTANCE_HIGH)
        channel.setSound(null,null)
        manager.createNotificationChannel(channel)
        val call = Notification.Builder(context, channel.id).setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("Incoming test call").setCategory(Notification.CATEGORY_CALL)
        if (intent.getStringExtra("style") == "screen") {
            val view = Intent(context, FixtureCallActivity::class.java)
            call.setFullScreenIntent(PendingIntent.getActivity(context, 1, view, PendingIntent.FLAG_IMMUTABLE), true)
            manager.notify(47, call.build())
            return
        }
        if (intent.getStringExtra("style") == "structured") {
            val caller = Person.Builder().setName("Robin").build()
            val decline = PendingIntent.getBroadcast(context, 0, Intent(context, FixtureCallReceiver::class.java)
                .setAction("DECLINE"), PendingIntent.FLAG_IMMUTABLE)
            val answer = PendingIntent.getActivity(context, 0, Intent(context, FixtureCallActivity::class.java)
                .setAction("ANSWER"), PendingIntent.FLAG_IMMUTABLE)
            val screen = PendingIntent.getActivity(context, 1, Intent(context, FixtureCallActivity::class.java)
                .setAction("SHOW_CALL"), PendingIntent.FLAG_IMMUTABLE)
            call.setFullScreenIntent(screen, true).setGroup("test-calls").setGroupSummary(true).setOngoing(true)
                .setStyle(Notification.CallStyle.forIncomingCall(caller, decline, answer))
            manager.notify(47, call.build())
            return
        }
        for (label in listOf("Answer", "Decline")) {
            val target = Intent(context, FixtureCallReceiver::class.java).setAction(label.uppercase())
            val action = PendingIntent.getBroadcast(context, 0, target, PendingIntent.FLAG_IMMUTABLE)
            call.addAction(Notification.Action.Builder(null, "\u2068$label\u2069", action).build())
        }
        manager.notify(47,call.build())
    }
}
