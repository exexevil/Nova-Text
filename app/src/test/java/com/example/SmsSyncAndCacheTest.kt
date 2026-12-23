package com.example

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.NovaDatabase
import com.example.data.local.ProviderSyncStateEntity
import com.example.data.sms.ContactRepository
import com.example.data.sms.ProviderChangeEvent
import com.example.data.sms.SmsProviderDataSource
import com.example.data.sms.SmsRoleManager
import com.example.data.sms.SmsSyncCoordinator
import com.example.domain.model.Message
import com.example.domain.model.MessageDirection
import com.example.domain.model.MessageStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SmsSyncAndCacheTest {

    private lateinit var context: Context
    private lateinit var db: NovaDatabase
    private lateinit var roleManager: SmsRoleManager
    private lateinit var contactRepo: ContactRepository
    private lateinit var providerDataSource: SmsProviderDataSource
    private lateinit var coordinator: SmsSyncCoordinator
    private lateinit var fakeSmsProvider: FakeTelephonyProvider
    private lateinit var fakeMmsProvider: FakeTelephonyProvider

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context as Application).grantPermissions(Manifest.permission.READ_SMS)

        fakeSmsProvider = FakeTelephonyProvider(tableName = "sms").apply { onCreate() }
        fakeMmsProvider = FakeTelephonyProvider(tableName = "mms").apply { onCreate() }
        ShadowContentResolver.registerProviderInternal("sms", fakeSmsProvider)
        ShadowContentResolver.registerProviderInternal("mms", fakeMmsProvider)

        db = Room.inMemoryDatabaseBuilder(context, NovaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        roleManager = SmsRoleManager(context)
        contactRepo = ContactRepository(context, roleManager)
        providerDataSource = SmsProviderDataSource(context, roleManager, contactRepo)
        coordinator = SmsSyncCoordinator(
            database = db,
            provider = providerDataSource,
            contactRepository = contactRepo,
            roleManager = roleManager,
            smsPageSize = 3,
            mmsPageSize = 2
        )
    }

    @After
    fun tearDown() {
        db.close()
        fakeSmsProvider.close()
        fakeMmsProvider.close()
    }

    @Test
    fun `paginated initial import caches all history including identical timestamps and runs once`() = runBlocking {
        // Seed 8 SMS messages across 2 threads, with 3 sharing the exact same timestamp (5000L)
        fakeSmsProvider.insertSms(1L, 10L, "+15550001111", "oldest", 1000L, read = 1)
        fakeSmsProvider.insertSms(2L, 10L, "+15550001111", "msg2", 2000L, read = 1)
        fakeSmsProvider.insertSms(3L, 10L, "+15550001111", "msg3", 3000L, read = 1)
        fakeSmsProvider.insertSms(4L, 20L, "+15550002222", "tieA", 5000L, read = 0)
        fakeSmsProvider.insertSms(5L, 20L, "+15550002222", "tieB", 5000L, read = 0)
        fakeSmsProvider.insertSms(6L, 20L, "+15550002222", "tieC", 5000L, read = 1)
        fakeSmsProvider.insertSms(7L, 10L, "+15550001111", "msg7", 6000L, read = 0)
        fakeSmsProvider.insertSms(8L, 20L, "+15550002222", "newest", 7000L, read = 1)

        // First sync runs resumable paginated initial import (page size = 3 -> 3 pages)
        coordinator.syncNow()
        assertEquals(1, coordinator.initialImportRunCount)
        assertEquals(0, coordinator.incrementalSyncRunCount)
        assertEquals(8, db.cachedMessageDao().getTotalCount())
        assertTrue(db.providerSyncStateDao().get()?.initialImportCompleted == true)
        assertEquals(8, db.providerSyncStateDao().get()?.lastSmsCount)

        val convos = db.cachedConversationDao().getAll()
        assertEquals(2, convos.size)
        assertEquals(20L, convos[0].threadId)
        assertEquals("newest", convos[0].snippet)
        assertEquals(2, convos[0].unreadCount) // tieA + tieB unread
        assertEquals(10L, convos[1].threadId)
        assertEquals("msg7", convos[1].snippet)
        assertEquals(1, convos[1].unreadCount)

        // Second sync MUST run incremental sync ONLY, NOT another initial import
        fakeSmsProvider.insertSms(9L, 10L, "+15550001111", "brand new", 8000L, read = 0)
        coordinator.syncNow()
        assertEquals(1, coordinator.initialImportRunCount)
        assertEquals(1, coordinator.incrementalSyncRunCount)
        assertEquals(9, db.cachedMessageDao().getTotalCount())
        val updated10 = db.cachedConversationDao().getByThreadId(10L)
        assertEquals("brand new", updated10?.snippet)
        assertEquals(2, updated10?.unreadCount)
    }

    @Test
    fun `resuming interrupted initial import finishes remaining rows without duplicates`() = runBlocking {
        fakeSmsProvider.insertSms(1L, 1L, "+15551110000", "one", 1000L, read = 1)
        fakeSmsProvider.insertSms(2L, 1L, "+15551110000", "two", 2000L, read = 1)
        fakeSmsProvider.insertSms(3L, 1L, "+15551110000", "three", 3000L, read = 1)
        fakeSmsProvider.insertSms(4L, 1L, "+15551110000", "four", 4000L, read = 1)

        // Simulate app killed after importing top message (id=4, date=4000L)
        coordinator.upsertLocalMessage(
            Message(
                id = 4L,
                threadId = 1L,
                address = "+15551110000",
                body = "four",
                timestamp = 4000L,
                direction = MessageDirection.INCOMING,
                status = MessageStatus.RECEIVED,
                isRead = true,
                isMms = false
            )
        )
        db.providerSyncStateDao().upsert(
            ProviderSyncStateEntity(
                initialImportCompleted = false,
                initialImportInProgress = false,
                smsImportCursorDateMs = 4000L,
                smsImportCursorId = 4L,
                smsLastSyncedDateMs = 4000L,
                smsLastSyncedId = 4L
            )
        )

        coordinator.syncNow()

        assertEquals(4, db.cachedMessageDao().getTotalCount())
        assertTrue(db.providerSyncStateDao().get()?.initialImportCompleted == true)
        val latest = db.cachedMessageDao().observeLatestForThread(1L, 20).first()
        assertEquals(listOf(4L, 3L, 2L, 1L), latest.map { it.providerId })
    }

    @Test
    fun `write-through status updates read state duplicate sync and deletions stay consistent`() = runBlocking {
        fakeSmsProvider.insertSms(10L, 5L, "+15553334444", "hi", 1000L, read = 0)
        fakeSmsProvider.insertSms(11L, 5L, "+15553334444", "hello", 2000L, read = 0)
        coordinator.syncNow()
        assertEquals(2, db.cachedMessageDao().getTotalCount())

        // Write-through outgoing SMS + duplicate call must not double-increment count
        val outgoing = Message(
            id = 12L,
            threadId = 5L,
            address = "+15553334444",
            body = "reply",
            timestamp = 3000L,
            direction = MessageDirection.OUTGOING,
            status = MessageStatus.SENDING,
            isRead = true,
            isMms = false
        )
        coordinator.upsertLocalMessage(outgoing)
        coordinator.upsertLocalMessage(outgoing)
        assertEquals(3, db.cachedMessageDao().getTotalCount())
        assertEquals(3, db.providerSyncStateDao().get()?.lastSmsCount)

        // Update delivery status
        coordinator.updateMessageStatus(12L, isMms = false, status = MessageStatus.DELIVERED)
        assertEquals("DELIVERED", db.cachedMessageDao().getByKey("sms:12")?.status)

        // Mark thread read immediately in cache
        coordinator.markThreadReadInCache(5L)
        assertEquals(0, db.cachedConversationDao().getByThreadId(5L)?.unreadCount)

        // Incremental sync when provider also has id=12 doesn't duplicate
        fakeSmsProvider.insertSms(12L, 5L, "+15553334444", "reply", 3000L, read = 1, type = Telephony.Sms.MESSAGE_TYPE_SENT)
        coordinator.syncNow()
        assertEquals(3, db.cachedMessageDao().getTotalCount())

        // Delete message from provider and verify deletion reconciliation removes it from cache
        fakeSmsProvider.deleteSms(11L)
        coordinator.syncNow()
        assertNull(db.cachedMessageDao().getByKey("sms:11"))
        assertNotNull(db.cachedMessageDao().getByKey("sms:10"))
        assertNotNull(db.cachedMessageDao().getByKey("sms:12"))
        assertEquals(2, db.cachedMessageDao().getTotalCount())
        assertEquals(2, db.providerSyncStateDao().get()?.lastSmsCount)
    }

    @Test
    fun `classifyUri distinguishes single item SMS MMS and collection URIs`() {
        val smsItem = providerDataSource.classifyUri(Uri.parse("content://sms/42"), isDelete = false)
        assertEquals(ProviderChangeEvent.ItemChanged(isMms = false, messageId = 42L, isDelete = false), smsItem)

        val smsDeleted = providerDataSource.classifyUri(Uri.parse("content://sms/42"), isDelete = true)
        assertEquals(ProviderChangeEvent.ItemChanged(isMms = false, messageId = 42L, isDelete = true), smsDeleted)

        val smsCol = providerDataSource.classifyUri(Uri.parse("content://sms/inbox"), isDelete = false)
        assertEquals(ProviderChangeEvent.CollectionChanged(isMms = false, isDelete = false), smsCol)

        val mmsItem = providerDataSource.classifyUri(Uri.parse("content://mms/99"), isDelete = false)
        assertEquals(ProviderChangeEvent.ItemChanged(isMms = true, messageId = 99L, isDelete = false), mmsItem)

        val mmsPart = providerDataSource.classifyUri(Uri.parse("content://mms/99/part/5"), isDelete = false)
        assertEquals(ProviderChangeEvent.CollectionChanged(isMms = true, isDelete = false), mmsPart)

        val generic = providerDataSource.classifyUri(Uri.parse("content://mms-sms/conversations"), isDelete = false)
        assertEquals(ProviderChangeEvent.UnknownChange, generic)

        val nullUri = providerDataSource.classifyUri(null, isDelete = false)
        assertEquals(ProviderChangeEvent.UnknownChange, nullUri)
        assertFalse(smsItem is ProviderChangeEvent.UnknownChange)
    }

    @Test
    fun `provider query failure does not wipe cached messages or falsely complete initial import`() = runBlocking {
        fakeSmsProvider.insertSms(1L, 10L, "+15550001111", "keep me", 1000L, read = 1)
        coordinator.syncNow()
        assertEquals(1, db.cachedMessageDao().getTotalCount())
        assertTrue(db.providerSyncStateDao().get()?.initialImportCompleted == true)

        // Simulate provider failure on subsequent deletion check — cached row must remain intact
        fakeSmsProvider.failQueries = true
        coordinator.syncNow(checkDeletions = true)
        assertEquals(1, db.cachedMessageDao().getTotalCount())
        assertNotNull(db.cachedMessageDao().getByKey("sms:1"))
        assertNotNull(coordinator.syncState.value.error)

        // Fresh DB where initial import fails mid-way must NOT mark initialImportCompleted = true
        val context2 = ApplicationProvider.getApplicationContext<Context>()
        val db2 = Room.inMemoryDatabaseBuilder(context2, NovaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val coord2 = SmsSyncCoordinator(
                database = db2,
                provider = providerDataSource,
                contactRepository = contactRepo,
                roleManager = roleManager
            )
            coord2.syncNow()
            assertFalse(db2.providerSyncStateDao().get()?.initialImportCompleted == true)
            assertNotNull(coord2.syncState.value.error)
        } finally {
            db2.close()
        }
    }

    private class FakeTelephonyProvider(private val tableName: String) : ContentProvider() {
        @Volatile
        var failQueries: Boolean = false
        private lateinit var sqlDb: SQLiteDatabase

        override fun onCreate(): Boolean {
            sqlDb = SQLiteDatabase.create(null)
            if (tableName == "sms") {
                sqlDb.execSQL(
                    """
                    CREATE TABLE sms (
                        _id INTEGER PRIMARY KEY,
                        thread_id INTEGER,
                        address TEXT,
                        body TEXT,
                        date INTEGER,
                        type INTEGER,
                        status INTEGER,
                        read INTEGER,
                        sub_id INTEGER
                    )
                    """.trimIndent()
                )
            } else {
                sqlDb.execSQL(
                    """
                    CREATE TABLE mms (
                        _id INTEGER PRIMARY KEY,
                        thread_id INTEGER,
                        date INTEGER,
                        msg_box INTEGER,
                        read INTEGER,
                        sub_id INTEGER
                    )
                    """.trimIndent()
                )
            }
            return true
        }

        fun insertSms(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            dateMs: Long,
            read: Int,
            type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX
        ) {
            val cv = ContentValues().apply {
                put("_id", id)
                put("thread_id", threadId)
                put("address", address)
                put("body", body)
                put("date", dateMs)
                put("type", type)
                put("status", -1)
                put("read", read)
                put("sub_id", -1)
            }
            sqlDb.replaceOrThrow("sms", null, cv)
        }

        fun deleteSms(id: Long) {
            sqlDb.delete("sms", "_id = ?", arrayOf(id.toString()))
        }

        fun close() {
            if (::sqlDb.isInitialized && sqlDb.isOpen) sqlDb.close()
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            if (failQueries) {
                throw IllegalStateException("Simulated telephony provider failure")
            }
            val lastSeg = uri.lastPathSegment?.toLongOrNull()
            val (where, args) = if (lastSeg != null) {
                "_id = ?" to arrayOf(lastSeg.toString())
            } else {
                selection to selectionArgs
            }
            return sqlDb.query(tableName, projection, where, args, null, null, sortOrder)
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
