package com.example.smstend

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** Notifications for received SMS. As the default SMS app, SMS Tend is the only app that shows them. */
object Notifier {
    private const val CHANNEL = "messages"
    private const val MMS_ID = 2

    private fun manager(context: Context): NotificationManager? {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return null
        val m = context.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.messages_channel),
            NotificationManager.IMPORTANCE_HIGH))
        return m
    }

    fun received(context: Context, m: SmsMessageData) {
        val manager = manager(context) ?: return
        val threadId = try { SmsStore.threadIdFor(context, m.address) } catch (e: Exception) { 0L }
        val open = PendingIntent.getActivity(context, threadId.toInt(),
            ThreadActivity.intent(context, threadId, m.address), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(notificationId(threadId), Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(m.name.ifEmpty { m.address })
            .setContentText(m.body)
            .setStyle(Notification.BigTextStyle().bigText(m.body))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }

    fun cancel(context: Context, threadId: Long) =
        context.getSystemService(NotificationManager::class.java).cancel(notificationId(threadId))

    fun mmsNotSupported(context: Context) {
        val manager = manager(context) ?: return
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, 2), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(MMS_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(context.getString(R.string.mms_title))
            .setContentText(context.getString(R.string.mms_text))
            .setStyle(Notification.BigTextStyle().bigText(context.getString(R.string.mms_text)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }

    private fun notificationId(threadId: Long) = 1000 + (threadId % 100_000).toInt()
}
