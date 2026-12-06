package com.example.smstend

import android.content.Context

/** Messages you locked: Delete refuses them, and deleting a whole conversation keeps them. This phone's own setting. */
object Locks {
    private fun prefs(c: Context) = c.getSharedPreferences("locks", Context.MODE_PRIVATE)

    fun all(c: Context): Set<String> = prefs(c).getStringSet("ids", emptySet()) ?: emptySet()
    fun isLocked(c: Context, providerId: Long) = providerId.toString() in all(c)

    fun set(c: Context, providerId: Long, locked: Boolean) {
        val ids = all(c).toMutableSet()
        if (locked) ids += providerId.toString() else ids -= providerId.toString()
        prefs(c).edit().putStringSet("ids", ids).apply()
    }
}
