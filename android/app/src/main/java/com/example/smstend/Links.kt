package com.example.smstend

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.UnderlineSpan
import android.view.View
import android.widget.TextView
import android.widget.Toast

/**
 * Links, phone numbers and email addresses in SMS text. Tapping one never acts at once: it shows the full value
 * with its options, because links and numbers in SMS can be scams. The same rule as linkify in the website's common.js: http(s):// links and
 * the scheme-less short links common in SMS ("dwz.cn/TkiHkFNj"); a link stops at spaces and non-ASCII text.
 */
object Links {
    private const val TLDS = "com|cn|net|org|io|co|me|cc|top|xyz|info|app|dev|gov|edu|us|uk|hk|tw|jp|kr|sg|ly|gl|gd|so|vip|shop|site|link|club|tv|ai|im|la|ws|in|de|fr|ca|au|ru|biz|mobi|tk|ml|ga|cf|online|store|tech|fun|wang|ink|ren|xin|tel|pro|asia"
    private val LINK = Regex(
        "(https?://[\\x21-\\x7e]+)|(?<![@A-Za-z0-9_.-])((?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+(?:$TLDS)(?::\\d{2,5})?(?:/[\\x21-\\x7e]*)?)(?![A-Za-z0-9_.-]*[a-z0-9])",
        RegexOption.IGNORE_CASE)

    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@(?:[A-Za-z0-9-]+\\.)+[A-Za-z]{2,}")

    // Only shapes that are clearly phone numbers, so amounts, dates and codes stay text: +international, Chinese
    // mobiles, landlines with area code, 400/800 and 95xxx service lines, and North American 3-3-4.
    private val PHONE = Regex("(?<![A-Za-z0-9.,/_-])(?:\\+\\d[\\d -]{6,16}\\d|1[3-9]\\d{9}|0\\d{2,3}-\\d{7,8}|[48]00-?\\d{3}-?\\d{4}|95\\d{3}|(?:\\+1[ -]?)?(?:\\(\\d{3}\\) ?|\\d{3}-)\\d{3}-\\d{4})(?![A-Za-z0-9_/-]|[.,]\\d| ?元)")

    private class Found(val start: Int, val end: Int, val open: () -> Unit)

    private fun find(activity: Activity, body: String): List<Found> {
        val found = mutableListOf<Found>()
        fun add(start: Int, end: Int, open: () -> Unit) {
            if (found.none { start < it.end && it.start < end }) found += Found(start, end, open)
        }
        for (match in EMAIL.findAll(body)) add(match.range.first, match.range.last + 1) { emailMenu(activity, match.value) }
        for (match in LINK.findAll(body)) {
            var url = match.value
            // Sentence punctuation after a link is not part of it; ")" stays only when it closes a "(" inside.
            while (url.isNotEmpty() && (url.last() in ".,;:!?'\"]}>" || (url.last() == ')' && url.count { it == '(' } < url.count { it == ')' })))
                url = url.dropLast(1)
            if (url.isEmpty()) continue
            val full = if (match.groups[1] != null) url else "http://$url"
            add(match.range.first, match.range.first + url.length) { linkMenu(activity, full) }
        }
        for (match in PHONE.findAll(body)) add(match.range.first, match.range.last + 1) { phoneMenu(activity, match.value) }
        return found
    }

    /** Make the links in [view]'s text tappable. [onLongPress] keeps the message menu working over the text. */
    fun apply(activity: Activity, view: TextView, body: String, color: Int, onLongPress: () -> Unit) {
        val found = find(activity, body)
        if (found.isEmpty()) return
        val text = SpannableString(body)
        var held = false   // a long press must not also count as a tap on the link
        for (item in found) {
            text.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { if (!held) item.open() }
            }, item.start, item.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(UnderlineSpan(), item.start, item.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        view.text = text
        view.setLinkTextColor(color)
        view.movementMethod = LinkMovementMethod.getInstance()
        view.setOnTouchListener { _, event -> if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) held = false; false }
        view.setOnLongClickListener { held = true; onLongPress(); true }
    }

    private fun linkMenu(activity: Activity, url: String) = menu(activity, url,
        "Open link" to { start(activity, Intent(Intent.ACTION_VIEW, Uri.parse(url))) },
        "Copy link" to { copy(activity, url) },
        "Share" to { start(activity, Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "Share link")) })

    private fun phoneMenu(activity: Activity, number: String) = menu(activity, number,
        // ACTION_DIAL only fills the dialer: the user presses call. No phone permission needed.
        "Call" to { start(activity, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))) },
        "Send message" to { start(activity, Intent(activity, ThreadActivity::class.java)
            .setAction(Intent.ACTION_SENDTO).setData(Uri.fromParts("smsto", number.filter { it.isDigit() || it == '+' }, null))) },
        "Add to contacts" to { start(activity, Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
            .putExtra(ContactsContract.Intents.Insert.PHONE, number)) },
        "Copy number" to { copy(activity, number) })

    private fun emailMenu(activity: Activity, email: String) = menu(activity, email,
        "Send email" to { start(activity, Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", email, null))) },
        "Copy address" to { copy(activity, email) })

    private fun menu(activity: Activity, title: String, vararg options: Pair<String, () -> Unit>) {
        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (title.length > 120) title.take(120) + "…" else title)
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
