package com.example.smstend

import android.content.Context
import android.provider.Telephony

/** Reads existing messages from the SMS content provider (needs READ_SMS). */
object SmsReader {
    /** Newest first. `selection` narrows it, e.g. to one conversation. */
    /** `names = false` skips the address book (names that were looked up before are still filled in). */
    fun readAll(context: Context, limit: Int = 1000, selection: String? = null, args: Array<String>? = null,
                names: Boolean = true): List<SmsMessageData> {
        val result = mutableListOf<SmsMessageData>()
        val contacts = ContactNames(context)
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE,
            Telephony.Sms.READ,
        )
        context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            projection,
            selection,
            args,
            "${Telephony.Sms.DATE} DESC",
        )?.use { c ->
            val iAddr = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val iBody = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val iDate = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val iType = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)
            val iRead = c.getColumnIndexOrThrow(Telephony.Sms.READ)
            val iId = c.getColumnIndexOrThrow(Telephony.Sms._ID)
            val iThread = c.getColumnIndexOrThrow(Telephony.Sms.THREAD_ID)
            while (c.moveToNext() && result.size < limit) {
                // Received and sent only: drafts, the outbox and failed sends are not messages yet.
                val type = when (c.getInt(iType)) {
                    Telephony.Sms.MESSAGE_TYPE_INBOX -> "inbox"
                    Telephony.Sms.MESSAGE_TYPE_SENT -> "sent"
                    else -> continue
                }
                val address = c.getString(iAddr) ?: "unknown"
                result += SmsMessageData(
                    address = address,
                    body = c.getString(iBody) ?: "",
                    timestamp = c.getLong(iDate),
                    type = type,
                    name = if (names) contacts.nameFor(address) else contacts.cached(address).orEmpty(),
                    read = c.getInt(iRead) != 0,
                    providerId = c.getLong(iId),
                    threadId = c.getLong(iThread),
                )
            }
        }
        // Picture and group messages (MMS) join the list everywhere the whole store is read (sync, conversations).
        if (selection == null) {
            val mms = MmsStore.read(context, limit = limit).map { it.toMessage(context, names) }
            return (result + mms).sortedByDescending { it.timestamp }.take(limit)
        }
        return result
    }

    fun MmsStore.Mms.toMessage(context: Context, names: Boolean): SmsMessageData {
        val contacts = ContactNames(context)
        return SmsMessageData(address = address, body = text, timestamp = date, type = if (inbox) "inbox" else "sent",
            name = if (names) contacts.nameFor(address) else contacts.cached(address).orEmpty(), read = read,
            providerId = -id, threadId = threadId, images = images)
    }
}
