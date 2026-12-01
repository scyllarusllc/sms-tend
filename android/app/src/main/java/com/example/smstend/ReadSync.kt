package com.example.smstend

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import org.json.JSONObject

/**
 * Keeps the website's read state in step with the phone, without "Sync all SMS":
 * - [run]: reads the newest messages, compares each READ flag (and whether it is new) with what was uploaded last
 *   time, and uploads only the ones that changed. SyncService calls it when the SMS store changes; ReadSyncJob every
 *   15 minutes as a fallback.
 * - [applyWebReads]: when SMS Tend is the default SMS app, applies what you read or marked unread on the website to
 *   the phone's own READ flags, then [run] uploads them so the website follows the phone again.
 */
object ReadSync {
    private const val TAG = "SmsTend"
    private const val WINDOW = 300   // newest messages compared each time

    // SMS is used only while SMS Tend is the default SMS app (Google Play's SMS policy); live sync is Pro.
    private fun ready(context: Context, settings: SyncSettings) = settings.token.isNotEmpty() && settings.uploadConsent &&
        Pro.isActive(context) && SmsStore.isDefault(context) && context.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    @Synchronized
    fun run(context: Context): Int {
        val settings = SyncSettings(context)
        if (!ready(context, settings)) return 0
        val messages = SmsReader.readAll(context, WINDOW)
        val prefs = context.getSharedPreferences("readsync", Context.MODE_PRIVATE)
        val seen = try { JSONObject(prefs.getString("seen", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        val changed = messages.filter { seen.optInt(key(it), -1) != flag(it) }
        if (changed.isNotEmpty()) SyncClient(settings).upload(changed)   // throws: nothing is remembered, retried next time
        val next = JSONObject()
        messages.forEach { next.put(key(it), flag(it)) }
        prefs.edit().putString("seen", next.toString()).apply()
        if (changed.isNotEmpty()) Log.i(TAG, "Uploaded ${changed.size} new or changed messages")
        return changed.size
    }

    @Synchronized
    fun applyWebReads(context: Context): Int {
        val settings = SyncSettings(context)
        if (!ready(context, settings) || !SmsStore.isDefault(context)) return 0
        var changed = 0
        for (mark in SyncClient(settings).readMarks()) {
            // Private mode: the website only has the encrypted message; open it for the number and text.
            var address = mark.address; var body = mark.body
            if (PrivateMode.isEncrypted(body)) {
                val inner = runCatching { org.json.JSONObject(PrivateMode.open(context, body)) }.getOrNull() ?: continue
                address = inner.optString("a"); body = inner.optString("b")
            }
            changed += SmsStore.setRead(context, address, body, mark.timestamp, mark.read)
        }
        return changed
    }

    private fun key(m: SmsMessageData) = "${m.type}|${m.address}|${m.timestamp}|${m.body.hashCode()}"
    private fun flag(m: SmsMessageData) = if (m.read) 1 else 0
}
