package com.example.receiver

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.example.NovaApplication
import com.example.domain.model.MessageStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Updates authoritative SMS Provider records and cached status immediately based on
 * real carrier sent/delivery callbacks. Never fakes delivery status before platform confirmation.
 */
class SmsStatusReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_SMS_SENT = "com.aistudio.novamessages.ACTION_SMS_SENT"
        const val ACTION_SMS_DELIVERED = "com.aistudio.novamessages.ACTION_SMS_DELIVERED"
        const val ACTION_MMS_SENT = "com.aistudio.novamessages.ACTION_MMS_SENT"

        const val EXTRA_MESSAGE_ID = "extra_message_id"
        const val EXTRA_THREAD_ID = "extra_thread_id"
        const val EXTRA_PART_INDEX = "extra_part_index"
        const val EXTRA_TOTAL_PARTS = "extra_total_parts"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val messageId = intent.getLongExtra(EXTRA_MESSAGE_ID, -1L)
        val app = context.applicationContext as? NovaApplication ?: return
        val code = resultCode

        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val repo = app.container.smsRepository
                val sync = app.container.syncCoordinator
                when (action) {
                    ACTION_SMS_SENT -> {
                        if (code == Activity.RESULT_OK) {
                            repo.provider.updateSmsTypeAndStatus(
                                messageId = messageId,
                                type = Telephony.Sms.MESSAGE_TYPE_SENT
                            )
                            sync.updateMessageStatus(messageId, isMms = false, status = MessageStatus.SENT)
                        } else {
                            repo.provider.updateSmsTypeAndStatus(
                                messageId = messageId,
                                type = Telephony.Sms.MESSAGE_TYPE_FAILED,
                                status = Telephony.Sms.STATUS_FAILED
                            )
                            sync.updateMessageStatus(messageId, isMms = false, status = MessageStatus.FAILED)
                        }
                    }

                    ACTION_SMS_DELIVERED -> {
                        if (code == Activity.RESULT_OK) {
                            repo.provider.updateSmsTypeAndStatus(
                                messageId = messageId,
                                status = Telephony.Sms.STATUS_COMPLETE
                            )
                            sync.updateMessageStatus(messageId, isMms = false, status = MessageStatus.DELIVERED)
                        } else {
                            repo.provider.updateSmsTypeAndStatus(
                                messageId = messageId,
                                status = Telephony.Sms.STATUS_FAILED
                            )
                            sync.updateMessageStatus(messageId, isMms = false, status = MessageStatus.FAILED)
                        }
                    }

                    ACTION_MMS_SENT -> {
                        sync.requestSync(forceFullReconcile = false)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
