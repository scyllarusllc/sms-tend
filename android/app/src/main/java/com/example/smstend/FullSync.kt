package com.example.smstend

import android.content.Context
import android.util.Log

/**
 * "Sync all SMS": every message on the phone to the website. Runs by itself once per sign-in (MainActivity after
 * signing in or on opening, Pro when a subscription reaches smstend.com), so nobody has to press the button;
 * the button stays for sending everything again. Nothing leaves the phone before the upload disclosure is accepted.
 *
 * smstend.com without Pro gets a free preview instead: only the newest [PREVIEW] messages, read only there.
 */
object FullSync {
    @Volatile private var running = false

    /** How many messages a free account on smstend.com sees (the website enforces the same number). */
    const val PREVIEW = 100

    /** Signed in to smstend.com without Pro: upload the preview, not everything. */
    fun preview(context: Context): Boolean = SyncSettings(context).hosted && !Pro.isActive(context)

    /** Whether the automatic first upload should run now. */
    fun due(context: Context): Boolean {
        val settings = SyncSettings(context)
        val done = if (preview(context)) settings.previewedFor else settings.fullSyncedFor
        return settings.token.isNotEmpty() && settings.uploadConsent && done != settings.connection &&
            SmsStore.isDefault(context) &&
            context.checkSelfPermission(android.Manifest.permission.READ_SMS) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /** Uploads everything; call off the main thread. Returns the line to show. */
    fun run(context: Context): String {
        if (running) return "Already syncing…"
        running = true
        val preview = preview(context)
        val settings = SyncSettings(context)
        return try {
            // Every message on the phone, sent in batches (the website takes at most 5000 per request). The preview
            // reads a few more than it sends, since "Me" notes are left out.
            val all = SmsReader.readAll(context, limit = if (preview) PREVIEW * 2 else Int.MAX_VALUE, names = true)
            val messages = if (preview) all.filter { it.address != MeNotes.SENDER }.take(PREVIEW) else all
            val client = SyncClient(settings)
            val added = messages.chunked(2000).sumOf { client.upload(it, preview) }
            if (preview) settings.previewedFor = settings.connection else settings.fullSyncedFor = settings.connection
            if (preview) "Your newest ${messages.size} messages are on smstend.com (free preview, read only)."
            else "Sent ${messages.size} messages, $added new on the website."
        } catch (e: Exception) {
            // A lapsed subscription gets no preview: do not try again by itself each time the app opens.
            if (preview && e.message?.contains("HTTP 402") == true) settings.previewedFor = settings.connection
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
