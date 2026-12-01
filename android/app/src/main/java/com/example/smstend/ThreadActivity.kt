package com.example.smstend

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/**
 * One conversation: a header with back, the bubbles (received left on a card, sent right in mint) and a reply box.
 * Opening it marks it read on the phone; live sync then tells the website. Also opens for sms:/smsto: links.
 */
class ThreadActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var threadId = 0L
    private var address = ""
    private var items = emptyList<SmsMessageData>()
    private lateinit var list: ListView
    private lateinit var title: TextView
    private lateinit var addContact: TextView
    private lateinit var number: TextView
    private lateinit var input: EditText
    private lateinit var send: TextView

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].providerId
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val m = items[position]
            val mine = m.type == "sent"
            val bubble = column().apply {
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = shape(if (mine) MINT else CARD, 20, !mine)
                m.images.forEach { addView(picture(it, m), android.widget.LinearLayout.LayoutParams(dp(220), ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }) }
                if (m.body.isNotEmpty() || m.images.isEmpty())
                    addView(text(m.body, 15f, false, if (mine) ON_MINT else TEXT))
                setOnLongClickListener { messageMenu(m); true }   // Copy, Send to me
                add(text(ago(m.timestamp), 11f, false, if (mine) 0xB304130C.toInt() else MUTED), 4)
            }
            return FrameLayout(this@ThreadActivity).apply {
                setPadding(dp(16), dp(4), dp(16), dp(4))
                addView(bubble, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    if (mine) Gravity.END else Gravity.START).apply { if (mine) leftMargin = dp(56) else rightMargin = dp(56) })
            }
        }
    }

    /** Long-press a message: copy its text, or send it to yourself (My notes on the website, and the "Me" conversation). */
    private fun messageMenu(m: SmsMessageData) {
        val options = arrayOf("Copy text", "Send to me")
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText("SMS", m.body))
                        android.widget.Toast.makeText(this, "Copied", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    1 -> Thread {
                        val photo = m.images.firstOrNull()?.let { android.net.Uri.parse("content://mms/part/$it") }
                        val who = m.name.ifEmpty { m.address }
                        val text = if (m.address == MeNotes.SENDER) m.body else "$who: ${m.body}".trim().trimEnd(':')
                        val result = runCatching { MeNotes.send(this, text, photo) }
                        main.post {
                            android.widget.Toast.makeText(this, result.fold({ "Sent to me" }, { it.message ?: "Could not send it to you" }),
                                android.widget.Toast.LENGTH_LONG).show()
                        }
                    }.start()
                }
            }
            .show()
    }

    // MMS pictures: decoded off the main thread, scaled to about the bubble's width, kept while the screen is open.
    private val pictures = HashMap<Long, android.graphics.Bitmap?>()

    private fun picture(partId: Long, m: SmsMessageData): View {
        val uri = android.net.Uri.parse("content://mms/part/$partId")
        val view = android.widget.ImageView(this).apply {
            adjustViewBounds = true
            scaleType = android.widget.ImageView.ScaleType.FIT_START
            contentDescription = "Picture"
            setOnClickListener {   // full size in the phone's gallery or photo viewer
                runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            }
            setOnLongClickListener { messageMenu(m); true }   // same menu as the text
        }
        if (pictures.containsKey(partId)) { pictures[partId]?.let(view::setImageBitmap); return view }
        pictures[partId] = null
        Thread {
            val bitmap = runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= dp(220)) sample *= 2
                contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) }
            }.getOrNull()
            main.post { pictures[partId] = bitmap; adapter.notifyDataSetChanged() }
        }.start()
        return view
    }

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = load()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val back = text("‹", 30f, false, TEXT).apply {
            gravity = Gravity.CENTER
            contentDescription = "Back"
            background = shape(CARD, 99, true)
            setOnClickListener { finish() }
        }
        title = text("", 20f, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        number = text("", 12f, false, MUTED)
        val names = column().apply { addView(title); addView(number) }
        // A number without a contact: open the system's "new contact" screen with the number filled in. No contacts
        // permission is needed; the contacts app does the saving.
        addContact = button("Add contact", false) { addToContacts() }.apply { visibility = View.GONE }
        val top = row().apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(names, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14) })
            addView(addContact, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginStart = dp(10) })
        }
        list = ListView(this).apply {
            adapter = this@ThreadActivity.adapter
            divider = null
            selector = shape(0, 0)
            transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL
            isStackFromBottom = true
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(8))
        }
        input = input("Write a message", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).apply {
            setSingleLine(false); maxLines = 5
        }
        send = button("Send", true) { sendNow() }
        val composer = row().apply {
            gravity = Gravity.BOTTOM
            setPadding(dp(16), dp(8), dp(16), dp(12))
            addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(send, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(52)).apply { marginStart = dp(10) })
        }
        val root = column().apply {
            setBackgroundColor(BG)
            addView(top)
            addView(View(this@ThreadActivity).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
            addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(composer)
        }
        fitSystemBars(root)
        setContentView(root)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (intent.action == Intent.ACTION_SENDTO || intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_VIEW) {
            address = HeadlessSmsSendService.recipient(intent.data)
            (intent.getStringExtra("sms_body") ?: intent.getStringExtra(Intent.EXTRA_TEXT))?.let { input.setText(it) }
            threadId = 0
        } else {
            address = intent.getStringExtra(EXTRA_ADDRESS).orEmpty()
            threadId = intent.getLongExtra(EXTRA_THREAD, 0)
        }
        if (threadId == 0L && address.isNotEmpty()) threadId = try { SmsStore.threadIdFor(this, address) } catch (e: Exception) { 0 }
        showName()
        load()
    }

    private fun showName() {
        val name = ContactNames(this).nameFor(address)
        title.text = name.ifEmpty { address.ifEmpty { "New message" } }
        number.text = if (name.isNotEmpty()) address else if (SmsStore.isDefault(this)) "SMS" else "SMS · sent with this phone's SIM"
        addContact.visibility = if (name.isEmpty() && address.count(Char::isDigit) >= 3) View.VISIBLE else View.GONE
    }

    private fun addToContacts() {
        val intent = Intent(android.provider.ContactsContract.Intents.Insert.ACTION)
            .setType(android.provider.ContactsContract.RawContacts.CONTENT_TYPE)
            .putExtra(android.provider.ContactsContract.Intents.Insert.PHONE, address)
            .putExtra(android.provider.ContactsContract.Intents.Insert.PHONE_TYPE,
                android.provider.ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            .putExtra("finishActivityOnSaveCompleted", true)   // come back here after saving
        try { startActivity(intent) } catch (e: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(this, "No contacts app found.", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
        contentResolver.registerContentObserver(Telephony.Mms.CONTENT_URI, true, observer)   // picture messages too
        if (address.isNotEmpty() && ContactNames(this).cached(address) == "") { ContactNames.forget(address); showName() }   // back from "Add contact"
        load()
    }

    override fun onPause() {
        contentResolver.unregisterContentObserver(observer)
        super.onPause()
    }

    private fun load() {
        val thread = threadId
        if (thread == 0L) return
        Thread {
            // Reading it here reads it: on the phone (when default) and, through live sync, on the website.
            if (SmsStore.markThreadRead(this, thread) > 0) Notifier.cancel(this, thread)
            val loaded = try { SmsStore.thread(this, thread) } catch (e: Exception) { emptyList() }
            main.post { items = loaded; adapter.notifyDataSetChanged() }
        }.start()
    }

    private fun sendNow() {
        val body = input.text.toString()
        if (body.isBlank() || address.isEmpty()) return
        send.isEnabled = false
        send.alpha = 0.5f
        Thread {
            // "Me" is My notes, not a phone number: post a note (website + this conversation) instead of an SMS.
            val error = if (address == MeNotes.SENDER) runCatching { MeNotes.send(applicationContext, body, null) }.exceptionOrNull()?.let { it.message ?: "Could not send it" }
                        else SmsSender.send(applicationContext, address, body)
            main.post {
                send.isEnabled = true
                send.alpha = 1f
                if (error == null) input.setText("") else Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    companion object {
        private const val EXTRA_THREAD = "threadId"
        private const val EXTRA_ADDRESS = "address"

        fun intent(context: Context, threadId: Long, address: String): Intent =
            Intent(context, ThreadActivity::class.java).putExtra(EXTRA_THREAD, threadId).putExtra(EXTRA_ADDRESS, address)
    }
}
