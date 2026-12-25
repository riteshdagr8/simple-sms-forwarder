package com.example.smsmail.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SmsMessage
import com.example.smsmail.data.ForwardMessage
import com.example.smsmail.data.Store

/**
 * Receives incoming SMS while Google Messages stays the default SMS app.
 * Multipart messages arrive as several PDUs in one broadcast and are joined here.
 */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val store = Store(context)
        if (!store.enabled) return

        val action = intent.action ?: return
        val isDataSms = action == Telephony.Sms.Intents.DATA_SMS_RECEIVED_ACTION
        if (action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION &&
            action != Telephony.Sms.Intents.SMS_DELIVER_ACTION &&
            !isDataSms
        ) return

        val raw = try {
            Telephony.Sms.Intents.getMessagesFromIntent(intent)
        } catch (e: Exception) {
            null
        }
        val messages: List<SmsMessage> = raw?.filterNotNull() ?: return
        if (messages.isEmpty()) return

        val first = messages.first()
        val body = if (isDataSms) {
            // Binary SMS has no user-readable text; show the payload as hex
            messages.joinToString("") { pdu ->
                pdu.userData?.joinToString("") { b -> "%02x".format(b) } ?: ""
            }
        } else {
            messages.joinToString("") { it.displayMessageBody ?: it.messageBody ?: "" }
        }
        val timestamp = messages.minOf { it.timestampMillis }.let { if (it > 0) it else System.currentTimeMillis() }
        val subId = try {
            intent.getIntExtra("subscription", -1)
        } catch (e: Exception) {
            -1
        }
        val simSlot = if (subId >= 0) try {
            val info = android.telephony.SubscriptionManager.from(context).getActiveSubscriptionInfo(subId)
            info?.simSlotIndex ?: -1
        } catch (e: Exception) {
            -1
        } else -1

        val sender = Capture.cleanAddress(first.displayOriginatingAddress ?: first.originatingAddress)
        val id = "sms-" + sender + "-" + timestamp + "-" + body.hashCode()

        Capture.submit(
            context,
            ForwardMessage(
                id = id,
                kind = "SMS",
                sender = sender,
                body = body,
                timestamp = timestamp,
                simSlot = simSlot
            )
        )
    }
}
