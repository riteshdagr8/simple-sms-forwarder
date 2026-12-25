package com.example.smsmail.data

import android.content.Context

/** Persistent settings (SharedPreferences). The SMTP password is stored encrypted only. */
class Store(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("forwarder_settings", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    /** Gmail account used to sign in to smtp.gmail.com (also the From address). */
    var gmailAddress: String
        get() = prefs.getString(KEY_GMAIL, "") ?: ""
        set(v) = prefs.edit().putString(KEY_GMAIL, v).apply()

    /** Where forwarded messages are sent. */
    var destination: String
        get() = prefs.getString(KEY_DEST, "") ?: ""
        set(v) = prefs.edit().putString(KEY_DEST, v).apply()

    /** Messages received before this moment are never forwarded ("only messages after setup"). */
    var forwardingSince: Long
        get() = prefs.getLong(KEY_SINCE, 0L)
        set(v) = prefs.edit().putLong(KEY_SINCE, v).apply()

    /** Highest SMS provider _id already handled by the SMS scan. */
    var lastSmsId: Long
        get() = prefs.getLong(KEY_LAST_SMS_ID, 0L)
        set(v) = prefs.edit().putLong(KEY_LAST_SMS_ID, v).apply()

    /** Highest MMS provider date (seconds) already scanned. */
    var mmsScannedSec: Long
        get() = prefs.getLong(KEY_MMS_SCANNED, 0L)
        set(v) = prefs.edit().putLong(KEY_MMS_SCANNED, v).apply()

    /** Gmail App Password. Encrypted with an Android Keystore key before it touches disk. */
    var appPassword: String
        get() = SecretStore.decrypt(prefs.getString(KEY_PASS_ENC, null)) ?: memoryPassword
        set(v) {
            val clean = v.replace("\\s".toRegex(), "") // App Passwords are shown as "abcd efgh ijkl mnop"
            val enc = if (clean.isEmpty()) null else SecretStore.encrypt(clean)
            memoryPassword = if (enc == null) clean else ""
            prefs.edit().apply {
                if (enc == null) remove(KEY_PASS_ENC) else putString(KEY_PASS_ENC, enc)
            }.apply()
        }

    fun hasPassword(): Boolean = appPassword.isNotEmpty()

    fun canSend(): Boolean =
        gmailAddress.isNotBlank() && destination.isNotBlank() && appPassword.isNotBlank()

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_GMAIL = "gmail_address"
        private const val KEY_DEST = "destination"
        private const val KEY_PASS_ENC = "password_enc"
        private const val KEY_SINCE = "forwarding_since"
        private const val KEY_LAST_SMS_ID = "last_sms_id"
        private const val KEY_MMS_SCANNED = "mms_scanned_sec"

        /** Fallback if Keystore encryption is unavailable: kept in memory only, never written to disk. */
        @Volatile
        private var memoryPassword: String = ""
    }
}
