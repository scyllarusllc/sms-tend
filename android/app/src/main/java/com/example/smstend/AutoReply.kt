package com.example.smstend

import android.content.Context

/**
 * Auto-reply ("I'm driving", "On holiday until Monday"): answers a new SMS with your message, from the SIM it came to.
 *
 * Careful by design, because it sends real SMS that may cost money:
 * - off by default, and only for people in your contacts unless you widen it;
 * - never to short codes and service senders (banks, delivery notices, verification codes), "Me", or blocked senders;
 * - at most once per person every [QUIET_HOURS] hours, so a conversation never turns into a loop;
 * - it can switch itself off at a time you set (for example after your holiday).
 */
object AutoReply {
    const val QUIET_HOURS = 6
    const val DEFAULT_TEXT = "I'm driving right now and will reply soon."

    private fun prefs(context: Context) = context.getSharedPreferences("autoreply", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean {
        val p = prefs(context)
        if (!p.getBoolean("on", false)) return false
        val until = p.getLong("until", 0)
        if (until in 1 until System.currentTimeMillis()) { p.edit().putBoolean("on", false).apply(); return false }
        return true
    }
    fun setEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean("on", on).apply()

    fun text(context: Context) = prefs(context).getString("text", DEFAULT_TEXT)!!.ifBlank { DEFAULT_TEXT }
    fun setText(context: Context, text: String) = prefs(context).edit().putString("text", text.trim().take(300)).apply()

    fun contactsOnly(context: Context) = prefs(context).getBoolean("contactsOnly", true)
    fun setContactsOnly(context: Context, on: Boolean) = prefs(context).edit().putBoolean("contactsOnly", on).apply()

    /** Turns itself off at this time (ms since epoch), or 0 for never. */
    fun until(context: Context) = prefs(context).getLong("until", 0)
    fun setUntil(context: Context, at: Long) = prefs(context).edit().putLong("until", at).apply()

    /** A personal phone number (at least 7 digits), not a short code or a named sender like "Bank". */
    fun isPersonal(address: String) = address.count(Char::isDigit) >= 7 && address.none { it.isLetter() }

    /** Called for each newly received SMS. Sends the auto-reply when every rule allows it. */
    fun maybeReply(context: Context, address: String, body: String, name: String, subId: Int) {
        if (!enabled(context) || !SmsStore.isDefault(context)) return
        if (address == MeNotes.SENDER || !isPersonal(address)) return
        if (Organize.isBlocked(context, address, body) || Organize.isCode(body)) return
        if (contactsOnly(context) && name.isEmpty()) return
        val key = "last:" + Organize.key(address)
        val p = prefs(context)
        val now = System.currentTimeMillis()
        if (now - p.getLong(key, 0) < QUIET_HOURS * 3600_000L) return
        p.edit().putLong(key, now).apply()
        val reply = text(context)
        Thread { SmsSender.send(context.applicationContext, address, reply, subId = if (subId >= 0) subId else Sims.forAddress(context, address)) }.start()
    }
}
