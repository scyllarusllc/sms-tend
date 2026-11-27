package com.example.smstend

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log

/** Forwards each incoming SMS to the website as soon as it arrives (needs RECEIVE_SMS). */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (SmsStore.isDefault(context)) return   // SmsDeliverReceiver stores and uploads it instead
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (parts.isEmpty()) return

        // A long SMS arrives in several parts: join them per sender.
        val names = ContactNames(context)
        val messages = parts.groupBy { it.originatingAddress ?: "unknown" }.map { (address, ps) ->
            SmsMessageData(
                address = address,
                body = ps.joinToString("") { it.messageBody ?: "" },
                timestamp = ps.first().timestampMillis,
                type = "inbox",
                name = names.nameFor(address),
                read = false,
            )
        }

        val pending = goAsync()
        Thread {
            try {
                SyncClient(SyncSettings(context)).upload(messages)
            } catch (e: Exception) {
                Log.w("SmsTend", "Upload of incoming SMS failed", e)
            } finally {
                pending.finish()
            }
        }.start()
    }
}
