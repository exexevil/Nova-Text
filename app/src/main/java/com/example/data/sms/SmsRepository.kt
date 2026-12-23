package com.example.data.sms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.core.content.FileProvider
import com.example.data.local.CachedAttachmentDao
import com.example.data.local.CachedAttachmentEntity
import com.example.data.local.CachedConversationDao
import com.example.data.local.CachedConversationEntity
import com.example.data.local.CachedMessageDao
import com.example.data.local.CachedMessageEntity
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
import com.example.domain.model.InboxCategory
import com.example.domain.model.Message
import com.example.domain.model.MessageDirection
import com.example.domain.model.MessageStatus
import com.example.domain.model.MmsAttachment
import com.example.domain.model.OtpDetectionResult
import com.example.domain.model.PendingDeletion
import com.example.domain.model.PendingDeletionType
import com.example.domain.model.SearchFilter
import com.example.domain.model.SearchResult
import com.example.domain.model.StarredMessageItem
import com.example.domain.model.SyncState
import com.example.domain.otp.OtpDetectionEngine
import com.example.domain.security.MessageClassifier
import com.example.receiver.SmsStatusReceiver
import com.example.util.SafeLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

sealed class SendResult {
    data class Sent(val messageId: Long, val threadId: Long) : SendResult()
    data class Error(val reason: String) : SendResult()
}

private data class OtpSettingsSlice(
    val enabled: Boolean,
    val strictMode: Boolean
)

/**
 * Cache-first SMS/MMS Repository.
 *
 * All UI observation flows (`conversations`, `observeMessages`, `observeMessageCount`)
 * read strictly from the persistent Room cache — NEVER executing ContentResolver queries
 * inside Flow combine transformations. Provider synchronization is managed exclusively
 * by [SmsSyncCoordinator].
 */
class SmsRepository(
    private val context: Context,
    val provider: SmsProviderDataSource,
    private val cachedConversationDao: CachedConversationDao,
    private val cachedMessageDao: CachedMessageDao,
    private val cachedAttachmentDao: CachedAttachmentDao,
    private val metaDao: ConversationMetaDao,
    private val starredDao: StarredMessageDao,
    private val draftDao: DraftDao,
    private val localBlockedDao: LocalBlockedDao,
    val syncCoordinator: SmsSyncCoordinator,
    val contactRepository: ContactRepository,
    val simManager: SimSubscriptionManager,
    val roleManager: SmsRoleManager,
    val otpEngine: OtpDetectionEngine,
    val settingsRepository: SettingsRepository,
    val pendingDeletionManager: PendingDeletionManager
) {
    private val requestCodeCounter = AtomicInteger(1000)

    // In-memory cache of Android's system BlockedNumber entries (refreshed only on role change / block mutations)
    private val systemBlockedCache = MutableStateFlow<List<BlockedEntry>>(emptyList())

    // Bounded memoization map for OTP detection so metadata changes (pin/draft/archive) don't re-run regex
    private val otpMemo = ConcurrentHashMap<String, OtpDetectionResult?>()

    val syncState: StateFlow<SyncState> get() = syncCoordinator.syncState

    private val otpSettingsFlow: Flow<OtpSettingsSlice> = settingsRepository.settings
        .map { OtpSettingsSlice(it.otpDetectorEnabled, it.strictOtpMode) }
        .distinctUntilChanged()

    /**
     * Triggers an incremental sync when needed (never blocks UI, never forces a full history scan
     * once initial import is complete).
     */
    fun requestIncrementalSync(forceFullReconcile: Boolean = false) {
        syncCoordinator.requestSync(forceFullReconcile = forceFullReconcile)
    }

    /**
     * Refreshes cached system blocked numbers only when appropriate (role grant, block/unblock, spam screen).
     */
    suspend fun refreshSystemBlockedNumbers() = withContext(Dispatchers.IO) {
        systemBlockedCache.value = provider.loadSystemBlockedNumbers()
    }

    /**
     * Pure Room-backed conversation stream.
     * Changing theme, pinning, archiving, starring, or saving drafts emits instantaneously from Room
     * with ZERO SMS Provider queries.
     */
    val conversations: Flow<List<Conversation>> = combine(
        cachedConversationDao.observeAll(),
        metaDao.observeAll(),
        draftDao.observeAll(),
        localBlockedDao.observeAll(),
        systemBlockedCache,
        pendingDeletionManager.activePendingDeletions,
        otpSettingsFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val cached = values[0] as List<CachedConversationEntity>
        @Suppress("UNCHECKED_CAST")
        val metas = (values[1] as List<ConversationMetaEntity>).associateBy { it.threadId }
        @Suppress("UNCHECKED_CAST")
        val drafts = (values[2] as List<DraftEntity>).associateBy { it.threadId }
        @Suppress("UNCHECKED_CAST")
        val localBlocked = (values[3] as List<LocalBlockedEntity>).map { it.normalizedNumber }.toSet()
        @Suppress("UNCHECKED_CAST")
        val systemBlocked = (values[4] as List<BlockedEntry>).map { it.normalizedNumber }.toSet()
        @Suppress("UNCHECKED_CAST")
        val pending = values[5] as List<PendingDeletion>
        val otpSettings = values[6] as OtpSettingsSlice

        val hiddenThreadIds = pending
            .filter { it.targetType == PendingDeletionType.CONVERSATION }
            .map { it.threadId }
            .toSet()

        val allBlocked = localBlocked + systemBlocked

        cached
            .filter { it.threadId !in hiddenThreadIds }
            .map { row ->
                val meta = metas[row.threadId]
                val draft = drafts[row.threadId]
                val normalizedAddr = PhoneNumberHelper.normalize(row.address)
                val isBlocked = allBlocked.contains(normalizedAddr) ||
                    allBlocked.any { PhoneNumberHelper.sameNumber(it, row.address) }

                val effectiveUnread = if (meta?.forceUnread == true && row.unreadCount == 0) 1 else row.unreadCount
                val otp = if (otpSettings.enabled && !row.lastMessageIsOutgoing && !row.lastMessageIsMms) {
                    detectOtpCached(
                        key = row.lastMessageKey ?: "conv:${row.threadId}:${row.timestamp}",
                        body = row.snippet,
                        sender = row.address,
                        strictMode = otpSettings.strictMode
                    )
                } else null

                val category = MessageClassifier.classify(
                    snippet = row.snippet,
                    sender = row.address,
                    isOutgoing = row.lastMessageIsOutgoing,
                    detectedOtp = otp,
                    isKnownContact = row.displayName.isNotBlank() && row.displayName != row.address
                )

                Conversation(
                    threadId = row.threadId,
                    address = row.address,
                    displayName = row.displayName,
                    photoUri = row.photoUri,
                    snippet = row.snippet,
                    timestamp = row.timestamp,
                    unreadCount = effectiveUnread,
                    messageCount = row.messageCount,
                    isPinned = meta?.isPinned == true,
                    isArchived = meta?.isArchived == true,
                    isBlocked = isBlocked,
                    draftText = draft?.body?.takeIf { it.isNotBlank() },
                    preferredSimSubId = meta?.preferredSimSubId,
                    lastMessageIsOutgoing = row.lastMessageIsOutgoing,
                    lastMessageIsMms = row.lastMessageIsMms,
                    detectedOtp = otp,
                    category = category
                )
            }
            .sortedWith(
                compareByDescending<Conversation> { it.isPinned }
                    .thenByDescending { metas[it.threadId]?.pinnedAt ?: 0L }
                    .thenByDescending { it.timestamp }
            )
    }.distinctUntilChanged()

    /**
     * Pure Room-backed paginated message history stream.
     * Opening a conversation renders cached history instantaneously with ZERO provider queries.
     */
    fun observeMessages(threadId: Long, limit: Int): Flow<List<Message>> = combine(
        cachedMessageDao.observeLatestForThread(threadId, limit),
        cachedAttachmentDao.observeForThread(threadId),
        starredDao.observeKeysForThread(threadId),
        pendingDeletionManager.activePendingDeletions,
        otpSettingsFlow
    ) { rows, attachments, starredKeys, pending, otpSettings ->
        val starredSet = starredKeys.toSet()
        val attachmentsByMsgKey = attachments.groupBy { it.messageKey }
        val excludedSmsIds = pending
            .filter { it.targetType == PendingDeletionType.MESSAGE && it.threadId == threadId && !it.isMms }
            .mapNotNull { it.messageId }
            .toSet()
        val excludedMmsIds = pending
            .filter { it.targetType == PendingDeletionType.MESSAGE && it.threadId == threadId && it.isMms }
            .mapNotNull { it.messageId }
            .toSet()

        rows
            .asReversed() // Query fetches DESC LIMIT :limit; present chronologically ASC
            .filter { row ->
                if (row.isMms) row.providerId !in excludedMmsIds else row.providerId !in excludedSmsIds
            }
            .map { row ->
                val direction = runCatching { MessageDirection.valueOf(row.direction) }
                    .getOrDefault(MessageDirection.INCOMING)
                val status = runCatching { MessageStatus.valueOf(row.status) }
                    .getOrDefault(if (direction == MessageDirection.INCOMING) MessageStatus.RECEIVED else MessageStatus.SENT)
                val otp = if (otpSettings.enabled && direction == MessageDirection.INCOMING && !row.isMms) {
                    detectOtpCached(
                        key = row.compositeKey,
                        body = row.body,
                        sender = row.address,
                        strictMode = otpSettings.strictMode
                    )
                } else null
                val mappedAttachments = attachmentsByMsgKey[row.compositeKey]?.map { it.toDomain() } ?: emptyList()

                Message(
                    id = row.providerId,
                    threadId = row.threadId,
                    address = row.address,
                    body = row.body,
                    timestamp = row.timestamp,
                    direction = direction,
                    status = status,
                    isRead = row.isRead,
                    isStarred = row.compositeKey in starredSet,
                    isMms = row.isMms,
                    subscriptionId = row.subscriptionId,
                    attachments = mappedAttachments,
                    otpResult = otp
                )
            }
    }.distinctUntilChanged()

    fun observeMessageCount(threadId: Long): Flow<Int> =
        cachedMessageDao.observeCountForThread(threadId).distinctUntilChanged()

    fun observeStarredMessages(): Flow<List<StarredMessageItem>> =
        starredDao.observeAllJoined().map { rows ->
            rows.map { row ->
                val direction = runCatching { MessageDirection.valueOf(row.direction.orEmpty()) }
                    .getOrDefault(MessageDirection.INCOMING)
                val addr = row.address.orEmpty().ifBlank { "Conversation" }
                StarredMessageItem(
                    compositeKey = row.compositeKey,
                    threadId = row.threadId,
                    messageId = row.messageId,
                    isMms = row.isMms,
                    starredAt = row.starredAt,
                    address = addr,
                    displayName = row.displayName?.takeIf { it.isNotBlank() } ?: addr,
                    body = row.body?.takeIf { it.isNotBlank() }
                        ?: if (row.isMms) "Picture message" else "",
                    timestamp = row.timestamp ?: row.starredAt,
                    direction = direction
                )
            }
        }.distinctUntilChanged()

    /**
     * Fast Room-backed search across cached conversations and message bodies, with optional filter chips.
     */
    suspend fun search(query: String, filter: SearchFilter = SearchFilter.ALL): List<SearchResult> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty() && filter == SearchFilter.ALL) return@withContext emptyList()

            val allCached = cachedConversationDao.getAll()
            val metas = metaDao.getAll().associateBy { it.threadId }
            val convoById = allCached.associateBy { it.threadId }

            val starredThreadSet = if (filter == SearchFilter.STARRED) starredDao.getStarredThreadIds().toSet() else emptySet()
            val attachmentThreadSet = if (filter == SearchFilter.ATTACHMENTS) cachedMessageDao.getThreadIdsWithAttachments().toSet() else emptySet()

            fun matchesFilter(row: CachedConversationEntity): Boolean {
                val meta = metas[row.threadId]
                val effectiveUnread = if (meta?.forceUnread == true && row.unreadCount == 0) 1 else row.unreadCount
                return when (filter) {
                    SearchFilter.ALL -> true
                    SearchFilter.UNREAD -> effectiveUnread > 0
                    SearchFilter.STARRED -> row.threadId in starredThreadSet
                    SearchFilter.CODES -> !row.lastMessageIsOutgoing &&
                        otpEngine.detect(row.snippet, row.address, strictMode = false).isOtp
                    SearchFilter.ATTACHMENTS -> row.lastMessageIsMms || row.threadId in attachmentThreadSet
                }
            }

            val results = LinkedHashMap<Long, SearchResult>()
            for (row in allCached) {
                if (!matchesFilter(row)) continue
                if (trimmed.isEmpty() ||
                    row.displayName.contains(trimmed, ignoreCase = true) ||
                    row.address.contains(trimmed, ignoreCase = true) ||
                    row.snippet.contains(trimmed, ignoreCase = true)
                ) {
                    results[row.threadId] = SearchResult(
                        conversation = row.toSearchConversation(metas[row.threadId])
                    )
                }
            }

            if (trimmed.isNotEmpty()) {
                val escaped = trimmed.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
                val bodyMatches = cachedMessageDao.searchBody(escaped, limit = 80)
                for (match in bodyMatches) {
                    val row = convoById[match.threadId] ?: continue
                    if (!matchesFilter(row)) continue
                    val existing = results[match.threadId]
                    if (existing == null || existing.matchedMessageBody == null) {
                        results[match.threadId] = SearchResult(
                            conversation = row.toSearchConversation(metas[row.threadId]),
                            matchedMessageBody = match.body,
                            matchedMessageId = match.providerId
                        )
                    }
                }
            }
            results.values.toList()
        }

    private fun CachedConversationEntity.toSearchConversation(meta: ConversationMetaEntity?): Conversation =
        Conversation(
            threadId = threadId,
            address = address,
            displayName = displayName,
            photoUri = photoUri,
            snippet = snippet,
            timestamp = timestamp,
            unreadCount = unreadCount,
            messageCount = messageCount,
            isPinned = meta?.isPinned == true,
            isArchived = meta?.isArchived == true,
            lastMessageIsOutgoing = lastMessageIsOutgoing,
            lastMessageIsMms = lastMessageIsMms
        )

    private fun detectOtpCached(
        key: String,
        body: String,
        sender: String,
        strictMode: Boolean
    ): OtpDetectionResult? {
        if (otpMemo.size > 600) otpMemo.clear()
        val memoKey = "$key|${body.hashCode()}|$strictMode"
        if (otpMemo.containsKey(memoKey)) return otpMemo[memoKey]
        val result = otpEngine.detect(
            messageBody = body,
            sender = sender,
            strictMode = strictMode
        ).takeIf { it.isOtp }
        otpMemo[memoKey] = result
        return result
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
        if (!roleManager.hasTelephonyHardware()) {
            return@withContext SendResult.Error("This device does not support cellular SMS/MMS.")
        }
        if (!roleManager.hasSendSmsPermission()) {
            return@withContext SendResult.Error("SMS send permission not granted")
        }

        val settings = settingsRepository.current()
        val subId = simManager.resolveSubscriptionId(preferredSimSubId, settings.preferredSimSubId)
        val smsManager = simManager.getSmsManager(subId)
            ?: return@withContext SendResult.Error("No active SIM card available to send this message.")

        val now = System.currentTimeMillis()
        val inserted = provider.insertOutgoingSms(
            address = trimmedRecipient,
            body = trimmedBody,
            threadId = threadId,
            subscriptionId = subId,
            timestampMs = now
        )
        val messageId = inserted?.first ?: -1L
        val resolvedThreadId = inserted?.second ?: provider.getOrCreateThreadId(setOf(trimmedRecipient))

        if (messageId > 0L && resolvedThreadId >= 0L) {
            syncCoordinator.upsertLocalMessage(
                Message(
                    id = messageId,
                    threadId = resolvedThreadId,
                    address = trimmedRecipient,
                    body = trimmedBody,
                    timestamp = now,
                    direction = MessageDirection.OUTGOING,
                    status = MessageStatus.SENDING,
                    isRead = true,
                    isMms = false,
                    subscriptionId = subId
                )
            )
        }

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
            SendResult.Sent(messageId = messageId, threadId = resolvedThreadId)
        } catch (e: Exception) {
            if (messageId > 0) {
                provider.updateSmsTypeAndStatus(
                    messageId = messageId,
                    type = Telephony.Sms.MESSAGE_TYPE_FAILED,
                    status = Telephony.Sms.STATUS_FAILED
                )
                syncCoordinator.updateMessageStatus(messageId, isMms = false, status = MessageStatus.FAILED)
            }
            SendResult.Error(e.localizedMessage ?: "Failed to send SMS")
        }
    }

    suspend fun retryFailedMessage(message: Message): SendResult {
        if (message.id > 0 && !message.isMms) {
            val deleted = provider.deleteMessage(message.id, isMms = false)
            if (deleted) {
                syncCoordinator.deleteMessageFromCache(message.id, isMms = false, threadId = message.threadId)
            }
        }
        return sendSms(
            recipient = message.address,
            body = message.body,
            threadId = message.threadId,
            preferredSimSubId = message.subscriptionId.takeIf { it >= 0 }
        )
    }

    suspend fun sendMmsImage(
        recipient: String,
        imageUri: Uri,
        caption: String,
        threadId: Long,
        preferredSimSubId: Int? = null
    ): SendResult = withContext(Dispatchers.IO) {
        if (!roleManager.hasTelephonyHardware()) {
            return@withContext SendResult.Error("This device does not support cellular SMS/MMS.")
        }
        if (!roleManager.hasSendSmsPermission()) {
            return@withContext SendResult.Error("SMS/MMS permission not granted")
        }
        val settings = settingsRepository.current()
        val subId = simManager.resolveSubscriptionId(preferredSimSubId, settings.preferredSimSubId)
        val smsManager = simManager.getSmsManager(subId)
            ?: return@withContext SendResult.Error("No active SIM card available for MMS.")

        var stagedFile: File? = null
        try {
            val mmsDir = File(context.cacheDir, "mms").apply { mkdirs() }
            stagedFile = File(mmsDir, "outgoing_${System.currentTimeMillis()}.pdu")
            val pduBytes = MmsPduBuilder.buildBasicImagePdu(
                context = context,
                recipient = recipient,
                imageUri = imageUri,
                caption = caption
            ) ?: return@withContext SendResult.Error("Could not prepare selected image for MMS.")
            stagedFile.writeBytes(pduBytes)

            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                stagedFile
            )
            val sentIntent = buildStatusPendingIntent(
                action = SmsStatusReceiver.ACTION_MMS_SENT,
                messageId = -1L,
                threadId = threadId,
                stagedPduPath = stagedFile.absolutePath
            )
            smsManager.sendMultimediaMessage(context, contentUri, null, null, sentIntent)
            val resolvedThread = if (threadId >= 0) threadId else provider.getOrCreateThreadId(setOf(recipient))
            syncCoordinator.requestSync(forceFullReconcile = false)
            SendResult.Sent(messageId = -1L, threadId = resolvedThread)
        } catch (e: Exception) {
            runCatching { stagedFile?.delete() }
            SafeLogger.w("SmsRepository", "MMS send failed", e)
            SendResult.Error("MMS sending depends on carrier configuration and active mobile data.")
        }
    }

    fun cleanupStaleMmsCacheFiles(maxAgeMs: Long = 24 * 60 * 60 * 1000L) {
        runCatching {
            val mmsDir = File(context.cacheDir, "mms")
            if (!mmsDir.exists()) return
            val cutoff = System.currentTimeMillis() - maxAgeMs
            mmsDir.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < cutoff) {
                    file.delete()
                }
            }
        }
    }

    suspend fun markThreadRead(threadId: Long) {
        provider.markThreadAsRead(threadId)
        val existing = metaDao.getByThreadId(threadId)
        if (existing != null && existing.forceUnread) {
            metaDao.upsert(existing.copy(forceUnread = false))
        }
        syncCoordinator.markThreadReadInCache(threadId)
    }

    suspend fun markThreadUnread(threadId: Long) {
        val existing = metaDao.getByThreadId(threadId) ?: ConversationMetaEntity(threadId = threadId)
        metaDao.upsert(existing.copy(forceUnread = true))
    }

    suspend fun markAllRead() {
        provider.markAllAsRead()
        syncCoordinator.markAllReadInCache()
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
        refreshSystemBlockedNumbers()
    }

    suspend fun unblockNumber(number: String) {
        val normalized = PhoneNumberHelper.normalize(number)
        localBlockedDao.delete(normalized)
        provider.unblockNumberInSystem(number)
        refreshSystemBlockedNumbers()
    }

    fun observeBlockedEntries(): Flow<List<BlockedEntry>> = combine(
        localBlockedDao.observeAll(),
        systemBlockedCache
    ) { local, system ->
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
        totalParts: Int = 1,
        stagedPduPath: String? = null
    ): PendingIntent {
        val intent = Intent(context, SmsStatusReceiver::class.java).apply {
            this.action = action
            putExtra(SmsStatusReceiver.EXTRA_MESSAGE_ID, messageId)
            putExtra(SmsStatusReceiver.EXTRA_THREAD_ID, threadId)
            putExtra(SmsStatusReceiver.EXTRA_PART_INDEX, partIndex)
            putExtra(SmsStatusReceiver.EXTRA_TOTAL_PARTS, totalParts)
            if (stagedPduPath != null) {
                putExtra(SmsStatusReceiver.EXTRA_STAGED_PDU_PATH, stagedPduPath)
            }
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

private fun CachedAttachmentEntity.toDomain(): MmsAttachment = MmsAttachment(
    partId = partId,
    contentType = contentType,
    contentUri = contentUri,
    fileName = fileName,
    isImage = isImage
)
