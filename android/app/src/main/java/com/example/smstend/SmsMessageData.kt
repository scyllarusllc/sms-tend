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
    val images: List<Long> = emptyList(), // MMS: picture part ids (content://mms/part/<id>); providerId is then -MMS id
) {
    val isMms get() = providerId < 0

    /** What the website shows: the text, with a camera mark for pictures (the pictures themselves stay on the phone). */
    val webBody get() = if (images.isEmpty()) body else ("📷".repeat(minOf(images.size, 3)) + (if (body.isEmpty()) "" else " $body"))

    fun toJson(deviceId: String): JSONObject = JSONObject()
        .put("deviceId", deviceId)
        .put("address", address)
        .put("body", webBody)
        .put("timestamp", timestamp)
        .put("type", type)
        .put("name", name)
        .put("read", read)
}
