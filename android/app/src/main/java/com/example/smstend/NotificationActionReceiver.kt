package com.example.smstend

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Buttons on SMS notifications. "Mark as read": every received SMS in that conversation, then the notification goes. */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MARK_READ) return
        val threadId = intent.getLongExtra(EXTRA_THREAD, -1)
        if (threadId < 0) return
        val done = goAsync()
        Thread {
            try {
                SmsStore.markThreadRead(context, threadId)
                Notifier.cancel(context, threadId)
            } finally {
                done.finish()
            }
        }.start()
    }

    companion object {
        const val MARK_READ = "com.example.smstend.MARK_READ"
        const val EXTRA_THREAD = "thread"
    }
}
