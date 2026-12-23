package com.example.data.sms

import android.os.SystemClock
import com.example.data.local.PendingDeletionDao
import com.example.data.local.PendingDeletionEntity
import com.example.domain.model.PendingDeletion
import com.example.domain.model.PendingDeletionType
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Genuine three-second Undo deletion manager backed by Room metadata and monotonic deadlines.
 *
 * Process-death safety:
 * - Never deletes the SMS from Android's Telephony Provider until the 3-second deadline expires.
 * - Tracks monotonic deadlines via [SystemClock.elapsedRealtime].
 * - On app restart after unexpected process death, uncommitted rows not owned by an active
 *   in-memory timer are safely cancelled and preserved rather than risking irreversible deletion.
 */
class PendingDeletionManager(
    private val dao: PendingDeletionDao,
    private val onCommitDelete: suspend (PendingDeletion) -> Boolean,
    private val onUndoRestored: suspend (PendingDeletion) -> Unit = {},
    private val undoDurationMs: Long = UNDO_DURATION_MS,
    private val elapsedClock: () -> Long = { SystemClock.elapsedRealtime() },
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    companion object {
        const val UNDO_DURATION_MS = 3_000L
        private const val TAG = "PendingDeletion"
    }

    private val activeJobs = ConcurrentHashMap<Long, Job>()

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 16)
    val events: SharedFlow<Event> = _events.asSharedFlow()

    sealed class Event {
        data class Scheduled(val item: PendingDeletion) : Event()
        data class Restored(val item: PendingDeletion) : Event()
        data class Committed(val item: PendingDeletion, val deleted: Boolean) : Event()
    }

    val activePendingDeletions: Flow<List<PendingDeletion>> =
        dao.observeActive()
            .map { list -> list.map { it.toDomain() } }
            .catch { t ->
                SafeLogger.e(TAG, "Failed observing active pending deletions", t)
                emit(emptyList())
            }

    /**
     * Called on cold start. Any uncommitted pending deletions left over from a prior process
     * are preserved (records cleared without deleting SMS) to guarantee zero accidental data loss.
     */
    suspend fun recoverAfterProcessStart() {
        val orphans = runCatching { dao.getActive() }.getOrElse { t ->
            SafeLogger.e(TAG, "Failed loading orphan pending deletions", t)
            return
        }
        for (entity in orphans) {
            if (!activeJobs.containsKey(entity.id)) {
                val domain = entity.toDomain()
                runCatching { dao.deleteById(entity.id) }
                runCatching { onUndoRestored(domain) }
                _events.tryEmit(Event.Restored(domain))
            }
        }
    }

    suspend fun scheduleMessageDeletion(
        threadId: Long,
        messageId: Long,
        isMms: Boolean,
        senderDisplay: String,
        previewSnippet: String,
        notificationId: Int? = null
    ): PendingDeletion {
        val nowWall = wallClock()
        val deadlineElapsed = elapsedClock() + undoDurationMs
        val entity = PendingDeletionEntity(
            targetType = PendingDeletionType.MESSAGE.name,
            threadId = threadId,
            messageId = messageId,
            isMms = isMms,
            senderDisplay = senderDisplay,
            previewSnippet = previewSnippet,
            createdAtWallMs = nowWall,
            deadlineElapsedMs = deadlineElapsed,
            notificationId = notificationId
        )
        val id = dao.insert(entity)
        val item = entity.copy(id = id).toDomain()
        startCommitTimer(item)
        _events.tryEmit(Event.Scheduled(item))
        return item
    }

    suspend fun scheduleConversationDeletion(
        threadId: Long,
        senderDisplay: String,
        previewSnippet: String,
        notificationId: Int? = null
    ): PendingDeletion {
        val nowWall = wallClock()
        val deadlineElapsed = elapsedClock() + undoDurationMs
        val entity = PendingDeletionEntity(
            targetType = PendingDeletionType.CONVERSATION.name,
            threadId = threadId,
            messageId = null,
            isMms = false,
            senderDisplay = senderDisplay,
            previewSnippet = previewSnippet,
            createdAtWallMs = nowWall,
            deadlineElapsedMs = deadlineElapsed,
            notificationId = notificationId
        )
        val id = dao.insert(entity)
        val item = entity.copy(id = id).toDomain()
        startCommitTimer(item)
        _events.tryEmit(Event.Scheduled(item))
        return item
    }

    suspend fun undo(pendingId: Long): PendingDeletion? {
        activeJobs.remove(pendingId)?.cancel()
        val entity = dao.getById(pendingId) ?: return null
        val item = entity.toDomain()
        dao.deleteById(pendingId)
        runCatching { onUndoRestored(item) }
        _events.tryEmit(Event.Restored(item))
        return item
    }

    suspend fun commitIfExpired(pendingId: Long): Boolean {
        val entity = dao.getById(pendingId) ?: return false
        val now = elapsedClock()
        if (now < entity.deadlineElapsedMs) return false
        activeJobs.remove(pendingId)?.cancel()
        return commitInternal(entity.toDomain())
    }

    suspend fun commitNow(pendingId: Long): Boolean {
        activeJobs.remove(pendingId)?.cancel()
        val entity = dao.getById(pendingId) ?: return false
        return commitInternal(entity.toDomain())
    }

    private fun startCommitTimer(item: PendingDeletion) {
        activeJobs.remove(item.id)?.cancel()
        val job = scope.launch {
            try {
                val remaining = (item.deadlineElapsedMs - elapsedClock()).coerceAtLeast(0L)
                if (remaining > 0L) delay(remaining)
                val stillPending = dao.getById(item.id)
                if (stillPending != null) {
                    commitInternal(stillPending.toDomain())
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                SafeLogger.e(TAG, "Commit timer failed safely for pending deletion", t)
            } finally {
                activeJobs.remove(item.id)
            }
        }
        activeJobs[item.id] = job
    }

    private suspend fun commitInternal(item: PendingDeletion): Boolean {
        val deleted = try {
            onCommitDelete(item)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Commit deletion callback failed", t)
            false
        }
        runCatching { dao.deleteById(item.id) }
        _events.tryEmit(Event.Committed(item, deleted))
        return deleted
    }

    fun remainingMillis(item: PendingDeletion): Long =
        (item.deadlineElapsedMs - elapsedClock()).coerceIn(0L, undoDurationMs)

    private fun PendingDeletionEntity.toDomain(): PendingDeletion = PendingDeletion(
        id = id,
        targetType = runCatching { PendingDeletionType.valueOf(targetType) }
            .getOrDefault(PendingDeletionType.MESSAGE),
        threadId = threadId,
        messageId = messageId,
        isMms = isMms,
        senderDisplay = senderDisplay,
        previewSnippet = previewSnippet,
        createdAtWallMs = createdAtWallMs,
        deadlineElapsedMs = deadlineElapsedMs,
        notificationId = notificationId
    )
}
