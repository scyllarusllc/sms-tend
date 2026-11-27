package com.example.smstend

import org.json.JSONObject

/** One SMS in the shape the website's POST /api/messages expects. */
data class SmsMessageData(
    val address: String,
    val body: String,
    val timestamp: Long,
    val type: String, // "inbox" or "sent"
    val name: String = "", // contact name, "" when unknown or not shared
    val read: Boolean = true, // the phone's READ flag; a newly received SMS is unread
    val providerId: Long = 0, // _ID in the phone's SMS store (0 = not stored there); never sent
    val threadId: Long = 0, // THREAD_ID in the phone's SMS store; never sent
) {
    fun toJson(deviceId: String): JSONObject = JSONObject()
        .put("deviceId", deviceId)
        .put("address", address)
        .put("body", body)
        .put("timestamp", timestamp)
        .put("type", type)
        .put("name", name)
        .put("read", read)
}
