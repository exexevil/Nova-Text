package com.example.data.sms

import androidx.room.withTransaction
import com.example.data.local.CachedAttachmentDao
import com.example.data.local.CachedAttachmentEntity
import com.example.data.local.CachedConversationDao
import com.example.data.local.CachedConversationEntity
import com.example.data.local.CachedMessageDao
import com.example.data.local.CachedMessageEntity
import com.example.data.local.NovaDatabase
import com.example.data.local.ProviderSyncStateDao
import com.example.data.local.ProviderSyncStateEntity
import com.example.domain.model.Message
import com.example.domain.model.MessageDirection
import com.example.domain.model.MessageStatus
import com.example.domain.model.SyncState
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates all synchronization between Android's authoritative Telephony SMS/MMS Provider
 * and the persistent Room cache.
 *
 * Strictly decoupled from UI Flows: metadata changes (pin, archive, draft, theme, star)
 * NEVER invoke this coordinator or query the Telephony Provider.
 */
class SmsSyncCoordinator(
    private val database: NovaDatabase,
    private val provider: SmsProviderDataSource,
    private val contactRepository: ContactRepository,
    private val roleManager: SmsRoleManager,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val smsPageSize: Int = DEFAULT_SMS_PAGE_SIZE,
    private val mmsPageSize: Int = DEFAULT_MMS_PAGE_SIZE,
    private val observerDebounceMs: Long = OBSERVER_DEBOUNCE_MS
) {
    private val convDao: CachedConversationDao get() = database.cachedConversationDao()
    private val msgDao: CachedMessageDao get() = database.cachedMessageDao()
    private val attDao: CachedAttachmentDao get() = database.cachedAttachmentDao()
    private val syncDao: ProviderSyncStateDao get() = database.providerSyncStateDao()

    private val syncMutex = Mutex()
    private val jobLock = Any()
    private val observerStarted = AtomicBoolean(false)
    private val contactObserverStarted = AtomicBoolean(false)
    private val queuedFullReconcile = AtomicBoolean(false)
    private val queuedIncrementalSync = AtomicBoolean(false)
    private val queuedDeleteReconcile = AtomicBoolean(false)
    private val isSyncActive = AtomicBoolean(false)

    private var observerJob: Job? = null
    private var contactObserverJob: Job? = null
    private var debouncedSyncJob: Job? = null

    private val _syncState = MutableStateFlow(SyncState())
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    // Lightweight diagnostic counters (no SMS content stored)
    private val _initialImportRunCount = AtomicInteger(0)
    private val _incrementalSyncRunCount = AtomicInteger(0)
    private val _targetedItemSyncRunCount = AtomicInteger(0)
    private val _fullReconcileRunCount = AtomicInteger(0)
    private val retryAttempts = AtomicInteger(0)
    private var retryJob: Job? = null

    val initialImportRunCount: Int get() = _initialImportRunCount.get()
    val incrementalSyncRunCount: Int get() = _incrementalSyncRunCount.get()
    val targetedItemSyncRunCount: Int get() = _targetedItemSyncRunCount.get()
    val fullReconcileRunCount: Int get() = _fullReconcileRunCount.get()

    /**
     * Starts reactive URI-based Telephony & Contacts observers without forcing a full reload.
     * Safe to call repeatedly; registers only once when permissions are available.
     */
    fun ensureObserversStarted() {
        synchronized(jobLock) {
            if (roleManager.hasReadSmsPermission() && observerStarted.compareAndSet(false, true)) {
                observerJob = scope.launch {
                    try {
                        provider.observeProviderChanges().collect { event ->
                            handleProviderEvent(event)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        SafeLogger.e(TAG, "Provider observer stopped unexpectedly", t)
                    } finally {
                        observerStarted.set(false)
                    }
                }
            }
            if (roleManager.hasContactsPermission() && contactObserverStarted.compareAndSet(false, true)) {
                contactObserverJob = scope.launch {
                    try {
                        contactRepository.observeContactChanges().collect {
                            try {
                                delay(400L)
                                contactRepository.clearCache()
                                refreshCachedContactInfo()
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                SafeLogger.w(TAG, "Contact change refresh failed safely", t)
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        SafeLogger.e(TAG, "Contact observer stopped unexpectedly", t)
                    } finally {
                        contactObserverStarted.set(false)
                    }
                }
            }
        }
    }

    /**
     * Re-evaluates observers after permission grants/revocations without clearing unrelated caches.
     */
    fun onPermissionsChanged(smsPermissionNowGranted: Boolean, contactsPermissionNowGranted: Boolean) {
        synchronized(jobLock) {
            if (!smsPermissionNowGranted && observerStarted.getAndSet(false)) {
                observerJob?.cancel()
                observerJob = null
            }
            if (!contactsPermissionNowGranted && contactObserverStarted.getAndSet(false)) {
                contactObserverJob?.cancel()
                contactObserverJob = null
            }
        }
        if (smsPermissionNowGranted || contactsPermissionNowGranted) {
            ensureObserversStarted()
        }
    }

    /**
     * Requests a background sync.
     * - First install (or incomplete historical import): runs resumable paginated initial import.
     * - Subsequent launches: runs lightweight incremental sync ONLY.
     * - Explicit repair / role restoration: runs targeted full reconciliation.
     */
    fun requestSync(forceFullReconcile: Boolean = false) {
        if (!roleManager.hasReadSmsPermission()) return
        ensureObserversStarted()
        if (forceFullReconcile) {
            queuedFullReconcile.set(true)
        } else {
            queuedIncrementalSync.set(true)
        }
        scheduleDrain(immediate = forceFullReconcile)
    }

    fun retryFailedSync() {
        retryAttempts.set(0)
        requestSync(forceFullReconcile = false)
    }

    /**
     * Runs a single sync cycle synchronously (ideal for tests and background receivers).
     */
    suspend fun syncNow(forceFullReconcile: Boolean = false, checkDeletions: Boolean = false) =
        withContext(Dispatchers.IO) {
            if (!roleManager.hasReadSmsPermission()) return@withContext
            syncMutex.withLock {
                val state = syncDao.get() ?: ProviderSyncStateEntity()
                when {
                    forceFullReconcile -> {
                        _fullReconcileRunCount.incrementAndGet()
                        runFullReconcileLocked(state)
                    }
                    !state.initialImportCompleted -> {
                        _initialImportRunCount.incrementAndGet()
                        runInitialImportLocked(state)
                    }
                    else -> {
                        _incrementalSyncRunCount.incrementAndGet()
                        runIncrementalSyncLocked(state, forceDeleteCheck = checkDeletions)
                    }
                }
            }
        }

    private fun handleProviderEvent(event: ProviderChangeEvent) {
        when (event) {
            is ProviderChangeEvent.ItemChanged -> {
                scope.launch {
                    try {
                        handleSingleItemChanged(event)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        SafeLogger.e(TAG, "Targeted item sync failed; falling back to incremental queue", t)
                        queuedIncrementalSync.set(true)
                        scheduleDrain(immediate = false)
                    }
                }
            }
            is ProviderChangeEvent.CollectionChanged -> {
                if (event.isDelete) queuedDeleteReconcile.set(true)
                queuedIncrementalSync.set(true)
                scheduleDrain(immediate = false)
            }
            ProviderChangeEvent.UnknownChange -> {
                queuedDeleteReconcile.set(true)
                queuedIncrementalSync.set(true)
                scheduleDrain(immediate = false)
            }
        }
    }

    private fun scheduleDrain(immediate: Boolean) {
        synchronized(jobLock) {
            val activeJob = debouncedSyncJob
            if (immediate) {
                if (activeJob?.isActive == true) {
                    // Never kill an active sync mid-transaction; drainQueuedSyncs() loops until flags clear.
                    if (isSyncActive.get()) return
                    activeJob.cancel()
                }
                debouncedSyncJob = scope.launch { drainQueuedSyncs() }
                return
            }
            if (activeJob?.isActive == true) return
            debouncedSyncJob = scope.launch {
                delay(observerDebounceMs)
                drainQueuedSyncs()
            }
        }
    }

    private suspend fun drainQueuedSyncs() {
        while (queuedFullReconcile.get() || queuedIncrementalSync.get()) {
            val doFull = queuedFullReconcile.getAndSet(false)
            val doDeleteCheck = queuedDeleteReconcile.getAndSet(false)
            queuedIncrementalSync.set(false)
            isSyncActive.set(true)
            try {
                syncNow(forceFullReconcile = doFull, checkDeletions = doDeleteCheck)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                SafeLogger.e(TAG, "Queued sync failed", t)
                _syncState.value = _syncState.value.copy(
                    isInitialImportRunning = false,
                    isSyncing = false,
                    error = t.localizedMessage ?: "Message sync failed"
                )
            } finally {
                isSyncActive.set(false)
            }
        }
    }

    private fun scheduleBoundedRetry() {
        val attempt = retryAttempts.incrementAndGet()
        if (attempt > MAX_RETRY_ATTEMPTS) return
        synchronized(jobLock) {
            if (retryJob?.isActive == true) return
            val backoffMs = (2_000L shl (attempt - 1)).coerceAtMost(16_000L)
            retryJob = scope.launch {
                delay(backoffMs)
                if (roleManager.hasReadSmsPermission()) {
                    requestSync(forceFullReconcile = false)
                }
            }
        }
    }

    // ==================== Targeted Single-Item Sync ====================

    private suspend fun handleSingleItemChanged(event: ProviderChangeEvent.ItemChanged) {
        if (!roleManager.hasReadSmsPermission()) return
        syncMutex.withLock {
            val state = syncDao.get() ?: ProviderSyncStateEntity()
            if (!state.initialImportCompleted) {
                queuedIncrementalSync.set(true)
                scheduleDrain(immediate = false)
                return@withLock
            }

            _targetedItemSyncRunCount.incrementAndGet()
            val key = compositeKey(event.isMms, event.messageId)
            val existing = msgDao.getByKey(key)

            val freshResult = if (event.isMms) {
                provider.loadMmsById(event.messageId)
            } else {
                provider.loadSmsById(event.messageId)
            }

            when (freshResult) {
                ProviderResult.PermissionDenied -> return@withLock
                is ProviderResult.Failure -> {
                    // Transient query error: never treat as deletion; queue safe incremental fallback
                    queuedIncrementalSync.set(true)
                    scheduleDrain(immediate = false)
                    return@withLock
                }
                is ProviderResult.Success -> {
                    val fresh = freshResult.value
                    if (fresh == null || event.isDelete) {
                        if (existing != null) {
                            database.withTransaction {
                                msgDao.deleteByKey(key)
                                attDao.deleteForMessage(key)
                            }
                            recomputeConversationSummaries(setOf(existing.threadId))
                            val updatedCountSms = if (!event.isMms) maxOf(0, state.lastSmsCount - 1) else state.lastSmsCount
                            val updatedCountMms = if (event.isMms) maxOf(0, state.lastMmsCount - 1) else state.lastMmsCount
                            syncDao.upsert(
                                state.copy(
                                    lastSmsCount = updatedCountSms,
                                    lastMmsCount = updatedCountMms,
                                    lastIncrementalSyncAt = System.currentTimeMillis()
                                )
                            )
                        }
                    } else {
                        val now = System.currentTimeMillis()
                        val entities = listOf(fresh.toCacheEntity(now))
                        val attEntities = fresh.toAttachmentEntities()
                        database.withTransaction {
                            msgDao.upsertAll(entities)
                            attDao.deleteForMessage(key)
                            if (attEntities.isNotEmpty()) attDao.upsertAll(attEntities)
                        }
                        val affectedThreads = mutableSetOf(fresh.threadId)
                        if (existing != null && existing.threadId != fresh.threadId) {
                            affectedThreads.add(existing.threadId)
                        }
                        recomputeConversationSummaries(affectedThreads)

                        val smsMaxDate = if (!fresh.isMms) maxOf(state.smsLastSyncedDateMs, fresh.timestamp) else state.smsLastSyncedDateMs
                        val smsMaxId = if (!fresh.isMms) maxOf(state.smsLastSyncedId, fresh.id) else state.smsLastSyncedId
                        val mmsMaxDateSec = if (fresh.isMms) maxOf(state.mmsLastSyncedDateSec, fresh.timestamp / 1000L) else state.mmsLastSyncedDateSec
                        val mmsMaxId = if (fresh.isMms) maxOf(state.mmsLastSyncedId, fresh.id) else state.mmsLastSyncedId

                        syncDao.upsert(
                            state.copy(
                                smsLastSyncedDateMs = smsMaxDate,
                                smsLastSyncedId = smsMaxId,
                                mmsLastSyncedDateSec = mmsMaxDateSec,
                                mmsLastSyncedId = mmsMaxId,
                                lastSmsCount = if (existing == null && !fresh.isMms) state.lastSmsCount + 1 else state.lastSmsCount,
                                lastMmsCount = if (existing == null && fresh.isMms) state.lastMmsCount + 1 else state.lastMmsCount,
                                lastIncrementalSyncAt = now
                            )
                        )
                    }
                }
            }
        }
    }

    // ==================== Resumable Paginated Initial Historical Import ====================

    private suspend fun runInitialImportLocked(initialState: ProviderSyncStateEntity): Boolean {
        val now = System.currentTimeMillis()
        var state = initialState.copy(
            initialImportInProgress = true,
            lastError = null
        )
        syncDao.upsert(state)

        var importedCount = msgDao.getTotalCount()
        _syncState.value = _syncState.value.copy(
            isInitialImportRunning = true,
            isSyncing = true,
            initialImportCompleted = false,
            importedMessageCount = importedCount,
            error = null
        )

        val threadAddresses = provider.loadThreadAddresses()

        var smsCursorDate = state.smsImportCursorDateMs
        var smsCursorId = state.smsImportCursorId
        var smsMaxDate = state.smsLastSyncedDateMs
        var smsMaxId = state.smsLastSyncedId
        var smsDone = (smsCursorDate == 0L && smsCursorId == 0L)

        try {
            // 1. Paginated SMS import (newest -> oldest so inbox populates immediately)
            while (!smsDone) {
                val batchResult = provider.loadSmsPage(
                    beforeDateMs = smsCursorDate,
                    beforeId = smsCursorId,
                    pageSize = smsPageSize
                )
                val batch = when (batchResult) {
                    is ProviderResult.Success -> batchResult.value
                    ProviderResult.PermissionDenied -> {
                        abortInitialImport(state, "SMS permission required to sync messages", shouldRetry = false)
                        return false
                    }
                    is ProviderResult.Failure -> {
                        abortInitialImport(state, batchResult.reason, shouldRetry = true)
                        return false
                    }
                }

                if (batch.messages.isEmpty()) {
                    smsDone = true
                    state = state.copy(
                        smsImportCursorDateMs = 0L,
                        smsImportCursorId = 0L,
                        smsLastSyncedDateMs = smsMaxDate,
                        smsLastSyncedId = smsMaxId
                    )
                    syncDao.upsert(state)
                    break
                }

                val entities = batch.messages.map { it.toCacheEntity(now) }
                val affectedThreads = batch.messages.map { it.threadId }.toSet()
                batch.messages.forEach { msg ->
                    if (msg.timestamp > smsMaxDate) smsMaxDate = msg.timestamp
                    if (msg.id > smsMaxId) smsMaxId = msg.id
                }

                database.withTransaction {
                    msgDao.upsertAll(entities)
                    recomputeConversationSummariesInternal(affectedThreads, threadAddresses, now)
                }

                importedCount += entities.size
                _syncState.value = _syncState.value.copy(importedMessageCount = importedCount)

                if (!batch.hasMore || batch.nextCursorDateMs == null || batch.nextCursorId == null) {
                    smsDone = true
                    smsCursorDate = 0L
                    smsCursorId = 0L
                } else {
                    smsCursorDate = batch.nextCursorDateMs
                    smsCursorId = batch.nextCursorId
                }

                state = state.copy(
                    smsImportCursorDateMs = smsCursorDate,
                    smsImportCursorId = smsCursorId,
                    smsLastSyncedDateMs = smsMaxDate,
                    smsLastSyncedId = smsMaxId
                )
                syncDao.upsert(state)
            }

            // 2. Paginated MMS import (metadata + content URIs only, never binary blobs)
            var mmsCursorDateSec = state.mmsImportCursorDateSec
            var mmsCursorId = state.mmsImportCursorId
            var mmsMaxDateSec = state.mmsLastSyncedDateSec
            var mmsMaxId = state.mmsLastSyncedId
            var mmsDone = (mmsCursorDateSec == 0L && mmsCursorId == 0L)

            while (!mmsDone) {
                val batchResult = provider.loadMmsPage(
                    beforeDateSec = mmsCursorDateSec,
                    beforeId = mmsCursorId,
                    pageSize = mmsPageSize
                )
                val batch = when (batchResult) {
                    is ProviderResult.Success -> batchResult.value
                    ProviderResult.PermissionDenied -> {
                        abortInitialImport(state, "SMS permission required to sync MMS", shouldRetry = false)
                        return false
                    }
                    is ProviderResult.Failure -> {
                        abortInitialImport(state, batchResult.reason, shouldRetry = true)
                        return false
                    }
                }

                if (batch.messages.isEmpty()) {
                    mmsDone = true
                    state = state.copy(
                        mmsImportCursorDateSec = 0L,
                        mmsImportCursorId = 0L,
                        mmsLastSyncedDateSec = mmsMaxDateSec,
                        mmsLastSyncedId = mmsMaxId
                    )
                    syncDao.upsert(state)
                    break
                }

                val entities = batch.messages.map { it.toCacheEntity(now) }
                val attEntities = batch.messages.flatMap { it.toAttachmentEntities() }
                val affectedThreads = batch.messages.map { it.threadId }.toSet()
                batch.messages.forEach { msg ->
                    val sec = msg.timestamp / 1000L
                    if (sec > mmsMaxDateSec) mmsMaxDateSec = sec
                    if (msg.id > mmsMaxId) mmsMaxId = msg.id
                }

                database.withTransaction {
                    msgDao.upsertAll(entities)
                    if (attEntities.isNotEmpty()) attDao.upsertAll(attEntities)
                    recomputeConversationSummariesInternal(affectedThreads, threadAddresses, now)
                }

                importedCount += entities.size
                _syncState.value = _syncState.value.copy(importedMessageCount = importedCount)

                if (!batch.hasMore || batch.nextCursorDateSec == null || batch.nextCursorId == null) {
                    mmsDone = true
                    mmsCursorDateSec = 0L
                    mmsCursorId = 0L
                } else {
                    mmsCursorDateSec = batch.nextCursorDateSec
                    mmsCursorId = batch.nextCursorId
                }

                state = state.copy(
                    mmsImportCursorDateSec = mmsCursorDateSec,
                    mmsImportCursorId = mmsCursorId,
                    mmsLastSyncedDateSec = mmsMaxDateSec,
                    mmsLastSyncedId = mmsMaxId
                )
                syncDao.upsert(state)
            }

            val totalSms = (provider.countSms() as? ProviderResult.Success)?.value ?: state.lastSmsCount
            val totalMms = (provider.countMms() as? ProviderResult.Success)?.value ?: state.lastMmsCount
            val finishedAt = System.currentTimeMillis()
            val completedState = state.copy(
                initialImportCompleted = true,
                initialImportInProgress = false,
                smsLastSyncedDateMs = smsMaxDate,
                smsLastSyncedId = smsMaxId,
                mmsLastSyncedDateSec = mmsMaxDateSec,
                mmsLastSyncedId = mmsMaxId,
                smsImportCursorDateMs = 0L,
                smsImportCursorId = 0L,
                mmsImportCursorDateSec = 0L,
                mmsImportCursorId = 0L,
                lastSmsCount = totalSms,
                lastMmsCount = totalMms,
                lastFullReconcileAt = finishedAt,
                lastIncrementalSyncAt = finishedAt,
                lastError = null
            )
            syncDao.upsert(completedState)
            retryAttempts.set(0)

            _syncState.value = SyncState(
                initialImportCompleted = true,
                isInitialImportRunning = false,
                isSyncing = false,
                importedMessageCount = msgDao.getTotalCount(),
                lastIncrementalSyncAt = finishedAt,
                lastFullReconcileAt = finishedAt
            )
            return true
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                runCatching {
                    syncDao.upsert(
                        state.copy(
                            initialImportCompleted = false,
                            initialImportInProgress = false
                        )
                    )
                }
            }
            _syncState.value = _syncState.value.copy(
                initialImportCompleted = false,
                isInitialImportRunning = false,
                isSyncing = false
            )
            throw ce
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Initial import failed", t)
            abortInitialImport(state, t.localizedMessage ?: "Initial sync failed", shouldRetry = true)
            return false
        }
    }

    private suspend fun abortInitialImport(
        state: ProviderSyncStateEntity,
        reason: String,
        shouldRetry: Boolean
    ) {
        withContext(NonCancellable) {
            runCatching {
                syncDao.upsert(
                    state.copy(
                        initialImportCompleted = false,
                        initialImportInProgress = false,
                        lastError = reason
                    )
                )
            }
        }
        _syncState.value = _syncState.value.copy(
            initialImportCompleted = false,
            isInitialImportRunning = false,
            isSyncing = false,
            error = reason
        )
        if (shouldRetry) scheduleBoundedRetry()
    }

    // ==================== Fast Incremental Sync ====================

    private suspend fun runIncrementalSyncLocked(
        initialState: ProviderSyncStateEntity,
        forceDeleteCheck: Boolean
    ) {
        val now = System.currentTimeMillis()
        _syncState.value = _syncState.value.copy(
            isSyncing = true,
            initialImportCompleted = true,
            error = null
        )

        try {
            var state = initialState
            val affectedThreads = mutableSetOf<Long>()
            var softError: String? = null

            // 1. Fetch only new/recent SMS within overlap window or newer ID
            val smsMinDate = (state.smsLastSyncedDateMs - OVERLAP_WINDOW_MS).coerceAtLeast(0L)
            var smsMaxDate = state.smsLastSyncedDateMs
            var smsMaxId = state.smsLastSyncedId
            when (val smsRes = provider.loadSmsSince(minDateMs = smsMinDate, minId = state.smsLastSyncedId)) {
                is ProviderResult.Success -> {
                    val newSms = smsRes.value
                    if (newSms.isNotEmpty()) {
                        val entities = newSms.map { it.toCacheEntity(now) }
                        newSms.forEach {
                            affectedThreads.add(it.threadId)
                            if (it.timestamp > smsMaxDate) smsMaxDate = it.timestamp
                            if (it.id > smsMaxId) smsMaxId = it.id
                        }
                        database.withTransaction { msgDao.upsertAll(entities) }
                    }
                }
                ProviderResult.PermissionDenied -> {
                    _syncState.value = _syncState.value.copy(isSyncing = false, error = "SMS permission denied")
                    return
                }
                is ProviderResult.Failure -> {
                    softError = smsRes.reason
                }
            }

            // 2. Fetch only new/recent MMS within overlap window or newer ID
            val mmsMinDateSec = (state.mmsLastSyncedDateSec - OVERLAP_WINDOW_SEC).coerceAtLeast(0L)
            var mmsMaxDateSec = state.mmsLastSyncedDateSec
            var mmsMaxId = state.mmsLastSyncedId
            when (val mmsRes = provider.loadMmsSince(minDateSec = mmsMinDateSec, minId = state.mmsLastSyncedId)) {
                is ProviderResult.Success -> {
                    val newMms = mmsRes.value
                    if (newMms.isNotEmpty()) {
                        val entities = newMms.map { it.toCacheEntity(now) }
                        val attEntities = newMms.flatMap { it.toAttachmentEntities() }
                        val mmsKeys = entities.map { it.compositeKey }
                        newMms.forEach {
                            affectedThreads.add(it.threadId)
                            val sec = it.timestamp / 1000L
                            if (sec > mmsMaxDateSec) mmsMaxDateSec = sec
                            if (it.id > mmsMaxId) mmsMaxId = it.id
                        }
                        database.withTransaction {
                            msgDao.upsertAll(entities)
                            attDao.deleteForMessages(mmsKeys)
                            if (attEntities.isNotEmpty()) attDao.upsertAll(attEntities)
                        }
                    }
                }
                ProviderResult.PermissionDenied -> {
                    _syncState.value = _syncState.value.copy(isSyncing = false, error = "SMS permission denied")
                    return
                }
                is ProviderResult.Failure -> {
                    softError = softError ?: mmsRes.reason
                }
            }

            // 3. Lightweight unread-ID reconciliation (fast: queries only read=0 rows)
            affectedThreads.addAll(reconcileUnreadFlags(isMms = false, now = now))
            affectedThreads.addAll(reconcileUnreadFlags(isMms = true, now = now))

            // 4. Lightweight count-based deletion detection (skip deletion check on provider query failure!)
            val smsCountRes = provider.countSms()
            val mmsCountRes = provider.countMms()
            val newSmsCount = (smsCountRes as? ProviderResult.Success)?.value ?: state.lastSmsCount
            val newMmsCount = (mmsCountRes as? ProviderResult.Success)?.value ?: state.lastMmsCount

            val smsDropped = smsCountRes is ProviderResult.Success && smsCountRes.value < state.lastSmsCount
            val mmsDropped = mmsCountRes is ProviderResult.Success && mmsCountRes.value < state.lastMmsCount

            if (forceDeleteCheck || smsDropped) {
                affectedThreads.addAll(reconcileDeletionsById(isMms = false))
            }
            if (forceDeleteCheck || mmsDropped) {
                affectedThreads.addAll(reconcileDeletionsById(isMms = true))
            }

            // 5. Recompute conversation summaries ONLY for affected threads
            if (affectedThreads.isNotEmpty()) {
                recomputeConversationSummaries(affectedThreads)
            }

            val finishedAt = System.currentTimeMillis()
            state = state.copy(
                smsLastSyncedDateMs = smsMaxDate,
                smsLastSyncedId = smsMaxId,
                mmsLastSyncedDateSec = mmsMaxDateSec,
                mmsLastSyncedId = mmsMaxId,
                lastSmsCount = newSmsCount,
                lastMmsCount = newMmsCount,
                lastIncrementalSyncAt = finishedAt,
                lastError = softError
            )
            syncDao.upsert(state)
            if (softError == null) {
                retryAttempts.set(0)
            } else {
                scheduleBoundedRetry()
            }

            _syncState.value = SyncState(
                initialImportCompleted = true,
                isInitialImportRunning = false,
                isSyncing = false,
                importedMessageCount = msgDao.getTotalCount(),
                lastIncrementalSyncAt = finishedAt,
                lastFullReconcileAt = state.lastFullReconcileAt,
                error = softError
            )
        } catch (ce: CancellationException) {
            _syncState.value = _syncState.value.copy(isSyncing = false)
            throw ce
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Incremental sync failed", t)
            _syncState.value = _syncState.value.copy(
                isSyncing = false,
                error = t.localizedMessage ?: "Incremental sync failed"
            )
            scheduleBoundedRetry()
        }
    }

    /**
     * Explicit full repair / role-restoration reconciliation.
     * Re-imports all rows cleanly and removes any stale cache records deleted from Provider.
     */
    private suspend fun runFullReconcileLocked(existingState: ProviderSyncStateEntity) {
        val resetState = existingState.copy(
            initialImportCompleted = false,
            initialImportInProgress = false,
            smsImportCursorDateMs = Long.MAX_VALUE,
            smsImportCursorId = Long.MAX_VALUE,
            mmsImportCursorDateSec = Long.MAX_VALUE,
            mmsImportCursorId = Long.MAX_VALUE,
            smsLastSyncedDateMs = 0L,
            smsLastSyncedId = 0L,
            mmsLastSyncedDateSec = 0L,
            mmsLastSyncedId = 0L
        )
        val imported = runInitialImportLocked(resetState)
        if (!imported) return

        val deletedSmsThreads = reconcileDeletionsById(isMms = false)
        val deletedMmsThreads = reconcileDeletionsById(isMms = true)
        val staleThreads = (deletedSmsThreads + deletedMmsThreads)
        if (staleThreads.isNotEmpty()) {
            recomputeConversationSummaries(staleThreads)
        }
    }

    private suspend fun reconcileUnreadFlags(isMms: Boolean, now: Long): Set<Long> {
        val unreadResult = if (isMms) provider.loadUnreadMmsIds() else provider.loadUnreadSmsIds()
        if (unreadResult !is ProviderResult.Success) {
            // Never overwrite cached read state when provider query failed or lacks permission
            return emptySet()
        }
        val providerUnreadKeys = unreadResult.value
            .map { compositeKey(isMms, it) }
            .toSet()
        val cachedUnreadKeys = msgDao.getUnreadKeysByType(isMms).toSet()

        val becameRead = (cachedUnreadKeys - providerUnreadKeys).toList()
        val becameUnread = (providerUnreadKeys - cachedUnreadKeys).toList()
        if (becameRead.isEmpty() && becameUnread.isEmpty()) return emptySet()

        val changedKeys = becameRead + becameUnread
        val affectedThreads = mutableSetOf<Long>()
        database.withTransaction {
            if (becameRead.isNotEmpty()) {
                becameRead.chunked(400).forEach { msgDao.updateReadStateForKeys(it, true, now) }
            }
            if (becameUnread.isNotEmpty()) {
                becameUnread.chunked(400).forEach { msgDao.updateReadStateForKeys(it, false, now) }
            }
            changedKeys.chunked(400).forEach { affectedThreads.addAll(msgDao.getThreadIdsForKeys(it)) }
        }
        return affectedThreads
    }

    private suspend fun reconcileDeletionsById(isMms: Boolean): Set<Long> {
        val idsResult = if (isMms) provider.loadAllMmsIds() else provider.loadAllSmsIds()
        if (idsResult !is ProviderResult.Success) {
            // Critical safety rule: never prune cache on query failure or SecurityException
            return emptySet()
        }
        val providerKeys = idsResult.value
            .map { compositeKey(isMms, it) }
            .toSet()
        val cachedKeys = msgDao.getAllKeysByType(isMms)
        val deletedKeys = cachedKeys.filter { it !in providerKeys }
        if (deletedKeys.isEmpty()) return emptySet()

        val affectedThreads = mutableSetOf<Long>()
        database.withTransaction {
            deletedKeys.chunked(400).forEach { chunk ->
                affectedThreads.addAll(msgDao.getThreadIdsForKeys(chunk))
                attDao.deleteForMessages(chunk)
                msgDao.deleteByKeys(chunk)
            }
        }
        return affectedThreads
    }

    // ==================== Immediate Local Write-Through Helpers ====================

    suspend fun upsertLocalMessage(message: Message) = withContext(Dispatchers.IO) {
        if (message.id <= 0L) return@withContext
        val now = System.currentTimeMillis()
        val entity = message.toCacheEntity(now)
        val atts = message.toAttachmentEntities()
        val alreadyCached = msgDao.getByKey(entity.compositeKey) != null
        database.withTransaction {
            msgDao.upsert(entity)
            if (message.isMms) {
                attDao.deleteForMessage(entity.compositeKey)
                if (atts.isNotEmpty()) attDao.upsertAll(atts)
            }
            recomputeConversationSummariesInternal(setOf(message.threadId), emptyMap(), now)
        }
        val state = syncDao.get()
        if (state != null) {
            syncDao.upsert(
                state.copy(
                    smsLastSyncedDateMs = if (!message.isMms) maxOf(state.smsLastSyncedDateMs, message.timestamp) else state.smsLastSyncedDateMs,
                    smsLastSyncedId = if (!message.isMms) maxOf(state.smsLastSyncedId, message.id) else state.smsLastSyncedId,
                    mmsLastSyncedDateSec = if (message.isMms) maxOf(state.mmsLastSyncedDateSec, message.timestamp / 1000L) else state.mmsLastSyncedDateSec,
                    mmsLastSyncedId = if (message.isMms) maxOf(state.mmsLastSyncedId, message.id) else state.mmsLastSyncedId,
                    lastSmsCount = if (!alreadyCached && !message.isMms) state.lastSmsCount + 1 else state.lastSmsCount,
                    lastMmsCount = if (!alreadyCached && message.isMms) state.lastMmsCount + 1 else state.lastMmsCount,
                    lastIncrementalSyncAt = now
                )
            )
        }
    }

    suspend fun updateMessageStatus(messageId: Long, isMms: Boolean, status: MessageStatus) =
        withContext(Dispatchers.IO) {
            if (messageId <= 0L) return@withContext
            msgDao.updateStatus(compositeKey(isMms, messageId), status.name, System.currentTimeMillis())
        }

    suspend fun markMessageReadInCache(messageId: Long, isMms: Boolean) =
        withContext(Dispatchers.IO) {
            if (messageId <= 0L) return@withContext
            val key = compositeKey(isMms, messageId)
            val existing = msgDao.getByKey(key) ?: return@withContext
            msgDao.updateReadState(key, true, System.currentTimeMillis())
            recomputeConversationSummaries(setOf(existing.threadId))
        }

    suspend fun markThreadReadInCache(threadId: Long) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        database.withTransaction {
            msgDao.markThreadRead(threadId, now)
            convDao.markThreadRead(threadId)
        }
    }

    suspend fun markAllReadInCache() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        database.withTransaction {
            msgDao.markAllRead(now)
            convDao.markAllRead()
        }
    }

    suspend fun deleteMessageFromCache(messageId: Long, isMms: Boolean, threadId: Long) =
        withContext(Dispatchers.IO) {
            val key = compositeKey(isMms, messageId)
            database.withTransaction {
                msgDao.deleteByKey(key)
                attDao.deleteForMessage(key)
                recomputeConversationSummariesInternal(setOf(threadId), emptyMap(), System.currentTimeMillis())
            }
            val state = syncDao.get()
            if (state != null) {
                syncDao.upsert(
                    state.copy(
                        lastSmsCount = if (!isMms) maxOf(0, state.lastSmsCount - 1) else state.lastSmsCount,
                        lastMmsCount = if (isMms) maxOf(0, state.lastMmsCount - 1) else state.lastMmsCount
                    )
                )
            }
        }

    suspend fun deleteConversationFromCache(threadId: Long) = withContext(Dispatchers.IO) {
        database.withTransaction {
            attDao.deleteForThread(threadId)
            msgDao.deleteForThread(threadId)
            convDao.deleteByThreadId(threadId)
        }
        val state = syncDao.get()
        if (state != null) {
            val smsCount = (provider.countSms() as? ProviderResult.Success)?.value ?: state.lastSmsCount
            val mmsCount = (provider.countMms() as? ProviderResult.Success)?.value ?: state.lastMmsCount
            syncDao.upsert(
                state.copy(
                    lastSmsCount = smsCount,
                    lastMmsCount = mmsCount
                )
            )
        }
    }

    suspend fun refreshCachedContactInfo() = withContext(Dispatchers.IO) {
        try {
            val conversations = convDao.getAll()
            for (convo in conversations) {
                val resolved = contactRepository.resolveSync(convo.address)
                val newName = resolved?.displayName ?: convo.address
                val newPhoto = resolved?.photoUri
                if (newName != convo.displayName || newPhoto != convo.photoUri) {
                    convDao.updateContactInfo(convo.threadId, newName, newPhoto)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SafeLogger.w(TAG, "Refreshing cached contact info failed safely", t)
        }
    }

    suspend fun recomputeConversationSummaries(threadIds: Set<Long>) = withContext(Dispatchers.IO) {
        if (threadIds.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        database.withTransaction {
            recomputeConversationSummariesInternal(threadIds, emptyMap(), now)
        }
    }

    private suspend fun recomputeConversationSummariesInternal(
        threadIds: Set<Long>,
        knownAddresses: Map<Long, String>,
        now: Long
    ) {
        for (threadId in threadIds) {
            val latest = msgDao.getLatestForThread(threadId)
            if (latest == null) {
                convDao.deleteByThreadId(threadId)
                continue
            }
            val count = msgDao.getCountForThread(threadId)
            val unread = msgDao.getUnreadCountForThread(threadId)
            val existing = convDao.getByThreadId(threadId)

            val address = latest.address.takeIf { it.isNotBlank() }
                ?: existing?.address?.takeIf { it.isNotBlank() && it != "Unknown" }
                ?: knownAddresses[threadId]
                ?: "Unknown"

            val contact = contactRepository.resolveSync(address)
            val displayName = contact?.displayName ?: existing?.displayName?.takeIf { it.isNotBlank() && it != "Unknown" } ?: address
            val photoUri = contact?.photoUri ?: if (contact == null) existing?.photoUri else null
            val snippet = when {
                latest.body.isNotBlank() -> latest.body
                latest.isMms -> "Picture message"
                else -> ""
            }

            convDao.upsert(
                CachedConversationEntity(
                    threadId = threadId,
                    address = address,
                    displayName = displayName,
                    photoUri = photoUri,
                    snippet = snippet,
                    timestamp = latest.timestamp,
                    unreadCount = unread,
                    messageCount = maxOf(count, 1),
                    lastMessageIsOutgoing = latest.direction == MessageDirection.OUTGOING.name,
                    lastMessageIsMms = latest.isMms,
                    lastMessageKey = latest.compositeKey,
                    lastSyncedAt = now
                )
            )
        }
    }

    companion object {
        private const val TAG = "SmsSyncCoordinator"
        const val DEFAULT_SMS_PAGE_SIZE = 200
        const val DEFAULT_MMS_PAGE_SIZE = 100
        const val OBSERVER_DEBOUNCE_MS = 150L
        const val OVERLAP_WINDOW_MS = 120_000L
        const val OVERLAP_WINDOW_SEC = 120L
        const val MAX_RETRY_ATTEMPTS = 3

        fun compositeKey(isMms: Boolean, id: Long): String = if (isMms) "mms:$id" else "sms:$id"
    }
}

private fun Message.toCacheEntity(now: Long): CachedMessageEntity = CachedMessageEntity(
    compositeKey = compositeKey,
    providerId = id,
    threadId = threadId,
    address = address,
    body = body,
    timestamp = timestamp,
    direction = direction.name,
    status = status.name,
    isRead = isRead,
    isMms = isMms,
    subscriptionId = subscriptionId,
    updatedAt = now
)

private fun Message.toAttachmentEntities(): List<CachedAttachmentEntity> =
    attachments.map { att ->
        CachedAttachmentEntity(
            compositeKey = "mms:$id:part:${att.partId}",
            messageKey = compositeKey,
            threadId = threadId,
            partId = att.partId,
            contentType = att.contentType,
            contentUri = att.contentUri,
            fileName = att.fileName,
            isImage = att.isImage
        )
    }
