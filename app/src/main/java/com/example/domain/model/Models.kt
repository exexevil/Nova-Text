package com.example.domain.model

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

enum class MessageDirection {
    INCOMING,
    OUTGOING
}

enum class MessageStatus {
    SENDING,
    SENT,
    DELIVERED,
    FAILED,
    RECEIVED
}

data class MmsAttachment(
    val partId: Long,
    val contentType: String,
    val contentUri: String,
    val fileName: String? = null,
    val isImage: Boolean = contentType.startsWith("image/")
)

data class OtpDetectionResult(
    val isOtp: Boolean,
    val code: String? = null,
    val confidence: Float = 0f,
    val matchedLabel: String? = null
)

data class SimInfo(
    val subscriptionId: Int,
    val slotIndex: Int,
    val displayName: String,
    val carrierName: String,
    val phoneNumber: String? = null
)

data class ContactInfo(
    val id: Long,
    val displayName: String,
    val phoneNumber: String,
    val normalizedNumber: String,
    val photoUri: String? = null,
    val label: String? = null
)

data class Message(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val timestamp: Long,
    val direction: MessageDirection,
    val status: MessageStatus,
    val isRead: Boolean,
    val isStarred: Boolean = false,
    val isMms: Boolean = false,
    val subscriptionId: Int = -1,
    val attachments: List<MmsAttachment> = emptyList(),
    val otpResult: OtpDetectionResult? = null
) {
    val compositeKey: String get() = if (isMms) "mms:$id" else "sms:$id"
}

data class Conversation(
    val threadId: Long,
    val address: String,
    val displayName: String,
    val photoUri: String? = null,
    val snippet: String,
    val timestamp: Long,
    val unreadCount: Int,
    val messageCount: Int,
    val isPinned: Boolean = false,
    val isArchived: Boolean = false,
    val isBlocked: Boolean = false,
    val draftText: String? = null,
    val preferredSimSubId: Int? = null,
    val lastMessageIsOutgoing: Boolean = false,
    val lastMessageIsMms: Boolean = false,
    val detectedOtp: OtpDetectionResult? = null
) {
    val isUnread: Boolean get() = unreadCount > 0
}

enum class PendingDeletionType {
    MESSAGE,
    CONVERSATION
}

data class PendingDeletion(
    val id: Long,
    val targetType: PendingDeletionType,
    val threadId: Long,
    val messageId: Long? = null,
    val isMms: Boolean = false,
    val senderDisplay: String,
    val previewSnippet: String,
    val createdAtWallMs: Long,
    val deadlineElapsedMs: Long,
    val notificationId: Int? = null
)

data class BlockedEntry(
    val normalizedNumber: String,
    val displayNumber: String,
    val isSystemBlocked: Boolean,
    val blockedAt: Long = 0L
)

data class NovaSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val otpDetectorEnabled: Boolean = true,
    val otpNotificationActionsEnabled: Boolean = true,
    val hideOtpOnLockScreen: Boolean = true,
    val strictOtpMode: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val showMessagePreviews: Boolean = true,
    val vibrationEnabled: Boolean = true,
    val deliveryReportsEnabled: Boolean = true,
    val autoSaveDraftsEnabled: Boolean = true,
    val preferredSimSubId: Int = -1,
    val defaultSmsOnboardingPresented: Boolean = false
)

data class SearchResult(
    val conversation: Conversation,
    val matchedMessageBody: String? = null,
    val matchedMessageId: Long? = null
)

enum class InboxFilter {
    ALL,
    UNREAD,
    CODES
}

data class SyncState(
    val initialImportCompleted: Boolean = false,
    val isInitialImportRunning: Boolean = false,
    val isSyncing: Boolean = false,
    val importedMessageCount: Int = 0,
    val lastIncrementalSyncAt: Long = 0L,
    val lastFullReconcileAt: Long = 0L,
    val error: String? = null
)
