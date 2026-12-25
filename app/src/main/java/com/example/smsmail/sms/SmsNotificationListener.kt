package com.example.smsmail.sms

import android.app.Notification
import android.content.Context
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.smsmail.data.ForwardMessage
import com.example.smsmail.data.SeenIds
import com.example.smsmail.data.Store

/**
 * Best-effort RCS capture. RCS is not part of Android's SMS/MMS provider, so the only way for a
 * non-default messaging app to see RCS text is through Google Messages' notifications.
 * Limitations: text only (no attachments), and only while notifications are enabled for
 * Google Messages. SMS/MMS notifications are ignored here because SmsReceiver/MmsScanner
 * already captured them (deduped by text + time in [Capture]).
 */
class SmsNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        // Notifications already showing when we connect belong to the past: mark them seen.
        try {
            activeNotifications?.forEach { sbn -> rememberAll(sbn) }
        } catch (e: Exception) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val ctx: Context = applicationContext
        val store = Store(ctx)
        if (!store.enabled) return
        if (sbn.packageName != GOOGLE_MESSAGES_PKG) return

        val n = sbn.notification
        if (n == null) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (n.category == Notification.CATEGORY_CALL || n.category == Notification.CATEGORY_MISSED_CALL) return
        if (n.category == Notification.CATEGORY_ERROR || n.category == Notification.CATEGORY_SERVICE) return

        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val messages = extractMessages(extras)

        if (messages.isEmpty()) {
            // Not a MessagingStyle notification: could be a service/status notice. Skip unless it
            // clearly looks like a message with both title and text.
            if (title.isEmpty() || text.isEmpty()) return
            handleMessage(ctx, store, sbn, title, text, n.`when`.takeIf { it > 0 } ?: System.currentTimeMillis())
            return
        }
        messages.forEach { m ->
            val sender = m.sender?.ifBlank { null } ?: title
            if (sender.isBlank() || m.text.isBlank()) return@forEach
            handleMessage(ctx, store, sbn, sender, m.text.trim(), m.time.takeIf { it > 0 } ?: System.currentTimeMillis())
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // Seen ids persist, so a reposted notification does not cause duplicates.
    }

    /** Marks every message in an already-showing notification as seen without forwarding it. */
    private fun rememberAll(sbn: StatusBarNotification) {
        if (sbn.packageName != GOOGLE_MESSAGES_PKG) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val messages = extractMessages(extras)
        if (messages.isEmpty()) {
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            if (title.isNotEmpty() && text.isNotEmpty()) {
                SeenIds.add(applicationContext, key(sbn, title, text, n.`when`.toLong()))
            }
            return
        }
        messages.forEach { m ->
            val sender = m.sender?.ifBlank { null } ?: title
            SeenIds.add(applicationContext, key(sbn, sender, m.text, m.time))
        }
    }

    private fun handleMessage(ctx: Context, store: Store, sbn: StatusBarNotification, sender: String, text: String, time: Long) {
        val k = key(sbn, sender, text, time)
        if (SeenIds.contains(ctx, k)) return
        // Mark seen before forwarding so a repost can never produce a second email.
        SeenIds.add(ctx, k)
        if (time < store.forwardingSince) return

        // If the SMS/MMS receiver already captured this exact text around the same time, it is an
        // SMS/MMS notification, not RCS.
        if (Capture.wasRecentlyCaptured(sender, text, time) ||
            Capture.wasLoggedRecently(ctx, text, time)
        ) return

        Capture.submit(
            ctx,
            ForwardMessage(
                id = k,
                kind = "RCS",
                sender = Capture.cleanAddress(sender),
                body = text,
                timestamp = time,
                simSlot = -1
            )
        )
    }

    private fun key(sbn: StatusBarNotification, sender: String, text: String, time: Long): String =
        "rcs-" + (sbn.key?.hashCode() ?: 0) + "-" + sender.hashCode() + "-" + time + "-" + text.hashCode()

    private data class NotifMessage(val sender: String?, val text: String, val time: Long)

    /** Reads MessagingStyle messages (API 24+: EXTRA_MESSAGES is a Parcelable[] of Bundles). */
    private fun extractMessages(extras: android.os.Bundle): List<NotifMessage> {
        val out = mutableListOf<NotifMessage>()
        try {
            val raw = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return out
            for (item in raw) {
                val b = item as? android.os.Bundle ?: continue
                val text = b.getCharSequence("text")?.toString()?.trim().orEmpty()
                if (text.isEmpty()) continue
                var sender: String? = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val person = b.getParcelable<android.app.Person>("sender_person")
                    sender = person?.name?.toString()
                }
                if (sender.isNullOrBlank()) {
                    val cs = b.getCharSequence("sender")
                    sender = cs?.toString()
                }
                val time = b.getLong("time", 0L)
                out.add(NotifMessage(sender, text, time))
            }
        } catch (e: Exception) {
        }
        return out
    }

    companion object {
        const val GOOGLE_MESSAGES_PKG = "com.google.android.apps.messaging"
    }
}
