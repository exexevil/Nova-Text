package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CachedAttachmentEntity
import com.example.data.local.CachedConversationEntity
import com.example.data.local.CachedMessageEntity
import com.example.data.local.NovaDatabase
import com.example.data.local.ProviderSyncStateEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NovaDatabaseMigrationTest {

    @Test
    fun `migration 1 to 2 preserves all v1 metadata and creates cache tables and indexes`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_migration_1_2.db"
        context.deleteDatabase(dbName)

        // 1. Create a real SQLite database matching Room v1 schema and seed user metadata rows
        val v1DbFile = context.getDatabasePath(dbName)
        v1DbFile.parentFile?.mkdirs()
        val sqlite = SQLiteDatabase.openOrCreateDatabase(v1DbFile, null)
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `conversation_meta` (
                `threadId` INTEGER NOT NULL,
                `isPinned` INTEGER NOT NULL,
                `pinnedAt` INTEGER NOT NULL,
                `isArchived` INTEGER NOT NULL,
                `preferredSimSubId` INTEGER,
                `forceUnread` INTEGER NOT NULL,
                PRIMARY KEY(`threadId`)
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `starred_messages` (
                `compositeKey` TEXT NOT NULL,
                `threadId` INTEGER NOT NULL,
                `messageId` INTEGER NOT NULL,
                `isMms` INTEGER NOT NULL,
                `starredAt` INTEGER NOT NULL,
                PRIMARY KEY(`compositeKey`)
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `drafts` (
                `threadId` INTEGER NOT NULL,
                `recipientAddress` TEXT NOT NULL,
                `body` TEXT NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                PRIMARY KEY(`threadId`)
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `pending_deletions` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `targetType` TEXT NOT NULL,
                `threadId` INTEGER NOT NULL,
                `messageId` INTEGER,
                `isMms` INTEGER NOT NULL,
                `senderDisplay` TEXT NOT NULL,
                `previewSnippet` TEXT NOT NULL,
                `createdAtWallMs` INTEGER NOT NULL,
                `deadlineElapsedMs` INTEGER NOT NULL,
                `notificationId` INTEGER,
                `committed` INTEGER NOT NULL
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `local_blocked` (
                `normalizedNumber` TEXT NOT NULL,
                `displayNumber` TEXT NOT NULL,
                `blockedAt` INTEGER NOT NULL,
                PRIMARY KEY(`normalizedNumber`)
            )
            """.trimIndent()
        )

        sqlite.execSQL("INSERT INTO conversation_meta VALUES (10, 1, 123456, 0, 2, 1)")
        sqlite.execSQL("INSERT INTO starred_messages VALUES ('sms:42', 10, 42, 0, 99999)")
        sqlite.execSQL("INSERT INTO drafts VALUES (10, '+15551234567', 'Saved draft text', 88888)")
        sqlite.execSQL(
            "INSERT INTO pending_deletions VALUES (1, 'MESSAGE', 10, 77, 0, 'Alice', 'Preview', 1000, 5000, 12, 0)"
        )
        sqlite.execSQL("INSERT INTO local_blocked VALUES ('+15550009999', '555-000-9999', 77777)")
        sqlite.version = 1
        sqlite.close()

        // 2. Open with Room v3 and explicit MIGRATION_1_2 + MIGRATION_2_3 (fails if schema or indexes mismatch!)
        val migratedDb = Room.databaseBuilder(context, NovaDatabase::class.java, dbName)
            .addMigrations(NovaDatabase.MIGRATION_1_2, NovaDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()

        try {
            // 3. Assert all v1 rows were preserved intact
            val meta = migratedDb.conversationMetaDao().getByThreadId(10L)
            assertNotNull(meta)
            assertEquals(true, meta?.isPinned)
            assertEquals(123456L, meta?.pinnedAt)
            assertEquals(2, meta?.preferredSimSubId)
            assertEquals(true, meta?.forceUnread)

            val allMetas = migratedDb.conversationMetaDao().getAll()
            assertEquals(1, allMetas.size)

            val starred = migratedDb.starredMessageDao().get("sms:42")
            assertNotNull(starred)
            assertEquals(42L, starred?.messageId)

            val draft = migratedDb.draftDao().getByThreadId(10L)
            assertNotNull(draft)
            assertEquals("Saved draft text", draft?.body)

            val pending = migratedDb.pendingDeletionDao().getActive()
            assertEquals(1, pending.size)
            assertEquals("Alice", pending[0].senderDisplay)

            val blocked = migratedDb.localBlockedDao().getAll()
            assertEquals(1, blocked.size)
            assertEquals("+15550009999", blocked[0].normalizedNumber)

            // 4. Assert new v2 tables accept reads & writes cleanly
            migratedDb.cachedConversationDao().upsert(
                CachedConversationEntity(
                    threadId = 10L,
                    address = "+15551234567",
                    displayName = "Alice",
                    snippet = "Hello",
                    timestamp = 5000L,
                    unreadCount = 1,
                    messageCount = 1,
                    lastMessageIsOutgoing = false,
                    lastMessageIsMms = false,
                    lastMessageKey = "sms:1",
                    lastSyncedAt = 5000L
                )
            )
            migratedDb.cachedMessageDao().upsert(
                CachedMessageEntity(
                    compositeKey = "sms:1",
                    providerId = 1L,
                    threadId = 10L,
                    address = "+15551234567",
                    body = "Hello",
                    timestamp = 5000L,
                    direction = "INCOMING",
                    status = "RECEIVED",
                    isRead = false,
                    isMms = false,
                    subscriptionId = -1,
                    updatedAt = 5000L
                )
            )
            migratedDb.cachedAttachmentDao().upsertAll(
                listOf(
                    CachedAttachmentEntity(
                        compositeKey = "mms:2:part:3",
                        messageKey = "mms:2",
                        threadId = 10L,
                        partId = 3L,
                        contentType = "image/jpeg",
                        contentUri = "content://mms/part/3",
                        fileName = "photo.jpg",
                        isImage = true
                    )
                )
            )
            migratedDb.providerSyncStateDao().upsert(
                ProviderSyncStateEntity(initialImportCompleted = true, lastSmsCount = 1)
            )

            assertEquals(1, migratedDb.cachedConversationDao().getAll().size)
            assertEquals(1, migratedDb.cachedMessageDao().getTotalCount())
            assertTrue(migratedDb.providerSyncStateDao().get()?.initialImportCompleted == true)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `migration 1 to 2 to 3 preserves v1 metadata and creates scheduled_messages and message_reminders`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_migration_1_2_3.db"
        context.deleteDatabase(dbName)

        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `conversation_meta` (
                `threadId` INTEGER NOT NULL,
                `isPinned` INTEGER NOT NULL,
                `pinnedAt` INTEGER NOT NULL,
                `isArchived` INTEGER NOT NULL,
                `preferredSimSubId` INTEGER,
                `forceUnread` INTEGER NOT NULL,
                PRIMARY KEY(`threadId`)
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `starred_messages` (
                `compositeKey` TEXT NOT NULL,
                `threadId` INTEGER NOT NULL,
                `messageId` INTEGER NOT NULL,
                `isMms` INTEGER NOT NULL,
                `starredAt` INTEGER NOT NULL,
                PRIMARY KEY(`compositeKey`)
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `drafts` (
                `threadId` INTEGER NOT NULL,
                `recipientAddress` TEXT NOT NULL,
                `body` TEXT NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                PRIMARY KEY(`threadId`)
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `pending_deletions` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `targetType` TEXT NOT NULL,
                `threadId` INTEGER NOT NULL,
                `messageId` INTEGER,
                `isMms` INTEGER NOT NULL,
                `senderDisplay` TEXT NOT NULL,
                `previewSnippet` TEXT NOT NULL,
                `createdAtWallMs` INTEGER NOT NULL,
                `deadlineElapsedMs` INTEGER NOT NULL,
                `notificationId` INTEGER,
                `committed` INTEGER NOT NULL
            )
            """.trimIndent()
        )
        sqlite.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `local_blocked` (
                `normalizedNumber` TEXT NOT NULL,
                `displayNumber` TEXT NOT NULL,
                `blockedAt` INTEGER NOT NULL,
                PRIMARY KEY(`normalizedNumber`)
            )
            """.trimIndent()
        )
        sqlite.execSQL("INSERT INTO conversation_meta VALUES (55, 1, 98765, 0, NULL, 0)")
        sqlite.execSQL("INSERT INTO starred_messages VALUES ('sms:100', 55, 100, 0, 55555)")
        sqlite.version = 1
        sqlite.close()

        val migratedDb = Room.databaseBuilder(context, NovaDatabase::class.java, dbName)
            .addMigrations(NovaDatabase.MIGRATION_1_2, NovaDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()

        try {
            assertEquals(true, migratedDb.conversationMetaDao().getByThreadId(55L)?.isPinned)
            assertEquals(100L, migratedDb.starredMessageDao().get("sms:100")?.messageId)

            val schedId = migratedDb.scheduledMessageDao().insert(
                com.example.data.local.ScheduledMessageEntity(
                    threadId = 55L,
                    recipientAddress = "+15550001234",
                    displayName = "Bob",
                    body = "Scheduled ping",
                    scheduledAtMs = 9999999L,
                    subscriptionId = -1,
                    status = "PENDING",
                    createdAtMs = 1000L,
                    updatedAtMs = 1000L
                )
            )
            assertTrue(schedId > 0L)
            assertEquals(1, migratedDb.scheduledMessageDao().getPending().size)

            val remId = migratedDb.messageReminderDao().insert(
                com.example.data.local.MessageReminderEntity(
                    messageKey = "sms:100",
                    threadId = 55L,
                    senderDisplay = "Bob",
                    snippet = "Remember this",
                    remindAtMs = 8888888L,
                    status = "PENDING",
                    createdAtMs = 1000L
                )
            )
            assertTrue(remId > 0L)
            assertEquals(1, migratedDb.messageReminderDao().getPending().size)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
