package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.example.NovaApplication
import com.example.data.sms.PhoneNumberHelper
import com.example.domain.model.Message
import com.example.domain.model.MessageDirection
import com.example.domain.model.MessageStatus
import com.example.util.SafeLogger
import kotlinx.coroutines.flow.first

/**
 * Handles incoming SMS broadcasts (SMS_DELIVER) when NOVA Messages is the default SMS app.
 * Joins multipart SMS PDUs cleanly, writes to the authoritative Telephony SMS Provider,
 * updates the persistent Room cache immediately, runs local Smart OTP detection,
 * and posts the appropriate notification inside a bounded, exception-safe coroutine.
 */
class SmsDeliverReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "SmsDeliverReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return

        val messages = runCatching {
            Telephony.Sms.Intents.getMessagesFromIntent(intent)
        }.getOrElse { t ->
            SafeLogger.e(TAG, "Failed extracting SMS PDUs from intent", t)
            return
        }
        if (messages.isNullOrEmpty()) return

        val senderAddress = messages.firstOrNull()?.displayOriginatingAddress
            ?.takeIf { it.isNotBlank() }
            ?: messages.firstOrNull()?.originatingAddress?.takeIf { it.isNotBlank() }
            ?: return

        val fullBody = buildString {
            for (part in messages) {
                append(part.displayMessageBody ?: part.messageBody ?: "")
            }
        }
        val timestamp = messages.firstOrNull()?.timestampMillis
            ?.takeIf { it > 0L } ?: System.currentTimeMillis()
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
            val inserted = repo.provider.insertIncomingSms(
                address = senderAddress,
                body = fullBody,
                timestampMs = timestamp,
                subscriptionId = subId
            ) ?: return@goAsyncSafely

            val (messageId, threadId) = inserted
            val isViewingThread = app.container.activeOpenThreadId == threadId

            app.container.syncCoordinator.upsertLocalMessage(
                Message(
                    id = messageId,
                    threadId = threadId,
                    address = senderAddress,
                    body = fullBody,
                    timestamp = timestamp,
                    direction = MessageDirection.INCOMING,
                    status = MessageStatus.RECEIVED,
                    isRead = isViewingThread,
                    isMms = false,
                    subscriptionId = subId
                )
            )

            val blocked = runCatching { repo.observeBlockedEntries().first() }.getOrDefault(emptyList())
            val isBlocked = blocked.any { PhoneNumberHelper.sameNumber(it.displayNumber, senderAddress) }
            if (isBlocked) return@goAsyncSafely

            if (isViewingThread) {
                repo.markThreadRead(threadId)
                return@goAsyncSafely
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
        }
    }
}
