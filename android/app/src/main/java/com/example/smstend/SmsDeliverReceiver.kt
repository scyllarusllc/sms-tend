package com.example.smstend

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log

/**
 * Only the default SMS app receives SMS_DELIVER, and it alone must store the message, or it is lost. So this stores
 * it first, then shows a notification, then uploads it to the website (with the same time as the stored copy, so
 * live sync recognises it and does not upload it twice).
 */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (parts.isEmpty()) return
        val subId = intent.getIntExtra("subscription", -1)
        val now = System.currentTimeMillis()
        val names = ContactNames(context)
        val messages = parts.groupBy { it.originatingAddress ?: "unknown" }.map { (address, ps) ->
            val body = ps.joinToString("") { it.messageBody ?: "" }
            SmsStore.insertReceived(context, address, body, now, ps.first().timestampMillis, subId)
            SmsMessageData(address, body, now, "inbox", names.nameFor(address), read = false)
        }
        messages.forEach { Notifier.received(context, it) }

        val pending = goAsync()
        Thread {
            try {
                SyncClient(SyncSettings(context)).upload(messages)
            } catch (e: Exception) {
                Log.w("SmsTend", "Upload of incoming SMS failed (live sync will retry)", e)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/**
 * Picture and group messages (MMS). A default SMS app must accept them, but SMS Tend does not download or show MMS:
 * it says so in a notification, so you can switch back to your usual messaging app to read it.
 */
class MmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Notifier.mmsNotSupported(context)
    }
}
