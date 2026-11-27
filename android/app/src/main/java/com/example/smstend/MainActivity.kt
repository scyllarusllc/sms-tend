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
    private var shown = PAGE
    private var conversations = emptyList<SmsStore.Conversation>()
    private var list: LinearLayout? = null
    private var subtitle: TextView? = null
    private var syncStatus: TextView? = null

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) { if (selected == 0) loadConversations() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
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
        if (!hasSmsPermissions()) requestPermissions(PERMISSIONS, REQUEST_PERMISSIONS)
        ReadSyncJob.schedule(this)
        SyncService.apply(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra(EXTRA_TAB)) { selected = intent.getIntExtra(EXTRA_TAB, 0); showPage() }
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putInt("tab", selected) }

    override fun onResume() {
        super.onResume()
        contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
        when {
            selected == 0 && list != null -> loadConversations()   // keep the scroll position
            selected != 1 -> showPage()                            // Sync keeps what you are typing
        }
    }

    override fun onPause() {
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
        subtitle = header(content, "Messages", "Read and reply on this phone.")
        if (!hasSmsPermissions()) {
            val c = card(content)
            c.addView(text("Allow SMS access", 18f, true))
            c.add(text("SMS Tend needs to read and send SMS to show your conversations and keep the website up to date.", 14f, false, MUTED), 8)
            c.add(button("Allow", true) { requestPermissions(PERMISSIONS, REQUEST_PERMISSIONS) }, 14)
            return
        }
        if (!SmsStore.isDefault(this)) {
            val c = card(content)
            c.addView(text("Not your default SMS app", 18f, true))
            c.add(text("Make SMS Tend the default to store new SMS here and mark them read when you read them on the website.", 14f, false, MUTED), 8)
            c.add(button("Make default SMS app", true) { DefaultSmsApp.request(this) }, 14)
        }
        val search = input("Search or type a number", query, InputType.TYPE_CLASS_TEXT)
        content.add(search, 20)
        filters = row().also { content.add(it, 14) }
        section(content, "Conversations", 20)
        list = column().also { content.add(it, 0) }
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

    /** One load at a time; changes during a load cause one more. Shows the list at once, then again with names. */
    private fun loadConversations() {
        if (!hasSmsPermissions()) return
        if (loading) { again = true; return }
        loading = true
        Thread {
            try {
                val quick = SmsStore.conversations(this, names = false)
                main.post { conversations = quick; renderConversations() }
                if (quick.any { it.name.isEmpty() }) {
                    val named = SmsStore.conversations(this, names = true)
                    main.post { conversations = named; renderConversations() }
                }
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
        fun chip(label: String, on: Boolean, action: () -> Unit) = text(label, 13f, true, if (on) ON_MINT else MUTED).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = RippleDrawable(ColorStateList.valueOf(0x3034D399), shape(if (on) MINT else FIELD, 99, !on), null)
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
        box.removeAllViews()
        val q = query.trim().lowercase()
        // With Unread on: conversations with unread, plus ones you just read, which fade out (see fadeOut).
        if (onlyUnread && lastOpened != 0L) { lingering += lastOpened; lastOpened = 0 }
        val pool = if (!onlyUnread) conversations else conversations.filter { it.unread > 0 || it.threadId in lingering }
        val matches = if (q.isEmpty()) pool else pool.filter {
            it.name.lowercase().contains(q) || it.address.lowercase().contains(q) ||
                it.address.filter(Char::isDigit).contains(q.filter(Char::isDigit).ifEmpty { "\u0000" }) || it.last.body.lowercase().contains(q)
        }
        val number = query.trim()
        if (number.count(Char::isDigit) >= 3 && number.all { it.isDigit() || it in "+ ()-." }) {
            box.add(button("New message to $number  ›", true) { startActivity(ThreadActivity.intent(this, 0, number)) }, 12)
        }
        matches.take(shown).forEach { c ->
            val card = conversationCard(c)
            box.add(card, 10)
            if (c.threadId in lingering && c.unread == 0) fadeOut(card, c.threadId)
        }
        if (matches.size > shown) box.add(button("Show more (${matches.size - shown})", false) { shown += PAGE; renderConversations() }, 12)
        if (matches.isEmpty()) box.add(text(when {
            q.isNotEmpty() -> "No matching conversations. Type a number to start a new message."
            onlyUnread -> "Nothing unread."
            else -> "No messages yet."
        }, 14f, false, MUTED), 16)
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
            top.addView(text(ago(c.last.timestamp), 12f, false, MUTED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            addView(top)
            if (c.name.isNotEmpty()) add(text(c.address, 12f, false, MUTED), 2)
            add(text((if (c.last.type == "sent") "You: " else "") + c.last.body.replace(Regex("\\s+"), " "), 13f, false, if (unread) TEXT else MUTED)
                .apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, 4)
            contentDescription = (c.name.ifEmpty { c.address }) + if (unread) ", ${c.unread} unread" else ""
            setOnClickListener {
                lastOpened = c.threadId
                startActivity(ThreadActivity.intent(this@MainActivity, c.threadId, c.address))
            }
            setOnLongClickListener {   // read / unread without opening it
                if (!SmsStore.isDefault(this@MainActivity)) { notDefault(); return@setOnLongClickListener true }
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val label = if (unread) "Mark as read" else "Mark as unread"
                android.app.AlertDialog.Builder(this@MainActivity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle(c.name.ifEmpty { c.address })
                    .setItems(arrayOf(label)) { _, _ ->
                        if (unread && onlyUnread) lingering += c.threadId
                        Thread { if (unread) SmsStore.markThreadRead(this@MainActivity, c.threadId) else SmsStore.markThreadUnread(this@MainActivity, c.threadId) }.start()
                    }
                    .show()
                true
            }
        }
    }

    // ------------------------------------------------------------------ Sync
    private fun syncPage() {
        header(content, "Sync", "Your phone. Your website.")
        val site = card(content)
        site.addView(text("01  ·  Website", 18f, true))
        site.add(text("Where this phone uploads. The token is SMS_TEND_DEVICE_TOKEN from the website's .env file.", 14f, false, MUTED), 8)
        val url = labeledInput(site, "Website URL", settings.serverUrl, "http://192.168.1.10:8120", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val token = labeledInput(site, "Sync token", settings.token, "Paste the device token", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        fun save() { settings.serverUrl = url.text.toString(); settings.token = token.text.toString() }
        site.add(button("Save", false) { save(); syncStatus?.text = "Saved."; SyncService.apply(this) }, 16)
        site.add(button("Sync all SMS", true) { save(); syncAll() }, 10)
        syncStatus = text("", 13f, true, MINT).also { site.add(it, 12) }

        val live = card(content)
        live.addView(text("02  ·  Live sync", 18f, true))
        toggle(live, "Live sync", "Reads, new and sent messages reach the website within seconds.", settings.liveSync) { on ->
            save(); settings.liveSync = on; serviceChanged()
        }
        toggle(live, "Send website replies", "This phone checks the website every 5 seconds and sends what you write there with its SIM.", settings.sendReplies) { on ->
            save(); settings.sendReplies = on; serviceChanged()
        }
        live.add(text("A quiet notification shows while it runs. Every 15 minutes a fallback check runs too, and both start again after a restart.", 13f, false, MUTED), 14)
        serviceChanged(false)
    }

    private fun toggle(parent: LinearLayout, title: String, description: String, on: Boolean, change: (Boolean) -> Unit) {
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
            setOnCheckedChangeListener { _, checked -> change(checked) }
        }
        line.addView(switch, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginStart = dp(12) })
        line.setOnClickListener { switch.toggle() }
        parent.add(line, 16)
    }

    private fun serviceChanged(apply: Boolean = true) {
        if (apply) { ReadSyncJob.schedule(this); SyncService.apply(this) }
        syncStatus?.text = when {
            !hasSmsPermissions() -> "Allow SMS access on the Phone tab first."
            settings.token.isEmpty() -> "Paste the sync token to start."
            settings.liveSync && settings.sendReplies -> "Live sync and replies on."
            settings.liveSync -> "Live sync on."
            settings.sendReplies -> "Replies on. Reads reach the website every 15 minutes."
            else -> "Live sync off. New SMS are still forwarded."
        }
    }

    private fun syncAll() {
        if (!hasSmsPermissions()) { requestPermissions(PERMISSIONS, REQUEST_PERMISSIONS); return }
        syncStatus?.text = "Syncing…"
        Thread {
            val text = try {
                val messages = SmsReader.readAll(this)
                val added = SyncClient(settings).upload(messages)
                "Sent ${messages.size} messages, $added new on the website."
            } catch (e: Exception) {
                "Sync failed: ${e.message ?: e.javaClass.simpleName}"
            }
            main.post { syncStatus?.text = text }
        }.start()
    }

    // ------------------------------------------------------------------ Phone
    private fun phonePage() {
        header(content, "Phone", "Default SMS app and permissions.")
        val isDefault = SmsStore.isDefault(this)
        val d = card(content)
        d.addView(text("Default SMS app", 18f, true))
        d.add(text(if (isDefault) "On  ·  SMS Tend stores and shows your SMS" else "Off  ·  another app handles your SMS", 13f, true, if (isDefault) MINT else MUTED), 8)
        d.add(text(if (isDefault) "What you read on the website is marked read on this phone too. Picture and group messages (MMS) are not supported: switch back to read them."
            else "As the default, SMS Tend stores new SMS itself and applies what you read on the website to this phone. Picture and group messages (MMS) are not supported.", 14f, false, MUTED), 10)
        d.add(if (isDefault) button("Switch back…", false) { DefaultSmsApp.openSettings(this) }
              else button("Make default SMS app", true) { DefaultSmsApp.request(this) }, 14)

        val p = card(content)
        p.addView(text("Permissions", 18f, true))
        permissionLine(p, "SMS", hasSmsPermissions(), "read, receive and send")
        permissionLine(p, "Contacts", granted(Manifest.permission.READ_CONTACTS), "names instead of numbers")
        permissionLine(p, "Add contacts", granted(Manifest.permission.WRITE_CONTACTS), "names you save on the website")
        if (Build.VERSION.SDK_INT >= 33) permissionLine(p, "Notifications", granted(Manifest.permission.POST_NOTIFICATIONS), "new messages and live sync")
        if (PERMISSIONS.any { !granted(it) }) p.add(button("Allow permissions", true) { requestPermissions(PERMISSIONS, REQUEST_PERMISSIONS) }, 16)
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

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == REQUEST_PERMISSIONS) { SyncService.apply(this); showPage() }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == DefaultSmsApp.REQUEST) showPage()
    }

    companion object {
        const val EXTRA_TAB = "tab"
        private const val PAGE = 60
        private const val REQUEST_PERMISSIONS = 1
        private val REQUIRED = listOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        // Asked for too, but optional: contact names (read, and write the names saved on the website) and notifications.
        private val PERMISSIONS = (REQUIRED + Manifest.permission.READ_CONTACTS + Manifest.permission.WRITE_CONTACTS +
            (if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList())).toTypedArray()
    }
}
