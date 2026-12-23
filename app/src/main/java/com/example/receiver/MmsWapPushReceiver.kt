package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.example.NovaApplication
import com.example.R
import com.example.util.SafeLogger

/**
 * Handles incoming MMS WAP_PUSH_DELIVER broadcasts required for the Default SMS Role.
 * Validates WAP push payload bytes, triggers immediate incremental provider sync so
 * downloaded MMS records populate in the cache, and posts an accurate incoming-MMS alert.
 */
class MmsWapPushReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "MmsWapPushReceiver"
        private const val MMS_MIME_TYPE = "application/vnd.wap.mms-message"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        val mimeType = intent.type
        if (!MMS_MIME_TYPE.equals(mimeType, ignoreCase = true)) return

        val pduData = runCatching { intent.getByteArrayExtra("data") }.getOrNull()
        if (pduData == null || pduData.isEmpty()) {
            SafeLogger.w(TAG, "Ignoring empty or malformed MMS WAP push payload")
            return
        }

        val subId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            intent.getIntExtra(
                SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
                intent.getIntExtra("subscription", -1)
            )
        } else {
            intent.getIntExtra("subscription", -1)
        }

        val app = context.applicationContext as? NovaApplication ?: return
        goAsyncSafely(scope = app.container.appScope, tag = TAG) {
            val repo = app.container.smsRepository
            repo.requestIncrementalSync(forceFullReconcile = false)

            val settings = repo.settingsRepository.current()
            app.container.notificationManager.showIncomingMessageNotification(
                threadId = -1L,
                messageId = -1L,
                senderAddress = context.getString(R.string.mms_preview_label),
                senderDisplay = context.getString(R.string.mms_incoming_title),
                body = context.getString(R.string.mms_incoming_body),
                timestampMs = System.currentTimeMillis(),
                otpResult = null,
                subscriptionId = subId,
                settings = settings,
                isMms = true
            )
        }
    }
}
