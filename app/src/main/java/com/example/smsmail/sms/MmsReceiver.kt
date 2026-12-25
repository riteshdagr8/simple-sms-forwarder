package com.example.smsmail.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.smsmail.forward.ForwardScheduler

/**
 * WAP push for an incoming MMS. With Google Messages as the default SMS app, Google Messages
 * downloads the MMS and writes it to the system MMS provider; we then pick it up from there
 * (see MmsScanner). On some devices/carriers the push is only sent to the default SMS app.
 * Scans are also run periodically and after reboot, so a late download is still caught.
 */
class MmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ForwardScheduler.scanNow(context)
    }
}
