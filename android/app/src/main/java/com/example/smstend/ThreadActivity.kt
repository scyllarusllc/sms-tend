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
    private var unlocked = false
    private var photo: android.net.Uri? = null          // a picture to send with the next message (an MMS)
    private lateinit var attachment: TextView
    private lateinit var simChoice: TextView                // "Send with: SIM 1 ▾", only on a dual-SIM phone   // a private conversation opens only after the phone's screen lock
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
                    addView(text(m.body, 15f, false, if (mine) ON_MINT else TEXT)
                        .also { Links.apply(this@ThreadActivity, it, m.body, m.timestamp, if (mine) 0xFF1D4ED8.toInt() else 0xFF60A5FA.toInt()) { messageMenu(m) } })
                setOnLongClickListener { messageMenu(m); true }   // Copy, Send to me
                add(text(ago(m.timestamp).toString() + (if (Locks.isLocked(this@ThreadActivity, m.providerId)) "  🔒" else ""), 11f, false, if (mine) 0xB304130C.toInt() else MUTED), 4)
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
        val locked = Locks.isLocked(this, m.providerId)
        val options = arrayOf("Copy text", "Send to me", if (locked) "Unlock" else "Lock (keep from being deleted)", "Delete")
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
                    2 -> { Locks.set(this, m.providerId, !locked); adapter.notifyDataSetChanged()
                        Toast.makeText(this, if (locked) "Unlocked" else "Locked: Delete and Delete conversation keep it", Toast.LENGTH_SHORT).show() }
                    3 -> deleteWithUndo(m)
                }
            }
            .show()
    }

    // MMS pictures: decoded off the main thread, scaled to about the bubble's width, kept while the screen is open.
    private val pictures = HashMap<Long, android.graphics.Bitmap?>()

    private val undoBar by lazy { UndoBar(this, 84) }
    private val pendingDelete = mutableSetOf<Long>()   // hidden here until the delete is final or undone

    /** Hide the message, offer Undo for 6 s, then delete it from the phone. Only the default SMS app may delete. */
    private fun deleteWithUndo(m: SmsMessageData) {
        if (Locks.isLocked(this, m.providerId)) { Toast.makeText(this, "This message is locked. Unlock it first.", Toast.LENGTH_LONG).show(); return }
        if (!SmsStore.isDefault(this)) {
            Toast.makeText(this, "Only the default SMS app can delete messages. Make SMS Tend the default on the Phone tab.", Toast.LENGTH_LONG).show()
            return
        }
        pendingDelete += m.providerId
        items = items.filter { it.providerId != m.providerId }; adapter.notifyDataSetChanged()
        undoBar.show("Message deleted", { pendingDelete -= m.providerId; load() }) {
            Thread { SmsStore.deleteMessage(this, m); main.post { pendingDelete -= m.providerId } }.start()
        }
    }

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

    /** Back goes up to the conversation list. Opened from a notification or the widget there is no list under this screen,
     *  so open it instead of leaving the app. */
    private fun goBack() {
        if (isTaskRoot) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    @Deprecated("Back button and gesture")
    override fun onBackPressed() = goBack()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val back = text("‹", 30f, false, TEXT).apply {
            gravity = Gravity.CENTER
            contentDescription = "Back"
            background = shape(CARD, 99, true)
            setOnClickListener { goBack() }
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
        val attach = button("＋", false) { pickPhoto() }.apply { contentDescription = "Add a picture" }
        attachment = text("", 13f, true, MINT).apply {
            visibility = View.GONE
            setPadding(dp(20), dp(8), dp(20), 0)
            setOnClickListener { setPhoto(null) }
        }
        simChoice = text("", 13f, true, MUTED).apply {
            visibility = View.GONE
            setPadding(dp(20), dp(8), dp(20), 0)
            setOnClickListener { chooseSim() }
        }
        val composer = row().apply {
            gravity = Gravity.BOTTOM
            setPadding(dp(16), dp(8), dp(16), dp(12))
            addView(attach, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(8) })
            addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(send, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(52)).apply { marginStart = dp(10) })
        }
        val root = column().apply {
            setBackgroundColor(BG)
            addView(top)
            addView(View(this@ThreadActivity).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
            addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(attachment)
            addView(simChoice)
            addView(composer)
        }
        fitSystemBars(root)
        setContentView(root)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Another conversation in the same screen: nothing of the previous one may carry over (draft, picture,
        // messages, unlock), or a message could go to the wrong person.
        input.setText("")
        setPhoto(null)
        items = emptyList(); adapter.notifyDataSetChanged()
        unlocked = false
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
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
        showSim()
        if (Organize.isPrivate(this, address)) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)   // not in screenshots or Recents
            askUnlock()
        } else unlocked = true
        load()
    }

    /** The phone's own screen lock (PIN, pattern, fingerprint). With no screen lock set there is nothing to ask. */
    private fun askUnlock() {
        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        @Suppress("DEPRECATION")
        val ask = if (keyguard?.isDeviceSecure == true)
            keyguard.createConfirmDeviceCredentialIntent("Private conversation", "Unlock to read it") else null
        if (ask == null) { unlocked = true; return }
        @Suppress("DEPRECATION")
        startActivityForResult(ask, UNLOCK)
    }

    /** The system photo picker (no storage permission needed); older phones get the document picker. */
    private fun pickPhoto() {
        val pick = if (android.os.Build.VERSION.SDK_INT >= 33) Intent(android.provider.MediaStore.ACTION_PICK_IMAGES)
                   else Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
        @Suppress("DEPRECATION")
        try { startActivityForResult(pick, PICK_PHOTO) } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "No photo picker found.", Toast.LENGTH_LONG).show()
        }
    }

    private fun setPhoto(uri: android.net.Uri?) {
        photo = uri
        attachment.text = "\uD83D\uDCF7 Picture attached · tap to remove"
        attachment.visibility = if (uri == null) View.GONE else View.VISIBLE
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_PHOTO) { if (resultCode == RESULT_OK) data?.data?.let { setPhoto(it) }; return }
        if (requestCode != UNLOCK) return
        if (resultCode == RESULT_OK) { unlocked = true; load() } else finish()
    }

    /** On a dual-SIM phone: which SIM this conversation sends with (tap to change; remembered). */
    private fun showSim() {
        val sims = Sims.active(this)
        if (sims.size <= 1 || address.isEmpty() || address == MeNotes.SENDER) { simChoice.visibility = View.GONE; return }
        val current = Sims.forAddress(this, address)
        simChoice.text = "Send with: " + (sims.firstOrNull { it.id == current }?.title ?: "default SIM") + "  ▾"
        simChoice.visibility = View.VISIBLE
    }

    private fun chooseSim() {
        val sims = Sims.active(this)
        val current = Sims.forAddress(this, address)
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Send with")
            .setSingleChoiceItems(sims.map { it.title }.toTypedArray(), sims.indexOfFirst { it.id == current }) { d, i ->
                Sims.choose(this, address, sims[i].id); showSim(); d.dismiss()
            }
            .show()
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
        undoBar.flush()
        contentResolver.unregisterContentObserver(observer)
        super.onPause()
    }

    private fun load() {
        val thread = threadId
        if (thread == 0L || !unlocked) return
        Thread {
            // Reading it here reads it: on the phone (when default) and, through live sync, on the website.
            if (SmsStore.markThreadRead(this, thread) > 0) Notifier.cancel(this, thread)
            val loaded = try { SmsStore.thread(this, thread) } catch (e: Exception) { emptyList() }
            main.post { items = loaded.filter { it.providerId !in pendingDelete }; adapter.notifyDataSetChanged() }
        }.start()
    }

    private fun sendNow() {
        val body = input.text.toString()
        val picture = photo
        if ((body.isBlank() && picture == null) || address.isEmpty()) return
        send.isEnabled = false
        send.alpha = 0.5f
        Thread {
            // "Me" is My notes, not a phone number: post a note (website + this conversation) instead of an SMS.
            val error = when {
                address == MeNotes.SENDER -> runCatching { MeNotes.send(applicationContext, body, picture) }.exceptionOrNull()?.let { it.message ?: "Could not send it" }
                picture != null -> MmsStore.send(applicationContext, address, body, picture)   // a picture message
                else -> SmsSender.send(applicationContext, address, body)
            }
            main.post {
                send.isEnabled = true
                send.alpha = 1f
                if (error == null) { input.setText(""); setPhoto(null); load() } else Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    companion object {
        private const val UNLOCK = 41
        private const val PICK_PHOTO = 42
        private const val EXTRA_THREAD = "threadId"
        private const val EXTRA_ADDRESS = "address"

        fun intent(context: Context, threadId: Long, address: String): Intent =
            Intent(context, ThreadActivity::class.java).putExtra(EXTRA_THREAD, threadId).putExtra(EXTRA_ADDRESS, address)
    }
}
