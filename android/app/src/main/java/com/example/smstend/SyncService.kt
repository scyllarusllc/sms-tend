package com.example.smstend

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Telephony
import android.util.Log

/**
 * Live sync. A foreground service (type remoteMessaging, so Android keeps it alive; a quiet notification shows it):
 * - watches the phone's SMS store: a message read, received or sent on the phone reaches the website in seconds;
 * - with "Send replies" on, asks the website every 5 seconds for replies to send with this phone's SIM;
 * - when SMS Tend is the default SMS app, applies what you read on the website to the phone (every 15 seconds);
 * - writes names you save on the website into the address book (every 15 seconds, see PhoneContacts).
 */
/** What the last sync attempt did, kept so the Sync tab can show a failure and how to fix it. */
object SyncHealth {
    private fun prefs(c: Context) = c.getSharedPreferences("synchealth", Context.MODE_PRIVATE)
    fun ok(c: Context) = prefs(c).edit().putLong("ok", System.currentTimeMillis()).remove("error").apply()
    fun failed(c: Context, kind: String, detail: String) =
        prefs(c).edit().putString("error", kind).putString("detail", detail.take(300)).putLong("errorAt", System.currentTimeMillis()).apply()
    fun lastOk(c: Context) = prefs(c).getLong("ok", 0)
    fun error(c: Context): Triple<String, String, Long>? = prefs(c).getString("error", null)?.let {
        Triple(it, prefs(c).getString("detail", "") ?: "", prefs(c).getLong("errorAt", 0))
    }
}

class SyncService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var settings: SyncSettings
    private var ticks = 0

    // The website said this account has no Pro (HTTP 402): stop asking every few seconds, and say so in the notification.
    @Volatile private var pausedUntil = 0L
    private var retryDelay = RETRY_MIN_MILLIS

    private fun paused() = System.currentTimeMillis() < pausedUntil

    /** Returns true when [e] was the website refusing for lack of Pro (and pauses all calls for a while). */
    private fun needsPro(e: Exception): Boolean {
        if (e.message?.contains("HTTP 402") != true) return false
        SyncHealth.failed(this, "pro", e.message.orEmpty())
        if (!paused()) {
            pausedUntil = System.currentTimeMillis() + PAUSE_MILLIS
            Log.w(TAG, "smstend.com says this account has no Pro; sync paused for ${PAUSE_MILLIS / 60000} minutes")
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(needsPro = true))
        }
        return true
    }

    private fun resumeNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private val upload = object : Runnable {
        override fun run() {
            if (paused()) { handler.postDelayed(this, pausedUntil - System.currentTimeMillis() + 1000); return }
            try {
                ReadSync.run(this@SyncService)
                SyncHealth.ok(this@SyncService)
                if (pausedUntil != 0L) { pausedUntil = 0; resumeNotification() }
                retryDelay = RETRY_MIN_MILLIS
            } catch (e: Exception) {
                if (needsPro(e)) { handler.postDelayed(this, PAUSE_MILLIS); return }
                // No network, or the website is down: nothing was marked as uploaded, so try again soon (up to 5 minutes apart)
                // instead of waiting for the next change or the 15-minute job.
                SyncHealth.failed(this@SyncService, "network", e.message.orEmpty())
                Log.w(TAG, "Live sync failed, retrying in ${retryDelay / 1000}s: ${e.message}")
                handler.removeCallbacks(this)
                handler.postDelayed(this, retryDelay)
                retryDelay = minOf(retryDelay * 2, RETRY_MAX_MILLIS)
            }
        }
    }

    private val observer by lazy {
        object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                // A read, an arrival or a send often changes the store several times: wait for it to settle.
                handler.removeCallbacks(upload)
                handler.postDelayed(upload, SETTLE_MILLIS)
            }
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            if (paused()) { handler.postDelayed(this, POLL_MILLIS); return }
            if (settings.sendReplies) {
                try {
                    SyncClient(settings).claimReplies().forEach { SmsSender.send(this@SyncService, it.address, it.body, it.id) }
                } catch (e: Exception) {
                    if (!needsPro(e)) Log.w(TAG, "Checking for replies failed: ${e.message}")
                }
            }
            if (ticks++ % 3 == 0) {
                try { ReadSync.applyWebReads(this@SyncService) } catch (e: Exception) { if (!needsPro(e)) Log.w(TAG, "Website reads failed: ${e.message}") }
                try { MeNotes.pull(this@SyncService) } catch (e: Exception) { if (!needsPro(e)) Log.w(TAG, "My notes failed: ${e.message}") }
                try { Organize.pull(this@SyncService) } catch (e: Exception) { if (!needsPro(e)) Log.w(TAG, "Pins and folders failed: ${e.message}") }
                try { Organize.cleanOldCodes(this@SyncService) } catch (e: Exception) { if (!needsPro(e)) Log.w(TAG, "Code clean-up failed: ${e.message}") }
                try { PhoneContacts.sync(this@SyncService) } catch (e: Exception) { if (!needsPro(e)) Log.w(TAG, "Contacts failed: ${e.message}") }
            }
            handler.postDelayed(this, POLL_MILLIS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        settings = SyncSettings(this)
        thread = HandlerThread("sync").apply { start() }
        handler = Handler(thread.looper)
        contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
        contentResolver.registerContentObserver(Telephony.Mms.CONTENT_URI, true, observer)   // picture messages too
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        handler.removeCallbacks(poll)
        handler.post(poll)
        handler.post(upload)   // catch up on what changed while it was off
        return START_STICKY
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(observer)
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(needsPro: Boolean = false): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.sync_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, 1), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(if (needsPro) getString(R.string.sync_notification_pro) else getString(if (settings.sendReplies) R.string.sync_notification_replies else R.string.sync_notification))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "SmsTend"
        private const val CHANNEL = "sync"
        private const val NOTIFICATION_ID = 1
        private const val POLL_MILLIS = 5_000L
        private const val SETTLE_MILLIS = 2_000L
        private const val PAUSE_MILLIS = 10 * 60_000L
        private const val RETRY_MIN_MILLIS = 15_000L
        private const val RETRY_MAX_MILLIS = 5 * 60_000L

        fun wanted(context: Context): Boolean {
            val s = SyncSettings(context)
            // Pro only, and only while SMS Tend is the default SMS app (Google Play's SMS policy).
            return (s.liveSync || s.sendReplies) && s.token.isNotEmpty() && s.uploadConsent && Pro.isActive(context) && SmsStore.isDefault(context) &&
                context.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        }

        /** Starts or stops the service to match the settings. */
        fun apply(context: Context) {
            val intent = Intent(context, SyncService::class.java)
            if (wanted(context)) context.startForegroundService(intent) else context.stopService(intent)
        }
    }
}
