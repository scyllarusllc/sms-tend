package com.example.smstend

import android.content.Context
import android.os.Build

/** Server URL and token, stored in SharedPreferences. */
class SyncSettings(context: Context) {
    val context: Context = context.applicationContext
    private val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)

    var serverUrl: String
        // Debug: the development website through `adb reverse`. Release: empty until you enter your https address.
        get() = prefs.getString("serverUrl", if (BuildConfig.DEBUG) "http://127.0.0.1:8120" else "") ?: ""
        set(value) {
            val v = value.trim().trimEnd('/')
            if (v != serverUrl) prefs.edit().putBoolean("demoVerified", false).apply()
            prefs.edit().putString("serverUrl", v).apply()
        }

    var token: String
        get() = prefs.getString("token", "") ?: ""
        set(value) {
            if (value.trim() != token) prefs.edit().putBoolean("demoVerified", false).apply()
            prefs.edit().putString("token", value.trim()).apply()
        }

    /** The Google account signed in to smstend.com (the hosted website), or "" for your own server. */
    var googleEmail: String
        get() = prefs.getString("googleEmail", "") ?: ""
        set(value) = prefs.edit().putString("googleEmail", value).apply()

    /** Syncing to smstend.com with a Google account (needs Pro there), rather than to a website of your own. */
    val hosted: Boolean
        get() = token.isNotEmpty() && googleEmail.isNotEmpty() && serverUrl == BuildConfig.HOSTED_URL

    /** Which website and token the first full upload ("Sync all SMS") was done for; a new sign-in uploads everything again. */
    var fullSyncedFor: String
        get() = prefs.getString("fullSyncedFor", "") ?: ""
        set(value) = prefs.edit().putString("fullSyncedFor", value).apply()

    /** The same for the free preview on smstend.com (its newest messages only), so it runs by itself once. */
    var previewedFor: String
        get() = prefs.getString("previewedFor", "") ?: ""
        set(value) = prefs.edit().putString("previewedFor", value).apply()

    /** This connection (website and token), without keeping the token in another place. */
    val connection: String
        get() = serverUrl + "|" + token.hashCode()

    /** True once the demo website ([DEMO_URL]) accepted this token. Google Play's reviewers cannot buy subscriptions, so
     *  the public demo site unlocks Pro; a self-hosted website never does. Reset whenever the address or token changes. */
    var demoVerified: Boolean
        get() = serverUrl == DEMO_URL && prefs.getBoolean("demoVerified", false)
        set(value) = prefs.edit().putBoolean("demoVerified", value).apply()

    /** The user agreed to the upload disclosure (MainActivity.withUploadConsent). Nothing leaves the phone before that:
     *  Google Play's prominent disclosure rule for SMS data. */
    var uploadConsent: Boolean
        get() = prefs.getBoolean("uploadConsent", false)
        set(value) = prefs.edit().putBoolean("uploadConsent", value).apply()

    /** Whether this phone sends the replies written on the website (SyncService). */
    var sendReplies: Boolean
        get() = prefs.getBoolean("sendReplies", false)
        set(value) = prefs.edit().putBoolean("sendReplies", value).apply()

    /** Live sync: SyncService watches the SMS store and uploads reads, arrivals and sends in seconds. On by default. */
    var liveSync: Boolean
        get() = prefs.getBoolean("liveSync", true)
        set(value) = prefs.edit().putBoolean("liveSync", value).apply()

    companion object {
        const val DEMO_URL = "https://smstend.com"
    }

    val deviceId: String
        get() = "${Build.MANUFACTURER} ${Build.MODEL}"
}
