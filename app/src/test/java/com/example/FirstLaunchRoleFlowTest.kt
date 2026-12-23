package com.example

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.NovaDatabase
import com.example.data.local.SettingsRepository
import com.example.data.sms.ContactRepository
import com.example.data.sms.PendingDeletionManager
import com.example.data.sms.RoleOnboardingState
import com.example.data.sms.SimSubscriptionManager
import com.example.data.sms.SmsProviderDataSource
import com.example.data.sms.SmsRepository
import com.example.data.sms.SmsRoleManager
import com.example.data.sms.SmsSyncCoordinator
import com.example.domain.otp.OtpDetectionEngine
import com.example.ui.inbox.InboxViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirstLaunchRoleFlowTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var db: NovaDatabase
    private lateinit var roleManager: SmsRoleManager
    private lateinit var contactRepo: ContactRepository
    private lateinit var providerDataSource: SmsProviderDataSource
    private lateinit var syncCoordinator: SmsSyncCoordinator
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var smsRepo: SmsRepository
    private lateinit var smsProvider: StrictFakeSmsProvider
    private lateinit var mmsProvider: StrictFakeSmsProvider
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        app = ApplicationProvider.getApplicationContext()
        context = app
        shadowOf(app).denyPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE
        )

        smsProvider = StrictFakeSmsProvider("sms").apply { onCreate() }
        mmsProvider = StrictFakeSmsProvider("mms").apply { onCreate() }
        ShadowContentResolver.registerProviderInternal("sms", smsProvider)
        ShadowContentResolver.registerProviderInternal("mms", mmsProvider)

        val roleManagerSys = context.getSystemService(android.app.role.RoleManager::class.java)
        shadowOf(roleManagerSys).addAvailableRole(android.app.role.RoleManager.ROLE_SMS)

        db = Room.inMemoryDatabaseBuilder(context, NovaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        roleManager = SmsRoleManager(context)
        contactRepo = ContactRepository(context, roleManager)
        providerDataSource = SmsProviderDataSource(context, roleManager, contactRepo)
        syncCoordinator = SmsSyncCoordinator(
            database = db,
            provider = providerDataSource,
            contactRepository = contactRepo,
            roleManager = roleManager,
            smsPageSize = 200,
            mmsPageSize = 100
        )
        settingsRepo = SettingsRepository(context)
        runBlocking { settingsRepo.setDefaultSmsOnboardingPresented(false) }

        val simManager = SimSubscriptionManager(context, roleManager)
        val pendingDeletionManager = PendingDeletionManager(
            dao = db.pendingDeletionDao(),
            onCommitDelete = { true },
            onUndoRestored = {}
        )
        smsRepo = SmsRepository(
            context = context,
            provider = providerDataSource,
            cachedConversationDao = db.cachedConversationDao(),
            cachedMessageDao = db.cachedMessageDao(),
            cachedAttachmentDao = db.cachedAttachmentDao(),
            metaDao = db.conversationMetaDao(),
            starredDao = db.starredMessageDao(),
            draftDao = db.draftDao(),
            localBlockedDao = db.localBlockedDao(),
            syncCoordinator = syncCoordinator,
            contactRepository = contactRepo,
            simManager = simManager,
            roleManager = roleManager,
            otpEngine = OtpDetectionEngine(),
            settingsRepository = settingsRepo,
            pendingDeletionManager = pendingDeletionManager
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
        smsProvider.close()
        mmsProvider.close()
    }

    @Test
    fun `first launch role acceptance runs single initial import with zero full reconciles`() = runBlocking {
        // Seed 50 messages before granting role
        for (i in 1L..50L) {
            smsProvider.insertSms(i, (i % 5L) + 1L, "+1555000${1000 + i}", "msg $i", i * 1000L, read = if (i % 2L == 0L) 1 else 0)
        }

        val vm = InboxViewModel(smsRepo)
        assertEquals(RoleOnboardingState.NOT_DEFAULT, vm.roleOnboardingState.value)

        // Tap "Set as default"
        vm.onRoleRequestLaunched()
        assertEquals(RoleOnboardingState.REQUESTING_DEFAULT, vm.roleOnboardingState.value)
        // Onboarding completion MUST NOT be persisted prematurely
        assertFalse(settingsRepo.settings.first().defaultSmsOnboardingPresented)

        // User accepts default SMS role + READ_SMS granted (Android 10+ role grant behavior)
        grantDefaultSmsRole(grantReadSms = true)
        vm.onDefaultSmsRoleResult(resultOk = true)
        testDispatcher.scheduler.advanceUntilIdle()

        // Confirm persisted presentation and READY state
        assertTrue(settingsRepo.settings.first().defaultSmsOnboardingPresented)
        assertEquals(RoleOnboardingState.READY, vm.roleOnboardingState.value)

        // Repeated onResume / duplicate callbacks must NOT trigger full reconcile or duplicate imports
        vm.refreshRoleAndPermissionState(fromResume = true)
        vm.refreshRoleAndPermissionState(fromResume = true)
        vm.onPermissionsResult()
        testDispatcher.scheduler.advanceUntilIdle()

        // Trigger the sync synchronously and confirm zero full reconciles
        syncCoordinator.syncNow()
        assertEquals(0, syncCoordinator.fullReconcileRunCount)
        assertEquals(1, syncCoordinator.initialImportRunCount)
        assertEquals(50, db.cachedMessageDao().getTotalCount())
        assertTrue(db.providerSyncStateDao().get()?.initialImportCompleted == true)
    }

    @Test
    fun `cancelling default SMS role dialog keeps onboarding recoverable and does not query provider`() = runBlocking {
        val vm = InboxViewModel(smsRepo)
        vm.onRoleRequestLaunched()
        assertEquals(RoleOnboardingState.REQUESTING_DEFAULT, vm.roleOnboardingState.value)

        // User cancels system dialog
        vm.onDefaultSmsRoleResult(resultOk = false)
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(settingsRepo.settings.first().defaultSmsOnboardingPresented)
        assertEquals(RoleOnboardingState.NOT_DEFAULT, vm.roleOnboardingState.value)
        assertEquals(0, smsProvider.queryCount)
        assertEquals(0, syncCoordinator.initialImportRunCount)
        assertEquals(0, syncCoordinator.fullReconcileRunCount)
    }

    @Test
    fun `role granted with READ_SMS denied transitions safely and recovers when READ_SMS granted`() = runBlocking {
        smsProvider.insertSms(1L, 10L, "+15551112222", "hello", 1000L, read = 0)

        val vm = InboxViewModel(smsRepo)
        vm.onRoleRequestLaunched()

        // Default role granted, but READ_SMS still denied
        grantDefaultSmsRole(grantReadSms = false)
        vm.onDefaultSmsRoleResult(resultOk = true)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(RoleOnboardingState.DEFAULT_GRANTED, vm.roleOnboardingState.value)
        assertTrue(settingsRepo.settings.first().defaultSmsOnboardingPresented)

        // Permission dialog returns with READ_SMS still denied
        vm.onPermissionRequestLaunched()
        vm.onPermissionsResult()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(RoleOnboardingState.PERMISSION_REQUIRED, vm.roleOnboardingState.value)
        assertEquals(0, smsProvider.queryCount)

        // Now READ_SMS granted (optional contacts/phone/notifications stay denied)
        shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        vm.onPermissionsResult()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(RoleOnboardingState.READY, vm.roleOnboardingState.value)

        // Sync now succeeds cleanly even without optional permissions
        syncCoordinator.syncNow()
        assertEquals(1, db.cachedMessageDao().getTotalCount())
        assertEquals(0, syncCoordinator.fullReconcileRunCount)
    }

    @Test
    fun `large history import and chunked deletion reconciliation stay bounded and accurate`() = runBlocking {
        grantDefaultSmsRole(grantReadSms = true)
        val total = 1200L
        smsProvider.bulkInsertSms(total, threadCount = 10L)

        // Force full reconcile on an empty fresh DB must safely downgrade to initial import
        syncCoordinator.syncNow(forceFullReconcile = true)
        assertEquals(0, syncCoordinator.fullReconcileRunCount)
        assertEquals(1, syncCoordinator.initialImportRunCount)
        assertEquals(total.toInt(), db.cachedMessageDao().getTotalCount())

        // Delete 3 messages spanning across multiple 400-ID chunks (id=5, id=450, id=1150)
        smsProvider.deleteSms(5L)
        smsProvider.deleteSms(450L)
        smsProvider.deleteSms(1150L)

        syncCoordinator.syncNow(checkDeletions = true)
        assertEquals((total - 3L).toInt(), db.cachedMessageDao().getTotalCount())
        assertNull(db.cachedMessageDao().getByKey("sms:5"))
        assertNull(db.cachedMessageDao().getByKey("sms:450"))
        assertNull(db.cachedMessageDao().getByKey("sms:1150"))
        assertNotNull(db.cachedMessageDao().getByKey("sms:4"))
        assertNotNull(db.cachedMessageDao().getByKey("sms:451"))
        assertNotNull(db.cachedMessageDao().getByKey("sms:1151"))
        assertTrue(smsProvider.findExistingCalls >= 3)
    }

    @Test
    fun `provider rejecting LIMIT in sortOrder falls back cleanly without crashing`() = runBlocking {
        grantDefaultSmsRole(grantReadSms = true)
        smsProvider.rejectLimitInSortOrder = true
        for (i in 1L..15L) {
            smsProvider.insertSms(i, 1L, "+15552223333", "m$i", i * 1000L, read = 1)
        }

        syncCoordinator.syncNow()
        assertEquals(15, db.cachedMessageDao().getTotalCount())
        assertTrue(db.providerSyncStateDao().get()?.initialImportCompleted == true)
    }

    @Test
    fun `non-advancing provider cursor terminates batch loop safely without infinite loop`() = runBlocking {
        grantDefaultSmsRole(grantReadSms = true)
        smsProvider.returnStuckDuplicateCursor = true

        syncCoordinator.syncNow()
        // Loop terminates safely instead of hanging or exhausting memory
        assertTrue(db.providerSyncStateDao().get()?.initialImportCompleted == true)
    }

    @Test
    fun `missingCorePermissions excludes SMS permissions when not default role`() {
        // Not default SMS app -> restricted SMS permissions must NOT be requested
        val missingNonDefault = roleManager.missingCorePermissions().toSet()
        assertFalse(missingNonDefault.contains(Manifest.permission.READ_SMS))
        assertFalse(missingNonDefault.contains(Manifest.permission.SEND_SMS))
        assertFalse(missingNonDefault.contains(Manifest.permission.RECEIVE_SMS))

        // Become default SMS app with READ_SMS already granted -> only missing ones requested
        grantDefaultSmsRole(grantReadSms = true)
        val missingWhenDefault = roleManager.missingCorePermissions().toSet()
        assertFalse(missingWhenDefault.contains(Manifest.permission.READ_SMS))
        assertTrue(missingWhenDefault.contains(Manifest.permission.SEND_SMS))
        assertTrue(missingWhenDefault.contains(Manifest.permission.RECEIVE_SMS))
    }

    private fun grantDefaultSmsRole(grantReadSms: Boolean) {
        val roleManagerSys = context.getSystemService(android.app.role.RoleManager::class.java)
        shadowOf(roleManagerSys).addHeldRole(android.app.role.RoleManager.ROLE_SMS)
        if (grantReadSms) {
            shadowOf(app).grantPermissions(Manifest.permission.READ_SMS)
        }
    }

    private class StrictFakeSmsProvider(private val tableName: String) : ContentProvider() {
        private lateinit var sqlDb: SQLiteDatabase
        var queryCount: Int = 0
        var findExistingCalls: Int = 0
        var rejectLimitInSortOrder: Boolean = false
        var returnStuckDuplicateCursor: Boolean = false

        override fun onCreate(): Boolean {
            sqlDb = SQLiteDatabase.create(null)
            sqlDb.execSQL(
                "CREATE TABLE $tableName (" +
                    "_id INTEGER PRIMARY KEY, " +
                    "thread_id INTEGER, " +
                    "address TEXT, " +
                    "body TEXT, " +
                    "date INTEGER, " +
                    "type INTEGER, " +
                    "read INTEGER, " +
                    "status INTEGER, " +
                    "sub_id INTEGER, " +
                    "msg_box INTEGER, " +
                    "sub TEXT)"
            )
            return true
        }

        fun insertSms(id: Long, threadId: Long, address: String, body: String, date: Long, read: Int) {
            val cv = ContentValues().apply {
                put("_id", id)
                put("thread_id", threadId)
                put("address", address)
                put("body", body)
                put("date", date)
                put("type", Telephony.Sms.MESSAGE_TYPE_INBOX)
                put("read", read)
                put("status", -1)
                put("sub_id", -1)
            }
            sqlDb.insertWithOnConflict(tableName, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }

        fun bulkInsertSms(count: Long, threadCount: Long) {
            sqlDb.beginTransaction()
            try {
                for (i in 1L..count) {
                    insertSms(i, (i % threadCount) + 1L, "+155599900${i % 10L}", "body $i", i * 1000L, 1)
                }
                sqlDb.setTransactionSuccessful()
            } finally {
                sqlDb.endTransaction()
            }
        }

        fun deleteSms(id: Long) {
            sqlDb.delete(tableName, "_id = ?", arrayOf(id.toString()))
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            queryCount++
            if (returnStuckDuplicateCursor && sortOrder?.contains("LIMIT") == true) {
                val cols = projection ?: arrayOf("_id", "thread_id", "address", "body", "date", "type", "read", "status", "sub_id")
                val cursor = MatrixCursor(cols)
                repeat(200) {
                    cursor.addRow(arrayOf<Any>(100L, 1L, "+1555000", "dup", 5000L, 1, 1, -1, -1))
                }
                return cursor
            }
            if (rejectLimitInSortOrder && sortOrder?.contains("LIMIT", ignoreCase = true) == true) {
                throw SQLiteException("Strict grammar rejected LIMIT in ORDER BY")
            }
            if (selection?.contains(" IN (") == true) {
                findExistingCalls++
            }
            val safeSort = if (sortOrder != null && sortOrder.contains("LIMIT", ignoreCase = true)) {
                val idx = sortOrder.indexOf("LIMIT", ignoreCase = true)
                val order = sortOrder.substring(0, idx).trim()
                val limit = sortOrder.substring(idx + 5).trim()
                return sqlDb.query(tableName, projection, selection, selectionArgs, null, null, order, limit)
            } else {
                sortOrder
            }
            return sqlDb.query(tableName, projection, selection, selectionArgs, null, null, safeSort)
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        fun close() {
            if (::sqlDb.isInitialized && sqlDb.isOpen) sqlDb.close()
        }
    }
}
