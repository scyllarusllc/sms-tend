package com.example.smstend

import android.content.Context
import android.os.Build

/** Server URL and token, stored in SharedPreferences. */
class SyncSettings(context: Context) {
    private val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString("serverUrl", "http://127.0.0.1:8120") ?: ""
        set(value) = prefs.edit().putString("serverUrl", value.trim().trimEnd('/')).apply()

    var token: String
        get() = prefs.getString("token", "") ?: ""
        set(value) = prefs.edit().putString("token", value.trim()).apply()

    /** Whether this phone sends the replies written on the website (SyncService). */
    var sendReplies: Boolean
        get() = prefs.getBoolean("sendReplies", false)
        set(value) = prefs.edit().putBoolean("sendReplies", value).apply()

    /** Live sync: SyncService watches the SMS store and uploads reads, arrivals and sends in seconds. On by default. */
    var liveSync: Boolean
        get() = prefs.getBoolean("liveSync", true)
        set(value) = prefs.edit().putBoolean("liveSync", value).apply()

    val deviceId: String
        get() = "${Build.MANUFACTURER} ${Build.MODEL}"
}
