package com.example.smstend

import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.telephony.TelephonyManager

/** "Respond via message" from the incoming-call screen. Required for a default SMS app. */
class HeadlessSmsSendService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == TelephonyManager.ACTION_RESPOND_VIA_MESSAGE) {
            val address = recipient(intent.data)
            val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            if (address.isNotEmpty() && text.isNotBlank()) {
                Thread { SmsSender.send(applicationContext, address, text); stopSelf(startId) }.start()
                return START_NOT_STICKY
            }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        /** The number in sms:, smsto:, mms: or mmsto: links (several numbers are joined with ',' or ';'; the first is used). */
        fun recipient(uri: Uri?): String =
            uri?.schemeSpecificPart?.substringBefore('?')?.split(',', ';')?.firstOrNull()?.trim().orEmpty()
    }
}
