package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationMetaDao {
    @Query("SELECT * FROM conversation_meta")
    fun observeAll(): Flow<List<ConversationMetaEntity>>

    @Query("SELECT * FROM conversation_meta")
    suspend fun getAll(): List<ConversationMetaEntity>

    @Query("SELECT * FROM conversation_meta WHERE threadId = :threadId LIMIT 1")
    suspend fun getByThreadId(threadId: Long): ConversationMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(meta: ConversationMetaEntity)

    @Query("DELETE FROM conversation_meta WHERE threadId = :threadId")
    suspend fun delete(threadId: Long)
}

@Dao
interface StarredMessageDao {
    @Query("SELECT compositeKey FROM starred_messages WHERE threadId = :threadId")
    fun observeKeysForThread(threadId: Long): Flow<List<String>>

    @Query("SELECT * FROM starred_messages WHERE compositeKey = :key LIMIT 1")
    suspend fun get(key: String): StarredMessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: StarredMessageEntity)

    @Query("DELETE FROM starred_messages WHERE compositeKey = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM starred_messages WHERE threadId = :threadId")
    suspend fun deleteForThread(threadId: Long)
}

@Dao
interface DraftDao {
    @Query("SELECT * FROM drafts")
    fun observeAll(): Flow<List<DraftEntity>>

    @Query("SELECT * FROM drafts WHERE threadId = :threadId LIMIT 1")
    suspend fun getByThreadId(threadId: Long): DraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(draft: DraftEntity)

    @Query("DELETE FROM drafts WHERE threadId = :threadId")
    suspend fun delete(threadId: Long)
}

@Dao
interface PendingDeletionDao {
    @Query("SELECT * FROM pending_deletions WHERE committed = 0 ORDER BY createdAtWallMs ASC")
    fun observeActive(): Flow<List<PendingDeletionEntity>>

    @Query("SELECT * FROM pending_deletions WHERE committed = 0 ORDER BY createdAtWallMs ASC")
    suspend fun getActive(): List<PendingDeletionEntity>

    @Query("SELECT * FROM pending_deletions WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): PendingDeletionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: PendingDeletionEntity): Long

    @Query("DELETE FROM pending_deletions WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM pending_deletions")
    suspend fun clearAll()
}

@Dao
interface LocalBlockedDao {
    @Query("SELECT * FROM local_blocked ORDER BY blockedAt DESC")
    fun observeAll(): Flow<List<LocalBlockedEntity>>

    @Query("SELECT * FROM local_blocked")
    suspend fun getAll(): List<LocalBlockedEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: LocalBlockedEntity)

    @Query("DELETE FROM local_blocked WHERE normalizedNumber = :normalized")
    suspend fun delete(normalized: String)
}

// ==================== Persistent Local SMS/MMS Cache DAOs ====================

@Dao
interface CachedConversationDao {
    @Query("SELECT * FROM cached_conversations ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<CachedConversationEntity>>

    @Query("SELECT * FROM cached_conversations ORDER BY timestamp DESC")
    suspend fun getAll(): List<CachedConversationEntity>

    @Query("SELECT * FROM cached_conversations WHERE threadId = :threadId LIMIT 1")
    suspend fun getByThreadId(threadId: Long): CachedConversationEntity?

    @Query("SELECT threadId FROM cached_conversations")
    suspend fun getAllThreadIds(): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CachedConversationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CachedConversationEntity>)

    @Query("UPDATE cached_conversations SET unreadCount = 0 WHERE threadId = :threadId")
    suspend fun markThreadRead(threadId: Long)

    @Query("UPDATE cached_conversations SET unreadCount = 0")
    suspend fun markAllRead()

    @Query("UPDATE cached_conversations SET unreadCount = :unreadCount WHERE threadId = :threadId")
    suspend fun updateUnreadCount(threadId: Long, unreadCount: Int)

    @Query("UPDATE cached_conversations SET displayName = :displayName, photoUri = :photoUri WHERE threadId = :threadId")
    suspend fun updateContactInfo(threadId: Long, displayName: String, photoUri: String?)

    @Query("DELETE FROM cached_conversations WHERE threadId = :threadId")
    suspend fun deleteByThreadId(threadId: Long)

    @Query("DELETE FROM cached_conversations WHERE threadId IN (:threadIds)")
    suspend fun deleteByThreadIds(threadIds: List<Long>)

    @Query("DELETE FROM cached_conversations")
    suspend fun clearAll()
}

data class ThreadUnreadCountRow(
    val threadId: Long,
    val unreadCount: Int
)

data class CachedMessageSearchRow(
    val providerId: Long,
    val threadId: Long,
    val body: String
)

@Dao
interface CachedMessageDao {
    @Query(
        "SELECT * FROM cached_messages " +
            "WHERE threadId = :threadId " +
            "ORDER BY timestamp DESC, providerId DESC " +
            "LIMIT :limit"
    )
    fun observeLatestForThread(threadId: Long, limit: Int): Flow<List<CachedMessageEntity>>

    @Query("SELECT COUNT(*) FROM cached_messages WHERE threadId = :threadId")
    fun observeCountForThread(threadId: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM cached_messages")
    suspend fun getTotalCount(): Int

    @Query("SELECT COUNT(*) FROM cached_messages WHERE threadId = :threadId")
    suspend fun getCountForThread(threadId: Long): Int

    @Query("SELECT COUNT(*) FROM cached_messages WHERE threadId = :threadId AND isRead = 0 AND direction = 'INCOMING'")
    suspend fun getUnreadCountForThread(threadId: Long): Int

    @Query("SELECT threadId, COUNT(*) AS unreadCount FROM cached_messages WHERE isRead = 0 AND direction = 'INCOMING' GROUP BY threadId")
    suspend fun getUnreadCountsByThread(): List<ThreadUnreadCountRow>

    @Query(
        "SELECT * FROM cached_messages " +
            "WHERE threadId = :threadId " +
            "ORDER BY timestamp DESC, providerId DESC " +
            "LIMIT 1"
    )
    suspend fun getLatestForThread(threadId: Long): CachedMessageEntity?

    @Query("SELECT * FROM cached_messages WHERE compositeKey = :compositeKey LIMIT 1")
    suspend fun getByKey(compositeKey: String): CachedMessageEntity?

    @Query("SELECT DISTINCT threadId FROM cached_messages")
    suspend fun getDistinctThreadIds(): List<Long>

    @Query("SELECT compositeKey FROM cached_messages WHERE isMms = :isMms")
    suspend fun getAllKeysByType(isMms: Boolean): List<String>

    @Query("SELECT compositeKey FROM cached_messages WHERE isMms = :isMms AND isRead = 0")
    suspend fun getUnreadKeysByType(isMms: Boolean): List<String>

    @Query("SELECT DISTINCT threadId FROM cached_messages WHERE compositeKey IN (:keys)")
    suspend fun getThreadIdsForKeys(keys: List<String>): List<Long>

    @Query(
        "SELECT providerId, threadId, body FROM cached_messages " +
            "WHERE body LIKE '%' || :query || '%' ESCAPE '\\' " +
            "ORDER BY timestamp DESC LIMIT :limit"
    )
    suspend fun searchBody(query: String, limit: Int = 80): List<CachedMessageSearchRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CachedMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CachedMessageEntity>)

    @Query("UPDATE cached_messages SET status = :status, updatedAt = :updatedAt WHERE compositeKey = :compositeKey")
    suspend fun updateStatus(compositeKey: String, status: String, updatedAt: Long)

    @Query("UPDATE cached_messages SET isRead = :isRead, updatedAt = :updatedAt WHERE compositeKey = :compositeKey")
    suspend fun updateReadState(compositeKey: String, isRead: Boolean, updatedAt: Long)

    @Query("UPDATE cached_messages SET isRead = :isRead, updatedAt = :updatedAt WHERE compositeKey IN (:keys)")
    suspend fun updateReadStateForKeys(keys: List<String>, isRead: Boolean, updatedAt: Long)

    @Query("UPDATE cached_messages SET isRead = 1, updatedAt = :updatedAt WHERE threadId = :threadId AND isRead = 0")
    suspend fun markThreadRead(threadId: Long, updatedAt: Long)

    @Query("UPDATE cached_messages SET isRead = 1, updatedAt = :updatedAt WHERE isRead = 0")
    suspend fun markAllRead(updatedAt: Long)

    @Query("DELETE FROM cached_messages WHERE compositeKey = :compositeKey")
    suspend fun deleteByKey(compositeKey: String)

    @Query("DELETE FROM cached_messages WHERE compositeKey IN (:keys)")
    suspend fun deleteByKeys(keys: List<String>)

    @Query("DELETE FROM cached_messages WHERE threadId = :threadId")
    suspend fun deleteForThread(threadId: Long)

    @Query("DELETE FROM cached_messages")
    suspend fun clearAll()
}

@Dao
interface CachedAttachmentDao {
    @Query("SELECT * FROM cached_attachments WHERE threadId = :threadId")
    fun observeForThread(threadId: Long): Flow<List<CachedAttachmentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CachedAttachmentEntity>)

    @Query("DELETE FROM cached_attachments WHERE messageKey = :messageKey")
    suspend fun deleteForMessage(messageKey: String)

    @Query("DELETE FROM cached_attachments WHERE messageKey IN (:messageKeys)")
    suspend fun deleteForMessages(messageKeys: List<String>)

    @Query("DELETE FROM cached_attachments WHERE threadId = :threadId")
    suspend fun deleteForThread(threadId: Long)

    @Query("DELETE FROM cached_attachments")
    suspend fun clearAll()
}

@Dao
interface ProviderSyncStateDao {
    @Query("SELECT * FROM provider_sync_state WHERE id = 1 LIMIT 1")
    fun observe(): Flow<ProviderSyncStateEntity?>

    @Query("SELECT * FROM provider_sync_state WHERE id = 1 LIMIT 1")
    suspend fun get(): ProviderSyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProviderSyncStateEntity)

    @Query("DELETE FROM provider_sync_state")
    suspend fun clear()
}
