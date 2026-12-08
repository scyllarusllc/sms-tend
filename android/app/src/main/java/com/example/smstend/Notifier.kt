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
        ConversationsWidget.refresh(context)
        if (Organize.isBlocked(context, m.address, m.body)) return   // blocked on your website: stored, never announced
        val manager = manager(context) ?: return
        val secret = Organize.isPrivate(context, m.address)            // private: who and what stay off the lock screen
        val threadId = try { SmsStore.threadIdFor(context, m.address) } catch (e: Exception) { 0L }
        val open = PendingIntent.getActivity(context, threadId.toInt(),
            ThreadActivity.intent(context, threadId, m.address), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(open)
            .setAutoCancel(true)
        if (secret) {   // private: nothing readable on the lock screen, and no reply from it
            builder.setContentTitle(context.getString(R.string.private_title)).setContentText(context.getString(R.string.private_text))
                .addAction(markReadAction(context, threadId))
        } else {
            // A chat-style notification with Reply and Mark as read: what Android Auto and watches read out and answer.
            val sender = android.app.Person.Builder().setName(m.name.ifEmpty { m.address }).setKey(m.address).build()
            val me = android.app.Person.Builder().setName(context.getString(R.string.you)).build()
            builder.setStyle(Notification.MessagingStyle(me).addMessage(m.body, m.timestamp, sender))
                .setContentTitle(m.name.ifEmpty { m.address }).setContentText(m.body)
            Finds.code(m.body)?.let { builder.addAction(copyCodeAction(context, threadId, it.value)) }   // first: the usual need
            builder.addAction(replyAction(context, threadId, m.address))
                .addAction(markReadAction(context, threadId))
        }
        manager.notify(notificationId(threadId), builder.build())
    }

    /** "Copy 123456" on a verification code's notification. */
    private fun copyCodeAction(context: Context, threadId: Long, code: String): Notification.Action {
        val intent = Intent(context, NotificationActionReceiver::class.java).setAction(NotificationActionReceiver.COPY_CODE)
            .putExtra(NotificationActionReceiver.EXTRA_THREAD, threadId).putExtra(NotificationActionReceiver.EXTRA_CODE, code)
        val pending = PendingIntent.getBroadcast(context, threadId.toInt() + 700_000, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(context, android.R.drawable.ic_menu_save),
            "Copy $code", pending).build()
    }

    /** "Reply" on the notification: type (or, in the car, say) an answer; it is sent with the conversation's SIM. */
    private fun replyAction(context: Context, threadId: Long, address: String): Notification.Action {
        val intent = Intent(context, NotificationActionReceiver::class.java).setAction(NotificationActionReceiver.REPLY)
            .putExtra(NotificationActionReceiver.EXTRA_THREAD, threadId).putExtra(NotificationActionReceiver.EXTRA_ADDRESS, address)
        val pending = PendingIntent.getBroadcast(context, threadId.toInt() + 500_000, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val input = android.app.RemoteInput.Builder(NotificationActionReceiver.KEY_TEXT).setLabel(context.getString(R.string.reply)).build()
        val action = Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(context, android.R.drawable.ic_menu_send),
            context.getString(R.string.reply), pending).addRemoteInput(input).setAllowGeneratedReplies(false)
        if (android.os.Build.VERSION.SDK_INT >= 28) action.setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
        return action.build()
    }

    /** "Mark as read" on the notification: marks the conversation read without opening the app (live sync then
     *  tells the website). Marked as the semantic mark-as-read action, so Android Auto and watches can use it too. */
    private fun markReadAction(context: Context, threadId: Long): Notification.Action {
        val intent = Intent(context, NotificationActionReceiver::class.java).setAction(NotificationActionReceiver.MARK_READ)
            .putExtra(NotificationActionReceiver.EXTRA_THREAD, threadId)
        val pending = PendingIntent.getBroadcast(context, threadId.toInt(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val action = Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(context, android.R.drawable.ic_menu_view),
            context.getString(R.string.mark_read), pending)
        if (android.os.Build.VERSION.SDK_INT >= 28) action.setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
        return action.build()
    }

    fun cancel(context: Context, threadId: Long) =
        context.getSystemService(NotificationManager::class.java).cancel(notificationId(threadId))

    /** A new picture or group message, stored and ready to read. */
    fun receivedMms(context: Context, m: MmsStore.Mms) {
        ConversationsWidget.refresh(context)
        if (Organize.isBlocked(context, m.address, m.text)) return
        val manager = manager(context) ?: return
        val secret = Organize.isPrivate(context, m.address)
        val name = if (secret) context.getString(R.string.private_title) else ContactNames(context).nameFor(m.address).ifEmpty { m.address }
        val text = if (secret) context.getString(R.string.private_text) else
            listOfNotNull(if (m.images.isNotEmpty()) context.getString(R.string.mms_photo, m.images.size) else null,
                          m.text.takeIf { it.isNotEmpty() }).joinToString(" ")
        val open = PendingIntent.getActivity(context, m.threadId.toInt(), ThreadActivity.intent(context, m.threadId, m.address),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(notificationId(m.threadId), Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(name)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(markReadAction(context, m.threadId))
            .build())
    }

    /** The carrier said a picture message was waiting, but it could not be downloaded (no mobile data, carrier error). */
    fun mmsFailed(context: Context, from: String) {
        val manager = manager(context) ?: return
        val who = ContactNames(context).nameFor(from).ifEmpty { from }
        val text = context.getString(R.string.mms_failed_text)
        manager.notify(MMS_ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(context.getString(R.string.mms_failed_title, who))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build())
    }

    private fun notificationId(threadId: Long) = 1000 + (threadId % 100_000).toInt()
}
