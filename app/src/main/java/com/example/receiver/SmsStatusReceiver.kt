package com.example.receiver

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.example.NovaApplication
import com.example.domain.model.MessageStatus
import com.example.util.SafeLogger
import java.io.File

/**
 * Updates authoritative SMS Provider records and cached status immediately based on
 * real carrier sent/delivery callbacks. Tracks multipart SMS part outcomes accurately and
 * never fakes delivery status before platform confirmation.
 */
class SmsStatusReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "SmsStatusReceiver"

        const val ACTION_SMS_SENT = "com.aistudio.novamessages.ACTION_SMS_SENT"
        const val ACTION_SMS_DELIVERED = "com.aistudio.novamessages.ACTION_SMS_DELIVERED"
        const val ACTION_MMS_SENT = "com.aistudio.novamessages.ACTION_MMS_SENT"

        const val EXTRA_MESSAGE_ID = "extra_message_id"
        const val EXTRA_THREAD_ID = "extra_thread_id"
        const val EXTRA_PART_INDEX = "extra_part_index"
        const val EXTRA_TOTAL_PARTS = "extra_total_parts"
        const val EXTRA_STAGED_PDU_PATH = "extra_staged_pdu_path"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val app = context.applicationContext as? NovaApplication ?: return
        val messageId = intent.getLongExtra(EXTRA_MESSAGE_ID, -1L)
        val partIndex = intent.getIntExtra(EXTRA_PART_INDEX, 0)
        val totalParts = intent.getIntExtra(EXTRA_TOTAL_PARTS, 1)
        val stagedPduPath = intent.getStringExtra(EXTRA_STAGED_PDU_PATH)
        val code = resultCode

        goAsyncSafely(scope = app.container.appScope, tag = TAG) {
            val repo = app.container.smsRepository
            val sync = app.container.syncCoordinator
            val tracker = app.container.multipartStatusTracker

            when (action) {
                ACTION_SMS_SENT -> {
                    if (messageId <= 0L) {
                        SafeLogger.w(TAG, "Ignoring ACTION_SMS_SENT with invalid messageId")
                        return@goAsyncSafely
                    }
                    val finalStatus = tracker.recordSentResult(
                        messageId = messageId,
                        partIndex = partIndex,
                        totalParts = totalParts,
                        success = code == Activity.RESULT_OK
                    ) ?: return@goAsyncSafely

                    if (finalStatus == MessageStatus.SENT) {
                        repo.provider.updateSmsTypeAndStatus(
                            messageId = messageId,
                            type = Telephony.Sms.MESSAGE_TYPE_SENT
                        )
                    } else {
                        repo.provider.updateSmsTypeAndStatus(
                            messageId = messageId,
                            type = Telephony.Sms.MESSAGE_TYPE_FAILED,
                            status = Telephony.Sms.STATUS_FAILED
                        )
                    }
                    sync.updateMessageStatus(messageId, isMms = false, status = finalStatus)
                }

                ACTION_SMS_DELIVERED -> {
                    if (messageId <= 0L) {
                        SafeLogger.w(TAG, "Ignoring ACTION_SMS_DELIVERED with invalid messageId")
                        return@goAsyncSafely
                    }
                    val finalStatus = tracker.recordDeliveryResult(
                        messageId = messageId,
                        partIndex = partIndex,
                        totalParts = totalParts,
                        success = code == Activity.RESULT_OK
                    ) ?: return@goAsyncSafely

                    if (finalStatus == MessageStatus.DELIVERED) {
                        repo.provider.updateSmsTypeAndStatus(
                            messageId = messageId,
                            status = Telephony.Sms.STATUS_COMPLETE
                        )
                    } else {
                        repo.provider.updateSmsTypeAndStatus(
                            messageId = messageId,
                            status = Telephony.Sms.STATUS_FAILED
                        )
                    }
                    sync.updateMessageStatus(messageId, isMms = false, status = finalStatus)
                }

                ACTION_MMS_SENT -> {
                    if (!stagedPduPath.isNullOrBlank()) {
                        runCatching { File(stagedPduPath).delete() }
                    }
                    sync.requestSync(forceFullReconcile = false)
                }
            }
        }
    }
}
