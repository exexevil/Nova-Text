package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.example.NovaApplication
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles incoming MMS WAP_PUSH_DELIVER broadcasts required for the Default SMS Role.
 * Surfaces incoming MMS arrival notification cleanly and triggers repository refresh so
 * platform-downloaded MMS records appear immediately.
 */
class MmsWapPushReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        val mimeType = intent.type
        if (mimeType != "application/vnd.wap.mms-message") return

        val pendingResult = goAsync()
        val app = context.applicationContext as? NovaApplication ?: run {
            pendingResult.finish()
            return
        }

        val subId = intent.getIntExtra(
            SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
            intent.getIntExtra("subscription", -1)
        )

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val repo = app.container.smsRepository
                repo.requestIncrementalSync(forceFullReconcile = false)

                val settings = repo.settingsRepository.current()
                app.container.notificationManager.showIncomingMessageNotification(
                    threadId = -1L,
                    messageId = -1L,
                    senderAddress = context.getString(R.string.mms_preview_label),
                    senderDisplay = context.getString(R.string.mms_preview_label),
                    body = context.getString(R.string.mms_attachment_unsupported),
                    timestampMs = System.currentTimeMillis(),
                    otpResult = null,
                    subscriptionId = subId,
                    settings = settings,
                    isMms = true
                )
            } finally {
                pendingResult.finish()
            }
        }
    }
}
