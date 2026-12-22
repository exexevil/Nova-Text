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
