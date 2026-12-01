package com.example.smstend

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.RemoteViews

/**
 * Home-screen widget: the four newest conversations (pinned first), each a tap away, and + for a new message.
 * Private conversations show no preview; blocked ones are left out, as in the app. Updated when messages arrive,
 * when the app's list reloads, and every 30 minutes.
 */
class ConversationsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context)

    companion object {
        private val ROWS = intArrayOf(R.id.row0, R.id.row1, R.id.row2, R.id.row3)

        /** Redraws every placed widget. Reads the SMS store, so call it off the main thread. */
        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ConversationsWidget::class.java))
            if (ids.isEmpty()) return
            val views = RemoteViews(context.packageName, R.layout.widget)
            views.setOnClickPendingIntent(R.id.widget_title, PendingIntent.getActivity(context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE))
            views.setOnClickPendingIntent(R.id.widget_new, PendingIntent.getActivity(context, 2,
                Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_NEW_MESSAGE, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))

            val canRead = SmsStore.isDefault(context) || context.checkSelfPermission(android.Manifest.permission.READ_SMS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val pins = Organize.pins(context)
            val list = if (!canRead) emptyList() else runCatching { SmsStore.conversations(context, names = true, limit = 300) }.getOrDefault(emptyList())
                .filter { !Organize.isBlocked(context, it.address, it.last.body, it.last.type == "sent") }
                .sortedByDescending { Organize.rk(context, it.address) in pins }
                .take(ROWS.size)
            ROWS.forEachIndexed { i, row ->
                val c = list.getOrNull(i)
                if (c == null) { views.setViewVisibility(row, View.GONE); return@forEachIndexed }
                views.setViewVisibility(row, View.VISIBLE)
                views.setTextViewText(row, line(context, c, Organize.rk(context, c.address) in pins))
                views.setOnClickPendingIntent(row, PendingIntent.getActivity(context, 100 + i,
                    ThreadActivity.intent(context, c.threadId, c.address).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            views.setViewVisibility(R.id.widget_empty, if (list.isEmpty()) View.VISIBLE else View.GONE)
            manager.updateAppWidget(ids, views)
        }

        /** "Name  ·  2 new" in bold, then the newest message (or nothing, for a private conversation). */
        private fun line(context: Context, c: SmsStore.Conversation, pinned: Boolean): CharSequence {
            val name = (if (pinned) "📌 " else "") + c.name.ifEmpty { c.address } + if (c.unread > 0) "  ·  ${c.unread} new" else ""
            val preview = if (Organize.isPrivate(context, c.address)) "🔒 Private conversation"
                          else (if (c.last.type == "sent") "You: " else "") + c.last.webBody.replace(Regex("\\s+"), " ")
            return SpannableStringBuilder(name).apply {
                setSpan(StyleSpan(android.graphics.Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append("\n")
                val start = length
                append(preview)
                setSpan(ForegroundColorSpan(if (c.unread > 0) 0xFFE5E7EB.toInt() else 0xFF94A3B8.toInt()), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        /** Off the main thread, from anywhere that changes the conversations. */
        fun refresh(context: Context) { val app = context.applicationContext; Thread { runCatching { update(app) } }.start() }

        /** Asks the launcher to place the widget (Android shows its own confirmation). False when it cannot. */
        fun pin(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            if (!manager.isRequestPinAppWidgetSupported) return false
            return manager.requestPinAppWidget(ComponentName(context, ConversationsWidget::class.java), null, null)
        }
    }
}
