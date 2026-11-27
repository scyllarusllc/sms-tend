package com.example.smstend

import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.provider.Telephony

/** Asking Android to make SMS Tend the default SMS app (you confirm in a system dialog), and switching back. */
object DefaultSmsApp {
    const val REQUEST = 7

    fun request(activity: Activity) {
        val intent = if (Build.VERSION.SDK_INT >= 29) {
            val roles = activity.getSystemService(RoleManager::class.java)
            if (!roles.isRoleAvailable(RoleManager.ROLE_SMS)) return
            roles.createRequestRoleIntent(RoleManager.ROLE_SMS)
        } else {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, activity.packageName)
        }
        activity.startActivityForResult(intent, REQUEST)
    }

    /** Android has no "give it back" call: open the default apps settings and pick your usual messaging app there. */
    fun openSettings(activity: Activity) =
        activity.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
}
