package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.RemoteInput
import com.example.NovaApplication
import com.example.R
import com.example.data.sms.ClipboardHelper
import com.example.data.sms.SendResult
import com.example.notification.NovaNotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles all interactive notification actions reliably even when MainActivity is closed:
 * - Copy Code (secure clipboard with EXTRA_IS_SENSITIVE, no OTP logging)
 * - Direct Reply via RemoteInput (real SMS send)
 * - Mark as Read (authoritative SMS Provider update + dismiss)
 * - Delete with genuine 3-second Undo notification
 * - Undo Delete (cancels pending deletion and restores original notification)
 */
class NotificationActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_COPY_OTP = "com.aistudio.novamessages.ACTION_COPY_OTP"
        const val ACTION_MARK_READ = "com.aistudio.novamessages.ACTION_MARK_READ"
        const val ACTION_REPLY = "com.aistudio.novamessages.ACTION_REPLY"
        const val ACTION_DELETE_MESSAGE = "com.aistudio.novamessages.ACTION_DELETE_MESSAGE"
        const val ACTION_UNDO_DELETE = "com.aistudio.novamessages.ACTION_UNDO_DELETE"

        const val EXTRA_NOTIFICATION_ID = "extra_notif_id"
        const val EXTRA_THREAD_ID = "extra_thread_id"
        const val EXTRA_MESSAGE_ID = "extra_message_id"
        const val EXTRA_IS_MMS = "extra_is_mms"
        const val EXTRA_ADDRESS = "extra_address"
        const val EXTRA_SENDER_DISPLAY = "extra_sender_display"
        const val EXTRA_BODY_PREVIEW = "extra_body_preview"
        const val EXTRA_OTP_CODE = "extra_otp_code"
        const val EXTRA_PENDING_ID = "extra_pending_id"
        const val EXTRA_SUB_ID = "extra_sub_id"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val app = context.applicationContext as? NovaApplication ?: return
        val notifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        val mainHandler = Handler(Looper.getMainLooper())

        when (action) {
            ACTION_COPY_OTP -> {
                val code = intent.getStringExtra(EXTRA_OTP_CODE)
                if (!code.isNullOrBlank()) {
                    ClipboardHelper.copyText(
                        context = context,
                        label = context.getString(R.string.notif_otp_label),
                        text = code,
                        isSensitive = true
                    )
                    mainHandler.post {
                        Toast.makeText(
                            context,
                            context.getString(R.string.notif_code_copied),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                if (notifId > 0) {
                    app.container.notificationManager.dismiss(notifId)
                }
                // Also mark read so the inbox unread badge stays accurate after OTP copy
                val threadId = intent.getLongExtra(EXTRA_THREAD_ID, -1L)
                if (threadId >= 0L) {
                    val pending = goAsync()
                    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                        try {
                            app.container.smsRepository.markThreadRead(threadId)
                        } finally {
                            pending.finish()
                        }
                    }
                }
            }

            ACTION_MARK_READ -> {
                val threadId = intent.getLongExtra(EXTRA_THREAD_ID, -1L)
                val messageId = intent.getLongExtra(EXTRA_MESSAGE_ID, -1L)
                val isMms = intent.getBooleanExtra(EXTRA_IS_MMS, false)
                val pending = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val repo = app.container.smsRepository
                        if (threadId >= 0L) {
                            repo.markThreadRead(threadId)
                        } else if (messageId > 0L) {
                            repo.provider.markMessageAsRead(messageId, isMms)
                            app.container.syncCoordinator.markMessageReadInCache(messageId, isMms)
                        }
                        if (notifId > 0) {
                            app.container.notificationManager.dismiss(notifId)
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }

            ACTION_REPLY -> {
                val replyText = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(NovaNotificationManager.KEY_REMOTE_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                val address = intent.getStringExtra(EXTRA_ADDRESS).orEmpty()
                val threadId = intent.getLongExtra(EXTRA_THREAD_ID, -1L)
                val subId = intent.getIntExtra(EXTRA_SUB_ID, -1).takeIf { it >= 0 }

                if (replyText.isBlank() || address.isBlank()) return

                val pending = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val repo = app.container.smsRepository
                        val result = repo.sendSms(
                            recipient = address,
                            body = replyText,
                            threadId = threadId,
                            preferredSimSubId = subId
                        )
                        if (result is SendResult.Sent) {
                            if (threadId >= 0L) repo.markThreadRead(threadId)
                            if (notifId > 0) app.container.notificationManager.dismiss(notifId)
                        } else {
                            mainHandler.post {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.notif_reply_failed),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }

            ACTION_DELETE_MESSAGE -> {
                val threadId = intent.getLongExtra(EXTRA_THREAD_ID, -1L)
                val messageId = intent.getLongExtra(EXTRA_MESSAGE_ID, -1L)
                val isMms = intent.getBooleanExtra(EXTRA_IS_MMS, false)
                val senderDisplay = intent.getStringExtra(EXTRA_SENDER_DISPLAY).orEmpty()
                val preview = intent.getStringExtra(EXTRA_BODY_PREVIEW).orEmpty()

                if (messageId <= 0L) {
                    if (notifId > 0) app.container.notificationManager.dismiss(notifId)
                    return
                }

                val pending = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val item = app.container.pendingDeletionManager.scheduleMessageDeletion(
                            threadId = threadId,
                            messageId = messageId,
                            isMms = isMms,
                            senderDisplay = senderDisplay,
                            previewSnippet = preview,
                            notificationId = notifId.takeIf { it > 0 }
                        )
                        if (notifId > 0) {
                            app.container.notificationManager.showPendingDeletionNotification(
                                notifId = notifId,
                                pendingId = item.id,
                                senderDisplay = senderDisplay
                            )
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }

            ACTION_UNDO_DELETE -> {
                val pendingId = intent.getLongExtra(EXTRA_PENDING_ID, -1L)
                if (pendingId <= 0L) return

                val pending = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val restored = app.container.pendingDeletionManager.undo(pendingId)
                        if (restored != null) {
                            val targetNotifId = restored.notificationId ?: notifId
                            val settings = app.container.settingsRepository.current()
                            if (targetNotifId > 0) {
                                app.container.notificationManager.restoreFromSnapshot(targetNotifId, settings)
                            }
                            mainHandler.post {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.notif_message_restored),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}
