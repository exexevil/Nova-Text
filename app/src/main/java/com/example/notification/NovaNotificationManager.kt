package com.example.notification

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.sms.SmsRoleManager
import com.example.domain.model.NovaSettings
import com.example.domain.model.OtpDetectionResult
import com.example.receiver.NotificationActionReceiver
import com.example.util.SafeLogger
import java.util.concurrent.ConcurrentHashMap

/**
 * Native Android notification manager for NOVA Messages.
 * - MessagingStyle normal SMS alerts with Direct Reply, Mark as Read, and Delete (3s Undo)
 * - Compact Smart OTP alerts with Copy Code (sensitive clipboard), Mark as Read, and Delete
 * - Message Reminder & Scheduled-failure alerts
 * - Lock-screen privacy redaction and collision-free PendingIntent request codes
 */
class NovaNotificationManager(
    private val context: Context,
    private val roleManager: SmsRoleManager
) {
    companion object {
        private const val TAG = "NovaNotif"

        const val CHANNEL_MESSAGES = "nova_messages"
        const val CHANNEL_OTP = "nova_otp"
        const val CHANNEL_PENDING_DELETE = "nova_pending_delete"
        const val CHANNEL_REMINDERS = "nova_reminders"

        const val GROUP_MESSAGES = "com.aistudio.novamessages.GROUP_MESSAGES"
        const val KEY_REMOTE_REPLY = "nova_remote_reply_text"

        const val EXTRA_OPEN_THREAD_ID = "extra_open_thread_id"
        const val EXTRA_OPEN_ADDRESS = "extra_open_address"

        private const val SUMMARY_NOTIFICATION_ID = 900_001
        private const val BASE_THREAD_NOTIF_ID = 10_000
        private const val BASE_REMINDER_NOTIF_ID = 800_000

        private const val RC_OFFSET_OPEN = 0
        private const val RC_OFFSET_MARK_READ = 1
        private const val RC_OFFSET_DELETE = 2
        private const val RC_OFFSET_COPY_OTP = 3
        private const val RC_OFFSET_REPLY = 4
        private const val RC_OFFSET_UNDO = 5
    }

    /** Cached snapshot so pressing Undo inside a 3-second window restores the exact notification. */
    data class NotificationSnapshot(
        val threadId: Long,
        val messageId: Long,
        val isMms: Boolean,
        val senderAddress: String,
        val senderDisplay: String,
        val body: String,
        val timestampMs: Long,
        val otpResult: OtpDetectionResult?,
        val subscriptionId: Int
    )

    private val snapshots = ConcurrentHashMap<Int, NotificationSnapshot>()

    fun ensureChannels(settings: NovaSettings) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val messagesChannel = NotificationChannel(
                CHANNEL_MESSAGES,
                context.getString(R.string.channel_messages_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_messages_desc)
                enableVibration(settings.vibrationEnabled)
                setShowBadge(true)
            }

            val otpChannel = NotificationChannel(
                CHANNEL_OTP,
                context.getString(R.string.channel_otp_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_otp_desc)
                enableVibration(settings.vibrationEnabled)
                setShowBadge(true)
            }

            val undoChannel = NotificationChannel(
                CHANNEL_PENDING_DELETE,
                context.getString(R.string.channel_pending_delete_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.channel_pending_delete_desc)
                enableVibration(false)
                setSound(null, null)
                setShowBadge(false)
            }

            val reminderChannel = NotificationChannel(
                CHANNEL_REMINDERS,
                context.getString(R.string.channel_reminders_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.channel_reminders_desc)
                enableVibration(settings.vibrationEnabled)
                setShowBadge(true)
            }

            manager.createNotificationChannels(
                listOf(messagesChannel, otpChannel, undoChannel, reminderChannel)
            )
        }.onFailure { t ->
            SafeLogger.w(TAG, "Failed creating notification channels", t)
        }
    }

    fun notificationIdForThread(threadId: Long): Int =
        BASE_THREAD_NOTIF_ID + (threadId.hashCode() and 0x7FFF)

    private fun requestCodeFor(notifId: Int, offset: Int): Int =
        (notifId * 16) + offset

    @SuppressLint("MissingPermission")
    fun showIncomingMessageNotification(
        threadId: Long,
        messageId: Long,
        senderAddress: String,
        senderDisplay: String,
        body: String,
        timestampMs: Long,
        otpResult: OtpDetectionResult?,
        subscriptionId: Int,
        settings: NovaSettings,
        isMms: Boolean = false
    ) {
        if (!settings.notificationsEnabled || !roleManager.hasNotificationPermission()) return
        ensureChannels(settings)

        val notifId = notificationIdForThread(threadId)
        val snapshot = NotificationSnapshot(
            threadId = threadId,
            messageId = messageId,
            isMms = isMms,
            senderAddress = senderAddress,
            senderDisplay = senderDisplay,
            body = body,
            timestampMs = timestampMs,
            otpResult = otpResult,
            subscriptionId = subscriptionId
        )
        snapshots[notifId] = snapshot

        val otpCode = otpResult?.code
        val isHighConfidenceOtp = settings.otpDetectorEnabled &&
            settings.otpNotificationActionsEnabled &&
            otpResult?.isOtp == true &&
            !otpCode.isNullOrBlank()

        val notification = if (isHighConfidenceOtp) {
            buildOtpNotification(notifId, snapshot, otpCode, settings)
        } else {
            buildRegularSmsNotification(notifId, snapshot, settings)
        }

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }.onFailure { t ->
            SafeLogger.w(TAG, "Failed posting incoming notification", t)
        }
        updateSummaryNotification()
    }

    @SuppressLint("MissingPermission")
    fun showReminderNotification(
        reminderId: Long,
        threadId: Long,
        senderDisplay: String,
        snippet: String,
        settings: NovaSettings
    ) {
        if (!settings.notificationsEnabled || !roleManager.hasNotificationPermission()) return
        ensureChannels(settings)

        val notifId = BASE_REMINDER_NOTIF_ID + (reminderId.toInt() and 0xFFFF)
        val openIntent = buildOpenConversationIntent(
            requestCode = requestCodeFor(notifId, RC_OFFSET_OPEN),
            threadId = threadId,
            address = senderDisplay
        )
        val displayBody = if (settings.showMessagePreviews) {
            snippet
        } else {
            context.getString(R.string.notif_sensitive_hidden_content)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setColor(ContextCompat.getColor(context, R.color.nova_blue))
            .setContentTitle(context.getString(R.string.notif_reminder_title, senderDisplay))
            .setContentText(displayBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(displayBody))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }.onFailure { t ->
            SafeLogger.w(TAG, "Failed posting reminder notification", t)
        }
    }

    @SuppressLint("MissingPermission")
    fun showScheduledFailureNotification(
        scheduledId: Long,
        threadId: Long,
        recipientDisplay: String,
        settings: NovaSettings
    ) {
        if (!settings.notificationsEnabled || !roleManager.hasNotificationPermission()) return
        ensureChannels(settings)
        val notifId = BASE_REMINDER_NOTIF_ID + 50_000 + (scheduledId.toInt() and 0xFFF)
        val openIntent = buildOpenConversationIntent(
            requestCode = requestCodeFor(notifId, RC_OFFSET_OPEN),
            threadId = threadId,
            address = recipientDisplay
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_REMINDERS)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setColor(ContextCompat.getColor(context, R.color.nova_blue))
            .setContentTitle(context.getString(R.string.notif_scheduled_failed_title))
            .setContentText(context.getString(R.string.notif_scheduled_failed_body, recipientDisplay))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }.onFailure { t ->
            SafeLogger.w(TAG, "Failed posting scheduled-failure notification", t)
        }
    }

    private fun buildRegularSmsNotification(
        notifId: Int,
        snap: NotificationSnapshot,
        settings: NovaSettings
    ): android.app.Notification {
        val openIntent = buildOpenConversationIntent(
            requestCode = requestCodeFor(notifId, RC_OFFSET_OPEN),
            threadId = snap.threadId,
            address = snap.senderAddress
        )
        val accentColor = ContextCompat.getColor(context, R.color.nova_blue)

        val displayBody = if (settings.showMessagePreviews) {
            snap.body
        } else {
            context.getString(R.string.notif_sensitive_hidden_content)
        }

        val senderPerson = Person.Builder()
            .setName(snap.senderDisplay)
            .setKey(snap.senderAddress)
            .build()

        val messagingStyle = NotificationCompat.MessagingStyle(
            Person.Builder().setName("You").build()
        )
            .setConversationTitle(null)
            .addMessage(displayBody, snap.timestampMs, senderPerson)

        val remoteInput = RemoteInput.Builder(KEY_REMOTE_REPLY)
            .setLabel(context.getString(R.string.notif_reply_hint))
            .build()

        val replyAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            context.getString(R.string.action_reply),
            buildReplyPendingIntent(notifId, snap)
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()

        val markReadAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_view,
            context.getString(R.string.action_mark_read),
            buildActionPendingIntent(
                requestCode = requestCodeFor(notifId, RC_OFFSET_MARK_READ),
                action = NotificationActionReceiver.ACTION_MARK_READ,
                notifId = notifId,
                snap = snap
            )
        ).build()

        val deleteAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_delete,
            context.getString(R.string.action_delete),
            buildActionPendingIntent(
                requestCode = requestCodeFor(notifId, RC_OFFSET_DELETE),
                action = NotificationActionReceiver.ACTION_DELETE_MESSAGE,
                notifId = notifId,
                snap = snap
            )
        ).build()

        val publicVersion = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(snap.senderDisplay)
            .setContentText(context.getString(R.string.notif_sensitive_hidden_content))
            .setColor(accentColor)
            .build()

        return NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setColor(accentColor)
            .setStyle(messagingStyle)
            .setContentTitle(snap.senderDisplay)
            .setContentText(displayBody)
            .setWhen(snap.timestampMs)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setGroup(GROUP_MESSAGES)
            .setContentIntent(openIntent)
            .setVisibility(
                if (settings.showMessagePreviews) NotificationCompat.VISIBILITY_PRIVATE
                else NotificationCompat.VISIBILITY_SECRET
            )
            .setPublicVersion(publicVersion)
            .addAction(replyAction)
            .addAction(markReadAction)
            .addAction(deleteAction)
            .build()
    }

    private fun buildOtpNotification(
        notifId: Int,
        snap: NotificationSnapshot,
        code: String,
        settings: NovaSettings
    ): android.app.Notification {
        val openIntent = buildOpenConversationIntent(
            requestCode = requestCodeFor(notifId, RC_OFFSET_OPEN),
            threadId = snap.threadId,
            address = snap.senderAddress
        )
        val accentColor = ContextCompat.getColor(context, R.color.nova_blue)

        val shortSummary = if (settings.showMessagePreviews) {
            "${context.getString(R.string.notif_otp_label)}: $code"
        } else {
            context.getString(R.string.notif_otp_hidden_content)
        }

        val expandedBody = if (settings.showMessagePreviews) {
            snap.body
        } else {
            context.getString(R.string.notif_otp_hidden_content)
        }

        val copyIntent = buildActionPendingIntent(
            requestCode = requestCodeFor(notifId, RC_OFFSET_COPY_OTP),
            action = NotificationActionReceiver.ACTION_COPY_OTP,
            notifId = notifId,
            snap = snap,
            otpCode = code
        )

        val copyAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_save,
            context.getString(R.string.action_copy_code),
            copyIntent
        ).build()

        val markReadAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_view,
            context.getString(R.string.action_mark_read),
            buildActionPendingIntent(
                requestCode = requestCodeFor(notifId, RC_OFFSET_MARK_READ),
                action = NotificationActionReceiver.ACTION_MARK_READ,
                notifId = notifId,
                snap = snap
            )
        ).build()

        val deleteAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_delete,
            context.getString(R.string.action_delete),
            buildActionPendingIntent(
                requestCode = requestCodeFor(notifId, RC_OFFSET_DELETE),
                action = NotificationActionReceiver.ACTION_DELETE_MESSAGE,
                notifId = notifId,
                snap = snap
            )
        ).build()

        val publicVersion = NotificationCompat.Builder(context, CHANNEL_OTP)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(snap.senderDisplay)
            .setContentText(context.getString(R.string.notif_otp_hidden_content))
            .setColor(accentColor)
            .build()

        val visibility = if (settings.hideOtpOnLockScreen) {
            NotificationCompat.VISIBILITY_PRIVATE
        } else {
            NotificationCompat.VISIBILITY_PUBLIC
        }

        return NotificationCompat.Builder(context, CHANNEL_OTP)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setColor(accentColor)
            .setContentTitle("${snap.senderDisplay} · ${context.getString(R.string.notif_otp_label)}")
            .setContentText(shortSummary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedBody))
            .setWhen(snap.timestampMs)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setGroup(GROUP_MESSAGES)
            .setContentIntent(openIntent)
            .setVisibility(visibility)
            .setPublicVersion(publicVersion)
            .addAction(copyAction)
            .addAction(markReadAction)
            .addAction(deleteAction)
            .build()
    }

    /**
     * Replaces the message notification with a 3-second Undo pending-deletion state.
     */
    @SuppressLint("MissingPermission")
    fun showPendingDeletionNotification(
        notifId: Int,
        pendingId: Long,
        senderDisplay: String
    ) {
        if (!roleManager.hasNotificationPermission()) return
        val undoIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_UNDO_DELETE
            putExtra(NotificationActionReceiver.EXTRA_PENDING_ID, pendingId)
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
        }
        val undoPending = PendingIntent.getBroadcast(
            context,
            requestCodeFor(notifId, RC_OFFSET_UNDO),
            undoIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_PENDING_DELETE)
            .setSmallIcon(android.R.drawable.ic_menu_delete)
            .setColor(ContextCompat.getColor(context, R.color.nova_blue))
            .setContentTitle(context.getString(R.string.notif_deleting_title))
            .setContentText("$senderDisplay · ${context.getString(R.string.notif_deleting_body)}")
            .setOnlyAlertOnce(true)
            .setOngoing(false)
            .setTimeoutAfter(3_500L)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setProgress(100, 100, true)
            .addAction(
                android.R.drawable.ic_menu_revert,
                context.getString(R.string.action_undo),
                undoPending
            )
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }.onFailure { t ->
            SafeLogger.w(TAG, "Failed showing pending-delete notification", t)
        }
    }

    fun restoreFromSnapshot(notifId: Int, settings: NovaSettings) {
        val snap = snapshots[notifId] ?: return
        showIncomingMessageNotification(
            threadId = snap.threadId,
            messageId = snap.messageId,
            senderAddress = snap.senderAddress,
            senderDisplay = snap.senderDisplay,
            body = snap.body,
            timestampMs = snap.timestampMs,
            otpResult = snap.otpResult,
            subscriptionId = snap.subscriptionId,
            settings = settings,
            isMms = snap.isMms
        )
    }

    fun dismiss(notifId: Int, clearSnapshot: Boolean = true) {
        if (clearSnapshot) snapshots.remove(notifId)
        runCatching {
            NotificationManagerCompat.from(context).cancel(notifId)
        }
        updateSummaryNotification()
    }

    fun dismissForThread(threadId: Long) {
        if (threadId < 0L) return
        dismiss(notificationIdForThread(threadId), clearSnapshot = true)
    }

    @SuppressLint("MissingPermission")
    private fun updateSummaryNotification() {
        if (!roleManager.hasNotificationPermission()) return
        val activeCount = snapshots.size
        if (activeCount < 2) {
            runCatching {
                NotificationManagerCompat.from(context).cancel(SUMMARY_NOTIFICATION_ID)
            }
            return
        }
        val openAppIntent = PendingIntent.getActivity(
            context,
            SUMMARY_NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
        )
        val summary = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setColor(ContextCompat.getColor(context, R.color.nova_blue))
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.notif_summary_messages, activeCount))
            .setGroup(GROUP_MESSAGES)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(SUMMARY_NOTIFICATION_ID, summary)
        }
    }

    private fun buildOpenConversationIntent(
        requestCode: Int,
        threadId: Long,
        address: String
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (threadId >= 0L) putExtra(EXTRA_OPEN_THREAD_ID, threadId)
            if (address.isNotBlank()) putExtra(EXTRA_OPEN_ADDRESS, address)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
        )
    }

    private fun buildReplyPendingIntent(
        notifId: Int,
        snap: NotificationSnapshot
    ): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_REPLY
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
            putExtra(NotificationActionReceiver.EXTRA_THREAD_ID, snap.threadId)
            putExtra(NotificationActionReceiver.EXTRA_MESSAGE_ID, snap.messageId)
            putExtra(NotificationActionReceiver.EXTRA_ADDRESS, snap.senderAddress)
            putExtra(NotificationActionReceiver.EXTRA_SUB_ID, snap.subscriptionId)
        }
        val mutability = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        return PendingIntent.getBroadcast(
            context,
            requestCodeFor(notifId, RC_OFFSET_REPLY),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or mutability
        )
    }

    private fun buildActionPendingIntent(
        requestCode: Int,
        action: String,
        notifId: Int,
        snap: NotificationSnapshot,
        otpCode: String? = null
    ): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            this.action = action
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
            putExtra(NotificationActionReceiver.EXTRA_THREAD_ID, snap.threadId)
            putExtra(NotificationActionReceiver.EXTRA_MESSAGE_ID, snap.messageId)
            putExtra(NotificationActionReceiver.EXTRA_IS_MMS, snap.isMms)
            putExtra(NotificationActionReceiver.EXTRA_ADDRESS, snap.senderAddress)
            putExtra(NotificationActionReceiver.EXTRA_SENDER_DISPLAY, snap.senderDisplay)
            putExtra(NotificationActionReceiver.EXTRA_BODY_PREVIEW, snap.body.take(80))
            if (otpCode != null) putExtra(NotificationActionReceiver.EXTRA_OTP_CODE, otpCode)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
        )
    }

    private fun immutableFlag(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_IMMUTABLE else 0
}
