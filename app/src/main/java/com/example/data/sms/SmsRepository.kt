package com.example.data.sms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.core.content.FileProvider
import com.example.data.local.ConversationMetaDao
import com.example.data.local.ConversationMetaEntity
import com.example.data.local.DraftDao
import com.example.data.local.DraftEntity
import com.example.data.local.LocalBlockedDao
import com.example.data.local.LocalBlockedEntity
import com.example.data.local.SettingsRepository
import com.example.data.local.StarredMessageDao
import com.example.data.local.StarredMessageEntity
import com.example.domain.model.BlockedEntry
import com.example.domain.model.Conversation
import com.example.domain.model.Message
import com.example.domain.model.MessageDirection
import com.example.domain.model.PendingDeletion
import com.example.domain.model.PendingDeletionType
import com.example.domain.model.SearchResult
import com.example.domain.otp.OtpDetectionEngine
import com.example.receiver.SmsStatusReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

sealed class SendResult {
    data class Sent(val messageId: Long, val threadId: Long) : SendResult()
    data class Error(val reason: String) : SendResult()
}

class SmsRepository(
    private val context: Context,
    val provider: SmsProviderDataSource,
    private val metaDao: ConversationMetaDao,
    private val starredDao: StarredMessageDao,
    private val draftDao: DraftDao,
    private val localBlockedDao: LocalBlockedDao,
    val contactRepository: ContactRepository,
    val simManager: SimSubscriptionManager,
    val roleManager: SmsRoleManager,
    val otpEngine: OtpDetectionEngine,
    val settingsRepository: SettingsRepository,
    val pendingDeletionManager: PendingDeletionManager
) {
    private val refreshTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    private val requestCodeCounter = AtomicInteger(1000)

    fun notifyDataChanged() {
        refreshTrigger.tryEmit(Unit)
    }

    private val changeStream: Flow<Unit> = merge(
        provider.observeProviderChanges(),
        refreshTrigger
    )

    val conversations: Flow<List<Conversation>> = combine(
        changeStream,
        metaDao.observeAll(),
        draftDao.observeAll(),
        localBlockedDao.observeAll(),
        pendingDeletionManager.activePendingDeletions,
        settingsRepository.settings
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val metas = (values[1] as List<ConversationMetaEntity>).associateBy { it.threadId }
        @Suppress("UNCHECKED_CAST")
        val drafts = (values[2] as List<DraftEntity>).associateBy { it.threadId }
        @Suppress("UNCHECKED_CAST")
        val localBlocked = (values[3] as List<LocalBlockedEntity>).map { it.normalizedNumber }.toSet()
        @Suppress("UNCHECKED_CAST")
        val pending = values[4] as List<PendingDeletion>
        val settings = values[5] as com.example.domain.model.NovaSettings

        val hiddenThreadIds = pending
            .filter { it.targetType == PendingDeletionType.CONVERSATION }
            .map { it.threadId }
            .toSet()

        val systemBlocked = provider.loadSystemBlockedNumbers().map { it.normalizedNumber }.toSet()
        val allBlocked = localBlocked + systemBlocked

        val raw = provider.loadConversations(excludedThreadIds = hiddenThreadIds)
        raw.map { convo ->
            val meta = metas[convo.threadId]
            val draft = drafts[convo.threadId]
            val normalizedAddr = PhoneNumberHelper.normalize(convo.address)
            val isBlocked = allBlocked.contains(normalizedAddr) ||
                allBlocked.any { PhoneNumberHelper.sameNumber(it, convo.address) }

            val otp = if (settings.otpDetectorEnabled && !convo.lastMessageIsOutgoing && !convo.lastMessageIsMms) {
                otpEngine.detect(
                    messageBody = convo.snippet,
                    sender = convo.address,
                    strictMode = settings.strictOtpMode
                ).takeIf { it.isOtp }
            } else null

            convo.copy(
                isPinned = meta?.isPinned == true,
                isArchived = meta?.isArchived == true,
                isBlocked = isBlocked,
                unreadCount = if (meta?.forceUnread == true && convo.unreadCount == 0) 1 else convo.unreadCount,
                draftText = draft?.body?.takeIf { it.isNotBlank() },
                preferredSimSubId = meta?.preferredSimSubId,
                detectedOtp = otp
            )
        }.sortedWith(
            compareByDescending<Conversation> { it.isPinned }
                .thenByDescending { metas[it.threadId]?.pinnedAt ?: 0L }
                .thenByDescending { it.timestamp }
        )
    }

    fun observeMessages(threadId: Long, limit: Int): Flow<List<Message>> = combine(
        changeStream,
        starredDao.observeKeysForThread(threadId),
        pendingDeletionManager.activePendingDeletions,
        settingsRepository.settings
    ) { _, starredKeys, pending, settings ->
        val starredSet = starredKeys.toSet()
        val excludedSmsIds = pending
            .filter { it.targetType == PendingDeletionType.MESSAGE && it.threadId == threadId && !it.isMms }
            .mapNotNull { it.messageId }
            .toSet()
        val excludedMmsIds = pending
            .filter { it.targetType == PendingDeletionType.MESSAGE && it.threadId == threadId && it.isMms }
            .mapNotNull { it.messageId }
            .toSet()

        provider.loadMessages(
            threadId = threadId,
            limit = limit,
            excludedMessageIds = excludedSmsIds,
            excludedMmsIds = excludedMmsIds
        ).map { msg ->
            val otp = if (settings.otpDetectorEnabled &&
                msg.direction == MessageDirection.INCOMING &&
                !msg.isMms
            ) {
                otpEngine.detect(
                    messageBody = msg.body,
                    sender = msg.address,
                    strictMode = settings.strictOtpMode
                ).takeIf { it.isOtp }
            } else null

            msg.copy(
                isStarred = msg.compositeKey in starredSet,
                otpResult = otp
            )
        }
    }

    suspend fun search(query: String): List<SearchResult> {
        val current = conversations.first()
        return provider.searchMessages(query, current)
    }

    suspend fun sendSms(
        recipient: String,
        body: String,
        threadId: Long = -1L,
        preferredSimSubId: Int? = null
    ): SendResult = withContext(Dispatchers.IO) {
        val trimmedRecipient = recipient.trim()
        val trimmedBody = body.trim()
        if (!PhoneNumberHelper.isValidRecipient(trimmedRecipient)) {
            return@withContext SendResult.Error("Enter a valid phone number")
        }
        if (trimmedBody.isEmpty()) {
            return@withContext SendResult.Error("Message cannot be empty")
        }
        if (!roleManager.hasSendSmsPermission()) {
            return@withContext SendResult.Error("SMS send permission not granted")
        }

        val settings = settingsRepository.current()
        val subId = simManager.resolveSubscriptionId(preferredSimSubId, settings.preferredSimSubId)
        val smsManager = simManager.getSmsManager(subId)
            ?: return@withContext SendResult.Error("No active SIM card available to send this message.")

        val inserted = provider.insertOutgoingSms(
            address = trimmedRecipient,
            body = trimmedBody,
            threadId = threadId,
            subscriptionId = subId
        )
        val messageId = inserted?.first ?: -1L
        val resolvedThreadId = inserted?.second ?: provider.getOrCreateThreadId(setOf(trimmedRecipient))

        try {
            val parts = smsManager.divideMessage(trimmedBody)
            if (parts.size <= 1) {
                val sentIntent = buildStatusPendingIntent(
                    action = SmsStatusReceiver.ACTION_SMS_SENT,
                    messageId = messageId,
                    threadId = resolvedThreadId
                )
                val deliveryIntent = if (settings.deliveryReportsEnabled) {
                    buildStatusPendingIntent(
                        action = SmsStatusReceiver.ACTION_SMS_DELIVERED,
                        messageId = messageId,
                        threadId = resolvedThreadId
                    )
                } else null
                smsManager.sendTextMessage(trimmedRecipient, null, trimmedBody, sentIntent, deliveryIntent)
            } else {
                val sentIntents = ArrayList<PendingIntent>(parts.size)
                val deliveryIntents = if (settings.deliveryReportsEnabled) ArrayList<PendingIntent>(parts.size) else null
                parts.forEachIndexed { index, _ ->
                    sentIntents.add(
                        buildStatusPendingIntent(
                            action = SmsStatusReceiver.ACTION_SMS_SENT,
                            messageId = messageId,
                            threadId = resolvedThreadId,
                            partIndex = index,
                            totalParts = parts.size
                        )
                    )
                    if (deliveryIntents != null) {
                        deliveryIntents.add(
                            buildStatusPendingIntent(
                                action = SmsStatusReceiver.ACTION_SMS_DELIVERED,
                                messageId = messageId,
                                threadId = resolvedThreadId,
                                partIndex = index,
                                totalParts = parts.size
                            )
                        )
                    }
                }
                smsManager.sendMultipartTextMessage(
                    trimmedRecipient,
                    null,
                    parts,
                    sentIntents,
                    deliveryIntents
                )
            }
            if (resolvedThreadId >= 0) {
                draftDao.delete(resolvedThreadId)
            }
            notifyDataChanged()
            SendResult.Sent(messageId = messageId, threadId = resolvedThreadId)
        } catch (e: Exception) {
            if (messageId > 0) {
                provider.updateSmsTypeAndStatus(
                    messageId = messageId,
                    type = Telephony.Sms.MESSAGE_TYPE_FAILED,
                    status = Telephony.Sms.STATUS_FAILED
                )
            }
            notifyDataChanged()
            SendResult.Error(e.localizedMessage ?: "Failed to send SMS")
        }
    }

    suspend fun retryFailedMessage(message: Message): SendResult {
        if (message.id > 0 && !message.isMms) {
            provider.deleteMessage(message.id, isMms = false)
        }
        return sendSms(
            recipient = message.address,
            body = message.body,
            threadId = message.threadId,
            preferredSimSubId = message.subscriptionId.takeIf { it >= 0 }
        )
    }

    /**
     * Practical MMS image dispatch via Android's SmsManager.sendMultimediaMessage.
     * Note: actual delivery requires carrier MMS APN configuration and active cellular data.
     */
    suspend fun sendMmsImage(
        recipient: String,
        imageUri: Uri,
        caption: String,
        threadId: Long,
        preferredSimSubId: Int? = null
    ): SendResult = withContext(Dispatchers.IO) {
        if (!roleManager.hasSendSmsPermission()) {
            return@withContext SendResult.Error("SMS/MMS permission not granted")
        }
        val settings = settingsRepository.current()
        val subId = simManager.resolveSubscriptionId(preferredSimSubId, settings.preferredSimSubId)
        val smsManager = simManager.getSmsManager(subId)
            ?: return@withContext SendResult.Error("No active SIM card available for MMS.")

        try {
            val mmsDir = File(context.cacheDir, "mms").apply { mkdirs() }
            val stagedFile = File(mmsDir, "outgoing_${System.currentTimeMillis()}.pdu")
            // Stage basic PDU-ready bytes safely via FileProvider; carrier validation happens in platform MMS service.
            val pduBytes = MmsPduBuilder.buildBasicImagePdu(
                context = context,
                recipient = recipient,
                imageUri = imageUri,
                caption = caption
            ) ?: return@withContext SendResult.Error("Could not read selected image for MMS.")
            stagedFile.writeBytes(pduBytes)

            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                stagedFile
            )
            val sentIntent = buildStatusPendingIntent(
                action = SmsStatusReceiver.ACTION_MMS_SENT,
                messageId = -1L,
                threadId = threadId
            )
            smsManager.sendMultimediaMessage(context, contentUri, null, null, sentIntent)
            val resolvedThread = if (threadId >= 0) threadId else provider.getOrCreateThreadId(setOf(recipient))
            notifyDataChanged()
            SendResult.Sent(messageId = -1L, threadId = resolvedThread)
        } catch (e: Exception) {
            SendResult.Error("MMS sending depends on carrier configuration and active mobile data.")
        }
    }

    suspend fun markThreadRead(threadId: Long) {
        provider.markThreadAsRead(threadId)
        val existing = metaDao.getByThreadId(threadId)
        if (existing != null && existing.forceUnread) {
            metaDao.upsert(existing.copy(forceUnread = false))
        }
        notifyDataChanged()
    }

    suspend fun markThreadUnread(threadId: Long) {
        val existing = metaDao.getByThreadId(threadId) ?: ConversationMetaEntity(threadId = threadId)
        metaDao.upsert(existing.copy(forceUnread = true))
        notifyDataChanged()
    }

    suspend fun markAllRead() {
        provider.markAllAsRead()
        notifyDataChanged()
    }

    suspend fun togglePin(threadId: Long) {
        val existing = metaDao.getByThreadId(threadId) ?: ConversationMetaEntity(threadId = threadId)
        val newPin = !existing.isPinned
        metaDao.upsert(existing.copy(isPinned = newPin, pinnedAt = if (newPin) System.currentTimeMillis() else 0L))
    }

    suspend fun setArchived(threadId: Long, archived: Boolean) {
        val existing = metaDao.getByThreadId(threadId) ?: ConversationMetaEntity(threadId = threadId)
        metaDao.upsert(existing.copy(isArchived = archived))
    }

    suspend fun setThreadPreferredSim(threadId: Long, subId: Int?) {
        val existing = metaDao.getByThreadId(threadId) ?: ConversationMetaEntity(threadId = threadId)
        metaDao.upsert(existing.copy(preferredSimSubId = subId))
    }

    suspend fun toggleStar(message: Message) {
        val existing = starredDao.get(message.compositeKey)
        if (existing != null) {
            starredDao.delete(message.compositeKey)
        } else {
            starredDao.insert(
                StarredMessageEntity(
                    compositeKey = message.compositeKey,
                    threadId = message.threadId,
                    messageId = message.id,
                    isMms = message.isMms,
                    starredAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun saveDraft(threadId: Long, recipient: String, body: String) {
        if (threadId <= 0L) return
        if (!settingsRepository.current().autoSaveDraftsEnabled) return
        if (body.isBlank()) {
            draftDao.delete(threadId)
        } else {
            draftDao.upsert(
                DraftEntity(
                    threadId = threadId,
                    recipientAddress = recipient,
                    body = body,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun getDraft(threadId: Long): String =
        draftDao.getByThreadId(threadId)?.body.orEmpty()

    suspend fun blockNumber(number: String) {
        val normalized = PhoneNumberHelper.normalize(number)
        if (normalized.isBlank()) return
        localBlockedDao.insert(
            LocalBlockedEntity(
                normalizedNumber = normalized,
                displayNumber = number,
                blockedAt = System.currentTimeMillis()
            )
        )
        provider.blockNumberInSystem(number)
        notifyDataChanged()
    }

    suspend fun unblockNumber(number: String) {
        val normalized = PhoneNumberHelper.normalize(number)
        localBlockedDao.delete(normalized)
        provider.unblockNumberInSystem(number)
        notifyDataChanged()
    }

    fun observeBlockedEntries(): Flow<List<BlockedEntry>> = combine(
        localBlockedDao.observeAll(),
        changeStream
    ) { local, _ ->
        val system = provider.loadSystemBlockedNumbers()
        val byNorm = LinkedHashMap<String, BlockedEntry>()
        system.forEach { byNorm[it.normalizedNumber] = it }
        local.forEach {
            if (!byNorm.containsKey(it.normalizedNumber)) {
                byNorm[it.normalizedNumber] = BlockedEntry(
                    normalizedNumber = it.normalizedNumber,
                    displayNumber = it.displayNumber,
                    isSystemBlocked = false,
                    blockedAt = it.blockedAt
                )
            }
        }
        byNorm.values.toList()
    }

    private fun buildStatusPendingIntent(
        action: String,
        messageId: Long,
        threadId: Long,
        partIndex: Int = 0,
        totalParts: Int = 1
    ): PendingIntent {
        val intent = Intent(context, SmsStatusReceiver::class.java).apply {
            this.action = action
            putExtra(SmsStatusReceiver.EXTRA_MESSAGE_ID, messageId)
            putExtra(SmsStatusReceiver.EXTRA_THREAD_ID, threadId)
            putExtra(SmsStatusReceiver.EXTRA_PART_INDEX, partIndex)
            putExtra(SmsStatusReceiver.EXTRA_TOTAL_PARTS, totalParts)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getBroadcast(
            context,
            requestCodeCounter.incrementAndGet(),
            intent,
            flags
        )
    }
}
