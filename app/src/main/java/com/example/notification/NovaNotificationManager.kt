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
import java.util.concurrent.ConcurrentHashMap

/**
 * Native Android notification manager for NOVA Messages.
 * Supports:
 * - MessagingStyle normal SMS alerts with Direct Reply, Mark as Read, and Delete (3s Undo)
 * - Compact Smart OTP alerts with Copy Code (sensitive clipboard), Mark as Read, and Delete
 * - Lock-screen privacy redaction
 * - In-place Pending Deletion Undo notification with clean restoration
 */
class NovaNotificationManager(
    private val context: Context,
    private val roleManager: SmsRoleManager
) {
    companion object {
        const val CHANNEL_MESSAGES = "nova_messages"
        const val CHANNEL_OTP = "nova_otp"
        const val CHANNEL_PENDING_DELETE = "nova_pending_delete"

        const val GROUP_MESSAGES = "com.aistudio.novamessages.GROUP_MESSAGES"
        const val KEY_REMOTE_REPLY = "nova_remote_reply_text"

        const val EXTRA_OPEN_THREAD_ID = "extra_open_thread_id"
        const val EXTRA_OPEN_ADDRESS = "extra_open_address"

        private const val SUMMARY_NOTIFICATION_ID = 900_001
        private const val BASE_THREAD_NOTIF_ID = 10_000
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

        manager.createNotificationChannels(listOf(messagesChannel, otpChannel, undoChannel))
    }

    fun notificationIdForThread(threadId: Long): Int =
        BASE_THREAD_NOTIF_ID + (threadId.hashCode() and 0x7FFFF)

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

        val isHighConfidenceOtp = settings.otpDetectorEnabled &&
            settings.otpNotificationActionsEnabled &&
            otpResult?.isOtp == true &&
            !otpResult.code.isNullOrBlank()

        val notification = if (isHighConfidenceOtp) {
            buildOtpNotification(notifId, snapshot, otpResult!!.code!!, settings)
        } else {
            buildRegularSmsNotification(notifId, snapshot, settings)
        }

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }
        updateSummaryNotification()
    }

    private fun buildRegularSmsNotification(
        notifId: Int,
        snap: NotificationSnapshot,
        settings: NovaSettings
    ): android.app.Notification {
        val openIntent = buildOpenConversationIntent(notifId, snap.threadId, snap.senderAddress)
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
                requestCode = notifId + 1,
                action = NotificationActionReceiver.ACTION_MARK_READ,
                notifId = notifId,
                snap = snap
            )
        ).build()

        val deleteAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_delete,
            context.getString(R.string.action_delete),
            buildActionPendingIntent(
                requestCode = notifId + 2,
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
        val openIntent = buildOpenConversationIntent(notifId, snap.threadId, snap.senderAddress)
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
            requestCode = notifId + 3,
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
                requestCode = notifId + 1,
                action = NotificationActionReceiver.ACTION_MARK_READ,
                notifId = notifId,
                snap = snap
            )
        ).build()

        val deleteAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_delete,
            context.getString(R.string.action_delete),
            buildActionPendingIntent(
                requestCode = notifId + 2,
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

        // Prioritize Copy Code, Mark as Read, Delete (compact, max 3 actions per Android guidelines)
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
            notifId + 17,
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
        NotificationManagerCompat.from(context).cancel(notifId)
        updateSummaryNotification()
    }

    fun dismissForThread(threadId: Long) {
        dismiss(notificationIdForThread(threadId), clearSnapshot = true)
    }

    @SuppressLint("MissingPermission")
    private fun updateSummaryNotification() {
        if (!roleManager.hasNotificationPermission()) return
        val activeCount = snapshots.size
        if (activeCount < 2) {
            NotificationManagerCompat.from(context).cancel(SUMMARY_NOTIFICATION_ID)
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
            putExtra(EXTRA_OPEN_THREAD_ID, threadId)
            putExtra(EXTRA_OPEN_ADDRESS, address)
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
        // RemoteInput requires FLAG_MUTABLE on Android 12+ (API 31+)
        val mutability = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        return PendingIntent.getBroadcast(
            context,
            notifId + 9,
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
