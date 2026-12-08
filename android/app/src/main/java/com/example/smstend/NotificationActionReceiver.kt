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
        val code = if (intent.action == COPY_CODE) intent.getStringExtra(EXTRA_CODE) else null
        if (code != null) {
            context.getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText("Verification code", code))
            android.widget.Toast.makeText(context, "Copied $code", android.widget.Toast.LENGTH_SHORT).show()
        }
        val reply = if (intent.action == REPLY) android.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_TEXT)?.toString()?.trim() else null
        val address = intent.getStringExtra(EXTRA_ADDRESS).orEmpty()
        if (intent.action != MARK_READ && code == null && (intent.action != REPLY || reply.isNullOrEmpty() || address.isEmpty())) return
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
        const val COPY_CODE = "com.example.smstend.COPY_CODE"
        const val EXTRA_CODE = "code"
        const val EXTRA_ADDRESS = "address"
        const val KEY_TEXT = "text"
        const val EXTRA_THREAD = "thread"
    }
}
