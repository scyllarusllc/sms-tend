package com.example.smstend

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log

/**
 * Send to yourself. Notes written on the website (My notes) arrive here as real messages in the phone's SMS store,
 * always from the sender "Me" (never a name the user picks: that would make forged SMS): text as an SMS, a note with a
 * photo as a picture message (MMS). From the phone, "Send to me" on any message posts it to My notes and keeps a copy
 * in the "Me" conversation. "Me" messages are not uploaded again as ordinary SMS.
 */
object MeNotes {
    const val SENDER = "Me"
    private const val TAG = "SmsTend"

    private fun prefs(context: Context) = context.getSharedPreferences("notes", Context.MODE_PRIVATE)

    /** New notes from the website into the SMS store. Call off the main thread (SyncService, every 15 seconds). */
    fun pull(context: Context) {
        val settings = SyncSettings(context)
        if (settings.token.isEmpty() || !SmsStore.isDefault(context)) return
        val key = "since:" + settings.connection
        val prefs = prefs(context)
        val first = !prefs.contains(key)
        val since = prefs.getLong(key, 0)
        val notes = SyncClient(settings).notes(since)
        if (notes.isEmpty()) {   // nothing yet: start from the beginning, so the very first note is not skipped
            if (first) prefs.edit().putLong(key, 0).apply()
            return
        }
        val newest = notes.maxOf { it.createdAt }
        if (first) { prefs.edit().putLong(key, newest).apply(); return }   // a new sign-in: only what comes next
        for (n in notes.filter { it.from == "web" }.sortedBy { it.createdAt }) {
            // Private mode: a note's text is encrypted by the browser (no photos in private mode).
            try { store(context, settings, n.copy(body = PrivateMode.open(context, n.body))) } catch (e: Exception) { Log.w(TAG, "Could not store a note: ${e.message}") }
        }
        prefs.edit().putLong(key, newest).apply()
    }

    private fun store(context: Context, settings: SyncSettings, n: SyncClient.Note) {
        if (n.photo == null) {
            SmsStore.insertReceived(context, SENDER, n.body, System.currentTimeMillis(), n.createdAt, -1)
            Notifier.received(context, SmsMessageData(address = SENDER, body = n.body, timestamp = n.createdAt, type = "inbox"))
            return
        }
        val bytes = SyncClient(settings).download(n.photo)
        val parts = buildList {
            add(MmsPdu.Part(n.photoType ?: "image/jpeg", "photo", 106, bytes))
            if (n.body.isNotEmpty()) add(MmsPdu.Part("text/plain", "text.txt", 106, n.body.toByteArray()))
        }
        val uri = MmsStore.insertLocal(context, MmsPdu.Message(SENDER, emptyList(), emptyList(), n.createdAt / 1000, "", "", "", parts))
        val id = uri?.lastPathSegment?.toLongOrNull() ?: return
        MmsStore.read(context, limit = 20).firstOrNull { it.id == id }?.let { Notifier.receivedMms(context, it) }
    }

    /** "Send to me" from the phone: to My notes on the website, and a copy into the "Me" conversation. */
    fun send(context: Context, body: String, photo: Uri?) {
        val settings = SyncSettings(context)
        check(settings.token.isNotEmpty()) { "Sign in on the Sync tab first: notes go through your website." }
        val bytes = photo?.let { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }
        val type = if (bytes != null) (context.contentResolver.getType(photo) ?: "image/jpeg") else null
        val keys = if (PrivateMode.websiteSaysOn(context)) PrivateMode.keys(context)
                   ?: throw IllegalStateException("Private mode: enter your private password on the Sync tab.") else null
        check(keys == null || bytes == null) { "Private mode: photos can't be sent to My notes yet. Send the text alone." }
        SyncClient(settings).sendNote(if (keys != null) PrivateMode.encrypt(keys, body) else body,
            bytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }, type)
        if (bytes == null) SmsStore.insertReceived(context, SENDER, body, System.currentTimeMillis(), System.currentTimeMillis(), -1)
        else MmsStore.insertLocal(context, MmsPdu.Message(SENDER, emptyList(), emptyList(), System.currentTimeMillis() / 1000, "", "", "",
            listOfNotNull(MmsPdu.Part(type ?: "image/jpeg", "photo", 106, bytes),
                          body.takeIf { it.isNotEmpty() }?.let { MmsPdu.Part("text/plain", "text.txt", 106, it.toByteArray()) })))
    }
}
