package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.example.NovaApplication
import com.example.data.sms.PhoneNumberHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Handles incoming SMS broadcasts (SMS_DELIVER) when NOVA Messages is the default SMS app.
 * Joins multipart SMS PDUs cleanly, writes to the authoritative Telephony SMS Provider,
 * runs local Smart OTP detection, and posts the appropriate notification.
 */
class SmsDeliverReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val pendingResult = goAsync()
        val app = context.applicationContext as? NovaApplication ?: run {
            pendingResult.finish()
            return
        }

        val senderAddress = messages.firstOrNull()?.displayOriginatingAddress
            ?: messages.firstOrNull()?.originatingAddress
            ?: return pendingResult.finish()

        // Concatenate multipart SMS bodies in order
        val fullBody = buildString {
            for (part in messages) {
                append(part.displayMessageBody ?: part.messageBody ?: "")
            }
        }
        val timestamp = messages.firstOrNull()?.timestampMillis
            ?.takeIf { it > 0L } ?: System.currentTimeMillis()
        val subId = intent.getIntExtra(
            SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX,
            intent.getIntExtra("subscription", -1)
        )

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val repo = app.container.smsRepository
                val inserted = repo.provider.insertIncomingSms(
                    address = senderAddress,
                    body = fullBody,
                    timestampMs = timestamp,
                    subscriptionId = subId
                ) ?: return@launch

                val (messageId, threadId) = inserted
                repo.notifyDataChanged()

                // Check if sender is blocked locally or in Android's BlockedNumber list
                val blocked = repo.observeBlockedEntries().first()
                val isBlocked = blocked.any { PhoneNumberHelper.sameNumber(it.displayNumber, senderAddress) }
                if (isBlocked) {
                    return@launch
                }

                // Skip heads-up notification if user is actively viewing this exact thread
                if (app.container.activeOpenThreadId == threadId) {
                    repo.markThreadRead(threadId)
                    return@launch
                }

                val settings = repo.settingsRepository.current()
                val otp = if (settings.otpDetectorEnabled) {
                    repo.otpEngine.detect(
                        messageBody = fullBody,
                        sender = senderAddress,
                        strictMode = settings.strictOtpMode
                    ).takeIf { it.isOtp }
                } else null

                val contactName = repo.contactRepository.resolveSync(senderAddress)?.displayName
                    ?: senderAddress

                app.container.notificationManager.showIncomingMessageNotification(
                    threadId = threadId,
                    messageId = messageId,
                    senderAddress = senderAddress,
                    senderDisplay = contactName,
                    body = fullBody,
                    timestampMs = timestamp,
                    otpResult = otp,
                    subscriptionId = subId,
                    settings = settings,
                    isMms = false
                )
            } finally {
                pendingResult.finish()
            }
        }
    }
}
