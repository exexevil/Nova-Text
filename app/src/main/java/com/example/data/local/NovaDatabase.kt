package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ConversationMetaEntity::class,
        StarredMessageEntity::class,
        DraftEntity::class,
        PendingDeletionEntity::class,
        LocalBlockedEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class NovaDatabase : RoomDatabase() {
    abstract fun conversationMetaDao(): ConversationMetaDao
    abstract fun starredMessageDao(): StarredMessageDao
    abstract fun draftDao(): DraftDao
    abstract fun pendingDeletionDao(): PendingDeletionDao
    abstract fun localBlockedDao(): LocalBlockedDao

    companion object {
        @Volatile
        private var instance: NovaDatabase? = null

        fun getInstance(context: Context): NovaDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    NovaDatabase::class.java,
                    "nova_metadata.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
