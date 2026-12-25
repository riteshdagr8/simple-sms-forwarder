package com.example.smsmail.data

import org.json.JSONArray
import org.json.JSONObject

/** One attachment of an MMS. Bytes are read from the MMS provider at send time. */
data class MmsAttachment(
    val partId: Long,
    val name: String,
    val mimeType: String,
    val size: Long = 0
) {
    fun toJson(): JSONObject = JSONObject()
        .put("partId", partId)
        .put("name", name)
        .put("mimeType", mimeType)
        .put("size", size)

    companion object {
        fun fromJson(o: JSONObject) = MmsAttachment(
            partId = o.optLong("partId"),
            name = o.optString("name"),
            mimeType = o.optString("mimeType"),
            size = o.optLong("size")
        )
    }
}

/** A message captured for forwarding. */
data class ForwardMessage(
    val id: String,
    val kind: String,            // "SMS" | "MMS" | "RCS"
    val sender: String,
    val body: String,
    val timestamp: Long,         // message time, epoch millis
    val simSlot: Int = -1,       // 0-based SIM slot, -1 if unknown
    val attachments: List<MmsAttachment> = emptyList(),
    val receivedAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject {
        val arr = JSONArray()
        attachments.forEach { arr.put(it.toJson()) }
        return JSONObject()
            .put("id", id)
            .put("kind", kind)
            .put("sender", sender)
            .put("body", body)
            .put("timestamp", timestamp)
            .put("simSlot", simSlot)
            .put("attachments", arr)
            .put("receivedAt", receivedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): ForwardMessage {
            val arr = o.optJSONArray("attachments") ?: JSONArray()
            val atts = (0 until arr.length()).map { MmsAttachment.fromJson(arr.getJSONObject(it)) }
            return ForwardMessage(
                id = o.getString("id"),
                kind = o.getString("kind"),
                sender = o.optString("sender"),
                body = o.optString("body"),
                timestamp = o.optLong("timestamp"),
                simSlot = o.optInt("simSlot", -1),
                attachments = atts,
                receivedAt = o.optLong("receivedAt")
            )
        }
    }
}

/** Queue entry: a message waiting to be emailed, plus how many attempts failed so far. */
data class PendingItem(val message: ForwardMessage, val attempts: Int = 0) {
    fun toJson(): JSONObject = JSONObject()
        .put("message", message.toJson())
        .put("attempts", attempts)

    companion object {
        fun fromJson(o: JSONObject) = PendingItem(
            message = ForwardMessage.fromJson(o.getJSONObject("message")),
            attempts = o.optInt("attempts", 0)
        )
    }
}

object LogStatus {
    const val PENDING = "pending"
    const val SENT = "sent"
    const val FAILED = "failed"
}

/** Row in the on-device forwarding log. */
data class LogEntry(
    val id: String,
    val kind: String,
    val sender: String,
    val preview: String,
    val timestamp: Long,
    val status: String,
    val error: String? = null,
    val attempts: Int = 0,
    val recipient: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("kind", kind)
        .put("sender", sender)
        .put("preview", preview)
        .put("timestamp", timestamp)
        .put("status", status)
        .put("error", error ?: JSONObject.NULL)
        .put("attempts", attempts)
        .put("recipient", recipient)

    companion object {
        fun fromJson(o: JSONObject) = LogEntry(
            id = o.getString("id"),
            kind = o.optString("kind"),
            sender = o.optString("sender"),
            preview = o.optString("preview"),
            timestamp = o.optLong("timestamp"),
            status = o.optString("status"),
            error = if (o.isNull("error")) null else o.optString("error"),
            attempts = o.optInt("attempts", 0),
            recipient = o.optString("recipient")
        )
    }
}
