package com.example.smstend

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sends an SMS with this phone's SIM. Used for replies written on the website and for replies typed in the phone's
 * inbox. When every part has gone out (or one failed) it stores the SMS in the phone's SMS store (the default SMS
 * app must do this itself) and, for a website reply, reports the result to the website.
 */
object SmsSender {
    private const val TAG = "SmsTend"
    const val ACTION_SENT = "com.example.smstend.SMS_SENT"
    const val EXTRA_TOKEN = "token"

    private class Pending(var left: Int, var error: String?, val address: String, val body: String, val replyId: Long?, val subId: Int)

    private val pending = mutableMapOf<Int, Pending>()
    private val next = AtomicInteger((System.currentTimeMillis() % 100_000).toInt() * 100)

    /** `replyId` is the website's outbox id, or null for an SMS typed on the phone. `subId` is the SIM (see [Sims]).
     *  Returns an error or null. */
    fun send(context: Context, address: String, body: String, replyId: Long? = null, subId: Int = Sims.forAddress(context, address)): String? {
        val token = next.addAndGet(100)
        return try {
            val sms = Sims.manager(context, subId)
            val parts = sms.divideMessage(body)
            synchronized(pending) { pending[token] = Pending(parts.size, null, address, body, replyId, subId) }
            val intents = ArrayList(parts.indices.map { index ->
                val sent = Intent(ACTION_SENT).setClass(context, SmsSentReceiver::class.java).putExtra(EXTRA_TOKEN, token)
                PendingIntent.getBroadcast(context, token + index, sent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            })
            sms.sendMultipartTextMessage(address, null, parts, intents, null)
            null
        } catch (e: Exception) {
            synchronized(pending) { pending.remove(token) }
            val error = e.message ?: e.javaClass.simpleName
            finish(context, Pending(0, error, address, body, replyId, subId))
            error
        }
    }

    /** Called from [SmsSentReceiver] once per part. */
    fun partDone(context: Context, token: Int, error: String?) {
        val done = synchronized(pending) {
            val p = pending[token] ?: return
            p.error = p.error ?: error
            p.left -= 1
            if (p.left > 0) null else pending.remove(token)
        } ?: return
        finish(context, done)
    }

    private fun finish(context: Context, p: Pending) {
        SmsStore.insertSent(context, p.address, p.body, System.currentTimeMillis(), failed = p.error != null, subId = p.subId)
        ConversationsWidget.refresh(context)
        if (p.replyId != null) {
            try {
                SyncClient(SyncSettings(context)).reportReply(p.replyId, p.error)
            } catch (e: Exception) {
                Log.w(TAG, "Reporting reply ${p.replyId} failed: ${e.message}")
            }
        }
    }

    fun describe(code: Int) = when (code) {
        Activity.RESULT_OK -> null
        SmsManager.RESULT_ERROR_NO_SERVICE -> "No mobile service"
        SmsManager.RESULT_ERROR_RADIO_OFF -> "Mobile radio is off (airplane mode?)"
        SmsManager.RESULT_ERROR_NULL_PDU -> "The phone could not encode the message"
        SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "The carrier refused the message"
        else -> "Sending failed (code $code)"
    }
}

/** Receives the "sent" result of each SMS part. */
class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.getIntExtra(SmsSender.EXTRA_TOKEN, -1)
        val error = SmsSender.describe(resultCode)
        val result = goAsync()
        Thread {   // finishing may report to the website: off the main thread
            try { SmsSender.partDone(context.applicationContext, token, error) } finally { result.finish() }
        }.start()
    }
}
