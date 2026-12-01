package com.example.smstend

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Buttons on SMS notifications (also used by Android Auto and watches):
 * "Mark as read" marks every received SMS in that conversation read; "Reply" sends the typed or spoken answer and
 * marks the conversation read. Either way the notification goes.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val threadId = intent.getLongExtra(EXTRA_THREAD, -1)
        if (threadId < 0) return
        val reply = if (intent.action == REPLY) android.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_TEXT)?.toString()?.trim() else null
        val address = intent.getStringExtra(EXTRA_ADDRESS).orEmpty()
        if (intent.action != MARK_READ && (intent.action != REPLY || reply.isNullOrEmpty() || address.isEmpty())) return
        val done = goAsync()
        Thread {
            try {
                if (reply != null) SmsSender.send(context.applicationContext, address, reply)
                SmsStore.markThreadRead(context, threadId)
                Notifier.cancel(context, threadId)
            } finally {
                done.finish()
            }
        }.start()
    }

    companion object {
        const val MARK_READ = "com.example.smstend.MARK_READ"
        const val REPLY = "com.example.smstend.REPLY"
        const val EXTRA_ADDRESS = "address"
        const val KEY_TEXT = "text"
        const val EXTRA_THREAD = "thread"
    }
}
