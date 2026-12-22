package com.example.receiver

import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.telephony.TelephonyManager
import com.example.NovaApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Required by Android's Default SMS Role to support "Respond via message" quick replies
 * from incoming phone calls.
 */
class HeadlessSmsSendService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == TelephonyManager.ACTION_RESPOND_VIA_MESSAGE) {
            val uri: Uri? = intent.data
            val recipient = uri?.schemeSpecificPart?.substringBefore('?')?.trim().orEmpty()
            val message = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            val app = applicationContext as? NovaApplication
            if (recipient.isNotBlank() && message.isNotBlank() && app != null) {
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        app.container.smsRepository.sendSms(recipient = recipient, body = message)
                    } finally {
                        stopSelf(startId)
                    }
                }
                return START_NOT_STICKY
            }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
