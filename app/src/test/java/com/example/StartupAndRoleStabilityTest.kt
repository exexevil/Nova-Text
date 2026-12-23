package com.example

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.NovaDatabase
import com.example.data.local.SettingsRepository
import com.example.data.sms.ContactRepository
import com.example.data.sms.MultipartSmsStatusTracker
import com.example.data.sms.PendingDeletionManager
import com.example.data.sms.SimSubscriptionManager
import com.example.data.sms.SmsProviderDataSource
import com.example.data.sms.SmsRepository
import com.example.data.sms.SmsRoleManager
import com.example.data.sms.SmsSyncCoordinator
import com.example.domain.otp.OtpDetectionEngine
import com.example.ui.compose.ComposeViewModel
import com.example.ui.conversation.ConversationViewModel
import com.example.ui.inbox.InboxViewModel
import com.example.ui.settings.SettingsViewModel
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowRoleManager
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StartupAndRoleStabilityTest {

    private lateinit var app: Application
    private lateinit var fakeSmsProvider: RichFakeTelephonyProvider
    private lateinit var fakeMmsProvider: RichFakeTelephonyProvider
    private lateinit var fakeContactsProvider: FakeContactsProvider
    private val uncaughtExceptions = CopyOnWriteArrayList<Throwable>()

    private fun testScope(): CoroutineScope {
        val handler = CoroutineExceptionHandler { _, throwable ->
            uncaughtExceptions.add(throwable)
        }
        return CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)
    }

    private fun createIsolatedHarness(
        scope: CoroutineScope,
        smsPageSize: Int = SmsSyncCoordinator.DEFAULT_SMS_PAGE_SIZE,
        mmsPageSize: Int = SmsSyncCoordinator.DEFAULT_MMS_PAGE_SIZE
    ): TestHarness {
        val db = Room.inMemoryDatabaseBuilder(app, NovaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settingsRepo = SettingsRepository(app)
        val roleManager = SmsRoleManager(app)
        val contactRepo = ContactRepository(app, roleManager)
        val provider = SmsProviderDataSource(app, roleManager, contactRepo)
        val syncCoordinator = SmsSyncCoordinator(
            database = db,
            provider = provider,
            contactRepository = contactRepo,
            roleManager = roleManager,
            scope = scope,
            smsPageSize = smsPageSize,
            mmsPageSize = mmsPageSize,
            observerDebounceMs = 20L
        )
        val pendingDeletionManager = PendingDeletionManager(
            dao = db.pendingDeletionDao(),
            onCommitDelete = { true },
            scope = scope
        )
        val repo = SmsRepository(
            context = app,
            provider = provider,
            cachedConversationDao = db.cachedConversationDao(),
            cachedMessageDao = db.cachedMessageDao(),
            cachedAttachmentDao = db.cachedAttachmentDao(),
            metaDao = db.conversationMetaDao(),
            starredDao = db.starredMessageDao(),
            draftDao = db.draftDao(),
            localBlockedDao = db.localBlockedDao(),
            syncCoordinator = syncCoordinator,
            contactRepository = contactRepo,
            simManager = SimSubscriptionManager(app, roleManager),
            roleManager = roleManager,
            otpEngine = OtpDetectionEngine(),
            settingsRepository = settingsRepo,
            pendingDeletionManager = pendingDeletionManager
        )
        return TestHarness(db, settingsRepo, roleManager, contactRepo, provider, syncCoordinator, repo)
    }

    private fun grantSmsRoleAndSmsPermissions() {
        val roleManager = app.getSystemService(RoleManager::class.java)
        val shadowRole = shadowOf(roleManager)
        shadowRole.addAvailableRole(RoleManager.ROLE_SMS)
        if (!roleManager.isRoleHeld(RoleManager.ROLE_SMS)) {
            @Suppress("DEPRECATION")
            shadowRole.addHeldRole(RoleManager.ROLE_SMS)
        }
        shadowOf(app).grantPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.RECEIVE_MMS
        )
    }

    private fun revokeSmsRoleAndPermissions() {
        val roleManager = app.getSystemService(RoleManager::class.java)
        val shadowRole = shadowOf(roleManager)
        shadowRole.addAvailableRole(RoleManager.ROLE_SMS)
        if (roleManager.isRoleHeld(RoleManager.ROLE_SMS)) {
            @Suppress("DEPRECATION")
            shadowRole.removeHeldRole(RoleManager.ROLE_SMS)
        }
        shadowOf(app).denyPermissions(
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.POST_NOTIFICATIONS
        )
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        uncaughtExceptions.clear()
        revokeSmsRoleAndPermissions()
        fakeSmsProvider = RichFakeTelephonyProvider(isMms = false).apply { onCreate() }
        fakeMmsProvider = RichFakeTelephonyProvider(isMms = true).apply { onCreate() }
        fakeContactsProvider = FakeContactsProvider().apply { onCreate() }
        ShadowContentResolver.registerProviderInternal("sms", fakeSmsProvider)
        ShadowContentResolver.registerProviderInternal("mms", fakeMmsProvider)
        ShadowContentResolver.registerProviderInternal(ContactsContract.AUTHORITY, fakeContactsProvider)
        runBlocking {
            SettingsRepository(app).setDefaultSmsOnboardingPresented(false)
        }
    }

    @After
    fun tearDown() {
        fakeSmsProvider.close()
        fakeMmsProvider.close()
    }

    @Test
    fun `01 first launch onboarding transitions to default SMS accept and imports inbox once without crash`() = runBlocking {
        val scope = testScope()
        val h = createIsolatedHarness(scope)
        try {
            fakeSmsProvider.insertSms(1L, 10L, "+15550001001", "Welcome to NOVA", 5000L, read = 0)
            fakeSmsProvider.insertSms(2L, 10L, "+15550001001", "Second message", 6000L, read = 1)

            val inboxVm = InboxViewModel(h.repo)
            inboxVm.refreshRoleAndPermissionState()
            val settingsBefore = h.settingsRepo.settings.first()
            assertFalse(settingsBefore.defaultSmsOnboardingPresented)
            assertFalse(h.roleManager.isDefaultSmsApp())

            // User taps Set as default -> Android grants ROLE_SMS -> returns to activity
            grantSmsRoleAndSmsPermissions()
            assertEquals(0, h.roleManager.missingRequiredSmsPermissions().size)

            inboxVm.onDefaultSmsRoleResult(true)
            inboxVm.refreshRoleAndPermissionState()
            shadowOf(Looper.getMainLooper()).idle()

            // Wait for background sync to complete
            var attempts = 0
            while ((!h.syncCoordinator.syncState.value.initialImportCompleted ||
                    !h.settingsRepo.settings.first().defaultSmsOnboardingPresented) && attempts < 120) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(50L)
                attempts++
            }

            assertTrue(h.syncCoordinator.syncState.value.initialImportCompleted)
            assertEquals(1, h.syncCoordinator.initialImportRunCount)
            assertEquals(2, h.db.cachedMessageDao().getTotalCount())
            assertTrue(h.settingsRepo.settings.first().defaultSmsOnboardingPresented)
            assertTrue(uncaughtExceptions.isEmpty())
        } finally {
            scope.cancel()
            h.db.close()
        }
    }

    @Test
    fun `02 existing SMS and MMS history syncs cleanly on first launch`() = runBlocking {
        val scope = testScope()
        val h = createIsolatedHarness(scope)
        try {
            grantSmsRoleAndSmsPermissions()
            fakeSmsProvider.insertSms(101L, 1L, "+15551234567", "Hello SMS", 10_000L, read = 1)
            fakeMmsProvider.insertMms(
                id = 201L,
                threadId = 2L,
                dateSec = 20L,
                read = 0,
                address = "+15557654321",
                textBody = "Photo caption",
                partId = 9001L,
                contentType = "image/jpeg"
            )

            h.syncCoordinator.syncNow()

            assertTrue(h.syncCoordinator.syncState.value.initialImportCompleted)
            assertEquals(2, h.db.cachedMessageDao().getTotalCount())
            val mmsMsg = h.db.cachedMessageDao().getByKey("mms:201")
            assertNotNull(mmsMsg)
            assertEquals("+15557654321", mmsMsg?.address)
            assertEquals("Photo caption", mmsMsg?.body)
            val mmsConv = h.db.cachedConversationDao().getByThreadId(2L)
            assertNotNull(mmsConv)
            assertEquals(1, mmsConv?.unreadCount)
            assertTrue(uncaughtExceptions.isEmpty())
        } finally {
            scope.cancel()
            h.db.close()
        }
    }

    @Test
    fun `03 large SMS history over multiple pages imports completely without OOM or truncation`() = runBlocking {
        val scope = testScope()
        val h = createIsolatedHarness(scope, smsPageSize = 100)
        try {
            grantSmsRoleAndSmsPermissions()
            val totalMessages = 550
            val threadCount = 25
            for (i in 1..totalMessages) {
                val threadId = ((i - 1) % threadCount + 1).toLong()
                fakeSmsProvider.insertSms(
                    id = i.toLong(),
                    threadId = threadId,
                    address = "+1555000${1000 + threadId}",
                    body = "History message #$i",
                    dateMs = 1_000_000L + i * 100L,
                    read = if (i % 5 == 0) 0 else 1
                )
            }

            h.syncCoordinator.syncNow()

            assertTrue(h.syncCoordinator.syncState.value.initialImportCompleted)
            assertEquals(totalMessages, h.db.cachedMessageDao().getTotalCount())
            assertEquals(threadCount, h.db.cachedConversationDao().getAll().size)
            assertNull(h.syncCoordinator.syncState.value.error)
            assertTrue(uncaughtExceptions.isEmpty())
        } finally {
            scope.cancel()
            h.db.close()
        }
    }

    @Test
    fun `04 activity destruction and recreation during default SMS role selection returns cleanly`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controller.create().start().resume()

        // Save state while external role picker is open, then destroy Activity
        val outState = Bundle()
        controller.saveInstanceState(outState)
        controller.pause().stop().destroy()

        // System grants ROLE_SMS while activity is destroyed
        grantSmsRoleAndSmsPermissions()

        val recreated = Robolectric.buildActivity(MainActivity::class.java)
        recreated.create(outState).start().resume()
        assertFalse(recreated.get().isFinishing)
        recreated.pause().stop().destroy()
    }

    @Test
    fun `05 rapid repeated onResume and permission callbacks coalesce without duplicate initial import`() = runBlocking {
        val scope = testScope()
        val h = createIsolatedHarness(scope)
        try {
            fakeSmsProvider.insertSms(1L, 1L, "+15551112222", "Msg 1", 1000L, read = 1)
            val inboxVm = InboxViewModel(h.repo)
            val settingsVm = SettingsViewModel(h.repo)

            grantSmsRoleAndSmsPermissions()
            inboxVm.onDefaultSmsRoleResult(true)

            repeat(10) {
                inboxVm.refreshRoleAndPermissionState()
                settingsVm.refresh()
                h.syncCoordinator.ensureObserversStarted()
                h.syncCoordinator.requestSync(forceFullReconcile = false)
            }
            shadowOf(Looper.getMainLooper()).idle()

            var attempts = 0
            while (!h.syncCoordinator.syncState.value.initialImportCompleted && attempts < 120) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(50L)
                attempts++
            }
            delay(100L)

            assertEquals(1, h.syncCoordinator.initialImportRunCount)
            assertEquals(1, h.db.cachedMessageDao().getTotalCount())
            assertTrue(uncaughtExceptions.isEmpty())
        } finally {
            scope.cancel()
            h.db.close()
        }
    }

    @Test
    fun `06 failures in provider query contact refresh and single item observer never crash process`() = runBlocking {
        val scope = testScope()
        val h = createIsolatedHarness(scope)
        try {
            grantSmsRoleAndSmsPermissions()
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            fakeSmsProvider.insertSms(1L, 1L, "+15559990001", "Initial ok", 1000L, read = 1)

            // 1. Failing provider during initial import surfaces safe error, does NOT throw uncaught
            fakeSmsProvider.failQueries = true
            h.syncCoordinator.syncNow()
            assertFalse(h.syncCoordinator.syncState.value.initialImportCompleted)
            assertNotNull(h.syncCoordinator.syncState.value.error)

            // 2. Recover provider and complete initial import
            fakeSmsProvider.failQueries = false
            h.syncCoordinator.retryFailedSync()
            var attempts = 0
            while (!h.syncCoordinator.syncState.value.initialImportCompleted && attempts < 120) {
                delay(50L)
                attempts++
            }
            assertTrue(h.syncCoordinator.syncState.value.initialImportCompleted)

            // 3. Inject failures into provider (triggered via single-item ContentObserver) & contacts
            h.syncCoordinator.ensureObserversStarted()
            fakeSmsProvider.failQueries = true
            fakeContactsProvider.failQueries = true
            app.contentResolver.notifyChange(Uri.parse("content://sms/42"), null)
            app.contentResolver.notifyChange(ContactsContract.Contacts.CONTENT_URI, null)
            h.syncCoordinator.refreshCachedContactInfo()
            delay(600L)

            // 4. Zero uncaught exceptions in SupervisorJob child coroutines
            assertTrue("Expected zero uncaught exceptions, got: $uncaughtExceptions", uncaughtExceptions.isEmpty())
        } finally {
            fakeSmsProvider.failQueries = false
            fakeContactsProvider.failQueries = false
            scope.cancel()
            h.db.close()
        }
    }

    @Test
    fun `07 denied optional permissions after default SMS grant still initialize inbox and ViewModels safely`() = runBlocking {
        val scope = testScope()
        val h = createIsolatedHarness(scope)
        try {
            grantSmsRoleAndSmsPermissions()
            shadowOf(app).denyPermissions(
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.POST_NOTIFICATIONS
            )
            fakeSmsProvider.insertSms(1L, 7L, "+15554443333", "Works without contacts", 3000L, read = 0)

            assertEquals(0, h.roleManager.missingRequiredSmsPermissions().size)
            assertTrue(h.roleManager.missingCorePermissions().contains(Manifest.permission.READ_CONTACTS))
            assertTrue(h.roleManager.missingCorePermissions().contains(Manifest.permission.READ_PHONE_STATE))

            h.syncCoordinator.syncNow()
            val inboxVm = InboxViewModel(h.repo)
            val convoVm = ConversationViewModel(h.repo, 7L, "+15554443333", "+15554443333")
            val composeVm = ComposeViewModel(h.repo)
            val settingsVm = SettingsViewModel(h.repo)
            settingsVm.refresh()
            delay(100L)

            assertEquals(1, h.db.cachedConversationDao().getAll().size)
            assertEquals("+15554443333", h.db.cachedConversationDao().getByThreadId(7L)?.displayName)
            assertFalse(inboxVm.uiState.value.showFirstLaunchOnboarding)
            assertNotNull(convoVm.uiState.value)
            assertNotNull(composeVm.uiState.value)
            assertTrue(uncaughtExceptions.isEmpty())
        } finally {
            scope.cancel()
            h.db.close()
        }
    }

    @Test
    fun `08 default SMS role revocation and re-grant updates state cleanly without onboarding loop`() = runBlocking {
        val scope = testScope()
        val h = createIsolatedHarness(scope)
        try {
            val inboxVm = InboxViewModel(h.repo)
            grantSmsRoleAndSmsPermissions()
            fakeSmsProvider.insertSms(1L, 1L, "+15558881111", "Hello", 1000L, read = 1)
            inboxVm.onDefaultSmsRoleResult(true)

            var attempts = 0
            while (!h.syncCoordinator.syncState.value.initialImportCompleted && attempts < 120) {
                delay(50L)
                attempts++
            }
            assertTrue(h.syncCoordinator.syncState.value.initialImportCompleted)

            // Revoke role & permissions externally
            revokeSmsRoleAndPermissions()
            inboxVm.refreshRoleAndPermissionState()
            assertFalse(inboxVm.uiState.value.showFirstLaunchOnboarding)

            // Re-grant role & permissions later with a new message
            grantSmsRoleAndSmsPermissions()
            fakeSmsProvider.insertSms(2L, 1L, "+15558881111", "While away", 2000L, read = 0)
            inboxVm.refreshRoleAndPermissionState()
            shadowOf(Looper.getMainLooper()).idle()

            var reGrantAttempts = 0
            while ((h.db.cachedMessageDao().getTotalCount() < 2 ||
                    h.syncCoordinator.syncState.value.isSyncing) && reGrantAttempts < 120) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(50L)
                reGrantAttempts++
            }
            assertEquals(2, h.db.cachedMessageDao().getTotalCount())
            assertTrue(uncaughtExceptions.isEmpty())
        } finally {
            scope.cancel()
            h.db.close()
        }
    }

    @Test
    fun `09 existing v1 Room database upgrades to v3 and preserves user metadata across first sync`() = runBlocking {
        val dbName = "nova_upgrade_stability_test.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // Create legacy v1 schema with user metadata (pinned thread, draft, starred row)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(app)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `conversation_meta` (
                                `threadId` INTEGER NOT NULL, `isPinned` INTEGER NOT NULL,
                                `pinnedAt` INTEGER NOT NULL, `isArchived` INTEGER NOT NULL,
                                `forceUnread` INTEGER NOT NULL, `preferredSimSubId` INTEGER,
                                PRIMARY KEY(`threadId`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `starred_messages` (
                                `compositeKey` TEXT NOT NULL, `threadId` INTEGER NOT NULL,
                                `messageId` INTEGER NOT NULL, `isMms` INTEGER NOT NULL,
                                `starredAt` INTEGER NOT NULL, PRIMARY KEY(`compositeKey`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `drafts` (
                                `threadId` INTEGER NOT NULL, `recipientAddress` TEXT NOT NULL,
                                `body` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL,
                                PRIMARY KEY(`threadId`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `local_blocked` (
                                `normalizedNumber` TEXT NOT NULL, `displayNumber` TEXT NOT NULL,
                                `blockedAt` INTEGER NOT NULL, PRIMARY KEY(`normalizedNumber`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `pending_deletions` (
                                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                `targetType` TEXT NOT NULL, `threadId` INTEGER NOT NULL,
                                `messageId` INTEGER, `isMms` INTEGER NOT NULL,
                                `senderDisplay` TEXT NOT NULL, `previewSnippet` TEXT NOT NULL,
                                `createdAtWallMs` INTEGER NOT NULL, `deadlineElapsedMs` INTEGER NOT NULL,
                                `notificationId` INTEGER, `committed` INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.use { v1 ->
            v1.execSQL("INSERT INTO conversation_meta VALUES (42, 1, 99999, 0, 0, NULL)")
            v1.execSQL("INSERT INTO drafts VALUES (42, '+15550004242', 'Saved draft', 12345)")
        }
        helper.close()

        val upgradedDb = Room.databaseBuilder(app, NovaDatabase::class.java, dbName)
            .addMigrations(NovaDatabase.MIGRATION_1_2, NovaDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        try {
            grantSmsRoleAndSmsPermissions()
            fakeSmsProvider.insertSms(10L, 42L, "+15550004242", "Synced msg", 5000L, read = 1)
            val roleManager = SmsRoleManager(app)
            val contactRepo = ContactRepository(app, roleManager)
            val provider = SmsProviderDataSource(app, roleManager, contactRepo)
            val coordinator = SmsSyncCoordinator(upgradedDb, provider, contactRepo, roleManager)
            coordinator.syncNow()

            assertTrue(upgradedDb.conversationMetaDao().getByThreadId(42L)?.isPinned == true)
            assertEquals("Saved draft", upgradedDb.draftDao().getByThreadId(42L)?.body)
            assertEquals(1, upgradedDb.cachedMessageDao().getTotalCount())
        } finally {
            upgradedDb.close()
            File(dbFile.path).delete()
        }
    }

    @Test
    fun `10 stress loop of repeated fresh launch role grants and syncs has zero uncaught exceptions`() = runBlocking {
        fakeSmsProvider.insertSms(1L, 1L, "+15557770001", "Msg A", 1000L, read = 0)
        fakeSmsProvider.insertSms(2L, 2L, "+15557770002", "Msg B", 2000L, read = 1)

        repeat(5) { cycle ->
            revokeSmsRoleAndPermissions()
            val scope = testScope()
            val h = createIsolatedHarness(scope)
            try {
                h.settingsRepo.setDefaultSmsOnboardingPresented(false)
                val vm = InboxViewModel(h.repo)
                grantSmsRoleAndSmsPermissions()
                vm.onDefaultSmsRoleResult(true)
                vm.refreshRoleAndPermissionState()
                shadowOf(Looper.getMainLooper()).idle()

                var attempts = 0
                while (!h.syncCoordinator.syncState.value.initialImportCompleted && attempts < 120) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(50L)
                    attempts++
                }
                assertTrue("Cycle $cycle did not finish import", h.syncCoordinator.syncState.value.initialImportCompleted)
                assertEquals(2, h.db.cachedMessageDao().getTotalCount())
            } finally {
                scope.cancel()
                h.db.close()
            }
        }
        assertTrue("Expected zero uncaught exceptions across stress cycles", uncaughtExceptions.isEmpty())
    }

    private data class TestHarness(
        val db: NovaDatabase,
        val settingsRepo: SettingsRepository,
        val roleManager: SmsRoleManager,
        val contactRepo: ContactRepository,
        val provider: SmsProviderDataSource,
        val syncCoordinator: SmsSyncCoordinator,
        val repo: SmsRepository
    )

    private class RichFakeTelephonyProvider(private val isMms: Boolean) : ContentProvider() {
        @Volatile
        var failQueries: Boolean = false
        private lateinit var sqlDb: SQLiteDatabase

        override fun onCreate(): Boolean {
            sqlDb = SQLiteDatabase.create(null)
            if (!isMms) {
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
                sqlDb.execSQL("CREATE TABLE mms_part (_id INTEGER PRIMARY KEY, mid INTEGER, ct TEXT, text TEXT, name TEXT)")
                sqlDb.execSQL("CREATE TABLE mms_addr (mms_id INTEGER, address TEXT, type INTEGER)")
            }
            return true
        }

        fun insertSms(id: Long, threadId: Long, address: String, body: String, dateMs: Long, read: Int) {
            val cv = ContentValues().apply {
                put("_id", id)
                put("thread_id", threadId)
                put("address", address)
                put("body", body)
                put("date", dateMs)
                put("type", Telephony.Sms.MESSAGE_TYPE_INBOX)
                put("status", -1)
                put("read", read)
                put("sub_id", -1)
            }
            sqlDb.replaceOrThrow("sms", null, cv)
        }

        fun insertMms(
            id: Long,
            threadId: Long,
            dateSec: Long,
            read: Int,
            address: String,
            textBody: String,
            partId: Long,
            contentType: String
        ) {
            sqlDb.replaceOrThrow("mms", null, ContentValues().apply {
                put("_id", id)
                put("thread_id", threadId)
                put("date", dateSec)
                put("msg_box", Telephony.Mms.MESSAGE_BOX_INBOX)
                put("read", read)
                put("sub_id", -1)
            })
            sqlDb.replaceOrThrow("mms_part", null, ContentValues().apply {
                put("_id", partId)
                put("mid", id)
                put("ct", "text/plain")
                put("text", textBody)
                put("name", "body.txt")
            })
            sqlDb.replaceOrThrow("mms_part", null, ContentValues().apply {
                put("_id", partId + 1L)
                put("mid", id)
                put("ct", contentType)
                put("text", null as String?)
                put("name", "photo.jpg")
            })
            sqlDb.insert("mms_addr", null, ContentValues().apply {
                put("mms_id", id)
                put("address", address)
                put("type", 137)
            })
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
            if (failQueries) throw IllegalStateException("Simulated telephony failure")
            val path = uri.path.orEmpty()
            if (isMms && path == "/part") {
                return sqlDb.query("mms_part", projection, selection, selectionArgs, null, null, sortOrder)
            }
            if (isMms && path.endsWith("/addr")) {
                val mmsId = uri.pathSegments.firstOrNull()?.toLongOrNull() ?: -1L
                return sqlDb.query("mms_addr", projection, "mms_id = ?", arrayOf(mmsId.toString()), null, null, null)
            }
            val table = if (isMms) "mms" else "sms"
            val lastSeg = uri.lastPathSegment?.toLongOrNull()
            val (where, args) = if (lastSeg != null) "_id = ?" to arrayOf(lastSeg.toString()) else selection to selectionArgs
            return sqlDb.query(table, projection, where, args, null, null, sortOrder)
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private class FakeContactsProvider : ContentProvider() {
        @Volatile
        var failQueries: Boolean = false
        override fun onCreate(): Boolean = true
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            if (failQueries) throw IllegalStateException("Simulated contacts failure")
            return MatrixCursor(projection ?: arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME))
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
