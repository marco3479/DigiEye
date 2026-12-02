package com.digieye.accessibility

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/** Resolve only the controls of an incoming WhatsApp call. A missed-call callback is never an answer. */
internal object WhatsAppCallActions {
    private val answerLabels = setOf("answer", "accept", "answer call", "accept call", "answer voice call",
        "answer video call", "accept without video", "contestar", "responder", "aceptar", "contestar llamada", "aceptar llamada")
    private val declineLabels = setOf("decline", "reject", "decline call", "reject call", "rechazar", "rechazar llamada")
    private val formatMarks = Regex("\\p{Cf}")
    private fun caption(text: CharSequence?) = text?.toString()?.replace(formatMarks, "")?.trim()?.lowercase(Locale.ROOT)

    @Suppress("DEPRECATION")
    private fun callNotice(pkg: String, n: Notification): Boolean {
        if (pkg !in DigiEyeNotificationListener.apps.getValue("whatsapp") || n.category != Notification.CATEGORY_CALL) return false
        if (n.flags and Notification.FLAG_GROUP_SUMMARY == 0) return true
        // WhatsApp groups the actual incoming call on Motorola. Distinguish its actionable
        // CallStyle summary from an ordinary notification digest or missed-call callback.
        if (Build.VERSION.SDK_INT < 31) return false
        return when (callType(n)) {
            Notification.CallStyle.CALL_TYPE_INCOMING ->
                n.extras.getParcelable<PendingIntent>(Notification.EXTRA_ANSWER_INTENT)?.creatorPackage == pkg
            Notification.CallStyle.CALL_TYPE_ONGOING ->
                n.extras.getParcelable<PendingIntent>(Notification.EXTRA_HANG_UP_INTENT)?.creatorPackage == pkg
            else -> false
        }
    }

    private fun callType(n: Notification) = if (Build.VERSION.SDK_INT >= 31) n.extras.getInt(Notification.EXTRA_CALL_TYPE) else 0

    fun incoming(pkg: String, n: Notification): Boolean {
        if (!callNotice(pkg,n)) return false
        return when (callType(n)) {
            Notification.CallStyle.CALL_TYPE_INCOMING -> true
            0 -> find(pkg,n,CallDecision.ANSWER) != null || n.fullScreenIntent?.creatorPackage == pkg ||
                (Build.VERSION.SDK_INT >= 26 && n.channelId.orEmpty().startsWith("voip_notification") && n.actions.orEmpty().size >= 2 &&
                    n.actions.orEmpty().none { caption(it.title) in setOf("end call","hang up","colgar","finalizar llamada") })
            else -> false
        }
    }

    // Read identity only from a current call notification, never from message previews.
    @Suppress("DEPRECATION")
    fun callerName(pkg: String, n: Notification): String? {
        if (!incoming(pkg, n)) return null
        val person = if (Build.VERSION.SDK_INT >= 31)
            (n.extras.get(Notification.EXTRA_CALL_PERSON) as? android.app.Person)?.name else null
        fun name(value: CharSequence?) = value?.toString()?.replace(formatMarks, "")?.trim()
            ?.takeIf { it.length in 1..128 && it.none(Char::isISOControl) && it.lowercase(Locale.ROOT) !in genericCallLabels }
        name(person)?.let { return it }
        // Older notifications put the caller in the title above a call-status line.
        if (caption(n.extras.getCharSequence(Notification.EXTRA_TEXT)) !in genericCallLabels) return null
        return name(n.extras.getCharSequence(Notification.EXTRA_TITLE))
    }

    private val genericCallLabels = setOf("whatsapp", "whatsapp business", "incoming call", "voice call",
        "video call", "incoming voice call", "incoming video call", "whatsapp audio", "whatsapp voice call",
        "whatsapp video call", "llamada entrante", "llamada de voz", "videollamada", "videollamada entrante",
        "llamada de voz entrante", "unknown", "unknown caller", "private number")

    fun ongoing(pkg: String, n: Notification) = callNotice(pkg,n) && (callType(n) == Notification.CallStyle.CALL_TYPE_ONGOING ||
        n.actions.orEmpty().any { caption(it.title) in setOf("end call","hang up","colgar","finalizar llamada") })

    @Suppress("DEPRECATION")
    fun find(pkg: String, n: Notification, decision: CallDecision): PendingIntent? {
        if (!callNotice(pkg,n) || callType(n) !in 0..1) return null
        if (Build.VERSION.SDK_INT >= 31 && callType(n) == Notification.CallStyle.CALL_TYPE_INCOMING) {
            val extra = if (decision == CallDecision.ANSWER) Notification.EXTRA_ANSWER_INTENT else Notification.EXTRA_DECLINE_INTENT
            n.extras.getParcelable<PendingIntent>(extra)?.takeIf { it.creatorPackage == pkg }?.let { return it }
        }
        val labels = if (decision == CallDecision.ANSWER) answerLabels else declineLabels
        return n.actions.orEmpty().firstOrNull { caption(it.title) in labels && it.actionIntent?.creatorPackage == pkg }?.actionIntent
    }

    fun send(context: Context, intent: PendingIntent) {
        if (Build.VERSION.SDK_INT >= 34) {
            val options = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            intent.send(context,0,null,null,null,null,options.toBundle())
        } else intent.send()
    }

    /** Match a call-specific WhatsApp view on the visible call screen, never generic Accept buttons. */
    fun visibleControl(decision: CallDecision): AccessibilityNodeInfo? {
        val root = DigiEyeAccessibilityService.instance?.rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString() ?: return null
        if (pkg !in DigiEyeNotificationListener.apps.getValue("whatsapp")) return null
        val ids = if (decision == CallDecision.ANSWER)
            listOf("tap_accept_button","accept_incoming_call_view","accept_incoming_call_container")
        else listOf("tap_decline_button","decline_incoming_call_view","decline_incoming_call_container")
        for (id in ids) for (node in root.findAccessibilityNodeInfosByViewId("$pkg:id/$id")) {
            if (!node.isVisibleToUser || !node.isEnabled) continue
            if (node.isClickable) return node
            val parent = node.parent
            if (parent?.packageName == pkg && parent.isVisibleToUser && parent.isEnabled && parent.isClickable) return parent
        }
        return null
    }
}
