package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversation_meta")
data class ConversationMetaEntity(
    @PrimaryKey val threadId: Long,
    val isPinned: Boolean = false,
    val pinnedAt: Long = 0L,
    val isArchived: Boolean = false,
    val preferredSimSubId: Int? = null,
    val forceUnread: Boolean = false
)

@Entity(tableName = "starred_messages")
data class StarredMessageEntity(
    @PrimaryKey val compositeKey: String,
    val threadId: Long,
    val messageId: Long,
    val isMms: Boolean,
    val starredAt: Long
)

@Entity(tableName = "drafts")
data class DraftEntity(
    @PrimaryKey val threadId: Long,
    val recipientAddress: String,
    val body: String,
    val updatedAt: Long
)

@Entity(tableName = "pending_deletions")
data class PendingDeletionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val targetType: String, // "MESSAGE" or "CONVERSATION"
    val threadId: Long,
    val messageId: Long? = null,
    val isMms: Boolean = false,
    val senderDisplay: String,
    val previewSnippet: String,
    val createdAtWallMs: Long,
    val deadlineElapsedMs: Long,
    val notificationId: Int? = null,
    val committed: Boolean = false
)

@Entity(tableName = "local_blocked")
data class LocalBlockedEntity(
    @PrimaryKey val normalizedNumber: String,
    val displayNumber: String,
    val blockedAt: Long
)

// ==================== Persistent Local SMS/MMS Cache (v2) ====================

@Entity(
    tableName = "cached_conversations",
    indices = [
        Index(value = ["timestamp"], name = "idx_cached_conv_timestamp")
    ]
)
data class CachedConversationEntity(
    @PrimaryKey val threadId: Long,
    val address: String,
    val displayName: String,
    val photoUri: String? = null,
    val snippet: String,
    val timestamp: Long,
    val unreadCount: Int,
    val messageCount: Int,
    val lastMessageIsOutgoing: Boolean,
    val lastMessageIsMms: Boolean,
    val lastMessageKey: String? = null,
    val lastSyncedAt: Long
)

@Entity(
    tableName = "cached_messages",
    indices = [
        Index(value = ["threadId", "timestamp"], name = "idx_cached_msg_thread_ts"),
        Index(value = ["providerId", "isMms"], name = "idx_cached_msg_provider"),
        Index(value = ["timestamp"], name = "idx_cached_msg_timestamp")
    ]
)
data class CachedMessageEntity(
    @PrimaryKey val compositeKey: String, // "sms:<id>" or "mms:<id>"
    val providerId: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val timestamp: Long,
    val direction: String, // "INCOMING" or "OUTGOING"
    val status: String, // MessageStatus.name
    val isRead: Boolean,
    val isMms: Boolean,
    val subscriptionId: Int,
    val updatedAt: Long
)

@Entity(
    tableName = "cached_attachments",
    indices = [
        Index(value = ["messageKey"], name = "idx_cached_att_msg_key"),
        Index(value = ["threadId"], name = "idx_cached_att_thread")
    ]
)
data class CachedAttachmentEntity(
    @PrimaryKey val compositeKey: String, // "mms:<mmsId>:part:<partId>"
    val messageKey: String,
    val threadId: Long,
    val partId: Long,
    val contentType: String,
    val contentUri: String,
    val fileName: String? = null,
    val isImage: Boolean
)

@Entity(tableName = "provider_sync_state")
data class ProviderSyncStateEntity(
    @PrimaryKey val id: Int = 1,
    val initialImportCompleted: Boolean = false,
    val initialImportInProgress: Boolean = false,
    val smsLastSyncedDateMs: Long = 0L,
    val smsLastSyncedId: Long = 0L,
    val mmsLastSyncedDateSec: Long = 0L,
    val mmsLastSyncedId: Long = 0L,
    val smsImportCursorDateMs: Long = Long.MAX_VALUE,
    val smsImportCursorId: Long = Long.MAX_VALUE,
    val mmsImportCursorDateSec: Long = Long.MAX_VALUE,
    val mmsImportCursorId: Long = Long.MAX_VALUE,
    val lastSmsCount: Int = 0,
    val lastMmsCount: Int = 0,
    val lastFullReconcileAt: Long = 0L,
    val lastIncrementalSyncAt: Long = 0L,
    val lastError: String? = null
)
