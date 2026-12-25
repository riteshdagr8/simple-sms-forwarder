package com.example.smsmail.data

import android.content.Context
import org.json.JSONArray

/** Bounded set of already-handled source ids (e.g. "mms-123"), used to make rescans idempotent. */
object SeenIds {
    private const val PREFS = "forwarder_seen"
    private const val KEY = "ids"
    private const val MAX = 1000

    @Synchronized
    fun contains(context: Context, id: String): Boolean = load(context).contains(id)

    @Synchronized
    fun add(context: Context, id: String) {
        val list = load(context).toMutableList()
        if (list.contains(id)) return
        list.add(id)
        val trimmed = if (list.size > MAX) list.subList(list.size - MAX, list.size) else list
        val arr = JSONArray()
        trimmed.forEach { arr.put(it) }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
    }

    private fun load(context: Context): List<String> {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
