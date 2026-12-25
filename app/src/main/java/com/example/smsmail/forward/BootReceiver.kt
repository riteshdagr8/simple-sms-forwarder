package com.example.smsmail.forward

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.smsmail.data.Store

/** After reboot or app update: reschedule periodic work, rescan MMS, retry pending emails. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = Store(context)
        if (!store.enabled) return
        ForwardScheduler.schedulePeriodic(context)
        ForwardScheduler.scanNow(context)
        Forwarder.retryPending(context)
    }
}
