package com.example.smstend

import android.content.Context
import android.util.Log

/**
 * "Sync all SMS": every message on the phone to the website. Runs by itself once per sign-in (MainActivity after
 * signing in or on opening, Pro when a subscription reaches smstend.com), so nobody has to press the button;
 * the button stays for sending everything again. Nothing leaves the phone before the upload disclosure is accepted.
 */
object FullSync {
    @Volatile private var running = false

    /** Whether the automatic first upload should run now. */
    fun due(context: Context): Boolean {
        val settings = SyncSettings(context)
        return settings.token.isNotEmpty() && settings.uploadConsent && settings.fullSyncedFor != settings.connection &&
            SmsStore.isDefault(context) &&
            context.checkSelfPermission(android.Manifest.permission.READ_SMS) == android.content.pm.PackageManager.PERMISSION_GRANTED && (!settings.hosted || Pro.isActive(context))
    }

    /** Uploads everything; call off the main thread. Returns the line to show. */
    fun run(context: Context): String {
        if (running) return "Already syncing…"
        running = true
        return try {
            val settings = SyncSettings(context)
            // Every message on the phone, sent in batches (the website takes at most 5000 per request).
            val messages = SmsReader.readAll(context, limit = Int.MAX_VALUE, names = true)
            val client = SyncClient(settings)
            val added = messages.chunked(2000).sumOf { client.upload(it) }
            settings.fullSyncedFor = settings.connection
            "Sent ${messages.size} messages, $added new on the website."
        } catch (e: Exception) {
            Log.w("SmsTend", "Full sync failed", e)
            "Sync failed: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            running = false
        }
    }

    /** In the background, if due. */
    fun runIfDue(context: Context) {
        val app = context.applicationContext
        if (due(app)) Thread { run(app) }.start()
    }
}
