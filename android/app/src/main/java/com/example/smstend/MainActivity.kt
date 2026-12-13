package com.example.smstend

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.Telephony
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable

/**
 * The app: one screen with a bottom pill navigation (ADB Ease style).
 * - Messages: your conversations on this phone, unread first in weight, search, new message.
 * - Sync: website URL and token, Sync all, live sync and website replies.
 * - Phone: default SMS app, permissions, this phone's name on the website.
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: SyncSettings
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var tabs: LinearLayout
    private lateinit var content: LinearLayout
    private var selected = 0
    private var query = ""
    private var lastOpened = 0L                  // the conversation you opened last: kept a moment in the Unread list
    private val lingering = mutableSetOf<Long>() // read conversations still fading out of the Unread list
    private val onlyUnread get() = getPreferences(MODE_PRIVATE).getBoolean("onlyUnread", false)
    /** Like the website's three views: "senders" (People, the default), "people" (Conversations) or "messages". */
    private val viewMode get() = getPreferences(MODE_PRIVATE).getString("view", "senders") ?: "senders"
    private var recent = emptyList<SmsMessageData>()   // Messages view: every SMS, newest first
    private var modes: LinearLayout? = null
    private var folderBar: LinearLayout? = null
    private var showBlocked = false                       // the Blocked chip: only what your website's rules block
    private var folderFilter: Long
        get() = getPreferences(MODE_PRIVATE).getLong("folder", 0)
        set(value) { getPreferences(MODE_PRIVATE).edit().putLong("folder", value).apply() }
    private var shown = PAGE
    private var conversations = emptyList<SmsStore.Conversation>()
    private var list: LinearLayout? = null
    private var subtitle: TextView? = null
    private var syncStatus: TextView? = null
    private var useToken = false   // Sync tab: paste a token instead of signing in
    private var useOwn = false     // Sync tab: your own server (email and password, QR code, token) instead of smstend.com

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) { if (selected == 0) loadConversations() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // Tablets and foldables: list and conversation side by side; nothing changes on a phone.
        runCatching { androidx.window.embedding.RuleController.getInstance(this)
            .setRules(androidx.window.embedding.RuleController.parseRules(this, R.xml.split_rules)) }
        settings = SyncSettings(this)
        selected = state?.getInt("tab") ?: intent.getIntExtra(EXTRA_TAB, 0)
        root = column().apply { setBackgroundColor(BG) }
        scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        tabs = row().apply { setPadding(dp(4), dp(4), dp(4), dp(4)); background = shape(0xFF323232.toInt(), 99) }
        root.addView(tabs, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { gravity = Gravity.CENTER; setMargins(dp(16), dp(8), dp(16), dp(12)) })
        fitSystemBars(root)
        setContentView(root)
        showPage()
        if (state == null) handleConnectLink(intent)
        if (state == null && intent.getBooleanExtra(EXTRA_NEW_MESSAGE, false)) main.post { pickContact() }
        // Google Play: SMS permissions only once SMS Tend is the default SMS app (the role brings them with it).
        if (SmsStore.isDefault(this)) askMissing()
        ReadSyncJob.schedule(this)
        SyncService.apply(this)
    }

    /** Back steps out one level at a time: another tab -> Messages; a search, folder or Blocked filter -> the full list; then leave. */
    @Deprecated("Back button and gesture")
    override fun onBackPressed() {
        when {
            selected != 0 -> { selected = 0; showPage() }
            query.isNotEmpty() || showBlocked || folderFilter != 0L -> { query = ""; showBlocked = false; folderFilter = 0L; shown = PAGE; showPage() }
            else -> super.onBackPressed()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleConnectLink(intent)
        if (intent.hasExtra(EXTRA_TAB)) { selected = intent.getIntExtra(EXTRA_TAB, 0); showPage() }
        if (intent.getBooleanExtra(EXTRA_NEW_MESSAGE, false)) { if (selected != 0) { selected = 0; showPage() }; pickContact() }
    }

    /** smstend://connect?url=...&token=... : the QR code on the website's Settings page. Asks before saving anything. */
    private fun handleConnectLink(link: Intent) {
        val data = link.data ?: return
        if (data.scheme != "smstend" || data.host != "connect") return
        link.data = null   // handle each scan once, not again after a rotation
        val url = data.getQueryParameter("url")?.trim()?.trimEnd('/').orEmpty()
        val token = data.getQueryParameter("token")?.trim().orEmpty()
        val allowed = url.startsWith("https://") || (BuildConfig.DEBUG && url.startsWith("http://"))
        if (!allowed || token.isEmpty() || url.length > 300 || token.length > 300) {
            android.widget.Toast.makeText(this, "This QR code is not a valid SMS Tend connection (it needs an https:// website).", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Connect to this website?")
            .setMessage("$url\n\nThis phone will upload its messages there.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Connect") { _, _ ->
                settings.serverUrl = url; settings.token = token
                selected = 1; showPage(); SyncService.apply(this)
                syncStatus?.text = "Connected. Tap Sync all SMS to upload your messages."
            }
            .show()
    }

    /** The + on Messages: a menu with Scan QR code (connect to your website) and New message. */
    private fun addMenu(anchor: View) {
        android.widget.PopupMenu(this, anchor, Gravity.END).apply {
            menu.add(0, 1, 0, "Scan QR code")
            menu.add(0, 2, 1, "New message")
            setOnMenuItemClickListener { item ->
                when (item.itemId) { 1 -> scanConnectCode(); 2 -> pickContact() }
                true
            }
            show()
        }
    }

    /** Scan the QR code on the website's Settings page. Google's code scanner needs no camera
     *  permission (Google Play services shows the camera and hands back only the code). */
    private fun scanConnectCode() {
        val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build()
        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { code ->
                val link = Uri.parse(code.rawValue.orEmpty())
                if (link.scheme == "smstend" && link.host == "connect") handleConnectLink(Intent(Intent.ACTION_VIEW, link))
                else android.widget.Toast.makeText(this, "That is not an SMS Tend QR code. Open Settings on your SMS Tend website and scan the code there.", android.widget.Toast.LENGTH_LONG).show()
            }
            .addOnFailureListener { e ->
                android.util.Log.w("SmsTend", "QR scan failed", e)
                android.widget.Toast.makeText(this, "Could not open the scanner. Your phone's camera app can scan the code too.", android.widget.Toast.LENGTH_LONG).show()
            }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt("tab", selected) }

    override fun onResume() {
        super.onResume()
        contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
        contentResolver.registerContentObserver(Telephony.Mms.CONTENT_URI, true, observer)   // picture messages too
        when {
            selected == 0 && list != null -> loadConversations()   // keep the scroll position
            selected != 1 -> showPage()                            // Sync keeps what you are typing
        }
        rcsNotice()
        val wasPro = Pro.isActive(this)
        Pro.listener = { main.post { showPage(); autoSync() } }   // a purchase finishing while this screen is open
        Pro.refresh(this) { active -> main.post { if (active != wasPro) showPage(); autoSync() } }
        autoSync()
        Thread {   // pins, folders and block rules from your website; old codes, if you asked for that
            runCatching { Organize.pull(this) }
            runCatching { Organize.cleanOldCodes(this) }
            main.post { if (selected == 0 && list != null) renderConversations() }
        }.start()
    }

    /** Signed in but everything not uploaded yet (a new sign-in, or Pro just started on smstend.com): do it now,
     *  without the Sync all SMS button. */
    private fun autoSync() {
        if (!FullSync.due(this)) return
        syncStatus?.text = "Syncing all SMS…"
        Thread {
            val text = FullSync.run(this)
            main.post { syncStatus?.text = text }
        }.start()
    }

    override fun onDestroy() {
        if (Pro.listener != null) Pro.listener = null
        super.onDestroy()
    }

    override fun onPause() {
        undoBar.flush()
        contentResolver.unregisterContentObserver(observer)
        super.onPause()
    }

    // ------------------------------------------------------------------ navigation
    private fun showPage() {
        list = null; subtitle = null; syncStatus = null
        scroll.removeAllViews()
        content = column().apply { isFocusableInTouchMode = true; setPadding(dp(20), dp(22), dp(20), dp(24)) }
        scroll.addView(content)
        tabs.removeAllViews()
        listOf("Messages", "Sync", "Phone").forEachIndexed { i, name ->
            tabs.addView(text(name, 13f, true, if (i == selected) TEXT else 0xFFC9C9C9.toInt()).apply {
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(14), dp(18), dp(14))
                minHeight = dp(48)
                if (i == selected) background = shape(0xFF191919.toInt(), 99)
                setOnClickListener {
                    if (selected == i) return@setOnClickListener   // the active tab does nothing
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    selected = i
                    showPage()
                    scroll.scrollTo(0, 0)
                }
            })
        }
        when (selected) { 0 -> messagesPage(); 1 -> syncPage(); else -> phonePage() }
    }

    // ------------------------------------------------------------------ Messages
    private fun messagesPage() {
        subtitle = header(content, "Messages", "Read and reply on this phone.", "More: scan QR code, new message") { addMenu(it) }
        if (!SmsStore.isDefault(this)) {   // SMS Tend reads and sends SMS only as the default SMS app
            val c = card(content)
            c.addView(text("Make SMS Tend your SMS app", 18f, true))
            c.add(text("SMS Tend works as your default SMS app: it receives, stores and sends your messages and keeps your website in step. " +
                "You can switch back to your previous app at any time on the Phone tab.", 14f, false, MUTED), 8)
            c.add(button("Make default SMS app", true) { DefaultSmsApp.request(this) }, 14)
            return
        }
        if (!hasSmsPermissions()) {
            val c = card(content)
            c.addView(text("Allow SMS access", 18f, true))
            c.add(text("Android did not give SMS Tend the SMS permissions that come with being the default SMS app.", 14f, false, MUTED), 8)
            c.add(button("Allow", true) { askMissing() }, 14)
            return
        }
        if (AutoReply.enabled(this)) content.add(text("Auto-reply is on · tap to change", 13f, true, MINT).apply {
            setPadding(dp(4), dp(6), dp(4), dp(2))
            setOnClickListener { selected = 2; showPage() }
        }, 12)
        val search = input("Search, or type a name or number", query, InputType.TYPE_CLASS_TEXT)
        content.add(search, 20)
        // One segmented control for the three views, then the read filters; new messages start from the + button.
        modes = row().also {
            it.setPadding(dp(4), dp(4), dp(4), dp(4))
            it.background = shape(FIELD, 16, true)
            content.add(it, 16)
        }
        filters = row().also { it.gravity = Gravity.CENTER_VERTICAL; content.add(it, 12) }
        folderBar = row().also { bar ->   // folders and Blocked; scrolls sideways when there are many
            content.add(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(bar) }, 10)
        }
        list = column().also { content.add(it, 6) }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { query = s.toString(); shown = PAGE; renderConversations() }
            override fun afterTextChanged(s: Editable?) {}
        })
        renderConversations()
        loadConversations()
    }

    private var loading = false
    private var again = false
    private var listLoaded = false

    /** One load at a time; changes during a load cause one more. Shows the list at once, then again with names. */
    private fun loadConversations() {
        if (!hasSmsPermissions()) return
        if (loading) { again = true; return }
        loading = true
        Thread {
            try {
                if (viewMode == "messages") {
                    // Show the messages at once without names (an address-book lookup per number is what took seconds),
                    // then again with the names.
                    val quickAll = SmsReader.readAll(this, limit = 500, names = false)
                    main.post { recent = quickAll; renderConversations() }
                    if (quickAll.any { it.name.isEmpty() }) {
                        val named = SmsReader.readAll(this, limit = 500)
                        main.post { recent = named; renderConversations() }
                    }
                }
                val quick = SmsStore.conversations(this, names = false)
                main.post { conversations = quick.filter { it.threadId !in pendingThreads }; listLoaded = true; renderConversations() }
                if (quick.any { it.name.isEmpty() }) {
                    val named = SmsStore.conversations(this, names = true)
                    main.post { conversations = named.filter { it.threadId !in pendingThreads }; renderConversations() }
                }
                ConversationsWidget.update(this)   // the home-screen widget shows the same
            } catch (e: Exception) {
                android.util.Log.w("SmsTend", "Could not read conversations", e)
            }
            main.post { loading = false; if (again) { again = false; loadConversations() } }
        }.start()
    }

    private var filters: LinearLayout? = null

    /** "All" and "Unread" chips (Unread is remembered), plus "Mark all read" while anything is unread. */
    private fun renderFilters(unread: Int) {
        val bar = filters ?: return
        bar.removeAllViews()
        // Lighter than the view switch above: a mint outline marks the active filter.
        fun chip(label: String, on: Boolean, action: () -> Unit) = text(label, 13f, true, if (on) MINT else MUTED).apply {
            gravity = Gravity.CENTER
            minHeight = dp(36)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = RippleDrawable(ColorStateList.valueOf(0x3034D399), shape(if (on) 0x2234D399 else FIELD, 99, !on), null)
            isSelected = on
            setOnClickListener { if (!on) { it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); action() } }
        }
        fun setUnread(on: Boolean) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("onlyUnread", on).apply()
            lingering.clear(); lastOpened = 0; shown = PAGE
            renderConversations()
        }
        val wrap = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        bar.addView(chip("All", !onlyUnread) { setUnread(false) }, wrap)
        bar.addView(chip(if (unread > 0) "Unread  $unread" else "Unread", onlyUnread) { setUnread(true) },
            LinearLayout.LayoutParams(wrap).apply { marginStart = dp(8) })
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        if (unread > 0) bar.addView(text("Mark all read", 13f, true, MINT).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(8), 0, dp(4), 0)
            setOnClickListener { confirmMarkAllRead(unread) }
        }, wrap)
    }

    private fun confirmMarkAllRead(unread: Int) {
        if (!SmsStore.isDefault(this)) { notDefault(); return }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Mark all as read?")
            .setMessage("$unread unread messages on this phone. Live sync marks them read on the website too.")
            .setPositiveButton("Mark read") { _, _ ->
                if (onlyUnread) conversations.filter { it.unread > 0 }.forEach { lingering += it.threadId }
                Thread { SmsStore.markAllRead(this) }.start()   // the change reloads the list
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun notDefault() = android.widget.Toast.makeText(this,
        "Only the default SMS app can change read state. Make SMS Tend the default on the Phone tab.", android.widget.Toast.LENGTH_LONG).show()

    private fun renderConversations() {
        val box = list ?: return
        val unread = conversations.sumOf { it.unread }
        subtitle?.text = if (conversations.isEmpty()) "Read and reply on this phone." else
            (if (unread > 0) "$unread unread · " else "All read · ") + "${conversations.size} conversations"
        renderFilters(unread)
        renderModes()
        box.removeAllViews()
        val q = query.trim().lowercase()
        // With Unread on: conversations with unread, plus ones you just read, which fade out (see fadeOut).
        if (onlyUnread && lastOpened != 0L) { lingering += lastOpened; lastOpened = 0 }
        renderFolders()
        // Blocked (rules from your website) stay out unless the Blocked chip is on; a folder keeps its own; pinned first.
        val pins = Organize.pins(this)
        val folder = Organize.folders(this).firstOrNull { it.id == folderFilter }
        val organized = conversations
            .filter { Organize.isBlocked(this, it.address, it.last.body, it.last.type == "sent") == showBlocked }
            .filter { folder == null || Organize.rk(this, it.address) in folder.keys }
            .sortedByDescending { Organize.rk(this, it.address) in pins }
        val pool = if (!onlyUnread) organized else organized.filter { it.unread > 0 || it.threadId in lingering }
        val matches = if (q.isEmpty()) pool else pool.filter {
            it.name.lowercase().contains(q) || it.address.lowercase().contains(q) ||
                it.address.filter(Char::isDigit).contains(q.filter(Char::isDigit).ifEmpty { "\u0000" }) ||
                (!Organize.isPrivate(this, it.address) && it.last.body.lowercase().contains(q))   // private text is not searched
        }
        val number = query.trim()
        if (number.count(Char::isDigit) >= 3 && number.all { it.isDigit() || it in "+ ()-." }) {
            box.add(button("New message to $number  ›", true) { startActivity(ThreadActivity.intent(this, 0, number)) }, 12)
        } else if (number.length >= 2) {
            // Typing a name: the phone's contacts that match, to start a new message (needs the contacts permission).
            contactMatches(number).forEach { (name, phone) ->
                box.add(button("$name · $phone  ›", false) { startActivity(ThreadActivity.intent(this, 0, phone)) }, 10)
            }
        }
        if (viewMode == "messages") { renderMessages(box, q); return }
        if (viewMode == "senders") {
            val groups = senders(matches)
            groups.take(shown).forEach { g -> box.add(if (g.size == 1 && (g[0].name.isNotEmpty() || signatureOf(g[0].last.body).isEmpty())) conversationCard(g[0]).also { if (g[0].threadId in lingering && g[0].unread == 0) fadeOut(it, g[0].threadId) } else senderCard(g), 10) }
            if (groups.size > shown) box.add(button("Show more (${groups.size - shown})", false) { shown += PAGE; renderConversations() }, 12)
        } else {
            matches.take(shown).forEach { c ->
                val card = conversationCard(c)
                box.add(card, 10)
                if (c.threadId in lingering && c.unread == 0) fadeOut(card, c.threadId)
            }
            if (matches.size > shown) box.add(button("Show more (${matches.size - shown})", false) { shown += PAGE; renderConversations() }, 12)
        }
        if (matches.isEmpty()) box.add(text(when {
            q.isNotEmpty() -> "No matching conversations. Type a number to start a new message."
            showBlocked -> "Nothing blocked."
            folder != null -> "Nothing in ${folder.name} yet. Long-press a conversation to add it."
            onlyUnread -> "Nothing unread."
            !listLoaded -> "Loading…"   // not "No messages yet" while the first read is still running
            else -> "No messages yet."
        }, 14f, false, MUTED), 16)
    }

    /** People / Conversations / Messages, like the website. Remembered. */
    private fun renderModes() {
        val bar = modes ?: return
        bar.removeAllViews()
        val mode = viewMode
        listOf("senders" to "People", "people" to "Conversations", "messages" to "Messages").forEachIndexed { i, (key, label) ->
            val on = key == mode
            bar.addView(text(label, 13f, true, if (on) ON_MINT else MUTED).apply {
                gravity = Gravity.CENTER
                minHeight = dp(40)
                maxLines = 1
                // Shrinks to fit a narrow pane (tablet split, small phones) instead of cutting the word.
                setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setPadding(dp(6), dp(8), dp(6), dp(8))
                background = RippleDrawable(ColorStateList.valueOf(0x3034D399), if (on) shape(MINT, 12, false) else null, shape(CARD, 12, false))
                isSelected = on
                contentDescription = "Show $label"
                setOnClickListener {
                    if (on) return@setOnClickListener
                    it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    getPreferences(MODE_PRIVATE).edit().putString("view", key).apply()
                    shown = PAGE
                    renderConversations()
                    if (key == "messages") loadConversations()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = dp(4) })
        }
    }

    /** People: numbers with the same contact name, or the same 【signature】 / [Signature], are one sender (as on the website). */
    private fun senders(list: List<SmsStore.Conversation>): List<List<SmsStore.Conversation>> =
        list.groupBy { c ->
            when {
                c.name.isNotEmpty() -> "name:" + c.name.lowercase().split(Regex("\\s+")).joinToString(" ")
                signatureOf(c.last.body).isNotEmpty() && c.last.type != "sent" -> "sign:" + signatureOf(c.last.body).lowercase()
                else -> "key:" + c.threadId
            }
        }.values.toList()   // groupBy keeps the order of the first (newest) conversation of each sender

    private val signatures = listOf(Regex("^\\s*【([^【】\\n]{1,20})】"), Regex("【([^【】\\n]{1,20})】\\s*$"), Regex("^\\s*\\[([^\\[\\]\\n]{2,30})]"))
    private fun signatureOf(body: String) = signatures.firstNotNullOfOrNull { it.find(body)?.groupValues?.get(1)?.trim() } ?: ""

    private fun senderCard(g: List<SmsStore.Conversation>): View {
        val first = g[0]
        val name = first.name.ifEmpty { signatureOf(first.last.body) }
        val unread = g.sumOf { it.unread }
        return column().apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = RippleDrawable(ColorStateList.valueOf(0x3034D399), shape(CARD, 20, true), null)
            isFocusable = true
            val top = row()
            top.addView(text(name, 16f, unread > 0, TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (unread > 0) top.addView(pill(unread.toString(), true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            pinMark(top, g)
            top.addView(text(ago(first.last.timestamp), 12f, false, MUTED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            addView(top)
            add(text(if (g.size == 1) first.address else "${g.size} numbers", 12f, false, MUTED), 2)
            add(text(preview(first), 13f, false, if (unread > 0) TEXT else MUTED)
                .apply { text = Links.tint(preview(first).toString()); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, 4)
            setOnLongClickListener { it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); organizeMenu(name, g); true }
            contentDescription = "$name, ${g.size} numbers" + if (unread > 0) ", $unread unread" else ""
            setOnClickListener {   // one sender, several numbers: choose which conversation to open
                if (g.size == 1) { lastOpened = first.threadId; startActivity(ThreadActivity.intent(this@MainActivity, first.threadId, first.address)); return@setOnClickListener }
                android.app.AlertDialog.Builder(this@MainActivity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle(name)
                    .setItems(g.map { c -> c.address + (if (c.unread > 0) "  ·  ${c.unread} unread" else "") + "\n" + c.last.webBody.take(60) }.toTypedArray()) { _, i ->
                        lastOpened = g[i].threadId
                        startActivity(ThreadActivity.intent(this@MainActivity, g[i].threadId, g[i].address))
                    }
                    .show()
            }
        }
    }

    /** Messages: every SMS, newest first; tap one to open its conversation. */
    private fun renderMessages(box: LinearLayout, q: String) {
        val visible = recent.filter { !Organize.isPrivate(this, it.address) && Organize.isBlocked(this, it.address, it.body, it.type == "sent") == showBlocked }
        val pool = if (onlyUnread) visible.filter { !it.read } else visible
        val matches = if (q.isEmpty()) pool else pool.filter { it.body.lowercase().contains(q) || it.address.lowercase().contains(q) || it.name.lowercase().contains(q) }
        matches.take(shown).forEach { m ->
            box.add(column().apply {
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = RippleDrawable(ColorStateList.valueOf(0x3034D399), shape(CARD, 20, true), null)
                val top = row()
                top.addView(text((if (m.type == "sent") "To " else "") + m.name.ifEmpty { m.address }, 14f, !m.read, TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                top.addView(text(ago(m.timestamp), 12f, false, MUTED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
                addView(top)
                add(text(m.webBody, 14f, false, if (m.read) MUTED else TEXT).apply { text = Links.tint(m.webBody); maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END }, 4)
                setOnClickListener { startActivity(ThreadActivity.intent(this@MainActivity, m.threadId, m.address)) }
            }, 10)
        }
        if (matches.size > shown) box.add(button("Show more (${matches.size - shown})", false) { shown += PAGE; renderConversations() }, 12)
        if (matches.isEmpty()) box.add(text(if (recent.isEmpty()) "Loading…" else if (q.isNotEmpty()) "No matching messages." else "Nothing here.", 14f, false, MUTED), 16)
    }

    /** Like Inbox Tend: a read conversation stays a second, fades, then its card closes. */
    private fun fadeOut(card: View, threadId: Long) {
        card.postDelayed({
            if (!card.isAttachedToWindow || !onlyUnread) return@postDelayed
            card.animate().alpha(0f).setDuration(400).withEndAction {
                val start = card.height
                android.animation.ValueAnimator.ofInt(start, 0).apply {
                    duration = 300
                    addUpdateListener { a ->
                        card.layoutParams = (card.layoutParams as LinearLayout.LayoutParams).apply {
                            height = a.animatedValue as Int
                            topMargin = (dp(10) * a.animatedFraction.let { 1 - it }).toInt()
                        }
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            lingering -= threadId
                            (card.parent as? LinearLayout)?.removeView(card)
                            subtitle?.let { renderFilters(conversations.sumOf { it.unread }) }
                        }
                    })
                    start()
                }
            }.start()
        }, 1000)
    }

    private fun conversationCard(c: SmsStore.Conversation): View {
        val unread = c.unread > 0
        return column().apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = RippleDrawable(ColorStateList.valueOf(0x3034D399), shape(CARD, 20, true), null)
            isFocusable = true
            val top = row()
            top.addView(text(c.name.ifEmpty { c.address }, 16f, unread, TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (unread) top.addView(pill(c.unread.toString(), true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            pinMark(top, listOf(c))
            top.addView(text(ago(c.last.timestamp), 12f, false, MUTED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            addView(top)
            if (c.name.isNotEmpty() && c.name.filter(Char::isDigit) != c.address.filter(Char::isDigit)) add(text(c.address, 12f, false, MUTED), 2)
            add(text(preview(c), 13f, false, if (unread) TEXT else MUTED)
                .apply { text = Links.tint(preview(c).toString()); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, 4)
            contentDescription = (c.name.ifEmpty { c.address }) + if (unread) ", ${c.unread} unread" else ""
            setOnClickListener {
                lastOpened = c.threadId
                startActivity(ThreadActivity.intent(this@MainActivity, c.threadId, c.address))
            }
            setOnLongClickListener {   // read / unread, pin, folders, private: without opening it
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                organizeMenu(c.name.ifEmpty { c.address }, listOf(c))
                true
            }
        }
    }

    /** The last message, or nothing for a private conversation. */
    private fun preview(c: SmsStore.Conversation) =
        if (Organize.isPrivate(this, c.address)) "\uD83D\uDD12 Private conversation"
        else (if (c.last.type == "sent") "You: " else "") + c.last.webBody.replace(Regex("\\s+"), " ")

    private fun pinMark(top: LinearLayout, g: List<SmsStore.Conversation>) {
        val pins = Organize.pins(this)
        if (g.none { Organize.rk(this, it.address) in pins }) return
        top.addView(text("\uD83D\uDCCC", 12f, false, MUTED).apply { contentDescription = "Pinned" },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
    }

    /** Runs a change to pins or folders off the main thread (it may go through your website), then redraws. */
    private fun organize(change: () -> Unit) {
        Thread {
            val error = runCatching(change).exceptionOrNull()
            main.post {
                if (error != null) android.widget.Toast.makeText(this, "Could not save: ${error.message?.take(120)}", android.widget.Toast.LENGTH_LONG).show()
                renderConversations()
            }
        }.start()
    }

    /** Long-press on a conversation or sender: read state, pin, folders, private. */
    private fun organizeMenu(title: String, g: List<SmsStore.Conversation>) {
        val addresses = g.map { it.address }
        val unread = g.sumOf { it.unread } > 0
        val pinned = g.any { Organize.rk(this, it.address) in Organize.pins(this) }
        val private = g.any { Organize.isPrivate(this, it.address) }
        val items = listOf<Pair<String, () -> Unit>>(
            (if (unread) "Mark as read" else "Mark as unread") to {
                if (!SmsStore.isDefault(this)) notDefault() else {
                    if (unread && onlyUnread) g.forEach { lingering += it.threadId }
                    Thread { g.forEach { c -> if (unread) SmsStore.markThreadRead(this, c.threadId) else SmsStore.markThreadUnread(this, c.threadId) } }.start()
                }
            },
            (if (pinned) "Unpin" else "Pin to top") to { organize { Organize.setPinned(this, addresses, !pinned) } },
            "Folders…" to { folderDialog(title, addresses) },
            "Delete conversation" to { confirmDelete(title, g) },
            (if (private) "Remove from private" else "Make private") to {
                Organize.setPrivate(this, addresses, !private)
                if (!private) android.widget.Toast.makeText(this, "Private: no preview here or in notifications, and your screen lock to open it.", android.widget.Toast.LENGTH_LONG).show()
                renderConversations()
            },
        )
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    /** Recently deleted: tap a text to put it back or remove it for good; "Empty" removes them all. */
    private fun trashDialog() {
        val items = Trash.all(this)
        if (items.isEmpty()) { showPage(); return }
        val shown = items.take(100)
        val labels = shown.map { e -> "${e.address}  ·  ${android.text.format.DateFormat.format("MMM d, HH:mm", e.timestamp)}\n${e.body.take(70)}" }.toTypedArray()
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Recently deleted (${items.size})")
            .setItems(labels) { _, i ->
                val e = shown[i]
                android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle(e.address).setMessage(e.body.take(400))
                    .setPositiveButton("Restore") { _, _ ->
                        if (!SmsStore.isDefault(this)) notDefault()
                        else Thread {
                            val ok = SmsStore.restore(this, e)
                            if (ok) Trash.remove(this, listOf(e))
                            main.post { android.widget.Toast.makeText(this, if (ok) "Restored" else "Could not restore it", android.widget.Toast.LENGTH_SHORT).show(); showPage(); loadConversations() }
                        }.start()
                    }
                    .setNegativeButton("Delete for good") { _, _ -> Thread { Trash.remove(this, listOf(e)); main.post { showPage() } }.start() }
                    .setNeutralButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton("Empty") { _, _ ->
                android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Empty recently deleted?")
                    .setMessage(if (items.size == 1) "This text is removed for good. It cannot be restored." else "${items.size} texts are removed for good. They cannot be restored.")
                    .setPositiveButton("Empty") { _, _ -> Thread { Trash.empty(this); main.post { showPage() } }.start() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setPositiveButton("Close", null)
            .show()
    }

    /** Once: SMS Tend is SMS and MMS only. Friends on RCS can seem to "send nothing" until RCS is off in the other app. */
    private fun rcsNotice() {
        val p = getSharedPreferences("ui", MODE_PRIVATE)
        if (p.getBoolean("rcsNoticeSeen", false)) return
        p.edit().putBoolean("rcsNoticeSeen", true).apply()
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("SMS and MMS only")
            .setMessage("SMS Tend sends and receives SMS and picture messages. It does not support RCS (chat features), because Android does not let other apps use it.\n\n" +
                "If some messages do not arrive, open your phone's other messages app, go to its settings and turn off RCS or Chat features.")
            .setPositiveButton("Got it", null)
            .show()
    }

    private val undoBar by lazy { UndoBar(this, 88) }
    private val pendingThreads = mutableSetOf<Long>()   // hidden until the delete is final or undone

    /** Says what goes, then hides the conversation and offers Undo for 6 s before it is deleted from this phone. */
    private fun confirmDelete(title: String, g: List<SmsStore.Conversation>) {
        if (!SmsStore.isDefault(this)) { android.widget.Toast.makeText(this,
            "Only the default SMS app can delete. Make SMS Tend the default on the Phone tab.", android.widget.Toast.LENGTH_LONG).show(); return }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Delete the conversation with $title?")
            .setMessage("Its messages are deleted from this phone, except any you locked. Undo for a few seconds, or restore the texts for ${Trash.DAYS} days in Phone > Recently deleted. Copies already on smstend.com stay there.")
            .setPositiveButton("Delete") { _, _ ->
                val ids = g.map { it.threadId }
                pendingThreads += ids
                conversations = conversations.filter { it.threadId !in pendingThreads }; renderConversations()
                undoBar.show("Conversation deleted", { pendingThreads -= ids.toSet(); loadConversations() }) {
                    Thread { ids.forEach { SmsStore.deleteThread(this, it) }; main.post { pendingThreads -= ids.toSet() } }.start()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Tick the folders this conversation belongs to; "New folder" adds one. Same folders as your website. */
    private fun folderDialog(title: String, addresses: List<String>) {
        val keys = addresses.map { Organize.rk(this, it) }
        val folders = Organize.folders(this)
        val checked = folders.map { f -> keys.any { it in f.keys } }.toBooleanArray()
        val builder = android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Folders · $title")
        if (folders.isEmpty()) builder.setMessage("No folders yet. Make one: Family, Work, Bills…")
        else builder.setMultiChoiceItems(folders.map { it.name }.toTypedArray(), checked) { _, i, on ->
            organize { Organize.setInFolder(this, folders[i].id, addresses, on) }
        }
        builder.setNeutralButton("New folder") { _, _ ->
            val field = input("Folder name", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
            android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("New folder")
                .setView(android.widget.FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) })
                .setPositiveButton("Add") { _, _ ->
                    val name = field.text.toString()
                    organize {
                        Organize.addFolder(this, name)
                        Organize.folders(this).firstOrNull { it.name.equals(name.trim(), true) }?.let { Organize.setInFolder(this, it.id, addresses, true) }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        builder.setPositiveButton("Done", null).show()
    }

    /** Folder chips and Blocked, when you have any: tap to show only that, tap again for everything. Long-press a folder to delete it. */
    private fun renderFolders() {
        val bar = folderBar ?: return
        bar.removeAllViews()
        val folders = Organize.folders(this)
        if (folderFilter != 0L && folders.none { it.id == folderFilter }) folderFilter = 0
        val blocks = Organize.hasBlocks(this)
        (bar.parent as? View)?.visibility = if (folders.isEmpty() && !blocks) View.GONE else View.VISIBLE
        if (folders.isEmpty() && !blocks) return
        fun chip(label: String, on: Boolean, click: () -> Unit, long: (() -> Unit)? = null) = text(label, 13f, true, if (on) MINT else MUTED).apply {
            gravity = Gravity.CENTER
            minHeight = dp(36)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = RippleDrawable(ColorStateList.valueOf(0x3034D399), shape(if (on) 0x2234D399 else FIELD, 99, !on), null)
            setOnClickListener { it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); click() }
            if (long != null) setOnLongClickListener { long(); true }
        }
        val gap = { i: Int -> LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (i > 0) marginStart = dp(8) } }
        var i = 0
        if (folders.isNotEmpty()) {
            folders.forEach { f ->
                bar.addView(chip("\uD83D\uDCC1 " + f.name, folderFilter == f.id && !showBlocked, {
                    folderFilter = if (folderFilter == f.id) 0 else f.id; showBlocked = false; shown = PAGE; renderConversations()
                }, {
                    android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Delete the folder ${f.name}?")
                        .setMessage("Its conversations stay; only the folder goes, here and on your website.")
                        .setPositiveButton("Delete") { _, _ -> organize { Organize.deleteFolder(this, f.id) } }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }), gap(i++))
            }
        }
        if (blocks) bar.addView(chip("\u2298 Blocked", showBlocked, { showBlocked = !showBlocked; if (showBlocked) folderFilter = 0; shown = PAGE; renderConversations() }), gap(i++))
    }

    // ------------------------------------------------------------------ Sync
    private fun syncPage() {
        header(content, "Sync", "Your SMS on the web.")
        val site = card(content)
        site.addView(text("01  ·  Website", 18f, true))
        // Release builds talk to the website over https only (Google Play data safety: encrypted in transit).
        fun httpsProblem(u: String): String? = when {
            u.isEmpty() -> "Enter your website address, starting with https://"
            !BuildConfig.DEBUG && !u.startsWith("https://") -> "Use an https:// address: SMS Tend sends messages encrypted only."
            else -> null
        }
        fun cleanUrl(raw: String) = raw.trim().trimEnd('/').let { if (it.isNotEmpty() && "://" !in it) "https://$it" else it }

        if (settings.hosted && !useToken) {
            hostedSignedIn(site)
        } else if (settings.token.isEmpty() && !useOwn && !useToken) {
            // smstend.com: Sign in with Google. Pro (7-day free trial, then US$1.99 a month) syncs there.
            site.add(text("Read and reply to your SMS from any browser at smstend.com. Sign in with your Google account.", 14f, false, MUTED), 8)
            lateinit var google: TextView
            google = button("Sign in with Google", true) { signInWithGoogle(google) }
            site.add(google, 16)
            freeBadge(site)
            site.add(text("Free: your newest ${FullSync.PREVIEW} messages, read only. Pro adds live sync and replies: FREE for 7 days, then US$1.99 a month.", 13f, false, MUTED), 10)
            site.add(text("Use your own server  ›", 13f, true, MINT).apply {
                setPadding(0, dp(14), 0, dp(4))
                contentDescription = "Use your own server instead of smstend.com"
                setOnClickListener { useOwn = true; showPage() }
            }, 4)
        } else if (settings.token.isNotEmpty() && !useToken) {
            // Signed in: the token is saved; it is never shown.
            val host = Uri.parse(settings.serverUrl).host ?: settings.serverUrl
            val line = row()
            line.addView(text("Signed in to $host", 15f, true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            line.addView(pill("Connected", true))
            site.add(line, 10)
            site.add(text("New messages go to ${settings.serverUrl}. Sign in there with the same email and password to read them.", 13f, false, MUTED), 6)
            site.add(button("Sync all SMS", true) { withUploadConsent { syncAll() } }, 16)
            site.add(button("Sign out", false) {
                android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Sign out of $host?")
                    .setMessage("This phone stops sending messages there. Messages already on the website stay.")
                    .setPositiveButton("Sign out") { _, _ -> settings.token = ""; SyncService.apply(this); showPage() }
                    .setNegativeButton("Cancel", null).show()
            }, 10)
        } else if (!useToken) {
            site.add(text("Sign in to your SMS Tend website with its admin email and password.", 14f, false, MUTED), 8)
            val url = labeledInput(site, "Website address", settings.serverUrl, "https://sms.example.com", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            val email = labeledInput(site, "Email", "", "you@example.com", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
            val password = labeledInput(site, "Password", "", "Your website password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            lateinit var signIn: TextView
            signIn = button("Sign in", true) {
                val address = cleanUrl(url.text.toString())
                httpsProblem(address)?.let { syncStatus?.text = it; return@button }
                if (email.text.isBlank() || password.text.isEmpty()) { syncStatus?.text = "Enter your email and password."; return@button }
                signIn.isEnabled = false; syncStatus?.text = "Signing in…"
                val mail = email.text.toString(); val pass = password.text.toString()
                Thread {
                    val result = runCatching { SyncClient.login(address, mail, pass, settings.deviceId) }
                    main.post {
                        result.onSuccess { token ->
                            settings.serverUrl = address; settings.token = token
                            ReadSyncJob.schedule(this); SyncService.apply(this)   // live sync and read marks start now
                            showPage()
                            syncStatus?.text = "Signed in."
                            withUploadConsent { syncAll() }   // first sign-in: show what is uploaded, then send everything
                        }.onFailure { e ->
                            signIn.isEnabled = true
                            syncStatus?.text = when (e) {
                                is java.net.UnknownHostException -> "Can't find $address. Check the address."
                                is java.io.IOException -> "Can't reach $address (${e.javaClass.simpleName})."
                                else -> e.message ?: "Sign-in failed."
                            }
                        }
                    }
                }.start()
            }
            site.add(signIn, 16)
            site.add(text("Scan the QR code from your website's Settings", 13f, true, MINT).apply {
                setPadding(0, dp(12), 0, dp(4))
                setOnClickListener { scanConnectCode() }
            }, 4)
            site.add(text("Use a sync token instead", 13f, true, MUTED).apply {
                setPadding(0, dp(12), 0, dp(4))
                setOnClickListener { useToken = true; showPage() }
            }, 4)
            site.add(text("Sign in to smstend.com with Google instead", 13f, true, MUTED).apply {
                setPadding(0, dp(12), 0, dp(4))
                setOnClickListener { useOwn = false; showPage() }
            }, 4)
        } else {
            // Advanced: paste SMS_TEND_DEVICE_TOKEN from the website's .env (older websites without sign-in).
            site.add(text("Paste the sync token: SMS_TEND_DEVICE_TOKEN in your website's .env file.", 14f, false, MUTED), 8)
            val url = labeledInput(site, "Website address", settings.serverUrl, "https://sms.example.com", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            val token = labeledInput(site, "Sync token", "", "Paste the sync token", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            site.add(button("Save and sync", true) {
                val address = cleanUrl(url.text.toString())
                httpsProblem(address)?.let { syncStatus?.text = it; return@button }
                if (token.text.isBlank()) { syncStatus?.text = "Paste the sync token."; return@button }
                settings.serverUrl = address; settings.token = token.text.toString()
                ReadSyncJob.schedule(this); SyncService.apply(this)
                useToken = false; showPage()
                withUploadConsent { syncAll() }
            }, 16)
            site.add(text("Sign in with email and password instead", 13f, true, MUTED).apply {
                setPadding(0, dp(12), 0, dp(4))
                setOnClickListener { useToken = false; showPage() }
            }, 4)
        }
        syncStatus = text("", 13f, true, MINT).also { site.add(it, 12) }

        healthCard()   // right under the website card: a failed sync must be seen first
        val pro = Pro.isActive(this)
        val live = card(content)
        val title = row()
        title.addView(text("02  ·  Live sync", 18f, true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        title.addView(pill(if (pro) "Pro" else "Pro", pro))
        live.addView(title)
        toggle(live, "Live sync", "Reads, new and sent messages reach the website within seconds.", settings.liveSync && pro, pro) { on ->
            settings.liveSync = on; serviceChanged()
        }
        toggle(live, "Send website replies", "This phone checks the website every 5 seconds and sends what you write there with its SIM.", settings.sendReplies && pro, pro) { on ->
            settings.sendReplies = on; serviceChanged()
        }
        live.add(text("A quiet notification shows while it runs. Every 15 minutes a fallback check runs too, and both start again after a restart.", 13f, false, MUTED), 14)
        proCard(pro)
        if (settings.token.isNotEmpty()) privateCard(pro)
        serviceChanged(false)
    }

    /** Signed in to smstend.com with Google: who, Pro or not, sync, sign out, delete the account (Play requires a way). */
    private fun hostedSignedIn(site: LinearLayout) {
        val pro = Pro.isActive(this)
        val line = row()
        line.addView(text("Signed in to smstend.com", 15f, true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        line.addView(pill(if (pro) "Connected" else "Free preview", pro))
        site.add(line, 10)
        site.add(text("As ${settings.googleEmail}. Read and reply at smstend.com: sign in there with the same Google account.", 13f, false, MUTED), 6)
        if (pro) site.add(button("Sync all SMS", true) { withUploadConsent { syncAll() } }, 16)
        else {
            freeBadge(site)
            site.add(text("Free: see your newest ${FullSync.PREVIEW} messages on smstend.com, read only. Pro adds all of them, live sync and replies from the web: FREE for 7 days, then US$1.99 a month.", 14f, false, MUTED), 14)
            site.add(button("Start free trial", true) { offerPro(direct = true) }, 12)
            site.add(button("Update free preview", false) { withUploadConsent { syncAll() } }, 10)
        }
        site.add(button("Sign out", false) {
            android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Sign out of smstend.com?")
                .setMessage("This phone stops sending messages there. Messages already on smstend.com stay; delete them in Settings on smstend.com.")
                .setPositiveButton("Sign out") { _, _ -> settings.token = ""; settings.googleEmail = ""; SyncService.apply(this); showPage() }
                .setNegativeButton("Cancel", null).show()
        }, 10)
        site.add(text("Delete your smstend.com account and messages  ›", 13f, true, MUTED).apply {
            setPadding(0, dp(14), 0, dp(4))
            setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("${BuildConfig.HOSTED_URL}/settings#account"))) }
        }, 4)
    }

    /** Sign in with Google (Credential Manager: the system's account sheet), then smstend.com gives this phone a token. */
    private fun signInWithGoogle(button: TextView) {
        button.isEnabled = false
        syncStatus?.text = "Opening Google sign-in…"
        val option = com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build()
        val request = androidx.credentials.GetCredentialRequest.Builder().addCredentialOption(option).build()
        fun failed(message: String) { button.isEnabled = true; syncStatus?.text = message }
        androidx.credentials.CredentialManager.create(this).getCredentialAsync(this, request, android.os.CancellationSignal(),
            java.util.concurrent.Executor { main.post(it) },
            object : androidx.credentials.CredentialManagerCallback<androidx.credentials.GetCredentialResponse, androidx.credentials.exceptions.GetCredentialException> {
                override fun onResult(result: androidx.credentials.GetCredentialResponse) {
                    val credential = result.credential
                    val idToken = if (credential is androidx.credentials.CustomCredential && credential.type ==
                        com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
                        runCatching { com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.createFrom(credential.data).idToken }.getOrNull()
                    else null
                    if (idToken == null) { failed("Google did not send an account. Try again."); return }
                    syncStatus?.text = "Signing in to smstend.com…"
                    Thread {
                        val signedIn = runCatching { SyncClient.googleLogin(idToken, settings.deviceId) }
                        main.post {
                            signedIn.onSuccess { (token, email, pro) ->
                                settings.serverUrl = BuildConfig.HOSTED_URL; settings.token = token; settings.googleEmail = email
                                Pro.forgetReport(this@MainActivity)
                                Pro.refresh(this@MainActivity)   // a subscription on this phone goes to smstend.com now
                                ReadSyncJob.schedule(this@MainActivity); SyncService.apply(this@MainActivity)
                                showPage()
                                // Ask once now; everything then uploads by itself as soon as Pro is on (FullSync).
                                withUploadConsent {
                                    Thread { runCatching { SyncClient(settings).reportConsent() } }.start()
                                    syncAll()   // everything with Pro, else the free preview
                                    if (!pro && !Pro.isActive(this@MainActivity)) offerPro()   // the trial is the next step
                                }
                            }.onFailure { e ->
                                failed(when (e) {
                                    is java.io.IOException -> "Can't reach smstend.com (${e.javaClass.simpleName})."
                                    else -> e.message ?: "Sign-in failed."
                                })
                            }
                        }
                    }.start()
                }

                override fun onError(e: androidx.credentials.exceptions.GetCredentialException) {
                    android.util.Log.w("SmsTend", "Google sign-in: ${e.type}", e)
                    failed(if (e is androidx.credentials.exceptions.GetCredentialCancellationException) ""
                           else "Google sign-in did not work (${e.javaClass.simpleName}). Try again.")
                }
            })
    }

    /** Private mode (Pro): end-to-end encryption between this phone and your browser. See PrivateMode. */
    private fun privateCard(pro: Boolean) {
        val c = card(content)
        val title = row()
        title.addView(text("Private mode", 18f, true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        title.addView(pill("Pro", pro))
        c.addView(title)
        val on = PrivateMode.websiteSaysOn(this)
        val unlocked = PrivateMode.keys(this) != null
        val status = text("", 13f, true, MINT)
        fun working(message: String) { status.text = message }
        when {
            !on -> {
                c.add(text("Encrypts your messages on this phone before they leave it. Your website stores only ciphertext " +
                    "it cannot read; you read them in your browser with a private password. Nobody else, not even us, can.", 14f, false, MUTED), 8)
                c.add(text("If you forget the password, the website's copy is lost (this phone keeps every message).", 13f, false, MUTED), 6)
                c.add(if (pro) button("Turn on private mode", true) { turnOnPrivate(status) }
                      else button("Get SMS Tend Pro for private mode", false) { offerPro(true) }, 14)
            }
            !unlocked -> {
                c.add(text("On for your account. Enter your private password so this phone can sync.", 14f, false, MUTED), 8)
                val pw = input("Private password", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
                c.add(pw, 12)
                c.add(button("Unlock", true) {
                    val password = pw.text.toString()
                    working("Checking…")
                    Thread {
                        val error = runCatching { unlockPrivate(password) }.exceptionOrNull()
                        main.post { if (error == null) { showPage(); autoSync() } else working(error.message ?: "Could not unlock") }
                    }.start()
                }, 10)
            }
            else -> {
                c.add(text("On. Messages are encrypted on this phone; your website stores only ciphertext. " +
                    "Read them on the website with your private password.", 14f, false, MUTED), 8)
                c.add(button("Turn off private mode", false) {
                    android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Turn off private mode?")
                        .setMessage("The encrypted copy on your website is deleted, then this phone uploads your messages again without encryption.")
                        .setPositiveButton("Turn off") { _, _ ->
                            working("Turning off…")
                            Thread {
                                val error = runCatching {
                                    SyncClient(settings).call("POST", "/api/private/disable", "{}")
                                    PrivateMode.forget(this); PrivateMode.setWebsiteSaysOn(this, false); settings.fullSyncedFor = ""
                                }.exceptionOrNull()
                                main.post { if (error == null) { showPage(); autoSync() } else working(error.message ?: "Could not turn it off") }
                            }.start()
                        }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }, 14)
            }
        }
        c.add(status, 8)
    }

    private fun turnOnPrivate(status: TextView) {
        val first = input("Private password (at least 8 characters)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val second = input("Same password again", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val form = column().apply { setPadding(dp(20), dp(8), dp(20), 0); addView(first); add(second, 10) }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Turn on private mode")
            .setMessage("Your website's current copy is deleted and this phone uploads everything again, encrypted. " +
                "Write the password down: without it the website's copy can't be read by anyone.")
            .setView(form)
            .setPositiveButton("Turn on") { _, _ ->
                val password = first.text.toString()
                when {
                    password.length < 8 -> status.text = "Use at least 8 characters."
                    password != second.text.toString() -> status.text = "The two passwords are not the same."
                    else -> {
                        status.text = "Encrypting… (this takes a few seconds)"
                        Thread {
                            val error = runCatching { enablePrivate(password) }.exceptionOrNull()
                            main.post { if (error == null) { showPage(); autoSync() } else status.text = error.message ?: "Could not turn it on" }
                        }.start()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** New salts, the verifier for the website and the key for this phone; the website deletes its plaintext copy. */
    private fun enablePrivate(password: String) {
        val random = java.security.SecureRandom()
        val salt1 = ByteArray(16).also(random::nextBytes); val salt2 = ByteArray(16).also(random::nextBytes)
        val verifier = PrivateMode.b64u(PrivateMode.derive(password, salt1))
        val key = PrivateMode.derive(password, salt2)
        SyncClient(settings).call("POST", "/api/private/enable", org.json.JSONObject().put("salt1", PrivateMode.b64u(salt1))
            .put("salt2", PrivateMode.b64u(salt2)).put("iterations", PrivateMode.ITERATIONS).put("verifier", verifier).toString())
        PrivateMode.remember(this, key)
        PrivateMode.setWebsiteSaysOn(this, true)
        settings.fullSyncedFor = ""   // everything goes up again, encrypted
    }

    /** Another phone, or a new install: the account is already private; check the password and keep the key. */
    private fun unlockPrivate(password: String) {
        val client = SyncClient(settings)
        val state = org.json.JSONObject(client.call("GET", "/api/private"))
        if (!state.optBoolean("enabled")) { PrivateMode.setWebsiteSaysOn(this, false); return }
        val iterations = state.getInt("iterations")
        val verifier = PrivateMode.b64u(PrivateMode.derive(password, PrivateMode.unb64u(state.getString("salt1")), iterations))
        try { client.call("POST", "/api/private/check", org.json.JSONObject().put("verifier", verifier).toString()) }
        catch (e: IllegalStateException) { throw IllegalStateException(if ("403" in (e.message ?: "")) "Wrong private password." else e.message) }
        PrivateMode.remember(this, PrivateMode.derive(password, PrivateMode.unb64u(state.getString("salt2")), iterations))
        settings.fullSyncedFor = ""
    }

    /** SMS Tend Pro: what it adds, the price from Google Play, and subscribe / manage. */
    /** The offer in one glance: big FREE, smaller trial note. The price follows in the text below it. */
    private fun freeBadge(parent: LinearLayout) {
        parent.addView(text("FREE", 44f, true, MINT))
        parent.addView(text("7-day trial", 14f, false, MINT))
    }

    /** A failed sync, in plain words, with the fix. Nothing shows while the last attempt worked. */
    private fun healthCard() {
        val (kind, detail, at) = SyncHealth.error(this) ?: return
        val c = card(content)
        c.addView(text("Sync is not working", 18f, true))
        val ago = android.text.format.DateUtils.getRelativeTimeSpanString(at).toString()
        c.add(text(when (kind) {
            "pro" -> "smstend.com says this account does not have SMS Tend Pro, so it refuses your messages (HTTP 402). Sync is paused and checks again every 10 minutes.\n\n" +
                "To fix it: start SMS Tend Pro below with the same Google account you signed in with, or sign in with the account that has Pro. " +
                "If you already pay for Pro, open Manage subscription and make sure it is the same Google Play account."
            else -> "The website could not be reached, so new messages are waiting on this phone. The app retries by itself (15 seconds, then longer). " +
                "To fix it: check the phone's internet connection and that smstend.com opens in a browser."
        }, 14f, false, MUTED), 8)
        c.add(text("Last failure $ago: ${detail.lineSequence().first()}", 12f, false, MUTED), 8)
        if (kind == "pro") c.add(button("Check again", false) { Thread { runCatching { Pro.refresh(this) }; SyncService.apply(this); main.post { showPage() } }.start() }, 12)
    }

    private fun proCard(pro: Boolean) {
        val c = card(content)
        if (!pro) freeBadge(c)
        c.addView(text(if (pro) "SMS Tend Pro is on" else "SMS Tend Pro", 18f, true))
        c.add(text("• Your SMS on smstend.com: read and reply from any browser\n" +
            "• Live sync: reads, arrivals and sends reach your website in seconds\n" +
            "• Replies you write on the website, sent by this phone\n" +
            "• Messages you read on the website marked read here\n" +
            "• Names you save on the website added to your contacts", 14f, false, MUTED), 8)
        if (pro) {
            val paid = !BuildConfig.DEBUG && !settings.demoVerified
            c.add(text(when {
                BuildConfig.DEBUG -> "Included in this development build."
                settings.demoVerified -> "Included while syncing with the demo website (smstend.com)."
                else -> "Thank you for supporting SMS Tend."
            }, 13f, true, MINT), 12)
            if (paid) c.add(button("Manage subscription", false) { Pro.manage(this) }, 12)
            return
        }
        c.add(text(if (settings.hosted) "Your messages sync to smstend.com while Pro is on."
            else "Free: the SMS app, and Sync all SMS to a website of your own.", 13f, false, MUTED), 10)
        val price = text("Loading the price from Google Play…", 13f, true, MINT).also { c.add(it, 12) }
        val buy = button("Start free trial", true) {}.also { c.add(it, 12); it.isEnabled = false; it.alpha = 0.5f }
        Pro.loadProduct(this) { details ->
            main.post {
                if (details == null) { price.text = "Pro is not available here yet (it needs the Google Play version of SMS Tend)."; return@post }
                price.text = Pro.describe(details) ?: "US$1.99 a month"
                buy.isEnabled = true; buy.alpha = 1f
                buy.setOnClickListener { if (!Pro.buy(this, details)) android.widget.Toast.makeText(this, "Google Play could not start the purchase.", android.widget.Toast.LENGTH_LONG).show() }
            }
        }
        c.add(text("Monthly subscription through Google Play. Cancel at any time in Google Play; you will not be charged if you cancel during the trial.", 12f, false, MUTED), 10)
    }

    private fun autoUntilLabel(): String {
        val until = AutoReply.until(this)
        return if (until <= 0) "Stays on until you turn it off." else
            "Turns itself off " + android.text.format.DateUtils.getRelativeDateTimeString(this, until,
                android.text.format.DateUtils.MINUTE_IN_MILLIS, android.text.format.DateUtils.WEEK_IN_MILLIS, 0) + "."
    }

    /** When auto-reply turns itself off again. */
    private fun chooseAutoUntil() {
        val now = java.util.Calendar.getInstance()
        val morning = (now.clone() as java.util.Calendar).apply {
            add(java.util.Calendar.DAY_OF_YEAR, 1); set(java.util.Calendar.HOUR_OF_DAY, 8); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0)
        }.timeInMillis
        val options = listOf("When I turn it off" to 0L, "In 1 hour" to now.timeInMillis + 3600_000L,
            "In 2 hours" to now.timeInMillis + 2 * 3600_000L, "Tomorrow at 8:00" to morning, "In a week" to now.timeInMillis + 7 * 86_400_000L)
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Turn auto-reply off…")
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> AutoReply.setUntil(this, options[i].second); showPage() }
            .setOnCancelListener { AutoReply.setUntil(this, 0); showPage() }
            .show()
    }

    private fun toggle(parent: LinearLayout, title: String, description: String, on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
        val line = row()
        val words = column()
        words.addView(text(title, 16f, true))
        words.add(text(description, 13f, false, MUTED), 2)
        line.addView(words, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val switch = Switch(this).apply {
            isChecked = on
            contentDescription = title
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(MINT, MUTED))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(0x8034D399.toInt(), LINE))
            isEnabled = enabled
            setOnCheckedChangeListener { _, checked -> change(checked) }
        }
        if (!enabled) { line.alpha = 0.55f; words.add(text("Pro", 11f, true, MINT), 4) }
        line.addView(switch, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginStart = dp(12) })
        line.setOnClickListener { if (enabled) switch.toggle() }
        parent.add(line, 16)
    }

    private fun serviceChanged(apply: Boolean = true) {
        if (apply) { ReadSyncJob.schedule(this); SyncService.apply(this) }
        syncStatus?.text = when {
            !SmsStore.isDefault(this) -> "Make SMS Tend your default SMS app first (Messages tab)."
            !hasSmsPermissions() -> "Allow SMS access on the Phone tab first."
            settings.hosted && !Pro.isActive(this) -> ""   // the Website card already says to start Pro
            !Pro.isActive(this) -> "Free: Sync all SMS, and new messages are forwarded. Live sync and replies are Pro."
            settings.token.isEmpty() -> "Sign in to your website to start."
            settings.liveSync && settings.sendReplies -> "Live sync and replies on."
            settings.liveSync -> "Live sync on."
            settings.sendReplies -> "Replies on. Reads reach the website every 15 minutes."
            else -> "Live sync off. New SMS are still forwarded."
        }
    }

    /**
     * Google Play's prominent disclosure for SMS data: before anything is uploaded, say in plain words what leaves the
     * phone and where it goes, and go on only if the user agrees. Asked once; "Not now" uploads nothing.
     */
    private fun withUploadConsent(then: () -> Unit) {
        if (settings.uploadConsent) { then(); return }
        val host = Uri.parse(settings.serverUrl).host ?: settings.serverUrl
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Send your messages to $host?")
            .setMessage(if (settings.hosted)
                "SMS Tend uploads your text messages (sender or recipient number, message text, time, read state) " +
                "and contact names on this phone to smstend.com, run by Scyllarus, LLC, where they are stored in a private " +
                "database for your Google account (${settings.googleEmail}) so you can read and answer them in a browser.\n\n" +
                "They are used for nothing else: no ads, no analytics, never sold or shared. " +
                "Without Pro only your newest ${FullSync.PREVIEW} messages are uploaded, when you sign in or ask. With Pro all of them " +
                "are, new ones as they arrive, and this phone also sends the replies you write on smstend.com.\n\n" +
                "Stop at any time by signing out; delete everything in Settings on smstend.com."
            else
                "SMS Tend uploads your text messages (sender or recipient number, message text, time, read state) " +
                "and the contact names on this phone to the website you entered, $host, so you can read and answer them there.\n\n" +
                "Nothing is sent anywhere else: no ads and no analytics. " +
                "With Pro it also sends replies you write on that website from this phone.\n\n" +
                "You can stop at any time by clearing the website address or turning off sync.")
            .setPositiveButton("Agree and upload") { _, _ ->
                settings.uploadConsent = true
                SyncService.apply(this)   // live sync waits for this answer
                then()
            }
            .setNegativeButton("Not now") { _, _ -> syncStatus?.text = "Nothing was uploaded." }
            .show()
    }

    private fun syncAll() {
        if (!SmsStore.isDefault(this)) { syncStatus?.text = "Make SMS Tend your default SMS app first (Messages tab)."; return }
        if (!hasSmsPermissions()) { askMissing(); return }
        syncStatus?.text = "Syncing…"
        val wasPro = Pro.isActive(this)
        Thread {
            val text = FullSync.run(this)
            main.post {
                if (Pro.isActive(this) != wasPro) { SyncService.apply(this); showPage() }
                syncStatus?.text = text
                if (text.contains("HTTP 402")) { syncStatus?.text = "Syncing to smstend.com needs SMS Tend Pro."; offerPro() }
            }
        }.start()
    }

    /**
     * SMS Tend Pro, offered where it is needed: right after signing in to smstend.com without it, or when smstend.com
     * refuses a sync (402). One sheet with Google Play's own price and trial, and one tap to start it. Asked at most once
     * per app session, so it never nags; the "Start free trial" button is always there for later. `direct` (that button):
     * straight to Google Play's purchase sheet.
     */
    private var proOffered = false
    private fun offerPro(direct: Boolean = false) {
        if (!direct && (proOffered || Pro.isActive(this))) return
        proOffered = true
        Pro.loadProduct(this) { details ->
            main.post {
                if (isFinishing) return@post
                if (details == null) {
                    android.widget.Toast.makeText(this, "Pro is not available here (it needs SMS Tend from Google Play).", android.widget.Toast.LENGTH_LONG).show()
                    return@post
                }
                val start = { if (!Pro.buy(this, details)) android.widget.Toast.makeText(this, "Google Play could not start the purchase.", android.widget.Toast.LENGTH_LONG).show() }
                if (direct) { start(); return@post }
                android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("FREE for 7 days")
                    .setMessage("Read and reply to your SMS from any browser, with live sync and replies sent by this phone.\n\n" +
                        (Pro.describe(details) ?: "US$1.99 a month") + ". Cancel any time in Google Play; nothing is charged if you cancel during the trial.")
                    .setPositiveButton("Start free trial") { _, _ -> start() }
                    .setNegativeButton("Not now", null)
                    .show()
            }
        }
    }

    // ------------------------------------------------------------------ Phone
    private fun phonePage() {
        header(content, "Phone", "Default SMS app and permissions.")
        val isDefault = SmsStore.isDefault(this)
        val d = card(content)
        d.addView(text("Default SMS app", 18f, true))
        d.add(text(if (isDefault) "On  ·  SMS Tend stores and shows your SMS" else "Off  ·  another app handles your SMS", 13f, true, if (isDefault) MINT else MUTED), 8)
        d.add(text(if (isDefault) "What you read on the website is marked read on this phone too. Picture messages (MMS) are received and shown; group chats and RCS are not supported."
            else "As the default, SMS Tend stores new SMS and picture messages itself and applies what you read on the website to this phone. Group chats and RCS are not supported.", 14f, false, MUTED), 10)
        d.add(if (isDefault) button("Switch back…", false) { DefaultSmsApp.openSettings(this) }
              else button("Make default SMS app", true) { DefaultSmsApp.request(this) }, 14)

        val w = card(content)
        w.addView(text("Home-screen widget", 18f, true))
        w.add(text("Your newest conversations on the home screen, one tap away, with + for a new message.", 14f, false, MUTED), 8)
        w.add(button("Add widget to home screen", false) {
            if (!ConversationsWidget.pin(this)) android.widget.Toast.makeText(this,
                "Your launcher can't add it from here: long-press the home screen → Widgets → SMS Tend.", android.widget.Toast.LENGTH_LONG).show()
        }, 14)

        val auto = card(content)
        auto.addView(text("Auto-reply", 18f, true))
        auto.add(text("Answers new SMS with your message: driving, on holiday, in a meeting. At most once per person every " +
            "${AutoReply.QUIET_HOURS} hours; never to banks, codes or other service senders.", 14f, false, MUTED), 8)
        val autoText = input("Your auto-reply", AutoReply.text(this), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        toggle(auto, "Auto-reply on", autoUntilLabel(), AutoReply.enabled(this), isDefault) { on ->
            AutoReply.setText(this, autoText.text.toString())
            AutoReply.setEnabled(this, on)
            if (on) chooseAutoUntil() else showPage()
        }
        auto.add(autoText, 12)
        auto.add(button("Save message", false) {
            AutoReply.setText(this, autoText.text.toString())
            android.widget.Toast.makeText(this, "Saved.", android.widget.Toast.LENGTH_SHORT).show()
        }, 10)
        toggle(auto, "Only people in my contacts", "Leave on to never answer strangers.", AutoReply.contactsOnly(this)) { AutoReply.setContactsOnly(this, it) }

        val tidy = card(content)
        tidy.addView(text("Tidy up", 18f, true))
        with(Organize) {
            toggle(tidy, "Delete old verification codes", "Received one-time codes are deleted from this phone after $CODE_DAYS days. " +
                "Other messages are never touched." + if (!isDefault) " Needs SMS Tend as the default SMS app." else "",
                this@MainActivity.deleteOldCodes, isDefault) { on ->
                this@MainActivity.deleteOldCodes = on
                if (on) Thread {
                    val n = runCatching { cleanOldCodes(this@MainActivity, force = true) }.getOrDefault(0)
                    main.post { android.widget.Toast.makeText(this@MainActivity, if (n > 0) "Deleted $n old codes." else "No codes older than $CODE_DAYS days.", android.widget.Toast.LENGTH_SHORT).show() }
                }.start()
            }
        }

        val trash = card(content)
        val trashed = Trash.count(this)
        trash.addView(text("Recently deleted", 18f, true))
        trash.add(text(if (trashed == 0) "Texts you delete are kept here for ${Trash.DAYS} days, so a mistake is never final. Nothing deleted yet."
            else "$trashed deleted ${if (trashed == 1) "text" else "texts"}, kept ${Trash.DAYS} days. Picture messages are not kept.", 14f, false, MUTED), 8)
        if (trashed > 0) trash.add(button("Open recently deleted", false) { trashDialog() }, 12)

        val zone = card(content)
        zone.addView(text("Time zone", 18f, true))
        zone.add(text("Message times use this phone's time zone: ${java.util.TimeZone.getDefault().id}. The website has its own time zone setting under Settings.", 14f, false, MUTED), 8)
        zone.add(button("Open date & time settings", false) {
            runCatching { startActivity(Intent(Settings.ACTION_DATE_SETTINGS)) }
        }, 12)

        val backup = card(content)
        backup.addView(text("Backup", 18f, true))
        backup.add(text("Save all your text messages to one file on this phone or in your cloud drive. Picture messages are not included.", 14f, false, MUTED), 8)
        backup.add(button("Save messages to a file", false) {
            if (!hasSmsPermissions()) { android.widget.Toast.makeText(this, "Allow SMS permission first.", android.widget.Toast.LENGTH_LONG).show(); return@button }
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "smstend-backup-${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())}.json"), REQUEST_BACKUP)
        }, 12)

        val p = card(content)
        p.addView(text("Permissions", 18f, true))
        permissionLine(p, "SMS", hasSmsPermissions(), "read, receive and send")
        permissionLine(p, "Contacts", granted(Manifest.permission.READ_CONTACTS), "names instead of numbers")
        permissionLine(p, "Add contacts", granted(Manifest.permission.WRITE_CONTACTS), "names you save on the website")
        if (Build.VERSION.SDK_INT >= 33) permissionLine(p, "Notifications", granted(Manifest.permission.POST_NOTIFICATIONS), "new messages and live sync")
        permissionLine(p, "Phone", granted(Manifest.permission.READ_PHONE_STATE), "dual SIM: choose which SIM sends")
        if (isDefault && PERMISSIONS.any { !granted(it) }) p.add(button("Allow permissions", true) { askMissing() }, 16)
        p.add(button("SMS Tend app settings", false) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }, 10)

        val me = card(content)
        me.addView(text(settings.deviceId, 20f, true))
        me.add(text("This name is sent with every message, so the website can tell your phones apart.\nAndroid ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})", 14f, false, MUTED), 8)

        val about = card(content)
        about.addView(text("SMS Tend", 18f, true))
        about.add(text("Your SMS on your own website.\n\nNo account. No ads. Messages go only to the website you set on the Sync tab.", 14f, false, MUTED), 8)
    }

    private fun permissionLine(parent: LinearLayout, name: String, ok: Boolean, what: String) {
        parent.add(text("$name  ·  ${if (ok) "Allowed" else "Not allowed"}  ·  $what", 14f, ok, if (ok) MINT else MUTED), 10)
    }

    // ------------------------------------------------------------------ permissions and results
    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun hasSmsPermissions() = REQUIRED.all(::granted)

    /** Asks for what is still missing. Only called while SMS Tend is the default SMS app (Google Play's SMS policy). */
    private fun askMissing() {
        val missing = PERMISSIONS.filter { !granted(it) }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), REQUEST_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == REQUEST_PERMISSIONS) { SyncService.apply(this); showPage() }
    }

    /** Up to 5 phone contacts whose name (or number) matches, as (name, number). Empty without the contacts permission. */
    private fun contactMatches(q: String): List<Pair<String, String>> {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val uri = Uri.withAppendedPath(android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(q))
        val out = mutableListOf<Pair<String, String>>()
        try {
            contentResolver.query(uri, arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                while (c.moveToNext() && out.size < 5) {
                    val name = c.getString(0).orEmpty(); val phone = c.getString(1).orEmpty()
                    if (phone.isNotBlank() && out.none { it.second.filter(Char::isDigit) == phone.filter(Char::isDigit) }) out += name to phone
                }
            }
        } catch (e: Exception) { android.util.Log.w("SmsTend", "Contact search failed", e) }
        return out
    }

    /** The system's contact picker: works without the contacts permission (Android grants access to the picked one). */
    private fun pickContact() {
        try {
            startActivityForResult(Intent(Intent.ACTION_PICK).setType(android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE), REQUEST_CONTACT)
        } catch (e: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(this, "No contacts app found. Type the number instead.", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CONTACT && resultCode == RESULT_OK) {
            val phone = data?.data?.let { uri ->
                try {
                    contentResolver.query(uri, arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                } catch (e: Exception) { null }
            }
            if (!phone.isNullOrBlank()) startActivity(ThreadActivity.intent(this, 0, phone))
            return
        }
        if (requestCode == REQUEST_BACKUP && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            android.widget.Toast.makeText(this, "Saving…", android.widget.Toast.LENGTH_SHORT).show()
            Thread {
                val n = runCatching {
                    val all = SmsReader.readAll(this, Int.MAX_VALUE, null, null, false)
                    val out = org.json.JSONArray()
                    all.forEach { m -> out.put(org.json.JSONObject().put("address", m.address).put("body", m.body)
                        .put("timestamp", m.timestamp).put("type", m.type).put("read", m.read)) }
                    contentResolver.openOutputStream(uri, "wt")!!.use { it.write(out.toString().toByteArray()) }
                    all.size
                }
                main.post { android.widget.Toast.makeText(this, n.fold({ "Saved $it messages." }, { "Could not save: ${it.message?.take(100)}" }), android.widget.Toast.LENGTH_LONG).show() }
            }.start()
            return
        }
        if (requestCode == DefaultSmsApp.REQUEST) {
            if (SmsStore.isDefault(this)) { askMissing(); SyncService.apply(this) }   // contacts and notifications, now that it is the SMS app
            showPage()
        }
    }

    companion object {
        const val EXTRA_TAB = "tab"
        const val EXTRA_NEW_MESSAGE = "newMessage"   // the widget's +: choose a contact to write to
        private const val PAGE = 60
        private const val REQUEST_PERMISSIONS = 1
        private const val REQUEST_CONTACT = 2
        private const val REQUEST_BACKUP = 3
        private val REQUIRED = listOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        // Asked for too, but optional: contact names (read, and write the names saved on the website) and notifications.
        private val PERMISSIONS = (REQUIRED + Manifest.permission.READ_CONTACTS + Manifest.permission.WRITE_CONTACTS +
            Manifest.permission.READ_PHONE_STATE + Manifest.permission.READ_PHONE_NUMBERS +   // dual SIM: which SIM sends
            (if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList())).toTypedArray()
    }
}
