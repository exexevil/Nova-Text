package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ConversationMetaEntity::class,
        StarredMessageEntity::class,
        DraftEntity::class,
        PendingDeletionEntity::class,
        LocalBlockedEntity::class,
        CachedConversationEntity::class,
        CachedMessageEntity::class,
        CachedAttachmentEntity::class,
        ProviderSyncStateEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class NovaDatabase : RoomDatabase() {
    abstract fun conversationMetaDao(): ConversationMetaDao
    abstract fun starredMessageDao(): StarredMessageDao
    abstract fun draftDao(): DraftDao
    abstract fun pendingDeletionDao(): PendingDeletionDao
    abstract fun localBlockedDao(): LocalBlockedDao

    abstract fun cachedConversationDao(): CachedConversationDao
    abstract fun cachedMessageDao(): CachedMessageDao
    abstract fun cachedAttachmentDao(): CachedAttachmentDao
    abstract fun providerSyncStateDao(): ProviderSyncStateDao

    companion object {
        const val DATABASE_NAME = "nova_metadata.db"

        /**
         * Preserves all existing v1 user metadata tables (pins, archives, preferred SIM,
         * starred messages, drafts, pending deletions, and locally blocked senders)
         * while introducing the persistent SMS/MMS cache tables and query indexes.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_conversations` (
                        `threadId` INTEGER NOT NULL,
                        `address` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `photoUri` TEXT,
                        `snippet` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `unreadCount` INTEGER NOT NULL,
                        `messageCount` INTEGER NOT NULL,
                        `lastMessageIsOutgoing` INTEGER NOT NULL,
                        `lastMessageIsMms` INTEGER NOT NULL,
                        `lastMessageKey` TEXT,
                        `lastSyncedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`threadId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_cached_conv_timestamp` ON `cached_conversations` (`timestamp`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_messages` (
                        `compositeKey` TEXT NOT NULL,
                        `providerId` INTEGER NOT NULL,
                        `threadId` INTEGER NOT NULL,
                        `address` TEXT NOT NULL,
                        `body` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `direction` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `isRead` INTEGER NOT NULL,
                        `isMms` INTEGER NOT NULL,
                        `subscriptionId` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`compositeKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_cached_msg_thread_ts` ON `cached_messages` (`threadId`, `timestamp`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_cached_msg_provider` ON `cached_messages` (`providerId`, `isMms`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_cached_msg_timestamp` ON `cached_messages` (`timestamp`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_attachments` (
                        `compositeKey` TEXT NOT NULL,
                        `messageKey` TEXT NOT NULL,
                        `threadId` INTEGER NOT NULL,
                        `partId` INTEGER NOT NULL,
                        `contentType` TEXT NOT NULL,
                        `contentUri` TEXT NOT NULL,
                        `fileName` TEXT,
                        `isImage` INTEGER NOT NULL,
                        PRIMARY KEY(`compositeKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_cached_att_msg_key` ON `cached_attachments` (`messageKey`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_cached_att_thread` ON `cached_attachments` (`threadId`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `provider_sync_state` (
                        `id` INTEGER NOT NULL,
                        `initialImportCompleted` INTEGER NOT NULL,
                        `initialImportInProgress` INTEGER NOT NULL,
                        `smsLastSyncedDateMs` INTEGER NOT NULL,
                        `smsLastSyncedId` INTEGER NOT NULL,
                        `mmsLastSyncedDateSec` INTEGER NOT NULL,
                        `mmsLastSyncedId` INTEGER NOT NULL,
                        `smsImportCursorDateMs` INTEGER NOT NULL,
                        `smsImportCursorId` INTEGER NOT NULL,
                        `mmsImportCursorDateSec` INTEGER NOT NULL,
                        `mmsImportCursorId` INTEGER NOT NULL,
                        `lastSmsCount` INTEGER NOT NULL,
                        `lastMmsCount` INTEGER NOT NULL,
                        `lastFullReconcileAt` INTEGER NOT NULL,
                        `lastIncrementalSyncAt` INTEGER NOT NULL,
                        `lastError` TEXT,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var instance: NovaDatabase? = null

        fun getInstance(context: Context): NovaDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    NovaDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
