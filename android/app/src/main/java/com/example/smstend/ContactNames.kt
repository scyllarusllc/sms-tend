package com.example.smstend

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import java.util.concurrent.ConcurrentHashMap

/** Looks up the contact name for a number in the phone's address book. Optional: without READ_CONTACTS it returns "". */
class ContactNames(private val context: Context) {
    fun nameFor(address: String): String = cache.getOrPut(address) { lookup(address) }

    /** The name if it was looked up already, without asking the address book (fast enough for the UI thread). */
    fun cached(address: String): String? = cache[address]

    companion object {
        /**
         * Android's PhoneLookup misses short service numbers written two ways ("10086910" in the SMS, "+8610086910" in
         * the address book). Fallback: a saved number that ends with the same digits (at least 5). Returns (contact id, name).
         */
        fun bySuffix(context: Context, address: String): Pair<Long, String>? {
            val digits = address.filter(Char::isDigit).let { d ->
                if (d.length == 13 && d.startsWith("86")) d.substring(2) else if (d.length == 11 && d.startsWith("1") && address.startsWith("+1")) d.substring(1) else d
            }
            if (digits.length < 5) return null
            val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val number = ContactsContract.CommonDataKinds.Phone.NUMBER
            val normalized = ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER
            return context.contentResolver.query(phone,
                arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, number),
                "$normalized LIKE ? OR $number LIKE ?", arrayOf("%$digits", "%$digits"), null)?.use { c ->
                    while (c.moveToNext()) {   // the stored number, digits only, must end with ours after an optional country code
                        val stored = c.getString(2).orEmpty().filter(Char::isDigit)
                        if (stored == digits || (stored.endsWith(digits) && stored.length - digits.length <= 3)) return@use c.getLong(0) to c.getString(1).orEmpty()
                    }
                    null
                }
        }

        /** After the address book changed for this number. */
        fun forget(address: String) { cache.remove(address) }

        // One lookup per number for the life of the app: the address book is slow (tens of ms per number).
        private val cache = ConcurrentHashMap<String, String>()
    }

    private fun lookup(address: String): String {
        if (address.none(Char::isDigit)) return ""
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return ""
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address))
        return try {
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() else "" }
                ?.ifEmpty { null } ?: bySuffix(context, address)?.second.orEmpty()
        } catch (e: Exception) {
            ""
        }
    }
}
