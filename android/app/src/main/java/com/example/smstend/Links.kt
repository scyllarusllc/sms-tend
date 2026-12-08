package com.example.smstend

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.UnderlineSpan
import android.view.View
import android.widget.TextView
import android.widget.Toast

/**
 * Codes, links, phone numbers, emails, tracking numbers and dates in SMS text (found by Finds). A code is copied
 * on tap; everything else shows its full value and options first, because links and numbers in SMS can be scams.
 */
object Links {
    /** Make what Finds sees in [view]'s text tappable. [onLongPress] keeps the message menu working over the text. */
    fun apply(activity: Activity, view: TextView, body: String, sentAt: Long, color: Int, onLongPress: () -> Unit) {
        val found = Finds.all(body, sentAt)
        if (found.isEmpty()) return
        val text = SpannableString(body)
        var held = false   // a long press must not also count as a tap on the link
        for (item in found) {
            text.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    if (held) return
                    when (item.kind) {
                        Finds.Kind.CODE -> codeMenu(activity, item.value)
                        Finds.Kind.EMAIL -> emailMenu(activity, item.value)
                        Finds.Kind.LINK -> linkMenu(activity, item.value)
                        Finds.Kind.PHONE -> phoneMenu(activity, item.value, item.extension)
                        Finds.Kind.TRACKING -> trackingMenu(activity, item.value)
                        Finds.Kind.DATE -> dateMenu(activity, item, body)
                    }
                }
            }, item.start, item.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(UnderlineSpan(), item.start, item.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        view.text = text
        view.setLinkTextColor(color)
        view.movementMethod = LinkMovementMethod.getInstance()
        view.setOnTouchListener { _, event -> if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) held = false; false }
        view.setOnLongClickListener { held = true; onLongPress(); true }
    }

    /** For list previews and search results: links in blue, not tappable (the whole card opens the conversation). */
    fun tint(body: String): CharSequence {
        val links = Finds.all(body, 0).filter { it.kind == Finds.Kind.LINK }
        if (links.isEmpty()) return body
        return SpannableString(body).apply {
            links.forEach { setSpan(ForegroundColorSpan(0xFF60A5FA.toInt()), it.start, it.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
    }

    private fun linkMenu(activity: Activity, url: String) = menu(activity, Finds.domain(url),
        "$url\n\nLinks in SMS can be scams. Check the address before you sign in or pay.",
        "Open link" to { start(activity, Intent(Intent.ACTION_VIEW, Uri.parse(url))) },
        "Copy link" to { copy(activity, url) },
        "Share" to { start(activity, Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "Share link")) })

    private fun phoneMenu(activity: Activity, number: String, extension: String) = menu(activity,
        if (extension.isEmpty()) number else "$number ext. $extension", "",
        // ACTION_DIAL only fills the dialer: the user presses call. No phone permission needed.
        "Call" to { start(activity, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", if (extension.isEmpty()) number else "$number,,$extension", null))) },
        "Send message" to { start(activity, Intent(activity, ThreadActivity::class.java)
            .setAction(Intent.ACTION_SENDTO).setData(Uri.fromParts("smsto", number.filter { it.isDigit() || it == '+' }, null))) },
        "Add to contacts" to { start(activity, Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
            .putExtra(ContactsContract.Intents.Insert.PHONE, number)) },
        "Copy number" to { copy(activity, number) })

    private fun codeMenu(activity: Activity, code: String) = copy(activity, code)   // one tap: a code is only ever copied

    private fun trackingMenu(activity: Activity, number: String) = menu(activity, number, "",
        "Copy tracking number" to { copy(activity, number) })

    private fun dateMenu(activity: Activity, item: Finds.Item, body: String) = menu(activity, item.value, "",
        "Add to calendar" to {
            val title = Regex("【(.{1,20}?)】").find(body)?.groupValues?.get(1) ?: body.take(40)
            start(activity, Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, title)
                .putExtra(CalendarContract.Events.DESCRIPTION, body)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, item.time)
                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, item.allDay))
        },
        "Copy date" to { copy(activity, item.value) })

    private fun emailMenu(activity: Activity, email: String) = menu(activity, email, "",
        "Send email" to { start(activity, Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", email, null))) },
        "Copy address" to { copy(activity, email) })

    private fun menu(activity: Activity, title: String, note: String, vararg options: Pair<String, () -> Unit>) {
        val head = TextView(activity).apply {
            val shown = if (title.length > 120) title.take(120) + "…" else title
            text = SpannableString(if (note.isEmpty()) shown else "$shown\n$note").apply {
                setSpan(android.text.style.RelativeSizeSpan(1.3f), 0, shown.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            textSize = 14f
            setTextColor(android.graphics.Color.WHITE)
            val pad = (24 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad / 3)
        }
        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
            .setCustomTitle(head)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .show()
    }

    private fun start(activity: Activity, intent: Intent) {
        runCatching { activity.startActivity(intent) }
            .onFailure { Toast.makeText(activity, "No app on this phone can do that", Toast.LENGTH_LONG).show() }
    }

    private fun copy(activity: Activity, value: String) {
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SMS", value))
        Toast.makeText(activity, "Copied", Toast.LENGTH_SHORT).show()
    }
}
