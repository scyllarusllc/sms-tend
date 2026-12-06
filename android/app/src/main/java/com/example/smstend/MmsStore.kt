package com.example.smstend

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Log
import java.io.File

/**
 * Picture and group messages (MMS), as the default SMS app:
 * 1. [MmsReceiver] gets the carrier's push (m-notification-ind) and asks Android to download the message
 *    (SmsManager.downloadMultimediaMessage, which uses the phone's mobile data and carrier settings);
 * 2. Android writes it through [MmsFileProvider] into a cache file;
 * 3. [MmsDownloadedReceiver] parses it ([MmsPdu]) and stores it in the phone's MMS store, where every messaging app
 *    (and SMS Tend's own screens) can read it, then notifies.
 */
object MmsStore {
    private const val TAG = "SmsTend"
    const val ACTION_DOWNLOADED = "com.example.smstend.MMS_DOWNLOADED"
    private const val FROM = 137; private const val TO = 151; private const val CC = 130

    /** Step 1: ask Android to download the message the push points to. */
    fun download(context: Context, pdu: ByteArray, subId: Int) {
        val n = MmsPdu.parseNotification(pdu) ?: run { Log.w(TAG, "MMS push not understood"); return }
        val name = "mms-" + System.nanoTime() + ".pdu"
        val uri = MmsFileProvider.uri(context, name)
        val done = Intent(ACTION_DOWNLOADED).setClass(context, MmsDownloadedReceiver::class.java)
            .putExtra("file", name).putExtra("sub", subId).putExtra("from", n.from)
        val pending = PendingIntent.getBroadcast(context, name.hashCode(), done, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val manager = smsManager(context, subId)
        context.grantUriPermission("com.android.phone", uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)   // the MMS service writes it
        try {
            manager.downloadMultimediaMessage(context, n.contentLocation, uri, null, pending)
        } catch (e: Exception) {
            Log.w(TAG, "MMS download could not start", e)
            Notifier.mmsFailed(context, n.from)
        }
    }

    private fun smsManager(context: Context, subId: Int): SmsManager {
        val base = context.getSystemService(SmsManager::class.java)
        return if (subId >= 0 && subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) base.createForSubscriptionId(subId) else base
    }

    /** Step 3: the downloaded file is a whole message: store it and tell the user. */
    fun stored(context: Context, file: File, subId: Int): Uri? {
        val message = MmsPdu.parseRetrieveConf(file.readBytes()) ?: return null
        return insertReceived(context, message, subId)
    }

    /** A message made on this phone (My notes from the website, "Send to me"), stored as a received picture message. */
    fun insertLocal(context: Context, m: MmsPdu.Message): Uri? = insertReceived(context, m, -1)

    private fun insertReceived(context: Context, m: MmsPdu.Message, subId: Int, box: Int = Telephony.Mms.MESSAGE_BOX_INBOX): Uri? {
        val resolver = context.contentResolver
        val outgoing = box != Telephony.Mms.MESSAGE_BOX_INBOX
        val others = (m.to + m.cc).filter { it.isNotBlank() && !samePhone(it, m.from) }
        // One recipient (this phone): a conversation with the sender. More: a group conversation with everyone.
        // Sent by this phone: a conversation with the recipients.
        val members = if (outgoing) m.to.toSet() else if (others.size <= 1) setOf(m.from) else (setOf(m.from) + others)
        val threadId = Telephony.Threads.getOrCreateThreadId(context, members)
        val date = if (m.date > 0) m.date else System.currentTimeMillis() / 1000
        val values = ContentValues().apply {
            put(Telephony.Mms.THREAD_ID, threadId)
            put(Telephony.Mms.MESSAGE_BOX, box)
            put(Telephony.Mms.MESSAGE_TYPE, if (outgoing) MmsPdu.TYPE_SEND_REQ else MmsPdu.TYPE_RETRIEVE_CONF)
            put(Telephony.Mms.DATE, System.currentTimeMillis() / 1000)
            put(Telephony.Mms.DATE_SENT, date)
            put(Telephony.Mms.READ, if (outgoing) 1 else 0)
            put(Telephony.Mms.SEEN, if (outgoing) 1 else 0)
            put(Telephony.Mms.CONTENT_TYPE, "application/vnd.wap.multipart.related")
            put(Telephony.Mms.MESSAGE_ID, m.messageId)
            put(Telephony.Mms.TRANSACTION_ID, m.transactionId)
            put(Telephony.Mms.MMS_VERSION, 0x12)
            put(Telephony.Mms.TEXT_ONLY, if (m.parts.all { it.isText || it.isSmil }) 1 else 0)
            if (m.subject.isNotEmpty()) { put(Telephony.Mms.SUBJECT, m.subject); put(Telephony.Mms.SUBJECT_CHARSET, 106) }
            if (subId >= 0) put(Telephony.Mms.SUBSCRIPTION_ID, subId)
        }
        val uri = try { resolver.insert(if (outgoing) Telephony.Mms.Outbox.CONTENT_URI else Telephony.Mms.Inbox.CONTENT_URI, values) } catch (e: Exception) {
            Log.w(TAG, "Could not store MMS: ${e.message}"); null
        } ?: return null
        val id = uri.lastPathSegment ?: return uri
        val addr = Uri.parse("content://mms/$id/addr")
        fun address(a: String, type: Int) = resolver.insert(addr, ContentValues().apply {
            put(Telephony.Mms.Addr.ADDRESS, a); put(Telephony.Mms.Addr.TYPE, type); put(Telephony.Mms.Addr.CHARSET, 106)
        })
        address(m.from, FROM)
        m.to.forEach { address(it, TO) }
        m.cc.forEach { address(it, CC) }
        val partUri = Uri.parse("content://mms/$id/part")
        m.parts.forEachIndexed { i, p ->
            val pv = ContentValues().apply {
                put(Telephony.Mms.Part.CONTENT_TYPE, p.contentType)
                put(Telephony.Mms.Part.CONTENT_ID, "<part$i>")
                put(Telephony.Mms.Part.CONTENT_LOCATION, p.name.ifEmpty { "part$i" })
                put(Telephony.Mms.Part.CHARSET, p.charset)
                if (p.isText || p.isSmil) put(Telephony.Mms.Part.TEXT, p.text())
            }
            val stored = runCatching { resolver.insert(partUri, pv) }.getOrNull()
            if (stored != null && !p.isText && !p.isSmil) {
                runCatching { resolver.openOutputStream(stored)?.use { it.write(p.data) } }
                    .onFailure { Log.w(TAG, "Could not store MMS part: ${it.message}") }
            }
        }
        return uri
    }

    // ------------------------------------------------------------------ sending
    const val ACTION_SENT = "com.example.smstend.MMS_SENT"

    /**
     * Sends a picture message (a photo and optional text) to one number with the default SIM. The photo is scaled
     * down to fit the carrier's MMS size limit. The message shows at once as "Sending…", then as sent or failed.
     * Off the main thread. Returns an error to show, or null.
     */
    fun send(context: Context, to: String, text: String, photo: Uri, subId: Int = Sims.forAddress(context, to)): String? {
        if (!SmsStore.isDefault(context)) return "Only the default SMS app can send picture messages."
        val manager = Sims.manager(context, subId)
        val limit = runCatching { manager.carrierConfigValues.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE) }.getOrDefault(0)
            .let { if (it in 50_000..2_000_000) it else 300_000 }
        val jpeg = runCatching { shrink(context, photo, limit - 10_000 - text.toByteArray().size) }.getOrNull()
            ?: return "Could not read that picture."
        val parts = buildList {
            add(MmsPdu.Part("image/jpeg", "image.jpg", 106, jpeg))
            if (text.isNotBlank()) add(MmsPdu.Part("text/plain", "text.txt", 106, text.trim().toByteArray()))
        }
        val stored = insertReceived(context, MmsPdu.Message("insert-address-token", listOf(to), emptyList(),
            System.currentTimeMillis() / 1000, "", "", "", parts), subId, Telephony.Mms.MESSAGE_BOX_OUTBOX)
            ?: return "Could not save the message."
        val name = "mms-" + System.nanoTime() + ".pdu"
        val file = File(MmsFileProvider.dir(context), name)
        file.writeBytes(MmsPdu.encodeSendReq(listOf(to), parts))
        val uri = MmsFileProvider.uri(context, name)
        context.grantUriPermission("com.android.phone", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val done = Intent(ACTION_SENT).setClass(context, MmsSentReceiver::class.java)
            .putExtra("file", name).putExtra("message", stored.toString())
        val pending = PendingIntent.getBroadcast(context, name.hashCode(), done, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return try {
            manager.sendMultimediaMessage(context, uri, null, null, pending)
            null
        } catch (e: Exception) {
            Log.w(TAG, "MMS send could not start", e)
            sent(context, stored, false); file.delete()
            "Could not send the picture message: ${e.message}"
        }
    }

    /** After Android's MMS service answers: Sent, or Failed (kept, so you can see it did not go). */
    fun sent(context: Context, message: Uri, ok: Boolean) {
        runCatching {
            context.contentResolver.update(message, ContentValues().apply {
                put(Telephony.Mms.MESSAGE_BOX, if (ok) Telephony.Mms.MESSAGE_BOX_SENT else Telephony.Mms.MESSAGE_BOX_FAILED)
            }, null, null)
        }.onFailure { Log.w(TAG, "Could not update MMS state: ${it.message}") }
    }

    /** A JPEG of the photo, at most `maxBytes`: smaller and lower quality until it fits. */
    private fun shrink(context: Context, photo: Uri, maxBytes: Int): ByteArray {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(photo)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        var side = 1600
        while (true) {
            val sample = generateSequence(1) { it * 2 }.first { maxOf(bounds.outWidth, bounds.outHeight) / (it * 2) < side }
            val bitmap = context.contentResolver.openInputStream(photo)!!.use {
                android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: throw IllegalStateException("Not a picture")
            val scale = minOf(1f, side.toFloat() / maxOf(bitmap.width, bitmap.height))
            val scaled = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true) else bitmap
            for (quality in listOf(85, 70, 55, 40)) {
                val bytes = java.io.ByteArrayOutputStream().also { scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
                if (bytes.size <= maxBytes) return bytes
            }
            if (side <= 320) throw IllegalStateException("Picture too large")
            side = side * 3 / 4
        }
    }

    private fun samePhone(a: String, b: String): Boolean {
        val x = a.filter(Char::isDigit).takeLast(9); val y = b.filter(Char::isDigit).takeLast(9)
        return x.isNotEmpty() && x == y
    }

    // ------------------------------------------------------------------ reading
    /** One stored MMS: who, when, its text and its pictures (part ids, for content://mms/part/<id>). */
    data class Mms(val id: Long, val threadId: Long, val address: String, val date: Long, val inbox: Boolean,
                   val read: Boolean, val text: String, val images: List<Long>)

    /** Newest first. `threadId` limits it to one conversation. */
    fun read(context: Context, threadId: Long? = null, limit: Int = 500): List<Mms> {
        val out = mutableListOf<Mms>()
        val resolver = context.contentResolver
        // inbox, sent, sending, failed
        val selection = "${Telephony.Mms.MESSAGE_BOX} IN (1,2,4,5)" + (threadId?.let { " AND ${Telephony.Mms.THREAD_ID}=$it" } ?: "")
        try {
            resolver.query(Telephony.Mms.CONTENT_URI, arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE,
                Telephony.Mms.MESSAGE_BOX, Telephony.Mms.READ, Telephony.Mms.MESSAGE_TYPE), selection, null, "${Telephony.Mms.DATE} DESC")?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val id = c.getLong(0); val inbox = c.getInt(3) == 1
                    var (body, images) = parts(context, id)
                    if (body.isEmpty() && images.isEmpty()) body = unreadable(context, id, c.getInt(5))
                    val text = when (c.getInt(3)) { 4 -> "Sending… $body".trim(); 5 -> "⚠ Not sent. $body".trim(); else -> body }
                    out += Mms(id, c.getLong(1), address(context, id, inbox), c.getLong(2) * 1000, inbox, c.getInt(4) != 0, text, images)
                }
            }
        } catch (e: Exception) { Log.w(TAG, "Could not read MMS: ${e.message}") }
        return out
    }

    /** A picture message with no text or picture we can show: say what it is instead of an empty bubble. */
    private fun unreadable(context: Context, id: Long, messageType: Int): String {
        val kinds = linkedSetOf<String>()
        context.contentResolver.query(Uri.parse("content://mms/part"), arrayOf(Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.TEXT),
            "${Telephony.Mms.Part.MSG_ID}=?", arrayOf(id.toString()), null)?.use { c ->
            while (c.moveToNext()) {
                val type = c.getString(0).orEmpty()
                when {
                    type.startsWith("text/html") -> c.getString(1)?.replace(Regex("<[^>]*>"), " ")?.replace(Regex("\\s+"), " ")?.trim()
                        ?.takeIf { it.isNotEmpty() }?.let { return it }
                    type.startsWith("video/") -> kinds += "video"
                    type.startsWith("audio/") -> kinds += "audio"
                    type.startsWith("text/x-vcard") || type.startsWith("text/vcard") -> kinds += "contact card"
                    type.startsWith("application/smil") || type.isEmpty() -> {}
                    else -> kinds += "attachment"
                }
            }
        }
        Log.i(TAG, "MMS $id has nothing to show (m_type $messageType, parts: ${kinds.joinToString()})")
        return when {
            kinds.isNotEmpty() -> "📎 Picture message with a ${kinds.joinToString(" and ")} (not shown in SMS Tend)"
            messageType == 130 -> "📎 Picture message waiting to download (turn on mobile data)"
            else -> "📎 Picture message with no content on this phone"
        }
    }

    private fun parts(context: Context, id: Long): Pair<String, List<Long>> {
        val texts = mutableListOf<String>(); val images = mutableListOf<Long>()
        context.contentResolver.query(Uri.parse("content://mms/part"), arrayOf(Telephony.Mms.Part._ID, Telephony.Mms.Part.CONTENT_TYPE,
            Telephony.Mms.Part.TEXT), "${Telephony.Mms.Part.MSG_ID}=?", arrayOf(id.toString()), null)?.use { c ->
            while (c.moveToNext()) {
                val type = c.getString(1).orEmpty()
                when {
                    type.startsWith("text/plain") -> c.getString(2)?.trim()?.takeIf { it.isNotEmpty() }?.let { texts += it }
                    type.startsWith("image/") -> images += c.getLong(0)
                }
            }
        }
        return texts.joinToString("\n") to images
    }

    /** The sender of a received MMS, or the first recipient of a sent one. */
    private fun address(context: Context, id: Long, inbox: Boolean): String {
        context.contentResolver.query(Uri.parse("content://mms/$id/addr"), arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE),
            null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val a = c.getString(0).orEmpty(); val t = c.getInt(1)
                if (a.isNotEmpty() && a != "insert-address-token" && ((inbox && t == FROM) || (!inbox && t == TO))) return a
            }
        }
        return "unknown"
    }

    fun markThreadRead(context: Context, threadId: Long) {
        if (!SmsStore.isDefault(context)) return
        runCatching {
            context.contentResolver.update(Telephony.Mms.CONTENT_URI, ContentValues().apply { put(Telephony.Mms.READ, 1); put(Telephony.Mms.SEEN, 1) },
                "${Telephony.Mms.THREAD_ID}=? AND ${Telephony.Mms.READ}=0", arrayOf(threadId.toString()))
        }
    }
}

/** The carrier's "picture message waiting" push (WAP_PUSH_DELIVER). Only the default SMS app gets it. */
class MmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pdu = intent.getByteArrayExtra("data") ?: return
        val subId = intent.getIntExtra("subscription", intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, -1))
        val done = goAsync()
        Thread { try { MmsStore.download(context, pdu, subId) } finally { done.finish() } }.start()
    }
}

/** Android finished (or failed) downloading an MMS into our cache file. */
class MmsDownloadedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val file = File(MmsFileProvider.dir(context), intent.getStringExtra("file") ?: return)
        val ok = resultCode == android.app.Activity.RESULT_OK && file.length() > 0
        val done = goAsync()
        Thread {
            try {
                val uri = if (ok) MmsStore.stored(context, file, intent.getIntExtra("sub", -1)) else null
                if (uri == null) {
                    Log.w("SmsTend", "MMS download failed: result $resultCode, ${file.length()} bytes")
                    Notifier.mmsFailed(context, intent.getStringExtra("from").orEmpty())
                } else {
                    val id = uri.lastPathSegment?.toLongOrNull() ?: 0
                    MmsStore.read(context, limit = 20).firstOrNull { it.id == id }?.let { Notifier.receivedMms(context, it) }
                    SyncService.apply(context)
                }
            } finally {
                file.delete()
                done.finish()
            }
        }.start()
    }
}

/** Android's MMS service finished sending one of ours. */
class MmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ok = resultCode == android.app.Activity.RESULT_OK
        if (!ok) Log.w("SmsTend", "MMS send failed: result $resultCode")
        intent.getStringExtra("message")?.let { MmsStore.sent(context, Uri.parse(it), ok) }
        intent.getStringExtra("file")?.let { File(MmsFileProvider.dir(context), it).delete() }
    }
}

/** Where Android's MMS service writes a downloaded message: one file per download in the app's cache. */
class MmsFileProvider : ContentProvider() {
    companion object {
        fun authority(context: Context) = context.packageName + ".mmsfiles"
        fun dir(context: Context) = File(context.cacheDir, "mms").apply { mkdirs() }
        fun uri(context: Context, name: String): Uri = Uri.parse("content://${authority(context)}/$name")
    }

    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val name = uri.lastPathSegment ?: throw IllegalArgumentException("No file")
        require(name.matches(Regex("mms-\\d+\\.pdu"))) { "Bad file" }
        val file = File(dir(context!!), name)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode).let {
            if (mode.contains('w')) it or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE else it })
    }
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri) = "application/vnd.wap.mms-message"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
