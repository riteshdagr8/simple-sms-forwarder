package com.example.smsmail.sms

import android.content.Context
import android.os.Build
import com.example.smsmail.data.ForwardMessage
import com.example.smsmail.data.LogEntry
import com.example.smsmail.data.LogStatus
import com.example.smsmail.data.MessageLog
import com.example.smsmail.data.PendingItem
import com.example.smsmail.data.QueueStore
import com.example.smsmail.data.Store
import com.example.smsmail.forward.ForwardScheduler
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Single entry point for captured messages: de-duplicates, queues, logs, schedules sending. */
object Capture {

    private data class Recent(val sender: String, val body: String, val time: Long, val kind: String)

    /** In-memory record of SMS/MMS captured in this process, used to tell SMS from RCS notifications. */
    private val recent = java.util.concurrent.CopyOnWriteArrayList<Recent>()

    /** Returns true if the message was accepted for forwarding. */
    fun submit(context: Context, msg: ForwardMessage): Boolean {
        val app = context.applicationContext
        val store = Store(app)
        if (!store.enabled) return false
        // "Only messages received after setup"
        if (msg.timestamp < store.forwardingSince) return false

        val log = MessageLog(app)
        if (log.hasId(msg.id)) return false

        if (msg.kind != "RCS") {
            recent.add(Recent(msg.sender, msg.body.trim(), msg.timestamp, msg.kind))
            if (recent.size > 50) recent.removeAt(0)
        }

        log.add(
            LogEntry(
                id = msg.id,
                kind = msg.kind,
                sender = msg.sender,
                preview = msg.body.replace('\n', ' ').take(120),
                timestamp = msg.timestamp,
                status = LogStatus.PENDING
            )
        )
        QueueStore(app).enqueue(PendingItem(msg))
        ForwardScheduler.kick(app)
        return true
    }

    /**
     * True if an SMS/MMS with the same text was captured within [windowMs] of [time].
     * Used so Google Messages' SMS/MMS notifications are not forwarded again as RCS.
     */
    fun wasRecentlyCaptured(sender: String, text: String, time: Long, windowMs: Long = 5 * 60_000L): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val hit = recent.any { r ->
            r.body == t && kotlin.math.abs(r.time - time) <= windowMs
        }
        if (hit) return true
        return false
    }

    /** Log-based fallback for [wasRecentlyCaptured] after the process was restarted. */
    fun wasLoggedRecently(context: Context, text: String, time: Long, windowMs: Long = 5 * 60_000L): Boolean {
        val preview = text.trim().replace('\n', ' ').take(120)
        if (preview.isEmpty()) return false
        return MessageLog(context).entries().any { e ->
            (e.kind == "SMS" || e.kind == "MMS") && e.preview == preview &&
                kotlin.math.abs(e.timestamp - time) <= windowMs
        }
    }

    fun formatTime(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))

    /** "SIM 1" / "SIM 2" for a 0-based SIM slot, or null if unknown. */
    fun simLabel(context: Context, slot: Int): String? {
        if (slot < 0) return null
        return "SIM ${slot + 1}"
    }

    /** A stable, filename-safe name for an attachment part. */
    fun attachmentName(partId: Long, mimeType: String): String {
        val ext = when (mimeType.lowercase(Locale.US)) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/heic" -> "heic"
            "video/mp4" -> "mp4"
            "video/3gpp" -> "3gp"
            "video/quicktime" -> "mov"
            "audio/amr" -> "amr"
            "audio/mp4" -> "m4a"
            "audio/mpeg" -> "mp3"
            "audio/ogg" -> "ogg"
            "text/plain" -> "txt"
            "text/x-vcard", "text/vcard" -> "vcf"
            "application/pdf" -> "pdf"
            else -> mimeType.substringAfter('/', "").ifBlank { "bin" }.replace(Regex("[^A-Za-z0-9]"), "")
        }
        return "attachment_${partId}.$ext"
    }

    /** Returns "unknown" for blank input. */
    fun cleanAddress(address: String?): String =
        address?.trim()?.ifBlank { null } ?: "unknown"

    /** Subject line, e.g. "[SMS] +14165550123". */
    fun subjectFor(kind: String, sender: String): String = "[$kind] $sender"

    /** Plain-text body with timestamp, sender, SIM and message text. */
    fun bodyFor(msg: ForwardMessage, simText: String?, footer: String? = null): String = buildString {
        append("Type: ").append(msg.kind).append('\n')
        append("From: ").append(msg.sender).append('\n')
        append("Received: ").append(formatTime(msg.timestamp)).append('\n')
        if (simText != null) append("SIM: ").append(simText).append('\n')
        append('\n')
        append(msg.body.ifBlank { "(no text)" })
        if (msg.kind == "MMS" && msg.attachments.isNotEmpty()) {
            append("\n\nAttachments: ")
            append(msg.attachments.joinToString(", ") { it.name })
        }
        if (footer != null) {
            append("\n\n---\n").append(footer)
        }
    }
}
