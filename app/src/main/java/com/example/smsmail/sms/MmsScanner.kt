package com.example.smsmail.sms

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.example.smsmail.data.ForwardMessage
import com.example.smsmail.data.MmsAttachment
import com.example.smsmail.data.SeenIds
import com.example.smsmail.data.Store
import java.io.ByteArrayOutputStream

/**
 * Finds MMS messages that Google Messages has downloaded into the system MMS provider and
 * hands them to [Capture]. Parts are not read here: only their provider ids are recorded, and
 * the bytes are read when the email is actually built.
 */
object MmsScanner {
    private const val MAX_ATTACHMENT_BYTES = 20 * 1024 * 1024
    private const val OVERLAP_SECONDS = 600L
    private const val ADDR_TYPE_FROM = 137

    private val MMS_COLUMNS = arrayOf(
        Telephony.Mms._ID,
        Telephony.Mms.DATE,
        Telephony.Mms.SUBJECT,
        Telephony.Mms.MESSAGE_TYPE,
        "sub_id"
    )

    private val PART_COLUMNS = arrayOf(
        Telephony.Mms.Part._ID,
        Telephony.Mms.Part.CONTENT_TYPE,
        Telephony.Mms.Part.NAME,
        Telephony.Mms.Part.TEXT,
        Telephony.Mms.Part.CONTENT_LOCATION,
        Telephony.Mms.Part._DATA,
        "_size"
    )

    /** Scans for MMS newer than the last scan. Safe to call repeatedly. */
    @Synchronized
    fun scan(context: Context) {
        val app = context.applicationContext
        val store = Store(app)
        if (!store.enabled) return

        val resolver = app.contentResolver
        val sinceSec = store.forwardingSince / 1000
        val lastScanned = store.mmsScannedSec
        // Re-scan a short overlap window so a late-downloaded MMS is not missed; SeenIds dedupes.
        val lowerBound = if (lastScanned > 0) maxOf(sinceSec, lastScanned - OVERLAP_SECONDS) else sinceSec

        // msg_box = inbox (1): downloaded, received MMS rows written by Google Messages
        val selection = "${Telephony.Mms.DATE} >= ? AND ${Telephony.Mms.MESSAGE_BOX} = ?"
        val args = arrayOf(lowerBound.toString(), Telephony.Mms.MESSAGE_BOX_INBOX.toString())
        val cursor = try {
            resolver.query(Telephony.Mms.CONTENT_URI, MMS_COLUMNS, selection, args, "${Telephony.Mms.DATE} ASC")
        } catch (e: Exception) {
            null
        } ?: return

        var highWater = lastScanned
        try {
            while (cursor.moveToNext()) {
                val mmsId = cursor.getLong(0)
                val dateSec = cursor.getLong(1)
                val subject = cursor.getString(2) ?: ""
                val subId = cursor.getInt(4)
                if (dateSec > highWater) highWater = dateSec
                if (dateSec < sinceSec) continue

                val seenKey = "mms-$mmsId"
                if (SeenIds.contains(app, seenKey)) continue

                val sender = senderAddress(app, mmsId)
                if (sender == null) {
                    // Address row not written yet; leave for the next scan
                    highWater = minOf(highWater, dateSec)
                    continue
                }

                val simSlot = if (subId >= 0) try {
                    SubscriptionManager.from(app).getActiveSubscriptionInfo(subId)?.simSlotIndex ?: -1
                } catch (e: Exception) {
                    -1
                } else -1

                val parts = readParts(app, mmsId)
                val bodyText = parts.mapNotNull { it.text }.filter { it.isNotBlank() }.joinToString("\n").trim()
                val body = if (bodyText.isNotBlank()) bodyText else subject
                val attachments = parts.filter { it.data != null && it.text == null }.map { it.toAttachment() }
                val timestamp = if (dateSec > 0) dateSec * 1000 else System.currentTimeMillis()

                val accepted = Capture.submit(
                    app,
                    ForwardMessage(
                        id = seenKey,
                        kind = "MMS",
                        sender = Capture.cleanAddress(sender),
                        body = body,
                        timestamp = timestamp,
                        simSlot = simSlot,
                        attachments = attachments
                    )
                )
                // Mark seen only once it was either forwarded or intentionally skipped (e.g. disabled)
                if (accepted || !store.enabled || timestamp < store.forwardingSince) {
                    SeenIds.add(app, seenKey)
                }
            }
        } catch (e: Exception) {
            // Provider may be mid-write; the next scan retries from the same high-water mark
        } finally {
            cursor.close()
        }
        if (highWater > lastScanned) store.mmsScannedSec = highWater
    }

    private fun senderAddress(context: Context, mmsId: Long): String? {
        val uri = Uri.parse("content://mms/$mmsId/addr")
        val projection = arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE)
        try {
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val a = c.getString(0)
                    val type = c.getInt(1)
                    if (type == ADDR_TYPE_FROM && !a.isNullOrBlank()) return a
                }
            }
        } catch (e: Exception) {
        }
        return null
    }

    private data class Part(
        val id: Long,
        val mimeType: String,
        val name: String,
        val text: String?,
        val data: String?,
        val size: Long
    ) {
        fun toAttachment() = MmsAttachment(partId = id, name = name, mimeType = mimeType, size = size)
    }

    private fun readParts(context: Context, mmsId: Long): List<Part> {
        val partsUri = Uri.parse("content://mms/$mmsId/part")
        val out = mutableListOf<Part>()
        try {
            context.contentResolver.query(partsUri, PART_COLUMNS, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val mime = (c.getString(1) ?: "").lowercase()
                    val name = c.getString(2) ?: ""
                    val text = c.getString(3)
                    val location = c.getString(4)
                    val data = c.getString(5)
                    val size = c.getLong(6)
                    // SMIL layout parts are not user content
                    if (mime.startsWith("application/smil")) continue
                    val isTextBody = mime.startsWith("text/") && data.isNullOrBlank() && location.isNullOrBlank()
                    if (isTextBody) {
                        if (!text.isNullOrBlank()) out.add(Part(id, mime, name, text, null, size))
                    } else if (!data.isNullOrBlank()) {
                        // Anything with a stored blob is an attachment (photos, video, audio, vCards, ...)
                        val effectiveMime = mime.ifBlank { "application/octet-stream" }
                        val effectiveName = name.ifBlank { location ?: "" }
                            .ifBlank { Capture.attachmentName(id, effectiveMime) }
                        out.add(Part(id, effectiveMime, effectiveName, null, data, size))
                    } else if (!text.isNullOrBlank()) {
                        // Text part without a content type but with a location (rare): treat as text
                        out.add(Part(id, "text/plain", name, text, null, size))
                    }
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    /** Reads one attachment's bytes from the MMS provider. Returns null if unreadable or too large. */
    fun readAttachmentBytes(context: Context, partId: Long): ByteArray? {
        val uri = ContentUris.withAppendedId(Telephony.Mms.Part.CONTENT_URI, partId)
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_ATTACHMENT_BYTES) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (e: Exception) {
            null
        }
    }
}
