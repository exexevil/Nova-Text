package com.example.receiver

import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.telephony.TelephonyManager
import com.example.NovaApplication
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Required by Android's Default SMS Role to support "Respond via message" quick replies
 * from incoming phone calls. Uses a lifecycle-bound scope cancelled in onDestroy.
 */
class HeadlessSmsSendService : Service() {

    companion object {
        private const val TAG = "HeadlessSmsService"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == TelephonyManager.ACTION_RESPOND_VIA_MESSAGE) {
            val rawRecipient = runCatching {
                Uri.decode(intent.data?.schemeSpecificPart.orEmpty())
            }.getOrDefault("")
            val recipient = rawRecipient
                .substringBefore('?')
                .substringBefore(';')
                .trim()
            val message = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
            val app = applicationContext as? NovaApplication
            if (recipient.isNotBlank() && message.isNotBlank() && app != null) {
                serviceScope.launch {
                    try {
                        app.container.smsRepository.sendSms(recipient = recipient, body = message)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        SafeLogger.e(TAG, "Quick-response SMS send failed cleanly", t)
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

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
