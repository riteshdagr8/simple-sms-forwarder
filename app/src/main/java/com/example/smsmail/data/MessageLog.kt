package com.example.smsmail.data

import android.content.Context
import org.json.JSONArray

/** On-device forwarding log (newest first, capped). Stored as JSON in SharedPreferences. */
class MessageLog(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("forwarder_log", Context.MODE_PRIVATE)

    @Synchronized
    fun entries(): List<LogEntry> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { LogEntry.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun hasId(id: String): Boolean = entries().any { it.id == id }

    @Synchronized
    fun add(entry: LogEntry) {
        val list = entries().filter { it.id != entry.id }
        save((listOf(entry) + list).take(MAX_ENTRIES))
    }

    @Synchronized
    fun update(id: String, transform: (LogEntry) -> LogEntry) {
        val list = entries()
        if (list.none { it.id == id }) return
        save(list.map { if (it.id == id) transform(it) else it })
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY).apply()
    }

    @Synchronized
    fun pendingCount(): Int = entries().count { it.status == LogStatus.PENDING }

    private fun save(list: List<LogEntry>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    companion object {
        private const val KEY = "entries"
        private const val MAX_ENTRIES = 200
    }
}
