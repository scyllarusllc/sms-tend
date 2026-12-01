package com.example.smstend

import android.content.Context
import android.provider.Telephony
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Your own order for conversations: pins, folders, blocking, private conversations and cleaning up old codes.
 *
 * Pins, folders and block rules live on your website, so the phone and the website show the same thing: the phone
 * reads them in its regular poll (GET /api/phone/prefs) and changes pins and folders through the website. Signed out,
 * they still work on this phone alone. Private conversations and code clean-up are this phone's own settings.
 *
 * Everything is keyed by person key, exactly like the website (website/app/people.py person_key), so "+1 555 0142"
 * and "5550142"-style variants of one number are one conversation.
 */
object Organize {
    private const val TAG = "SmsTend"
    data class Folder(val id: Long, val name: String, val keys: Set<String>)

    private fun prefs(context: Context) = context.getSharedPreferences("organize", Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ person keys (same rule as the website)
    private val COUNTRY_CODES = listOf("86" to 11, "1" to 10)

    fun key(address: String): String {
        val raw = address.trim()
        val digits = raw.filter(Char::isDigit)
        if (digits.isEmpty()) return raw.lowercase()
        for ((code, national) in COUNTRY_CODES) {
            if (digits.length == code.length + national && digits.startsWith(code) &&
                (raw.startsWith("+") || raw.startsWith("00") || code == "86")) return digits.substring(code.length)
        }
        return digits
    }

    /** The website's key for this number: its pseudonym in private mode (PrivateMode), else the person key. */
    fun rk(context: Context, address: String) = PrivateMode.remoteKey(context, address)

    // ------------------------------------------------------------------ what the website says
    fun pins(context: Context): Set<String> = prefs(context).getStringSet("pins", emptySet())!!.toSet()

    fun folders(context: Context): List<Folder> = runCatching {
        val list = JSONArray(prefs(context).getString("folders", "[]"))
        (0 until list.length()).map { i ->
            val f = list.getJSONObject(i)
            val keys = f.getJSONArray("keys")
            Folder(f.getLong("id"), f.getString("name"), (0 until keys.length()).map { keys.getString(it) }.toSet())
        }
    }.getOrDefault(emptyList())

    private fun blockedNumbers(context: Context) = prefs(context).getStringSet("blockNumbers", emptySet())!!
    private fun blockedWords(context: Context) = prefs(context).getStringSet("blockWords", emptySet())!!

    fun hasBlocks(context: Context) = blockedNumbers(context).isNotEmpty() || blockedWords(context).isNotEmpty()

    /** Like the website: from a blocked number, or a received message containing a blocked word. */
    fun isBlocked(context: Context, address: String, body: String, sent: Boolean = false): Boolean {
        if (rk(context, address) in blockedNumbers(context)) return true
        if (sent) return false
        val text = body.lowercase()
        return blockedWords(context).any { it.isNotEmpty() && text.contains(it) }
    }

    private fun connected(context: Context) = SyncSettings(context).let { it.token.isNotEmpty() && it.serverUrl.isNotEmpty() }

    /** From the website, during SyncService's poll. Off the main thread. */
    fun pull(context: Context) {
        if (!connected(context)) return
        val client = SyncClient(SyncSettings(context))
        // Private mode on or off for this account (a phone that has no key yet must not upload plaintext).
        runCatching { PrivateMode.setWebsiteSaysOn(context, JSONObject(client.call("GET", "/api/private")).optBoolean("enabled")) }
        save(context, JSONObject(client.call("GET", "/api/phone/prefs")))
    }

    private fun strings(a: JSONArray?) = if (a == null) emptySet() else (0 until a.length()).map { a.getString(it) }.toSet()

    private fun save(context: Context, json: JSONObject) {
        val e = prefs(context).edit()
        if (json.has("pins")) e.putStringSet("pins", strings(json.getJSONArray("pins")))
        if (json.has("folders")) e.putString("folders", json.getJSONArray("folders").toString())
        json.optJSONObject("blocks")?.let { b ->
            e.putStringSet("blockNumbers", strings(b.optJSONArray("numbers")))
            e.putStringSet("blockWords", strings(b.optJSONArray("keywords")).map { it.lowercase() }.toSet())
        }
        e.apply()
    }

    private fun keysJson(context: Context, addresses: Collection<String>) = JSONArray(addresses.map { rk(context, it) }.distinct())

    // ------------------------------------------------------------------ changes (off the main thread)
    fun setPinned(context: Context, addresses: Collection<String>, pinned: Boolean) {
        val keys = addresses.map { rk(context, it) }.toSet()
        if (connected(context)) {
            val out = SyncClient(SyncSettings(context)).call("POST", "/api/pins",
                JSONObject().put("keys", keysJson(context, addresses)).put("pinned", pinned).toString())
            save(context, JSONObject(out))
        } else {
            val now = pins(context).toMutableSet().apply { if (pinned) addAll(keys) else removeAll(keys) }
            prefs(context).edit().putStringSet("pins", now).apply()
        }
    }

    private fun localFolders(context: Context, change: (MutableList<Folder>) -> Unit) {
        val list = folders(context).toMutableList().also(change)
        val json = JSONArray(list.map { JSONObject().put("id", it.id).put("name", it.name).put("keys", JSONArray(it.keys.sorted())) })
        prefs(context).edit().putString("folders", json.toString()).apply()
    }

    fun addFolder(context: Context, name: String) {
        val clean = name.trim().split(Regex("\\s+")).joinToString(" ")
        if (clean.isEmpty()) return
        if (connected(context)) {
            save(context, JSONObject(SyncClient(SyncSettings(context)).call("POST", "/api/folders", JSONObject().put("name", clean).toString())))
        } else localFolders(context) { list ->
            if (list.none { it.name.equals(clean, true) }) list += Folder(-(System.currentTimeMillis()), clean, emptySet())
        }
    }

    fun deleteFolder(context: Context, id: Long) {
        if (connected(context) && id > 0) save(context, JSONObject(SyncClient(SyncSettings(context)).call("DELETE", "/api/folders/$id")))
        else localFolders(context) { list -> list.removeAll { it.id == id } }
    }

    fun setInFolder(context: Context, id: Long, addresses: Collection<String>, member: Boolean) {
        if (connected(context) && id > 0) {
            save(context, JSONObject(SyncClient(SyncSettings(context)).call("PUT", "/api/folders/$id/members",
                JSONObject().put("keys", keysJson(context, addresses)).put("member", member).toString())))
        } else localFolders(context) { list ->
            val i = list.indexOfFirst { it.id == id }
            if (i >= 0) {
                val keys = addresses.map { rk(context, it) }
                list[i] = list[i].copy(keys = if (member) list[i].keys + keys else list[i].keys - keys.toSet())
            }
        }
    }

    // ------------------------------------------------------------------ private conversations (this phone only)
    /** Private: no preview in the list or in notifications, and the phone's screen lock to open it. */
    fun private(context: Context): Set<String> = prefs(context).getStringSet("private", emptySet())!!.toSet()
    fun isPrivate(context: Context, address: String) = key(address) in private(context)
    fun setPrivate(context: Context, addresses: Collection<String>, on: Boolean) {
        val keys = addresses.map(::key)
        prefs(context).edit().putStringSet("private", private(context).toMutableSet().apply { if (on) addAll(keys) else removeAll(keys.toSet()) }).apply()
    }

    // ------------------------------------------------------------------ old verification codes (this phone only)
    const val CODE_DAYS = 30
    var Context.deleteOldCodes: Boolean
        get() = prefs(this).getBoolean("deleteOldCodes", false)
        set(value) { prefs(this).edit().putBoolean("deleteOldCodes", value).apply() }

    private val CODE_WORDS = Regex("验证码|校验码|动态码|verification|verify|one-time|passcode|\\bcode\\b|\\bOTP\\b", RegexOption.IGNORE_CASE)
    private val CODE_NUMBER = Regex("(?<!\\d|\\d[.,])\\d{4,8}(?!\\d|[.,]\\d)")   // not part of an amount like 1,234.50

    /** A one-time code message: says it is a code and carries a 4–8 digit number. */
    fun isCode(body: String) = CODE_WORDS.containsMatchIn(body) && CODE_NUMBER.containsMatchIn(body)

    /** Once a day at most: deletes received verification codes older than [CODE_DAYS] days, when turned on (Phone
     *  tab). Only the default SMS app may delete; nothing else is touched. Off the main thread. */
    fun cleanOldCodes(context: Context, force: Boolean = false): Int {
        if (!context.deleteOldCodes || !SmsStore.isDefault(context)) return 0
        val p = prefs(context)
        val now = System.currentTimeMillis()
        if (!force && now - p.getLong("codesCleanedAt", 0) < 24 * 3600_000L) return 0
        p.edit().putLong("codesCleanedAt", now).apply()
        val before = now - CODE_DAYS * 24 * 3600_000L
        val ids = mutableListOf<Long>()
        context.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY, Telephony.Sms.ADDRESS),
            "${Telephony.Sms.DATE} < ?", arrayOf(before.toString()), null)?.use { c ->
            while (c.moveToNext()) {
                val body = c.getString(1) ?: continue
                if (c.getString(2) != MeNotes.SENDER && isCode(body)) ids += c.getLong(0)
            }
        }
        var deleted = 0
        ids.chunked(200).forEach { chunk ->
            deleted += context.contentResolver.delete(Telephony.Sms.CONTENT_URI,
                "${Telephony.Sms._ID} IN (${chunk.joinToString(",")})", null)
        }
        if (deleted > 0) Log.i(TAG, "Deleted $deleted old verification codes")
        return deleted
    }
}
