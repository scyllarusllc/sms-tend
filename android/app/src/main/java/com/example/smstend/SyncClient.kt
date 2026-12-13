package com.example.smstend

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A reply written on the website, waiting to be sent by this phone. */
data class Reply(val id: Long, val address: String, val body: String)

/** A name saved (or removed) on the website, for this phone's address book. */
data class SavedContact(val key: String, val name: String, val address: String, val deleted: Boolean, val updatedAt: Long)

/** A message read (or marked unread) on the website, to apply to this phone. */
data class ReadMark(val address: String, val body: String, val timestamp: Long, val read: Boolean)

/** Talks to the website. Call it off the main thread. */
class SyncClient(private val settings: SyncSettings) {
    private val context get() = settings.context

    companion object {
        /**
         * Signs in with the website's admin email and password and returns its sync (device) token, so the user never
         * copies the token by hand. The password is sent once over the connection and not stored.
         * Throws IllegalStateException with a message to show (wrong password, too many attempts, unreachable).
         */
        /** smstend.com sign-in: a Google ID token from Credential Manager. Returns (sync token, email, Pro there). */
        fun googleLogin(idToken: String, deviceId: String): Triple<String, String, Boolean> {
            val conn = URL("${BuildConfig.HOSTED_URL}/api/phone/google").openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 10_000
                conn.readTimeout = 20_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(JSONObject().put("idToken", idToken).put("deviceId", deviceId).toString().toByteArray()) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val detail = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                        .let { runCatching { JSONObject(it).optString("error") }.getOrNull().orEmpty() }
                    throw IllegalStateException(detail.ifEmpty { "smstend.com answered HTTP $code." })
                }
                val reply = JSONObject(conn.inputStream.bufferedReader().readText())
                val token = reply.optString("token")
                check(token.isNotEmpty()) { "smstend.com sent no sync token." }
                return Triple(token, reply.optString("email"), reply.optBoolean("pro"))
            } finally {
                conn.disconnect()
            }
        }

        fun login(serverUrl: String, email: String, password: String, deviceId: String): String {
            val conn = URL("$serverUrl/api/phone/login").openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 10_000
                conn.readTimeout = 20_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                val body = JSONObject().put("email", email.trim()).put("password", password).put("deviceId", deviceId)
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val detail = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                        .let { runCatching { JSONObject(it).let { j -> j.optString("error").ifEmpty { j.optString("detail") } } }.getOrNull().orEmpty() }
                    throw IllegalStateException(when {
                        // 404: an SMS Tend website from before sign-in existed (or not an SMS Tend website at all).
                        code == 404 -> "This website can't sign in yet. Update it (run the install command again), or use a sync token."
                        detail.isNotEmpty() -> detail
                        else -> "The website answered HTTP $code."
                    })
                }
                val token = JSONObject(conn.inputStream.bufferedReader().readText()).optString("token")
                check(token.isNotEmpty()) { "The website sent no sync token." }
                return token
            } finally {
                conn.disconnect()
            }
        }
    }

    /** smstend.com: this account's SMS Tend Pro subscription (Google Play purchase token); the website checks it with
     *  Google. Returns whether the account is Pro there. */
    fun reportPro(purchaseToken: String): Boolean =
        JSONObject(request("/api/phone/pro", JSONObject().put("purchaseToken", purchaseToken).toString())).optBoolean("pro")

    /** smstend.com: this account agreed to the upload disclosure (counted on the administrator's funnel, nothing else). */
    fun reportConsent() { request("/api/phone/consent", "{}") }

    /** Returns how many messages the server added (duplicates are ignored server-side). */
    fun upload(messages: List<SmsMessageData>, preview: Boolean = false): Int {
        if (messages.isEmpty() || !settings.uploadConsent) return 0   // nothing leaves the phone before the disclosure
        // Private mode: only ever ciphertext. Without the key on this phone, nothing goes up until you unlock it.
        val private = PrivateMode.websiteSaysOn(context)
        val keys = if (private) PrivateMode.keys(context) ?: throw IllegalStateException("Private mode: enter your private password on the Sync tab") else null
        val payload = JSONArray().apply {   // "Me" (My notes) is already on the website as notes
            messages.filter { it.address != MeNotes.SENDER }.forEach { m ->
                val json = m.toJson(settings.deviceId)
                if (keys != null) {
                    val (address, body, bodyTag) = PrivateMode.seal(keys, m)
                    json.put("address", address).put("body", body).put("bodyTag", bodyTag).put("name", "")
                }
                put(json)
            }
        }
        if (payload.length() == 0) return 0
        val conn = URL("${settings.serverUrl}/api/messages" + if (preview) "?preview=1" else "").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer ${settings.token}")
            conn.outputStream.use { it.write(payload.toString().toByteArray()) }

            val code = conn.responseCode
            if (settings.serverUrl == SyncSettings.DEMO_URL) {
                if (code in 200..299) settings.demoVerified = true else if (code == 401 || code == 403) settings.demoVerified = false
            }
            if (code == 409) {   // private mode was turned on or off (another phone, the website): upload everything again
                PrivateMode.setWebsiteSaysOn(context, !private)
                settings.fullSyncedFor = ""
            }
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                throw IllegalStateException("HTTP $code $err")
            }
            val body = conn.inputStream.bufferedReader().readText()
            return JSONObject(body).optInt("added", 0)
        } finally {
            conn.disconnect()
        }
    }

    /** Takes the replies queued on the website. Each one must be reported with [reportReply]. */
    fun claimReplies(): List<Reply> {
        val body = post("/api/outbox/claim", JSONObject().put("deviceId", settings.deviceId).toString())
        val list = JSONObject(body).getJSONArray("replies")
        return (0 until list.length()).map { i ->
            val r = list.getJSONObject(i)
            // Private mode: the browser encrypted the number and the text; only this phone can read them.
            Reply(r.getLong("id"), PrivateMode.open(context, r.getString("address")), PrivateMode.open(context, r.getString("body")))
        }
    }

    /** Tells the website whether a reply went out. `error == null` means sent. */
    fun reportReply(id: Long, error: String?) {
        val payload = JSONObject()
            .put("status", if (error == null) "sent" else "failed")
            .put("error", (error ?: "").take(300))
            .put("deviceId", settings.deviceId)
        post("/api/outbox/$id/result", payload.toString())
    }

    /** What was read or marked unread on the website (see POST /api/phone/read-marks). */
    fun readMarks(): List<ReadMark> {
        val body = post("/api/phone/read-marks", JSONObject().put("deviceId", settings.deviceId).toString())
        val list = JSONObject(body).getJSONArray("marks")
        return (0 until list.length()).map { i ->
            val m = list.getJSONObject(i)
            ReadMark(m.getString("address"), m.getString("body"), m.getLong("timestamp"), m.getBoolean("read"))
        }
    }

    /** Names saved or removed on the website after `since` (POST /api/phone/contacts), oldest first. */
    fun savedContacts(since: Long): List<SavedContact> {
        val body = post("/api/phone/contacts", JSONObject().put("deviceId", settings.deviceId).put("since", since).toString())
        val list = JSONObject(body).getJSONArray("contacts")
        return (0 until list.length()).map { i ->
            val c = list.getJSONObject(i)
            SavedContact(c.getString("key"), c.getString("name"), c.getString("address"), c.getBoolean("deleted"), c.getLong("updatedAt"))
        }
    }

    /** What this phone did with one saved name: added, updated, removed, exists (left alone) or failed. */
    fun reportContact(key: String, status: String) {
        post("/api/phone/contacts/result", JSONObject().put("key", key).put("status", status).put("deviceId", settings.deviceId).toString())
    }

    private fun post(path: String, json: String): String {
        check(settings.uploadConsent) { "Upload disclosure not accepted yet" }
        return request(path, json)
    }

    /** A note in My notes (see MeNotes). `photo` is a path on the website, e.g. /api/notes/7/photo. */
    data class Note(val id: Long, val body: String, val from: String, val createdAt: Long, val photo: String?, val photoType: String?)

    fun notes(since: Long): List<Note> {
        val conn = URL("${settings.serverUrl}/api/notes?since=$since").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000; conn.readTimeout = 20_000
            conn.setRequestProperty("Authorization", "Bearer ${settings.token}")
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            val list = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("notes")
            return (0 until list.length()).map { i ->
                val n = list.getJSONObject(i)
                Note(n.getLong("id"), n.optString("body"), n.optString("from"), n.getLong("createdAt"),
                     n.optString("photo").takeIf { it.isNotEmpty() && it != "null" }, n.optString("photoType").takeIf { it.isNotEmpty() && it != "null" })
            }
        } finally { conn.disconnect() }
    }

    fun download(path: String): ByteArray {
        val conn = URL("${settings.serverUrl}$path").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000; conn.readTimeout = 60_000
            conn.setRequestProperty("Authorization", "Bearer ${settings.token}")
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally { conn.disconnect() }
    }

    fun sendNote(body: String, photoBase64: String?, photoType: String?) {
        val json = JSONObject().put("body", body)
        if (photoBase64 != null) json.put("photo", photoBase64).put("photoType", photoType)
        request("/api/notes", json.toString())
    }

    /** Any method with this phone's token (pins, folders, prefs: no messages, so no upload consent needed). */
    fun call(method: String, path: String, json: String? = null): String {
        val conn = URL("${settings.serverUrl}$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("Authorization", "Bearer ${settings.token}")
            if (json != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(json.toByteArray()) }
            }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code ${conn.errorStream?.bufferedReader()?.readText().orEmpty()}")
            return conn.inputStream.bufferedReader().readText()
        } finally { conn.disconnect() }
    }

    /** POST with this phone's token. Unlike [post] it sends no messages, so it needs no upload consent. */
    private fun request(path: String, json: String): String {
        val conn = URL("${settings.serverUrl}$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer ${settings.token}")
            conn.outputStream.use { it.write(json.toByteArray()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                throw IllegalStateException("HTTP $code $err")
            }
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }
}
