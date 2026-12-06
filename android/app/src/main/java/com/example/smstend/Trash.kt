package com.example.smstend

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Recently deleted: a copy of every text message deleted in SMS Tend, kept on this phone for 30 days so a mistake can be
 * undone after the Undo bar has gone. Text messages only: a picture message cannot be put back safely, so it is deleted for good.
 * The copy never leaves the phone (it is not synced and not part of any backup unless you make one).
 */
object Trash {
    const val DAYS = 30
    data class Entry(val address: String, val body: String, val timestamp: Long, val type: String, val deletedAt: Long)

    private val lock = Any()
    private fun file(c: Context) = File(c.filesDir, "recently-deleted.json")

    private fun read(c: Context): MutableList<Entry> = synchronized(lock) {
        val f = file(c)
        if (!f.exists()) return mutableListOf()
        runCatching {
            val a = JSONArray(f.readText())
            MutableList(a.length()) { i -> a.getJSONObject(i).let { Entry(it.getString("address"), it.getString("body"), it.getLong("timestamp"), it.getString("type"), it.getLong("deletedAt")) } }
        }.getOrDefault(mutableListOf())
    }

    private fun write(c: Context, list: List<Entry>) = synchronized(lock) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("address", it.address).put("body", it.body).put("timestamp", it.timestamp).put("type", it.type).put("deletedAt", it.deletedAt)) }
        file(c).writeText(a.toString())
    }

    /** Newest deleted first; anything older than [DAYS] days is dropped here. */
    fun all(c: Context): List<Entry> {
        val cutoff = System.currentTimeMillis() - DAYS * 24 * 3600_000L
        val list = read(c)
        val fresh = list.filter { it.deletedAt >= cutoff }
        if (fresh.size != list.size) write(c, fresh)
        return fresh.sortedByDescending { it.deletedAt }
    }

    fun count(c: Context) = all(c).size

    /** Keeps a copy of text messages about to be deleted. Picture messages are skipped. */
    fun add(c: Context, messages: List<SmsMessageData>) {
        val now = System.currentTimeMillis()
        val texts = messages.filter { !it.isMms && it.body.isNotEmpty() }
        if (texts.isEmpty()) return
        write(c, read(c) + texts.map { Entry(it.address, it.body, it.timestamp, it.type, now) })
    }

    fun remove(c: Context, entries: Collection<Entry>) = write(c, read(c).filter { it !in entries })
    fun empty(c: Context) = write(c, emptyList())
}
