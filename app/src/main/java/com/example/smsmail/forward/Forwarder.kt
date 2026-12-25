package com.example.smsmail.forward

import android.content.Context
import android.util.Log
import com.example.smsmail.data.LogEntry
import com.example.smsmail.data.LogStatus
import com.example.smsmail.data.MessageLog
import com.example.smsmail.data.PendingItem
import com.example.smsmail.data.QueueStore
import com.example.smsmail.data.Store
import com.example.smsmail.sms.Capture
import com.example.smsmail.sms.MmsScanner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Drains the persistent queue: builds an email per message and sends it via Gmail SMTP. */
object Forwarder {
    private const val TAG = "SmsForwarder"

    /** After this many failed attempts a message is marked failed and stops auto-retrying. */
    const val MAX_ATTEMPTS = 12

    private val lock = Any()

    fun processQueue(context: Context) {
        synchronized(lock) {
            val app = context.applicationContext
            val store = Store(app)
            val queue = QueueStore(app)
            val log = MessageLog(app)
            if (queue.isEmpty()) return
            if (!store.canSend()) {
                Log.w(TAG, "Queue has ${queue.size()} item(s) but email settings are incomplete")
                return
            }
            val config = MailConfig(store.gmailAddress.trim(), store.appPassword, store.destination.trim())

            while (true) {
                val item = queue.items().firstOrNull() ?: break
                if (item.attempts >= MAX_ATTEMPTS) {
                    // Already gave up on this one; drop from queue (log keeps the failure)
                    queue.remove(item.message.id)
                    continue
                }
                try {
                    val attachments = buildAttachments(app, item)
                    Mailer.send(
                        config = config,
                        subject = Capture.subjectFor(item.message.kind, item.message.sender),
                        body = Capture.bodyFor(item.message, Capture.simLabel(app, item.message.simSlot)),
                        attachments = attachments,
                        sentDate = Date(item.message.timestamp)
                    )
                    queue.remove(item.message.id)
                    log.update(item.message.id) {
                        it.copy(status = LogStatus.SENT, error = null, attempts = item.attempts + 1, recipient = config.destination)
                    }
                } catch (e: MailSendException) {
                    val attempts = item.attempts + 1
                    if (e.permanent || attempts >= MAX_ATTEMPTS) {
                        queue.remove(item.message.id)
                        log.update(item.message.id) {
                            it.copy(status = LogStatus.FAILED, error = e.message, attempts = attempts, recipient = config.destination)
                        }
                    } else {
                        queue.update(item.copy(attempts = attempts))
                        log.update(item.message.id) {
                            it.copy(status = LogStatus.PENDING, error = e.message, attempts = attempts, recipient = config.destination)
                        }
                        Log.w(TAG, "Send failed (attempt $attempts), will retry: ${e.message}")
                        break // network problem: stop for now, retry later
                    }
                } catch (e: Exception) {
                    val attempts = item.attempts + 1
                    queue.update(item.copy(attempts = attempts))
                    log.update(item.message.id) {
                        it.copy(status = LogStatus.PENDING, error = e.message ?: "Unknown error", attempts = attempts)
                    }
                    Log.w(TAG, "Unexpected send error", e)
                    break
                }
            }
        }
    }

    private fun buildAttachments(app: Context, item: PendingItem): List<MailAttachment> {
        if (item.message.attachments.isEmpty()) return emptyList()
        val out = mutableListOf<MailAttachment>()
        for (att in item.message.attachments) {
            val bytes = MmsScanner.readAttachmentBytes(app, att.partId)
            if (bytes == null || bytes.isEmpty()) {
                Log.w(TAG, "Attachment ${att.partId} could not be read; sending without it")
                continue
            }
            val name = sanitizeFileName(att.name.ifBlank { Capture.attachmentName(att.partId, att.mimeType) })
            out.add(MailAttachment(name = name, mimeType = att.mimeType.ifBlank { "application/octet-stream" }, bytes = bytes))
        }
        return out
    }

    private fun sanitizeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").take(120).ifBlank { "attachment.bin" }

    /** Retries messages that were left pending (e.g. after reboot). */
    fun retryPending(context: Context) {
        val app = context.applicationContext
        val queue = QueueStore(app)
        val log = MessageLog(app)
        queue.items().filter { it.attempts < MAX_ATTEMPTS }.forEach { item ->
            log.update(item.message.id) { it.copy(status = LogStatus.PENDING, error = null) }
        }
        ForwardScheduler.kick(app)
    }

    /** Sends a test email with the supplied settings (not saved yet). Returns null on success, else error text. */
    fun sendTestEmail(gmailAddress: String, appPassword: String, destination: String): String? {
        val config = MailConfig(gmailAddress.trim(), appPassword.replace("\\s".toRegex(), ""), destination.trim())
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val body = "This is a test email from Simple SMS forwarder.\n\n" +
            "If you can read this, Gmail sign-in and delivery to $destination are working.\n\n" +
            "Sent: $stamp"
        return try {
            Mailer.send(config, "[Test] Simple SMS forwarder", body)
            null
        } catch (e: MailSendException) {
            e.message ?: "Send failed"
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }
}
