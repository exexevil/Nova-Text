package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.example.NovaApplication
import com.example.data.sms.PhoneNumberHelper
import com.example.domain.model.Message
import com.example.domain.model.MessageDirection
import com.example.domain.model.MessageStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Handles incoming SMS broadcasts (SMS_DELIVER) when NOVA Messages is the default SMS app.
 * Joins multipart SMS PDUs cleanly, writes to the authoritative Telephony SMS Provider,
 * updates the persistent Room cache immediately, runs local Smart OTP detection,
 * and posts the appropriate notification.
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
                val isViewingThread = app.container.activeOpenThreadId == threadId

                // Write through immediately into persistent Room cache (zero full-history scan)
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

                val blocked = repo.observeBlockedEntries().first()
                val isBlocked = blocked.any { PhoneNumberHelper.sameNumber(it.displayNumber, senderAddress) }
                if (isBlocked) {
                    return@launch
                }

                if (isViewingThread) {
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
