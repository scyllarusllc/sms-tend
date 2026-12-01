package com.example.smstend

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.util.Log

/** The phone's SMS store. Android lets only the default SMS app write to it, so every write checks [isDefault]. */
object SmsStore {
    private const val TAG = "SmsTend"
    private const val SAME_SMS_MILLIS = 60_000L

    /**
     * Whether SMS Tend holds the SMS role. On Android 10+ the role is the source of truth: getDefaultSmsPackage() reads an
     * older setting that can be out of step with it (seen on Android 16: role held, setting null).
     */
    fun isDefault(context: Context): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            context.getSystemService(android.app.role.RoleManager::class.java)?.isRoleHeld(android.app.role.RoleManager.ROLE_SMS) == true
        } else {
            Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
        }

    /**
     * Stores a received SMS. Only the default SMS app gets SMS_DELIVER and it alone stores the message, so this does not
     * re-check the role: a wrong check here would lose the message for good.
     */
    fun insertReceived(context: Context, address: String, body: String, date: Long, dateSent: Long, subId: Int): Uri? =
        insert(context, Telephony.Sms.Inbox.CONTENT_URI, checkRole = false, values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, date)
            put(Telephony.Sms.DATE_SENT, dateSent)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SEEN, 0)
            put(Telephony.Sms.SUBSCRIPTION_ID, subId)
        })

    /** Stores an SMS this phone sent (or failed to send). The system does this itself for other apps, not for the default one. */
    fun insertSent(context: Context, address: String, body: String, date: Long, failed: Boolean, subId: Int = -1): Uri? =
        insert(context, if (failed) Telephony.Sms.CONTENT_URI else Telephony.Sms.Sent.CONTENT_URI, ContentValues().apply {
            if (subId >= 0) put(Telephony.Sms.SUBSCRIPTION_ID, subId)
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, date)
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SEEN, 1)
            if (failed) put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_FAILED)
        })

    private fun insert(context: Context, uri: Uri, values: ContentValues, checkRole: Boolean = true): Uri? {
        if (checkRole && !isDefault(context)) return null
        return try { context.contentResolver.insert(uri, values) } catch (e: Exception) {
            Log.w(TAG, "Could not store SMS: ${e.message}"); null
        }
    }

    /** Marks every received SMS (and MMS) in a conversation read. */
    fun markThreadRead(context: Context, threadId: Long): Int {
        if (!isDefault(context)) return 0
        MmsStore.markThreadRead(context, threadId)
        val values = ContentValues().apply { put(Telephony.Sms.READ, 1); put(Telephony.Sms.SEEN, 1) }
        return try {
            context.contentResolver.update(Telephony.Sms.Inbox.CONTENT_URI, values,
                "${Telephony.Sms.THREAD_ID}=? AND ${Telephony.Sms.READ}=0", arrayOf(threadId.toString()))
        } catch (e: Exception) { Log.w(TAG, "Could not mark read: ${e.message}"); 0 }
    }

    /** Marks a conversation unread: its newest received SMS, like most messaging apps. */
    fun markThreadUnread(context: Context, threadId: Long): Int {
        if (!isDefault(context)) return 0
        val newest = context.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms._ID),
            "${Telephony.Sms.THREAD_ID}=?", arrayOf(threadId.toString()), "${Telephony.Sms.DATE} DESC")
            ?.use { c -> if (c.moveToFirst()) c.getLong(0) else null } ?: return 0
        return try {
            context.contentResolver.update(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply { put(Telephony.Sms.READ, 0) },
                "${Telephony.Sms._ID}=?", arrayOf(newest.toString()))
        } catch (e: Exception) { Log.w(TAG, "Could not mark unread: ${e.message}"); 0 }
    }

    /** Marks every received SMS read. */
    fun markAllRead(context: Context): Int {
        if (!isDefault(context)) return 0
        val values = ContentValues().apply { put(Telephony.Sms.READ, 1); put(Telephony.Sms.SEEN, 1) }
        return try {
            context.contentResolver.update(Telephony.Sms.Inbox.CONTENT_URI, values, "${Telephony.Sms.READ}=0", null)
        } catch (e: Exception) { Log.w(TAG, "Could not mark all read: ${e.message}"); 0 }
    }

    /** Sets READ on the received SMS that matches a website message (same number and text, within a minute). */
    fun setRead(context: Context, address: String, body: String, timestamp: Long, read: Boolean): Int {
        if (!isDefault(context)) return 0
        val values = ContentValues().apply { put(Telephony.Sms.READ, if (read) 1 else 0); if (read) put(Telephony.Sms.SEEN, 1) }
        return try {
            context.contentResolver.update(Telephony.Sms.Inbox.CONTENT_URI, values,
                "${Telephony.Sms.ADDRESS}=? AND ${Telephony.Sms.BODY}=? AND ${Telephony.Sms.DATE} BETWEEN ? AND ?",
                arrayOf(address, body, (timestamp - SAME_SMS_MILLIS).toString(), (timestamp + SAME_SMS_MILLIS).toString()))
        } catch (e: Exception) { Log.w(TAG, "Could not set read: ${e.message}"); 0 }
    }

    fun threadIdFor(context: Context, address: String): Long = Telephony.Threads.getOrCreateThreadId(context, address)

    /** One row per conversation, newest first (for the phone's own inbox screen). */
    data class Conversation(val threadId: Long, val address: String, val name: String, val last: SmsMessageData, val unread: Int)

    /** With `names = false` it is quick (no address book); call again with names to fill them in. */
    fun conversations(context: Context, names: Boolean = true, limit: Int = 3000): List<Conversation> {
        val byThread = linkedMapOf<Long, MutableList<SmsMessageData>>()
        SmsReader.readAll(context, limit, names = false).forEach { byThread.getOrPut(it.threadId) { mutableListOf() } += it }
        val contacts = ContactNames(context)
        return byThread.map { (thread, list) ->
            val last = list.first()
            val name = if (names) contacts.nameFor(last.address) else contacts.cached(last.address).orEmpty()
            Conversation(thread, last.address, name, last, list.count { it.type == "inbox" && !it.read })
        }
    }

    /** One conversation, oldest first. */
    fun thread(context: Context, threadId: Long): List<SmsMessageData> {
        val sms = SmsReader.readAll(context, 2000, "${Telephony.Sms.THREAD_ID}=?", arrayOf(threadId.toString()))
        val mms = with(SmsReader) { MmsStore.read(context, threadId, 500).map { it.toMessage(context, true) } }
        return (sms + mms).sortedBy { it.timestamp }
    }
}
