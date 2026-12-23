package com.example

import android.app.ActivityManager
import android.app.Application
import android.os.Build
import com.example.data.backup.EncryptedBackupManager
import com.example.data.local.NovaDatabase
import com.example.data.local.SettingsRepository
import com.example.data.sms.ContactRepository
import com.example.data.sms.MessageReminderManager
import com.example.data.sms.MultipartSmsStatusTracker
import com.example.data.sms.PendingDeletionManager
import com.example.data.sms.ScheduledMessageManager
import com.example.data.sms.SimSubscriptionManager
import com.example.data.sms.SmsProviderDataSource
import com.example.data.sms.SmsRepository
import com.example.data.sms.SmsRoleManager
import com.example.data.sms.SmsSyncCoordinator
import com.example.domain.model.PendingDeletionType
import com.example.domain.otp.OtpDetectionEngine
import com.example.notification.NovaNotificationManager
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Lightweight dependency container initialized lazily to keep cold start fast.
 */
class NovaAppContainer(private val application: Application) {

    @Volatile
    var activeOpenThreadId: Long = -1L

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var databaseCreated = false

    val database: NovaDatabase by lazy {
        NovaDatabase.getInstance(application).also { databaseCreated = true }
    }
    val settingsRepository: SettingsRepository by lazy { SettingsRepository(application) }
    val roleManager: SmsRoleManager by lazy { SmsRoleManager(application) }
    val simManager: SimSubscriptionManager by lazy { SimSubscriptionManager(application, roleManager) }
    val contactRepository: ContactRepository by lazy { ContactRepository(application, roleManager) }
    val otpEngine: OtpDetectionEngine by lazy { OtpDetectionEngine() }
    val multipartStatusTracker: MultipartSmsStatusTracker by lazy { MultipartSmsStatusTracker() }

    val providerDataSource: SmsProviderDataSource by lazy {
        SmsProviderDataSource(application, roleManager, contactRepository)
    }
    val notificationManager: NovaNotificationManager by lazy {
        NovaNotificationManager(application, roleManager)
    }

    val syncCoordinator: SmsSyncCoordinator by lazy {
        SmsSyncCoordinator(
            database = database,
            provider = providerDataSource,
            contactRepository = contactRepository,
            roleManager = roleManager,
            scope = appScope
        )
    }

    val scheduledMessageManager: ScheduledMessageManager by lazy {
        ScheduledMessageManager(application, database.scheduledMessageDao())
    }

    val reminderManager: MessageReminderManager by lazy {
        MessageReminderManager(application, database.messageReminderDao())
    }

    val encryptedBackupManager: EncryptedBackupManager by lazy {
        EncryptedBackupManager(application, database, settingsRepository)
    }

    val pendingDeletionManager: PendingDeletionManager by lazy {
        PendingDeletionManager(
            dao = database.pendingDeletionDao(),
            onCommitDelete = { item ->
                val deleted = when (item.targetType) {
                    PendingDeletionType.MESSAGE -> {
                        val msgId = item.messageId ?: return@PendingDeletionManager false
                        val ok = providerDataSource.deleteMessage(msgId, isMms = item.isMms)
                        if (ok) {
                            syncCoordinator.deleteMessageFromCache(msgId, item.isMms, item.threadId)
                        }
                        ok
                    }
                    PendingDeletionType.CONVERSATION -> {
                        val ok = providerDataSource.deleteConversation(item.threadId)
                        if (ok) {
                            syncCoordinator.deleteConversationFromCache(item.threadId)
                            database.conversationMetaDao().delete(item.threadId)
                            database.starredMessageDao().deleteForThread(item.threadId)
                            database.draftDao().delete(item.threadId)
                        }
                        ok
                    }
                }
                item.notificationId?.let { notificationManager.dismiss(it, clearSnapshot = true) }
                deleted
            },
            onUndoRestored = {
                // Provider record was never deleted yet — removing pending row restores immediately from cache.
            },
            scope = appScope
        )
    }

    val smsRepository: SmsRepository by lazy {
        SmsRepository(
            context = application,
            provider = providerDataSource,
            cachedConversationDao = database.cachedConversationDao(),
            cachedMessageDao = database.cachedMessageDao(),
            cachedAttachmentDao = database.cachedAttachmentDao(),
            metaDao = database.conversationMetaDao(),
            starredDao = database.starredMessageDao(),
            draftDao = database.draftDao(),
            localBlockedDao = database.localBlockedDao(),
            syncCoordinator = syncCoordinator,
            contactRepository = contactRepository,
            simManager = simManager,
            roleManager = roleManager,
            otpEngine = otpEngine,
            settingsRepository = settingsRepository,
            pendingDeletionManager = pendingDeletionManager
        )
    }

    fun warmUpAsync() {
        appScope.launch {
            try {
                logPreviousAbnormalExitIfAny()
                val settings = settingsRepository.current()
                notificationManager.ensureChannels(settings)
                pendingDeletionManager.recoverAfterProcessStart()
                smsRepository.cleanupStaleMmsCacheFiles()
                scheduledMessageManager.recoverPendingWork()
                reminderManager.recoverPendingReminders()

                if (roleManager.hasReadSmsPermission()) {
                    syncCoordinator.ensureObserversStarted()
                    syncCoordinator.requestSync(forceFullReconcile = false)
                }
                if (roleManager.isDefaultSmsApp()) {
                    smsRepository.refreshSystemBlockedNumbers()
                }
                pendingDeletionManager.events.collectLatest { event ->
                    if (event is PendingDeletionManager.Event.Committed) {
                        event.item.notificationId?.let {
                            notificationManager.dismiss(it, clearSnapshot = true)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                SafeLogger.e("NovaApplication", "Warm-up task failed", t)
            }
        }
    }

    private fun logPreviousAbnormalExitIfAny() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = application.getSystemService(ActivityManager::class.java) ?: return
            val lastExit = am.getHistoricalProcessExitReasons(application.packageName, 0, 1)
                .firstOrNull() ?: return
            if (lastExit.reason != android.app.ApplicationExitInfo.REASON_EXIT_SELF) {
                SafeLogger.w(
                    "NovaApplication",
                    "Previous exit reason=${lastExit.reason} status=${lastExit.status}"
                )
            }
        }
    }
    internal fun shutdownForEmulatedProcess() {
        appScope.cancel()
        SettingsRepository.releaseContextStore(application)
        if (databaseCreated) {
            NovaDatabase.closeAndClearInstanceIfSame(database)
        }
    }
}

class NovaApplication : Application() {
    @Volatile
    private var containerCreated = false

    val container: NovaAppContainer by lazy {
        NovaAppContainer(this).also { containerCreated = true }
    }

    override fun onCreate() {
        super.onCreate()
        container.warmUpAsync()
    }

    override fun onTerminate() {
        if (containerCreated) {
            container.shutdownForEmulatedProcess()
        }
        super.onTerminate()
    }
}
