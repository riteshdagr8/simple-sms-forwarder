package com.example.smsmail.data

import android.content.Context
import org.json.JSONArray

/** Persistent FIFO queue of messages waiting to be emailed. Survives app death and reboot. */
class QueueStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("forwarder_queue", Context.MODE_PRIVATE)

    @Synchronized
    fun items(): List<PendingItem> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { PendingItem.fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun enqueue(item: PendingItem) {
        val list = items()
        if (list.any { it.message.id == item.message.id }) return
        save(list + item)
    }

    @Synchronized
    fun update(item: PendingItem) {
        save(items().map { if (it.message.id == item.message.id) item else it })
    }

    @Synchronized
    fun remove(id: String) {
        save(items().filter { it.message.id != id })
    }

    @Synchronized
    fun isEmpty(): Boolean = items().isEmpty()

    @Synchronized
    fun size(): Int = items().size

    private fun save(list: List<PendingItem>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        // commit() so a captured message is never lost if the process dies right after
        prefs.edit().putString(KEY, arr.toString()).commit()
    }

    companion object {
        private const val KEY = "queue"
    }
}
