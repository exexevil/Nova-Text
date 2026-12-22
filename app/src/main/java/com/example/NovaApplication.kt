package com.example

import android.app.Application
import com.example.data.local.NovaDatabase
import com.example.data.local.SettingsRepository
import com.example.data.sms.ContactRepository
import com.example.data.sms.PendingDeletionManager
import com.example.data.sms.SimSubscriptionManager
import com.example.data.sms.SmsProviderDataSource
import com.example.data.sms.SmsRepository
import com.example.data.sms.SmsRoleManager
import com.example.domain.model.PendingDeletionType
import com.example.domain.otp.OtpDetectionEngine
import com.example.notification.NovaNotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Lightweight dependency container initialized lazily to keep cold start fast.
 */
class NovaAppContainer(private val application: Application) {

    @Volatile
    var activeOpenThreadId: Long = -1L

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: NovaDatabase by lazy { NovaDatabase.getInstance(application) }
    val settingsRepository: SettingsRepository by lazy { SettingsRepository(application) }
    val roleManager: SmsRoleManager by lazy { SmsRoleManager(application) }
    val simManager: SimSubscriptionManager by lazy { SimSubscriptionManager(application, roleManager) }
    val contactRepository: ContactRepository by lazy { ContactRepository(application, roleManager) }
    val otpEngine: OtpDetectionEngine by lazy { OtpDetectionEngine() }
    val providerDataSource: SmsProviderDataSource by lazy {
        SmsProviderDataSource(application, roleManager, contactRepository)
    }
    val notificationManager: NovaNotificationManager by lazy {
        NovaNotificationManager(application, roleManager)
    }

    val pendingDeletionManager: PendingDeletionManager by lazy {
        PendingDeletionManager(
            dao = database.pendingDeletionDao(),
            onCommitDelete = { item ->
                val deleted = when (item.targetType) {
                    PendingDeletionType.MESSAGE -> {
                        val msgId = item.messageId ?: return@PendingDeletionManager false
                        providerDataSource.deleteMessage(msgId, isMms = item.isMms)
                    }
                    PendingDeletionType.CONVERSATION -> {
                        val ok = providerDataSource.deleteConversation(item.threadId)
                        if (ok) {
                            database.conversationMetaDao().delete(item.threadId)
                            database.starredMessageDao().deleteForThread(item.threadId)
                            database.draftDao().delete(item.threadId)
                        }
                        ok
                    }
                }
                item.notificationId?.let { notificationManager.dismiss(it, clearSnapshot = true) }
                smsRepository.notifyDataChanged()
                deleted
            },
            onUndoRestored = {
                smsRepository.notifyDataChanged()
            },
            scope = appScope
        )
    }

    val smsRepository: SmsRepository by lazy {
        SmsRepository(
            context = application,
            provider = providerDataSource,
            metaDao = database.conversationMetaDao(),
            starredDao = database.starredMessageDao(),
            draftDao = database.draftDao(),
            localBlockedDao = database.localBlockedDao(),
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
            val settings = settingsRepository.current()
            notificationManager.ensureChannels(settings)
            pendingDeletionManager.recoverAfterProcessStart()
            // Keep notification channel dismissal aligned when pending deletion commits
            pendingDeletionManager.events.collectLatest { event ->
                if (event is PendingDeletionManager.Event.Committed) {
                    event.item.notificationId?.let {
                        notificationManager.dismiss(it, clearSnapshot = true)
                    }
                }
            }
        }
    }
}

class NovaApplication : Application() {
    val container: NovaAppContainer by lazy { NovaAppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        container.warmUpAsync()
    }
}
