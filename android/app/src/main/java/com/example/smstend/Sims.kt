package com.example.smstend

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager

/**
 * Dual SIM: which SIM sends a message.
 *
 * Each conversation remembers the SIM you chose for it. Until you choose, it answers with the SIM the other person
 * last wrote to (so a reply goes out on the number they know), and otherwise the phone's default SMS SIM.
 * Replies written on the website follow the same rule. With one SIM all of this is invisible.
 */
object Sims {
    data class Sim(val id: Int, val slot: Int, val label: String, val number: String) {
        /** "SIM 1 · +1 843…" style label for the composer and menus. */
        val title get() = if (number.isNotEmpty()) "$label · $number" else label
    }

    private fun prefs(context: Context) = context.getSharedPreferences("sims", Context.MODE_PRIVATE)

    fun canRead(context: Context) =
        context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    /** The SIMs that are on now, by slot. Empty when the phone-state permission is missing. */
    @SuppressLint("MissingPermission")
    fun active(context: Context): List<Sim> {
        if (!canRead(context)) return emptyList()
        val manager = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        return runCatching { manager.activeSubscriptionInfoList.orEmpty() }.getOrDefault(emptyList())
            .sortedBy { it.simSlotIndex }
            .map { info ->
                val number = runCatching {
                    if (android.os.Build.VERSION.SDK_INT >= 33) manager.getPhoneNumber(info.subscriptionId) else @Suppress("DEPRECATION") info.number
                }.getOrNull().orEmpty()
                Sim(info.subscriptionId, info.simSlotIndex, info.displayName?.toString()?.ifBlank { null } ?: "SIM ${info.simSlotIndex + 1}", number)
            }
    }

    fun dual(context: Context) = active(context).size > 1

    private fun key(address: String) = "sim:" + Organize.key(address)

    /** The SIM to send to `address` with: your choice for this conversation, the SIM they last wrote to, or the default. */
    fun forAddress(context: Context, address: String): Int {
        val sims = active(context)
        if (sims.size <= 1) return sims.firstOrNull()?.id ?: SubscriptionManager.getDefaultSmsSubscriptionId()
        val ids = sims.map { it.id }.toSet()
        prefs(context).getInt(key(address), -1).takeIf { it in ids }?.let { return it }
        lastReceivedOn(context, address)?.takeIf { it in ids }?.let { return it }
        return SubscriptionManager.getDefaultSmsSubscriptionId().takeIf { it in ids } ?: sims.first().id
    }

    fun choose(context: Context, address: String, subId: Int) = prefs(context).edit().putInt(key(address), subId).apply()

    /** The SIM their newest SMS to this phone arrived on, if the phone recorded it. */
    private fun lastReceivedOn(context: Context, address: String): Int? = runCatching {
        val threadId = SmsStore.threadIdFor(context, address)
        context.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms.SUBSCRIPTION_ID),
            "${Telephony.Sms.THREAD_ID}=?", arrayOf(threadId.toString()), "${Telephony.Sms.DATE} DESC LIMIT 1")?.use { c ->
            if (c.moveToFirst()) c.getInt(0).takeIf { it >= 0 } else null
        }
    }.getOrNull()

    /** The SmsManager for one SIM (the default one for an unknown id). */
    fun manager(context: Context, subId: Int): SmsManager {
        val base = if (android.os.Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
        return if (subId >= 0 && subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) base.createForSubscriptionId(subId) else base
    }
}
