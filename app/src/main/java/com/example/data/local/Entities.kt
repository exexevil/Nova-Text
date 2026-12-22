package com.example.data.local

import androidx.room.Entity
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
