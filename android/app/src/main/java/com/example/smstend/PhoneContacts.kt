package com.example.smstend

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.util.Log
import org.json.JSONObject

/**
 * Writes the names you save on the website ("Add to contacts") into this phone's address book.
 *
 * Safe by design:
 * - A number that already has a contact on the phone is left alone (reported as "exists").
 * - SMS Tend only renames or removes contacts it created itself; it remembers their ids in its own preferences.
 * Needs WRITE_CONTACTS (asked for with the contacts permission); without it nothing happens.
 */
object PhoneContacts {
    private const val TAG = "SmsTend"
    private const val NOTE = "Added by SMS Tend"

    fun allowed(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Applies the website's changes since the last run. Returns how many it applied. */
    @Synchronized
    fun sync(context: Context): Int {
        val settings = SyncSettings(context)
        if (settings.token.isEmpty() || !settings.uploadConsent || !allowed(context) || !Pro.isActive(context)) return 0   // Pro feature
        val prefs = context.getSharedPreferences("contacts", Context.MODE_PRIVATE)
        val mine = try { JSONObject(prefs.getString("created", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        var since = prefs.getLong("since", 0)
        val client = SyncClient(settings)
        var applied = 0
        for (change in client.savedContacts(since)) {
            val status = try { apply(context, mine, change) } catch (e: Exception) {
                Log.w(TAG, "Contact ${change.key} failed: ${e.message}"); "failed"
            }
            prefs.edit().putString("created", mine.toString()).putLong("since", change.updatedAt).apply()
            since = change.updatedAt
            ContactNames.forget(change.address)
            try { client.reportContact(change.key, status) } catch (e: Exception) { Log.w(TAG, "Reporting contact failed: ${e.message}") }
            applied++
        }
        return applied
    }

    private fun apply(context: Context, mine: JSONObject, c: SavedContact): String {
        val ownId = mine.optLong(c.key, 0).takeIf { it > 0 && exists(context, it) }
        if (c.deleted) {
            if (ownId == null) { mine.remove(c.key); return "removed" }   // nothing of ours to remove
            context.contentResolver.delete(ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, ownId), null, null)
            mine.remove(c.key)
            return "removed"
        }
        if (ownId != null) {
            val values = android.content.ContentValues().apply { put(StructuredName.DISPLAY_NAME, c.name) }
            context.contentResolver.update(ContactsContract.Data.CONTENT_URI, values,
                "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                arrayOf(ownId.toString(), StructuredName.CONTENT_ITEM_TYPE))
            return "updated"
        }
        if (c.address.none(Char::isDigit) || hasContact(context, c.address)) return "exists"   // yours: left alone
        val ops = arrayListOf(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)   // a phone-only contact
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build(),
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                .withValue(StructuredName.DISPLAY_NAME, c.name).build(),
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                .withValue(Phone.NUMBER, c.address)
                .withValue(Phone.TYPE, Phone.TYPE_MOBILE).build(),
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, Note.CONTENT_ITEM_TYPE)
                .withValue(Note.NOTE, NOTE).build(),
        )
        val result = context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        mine.put(c.key, ContentUris.parseId(result[0].uri!!))
        return "added"
    }

    private fun exists(context: Context, rawId: Long): Boolean =
        context.contentResolver.query(ContentUris.withAppendedId(ContactsContract.RawContacts.CONTENT_URI, rawId),
            arrayOf(ContactsContract.RawContacts.DELETED), null, null, null)
            ?.use { it.moveToFirst() && it.getInt(0) == 0 } ?: false

    private fun hasContact(context: Context, address: String): Boolean {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address))
        val found = context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup._ID), null, null, null)
            ?.use { it.moveToFirst() } ?: false
        return found || ContactNames.bySuffix(context, address) != null
    }
}
