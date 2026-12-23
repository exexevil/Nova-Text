package com.example.data.sms

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.data.local.ScheduledMessageDao
import com.example.data.local.ScheduledMessageEntity
import com.example.data.work.ScheduledSmsWorker
import com.example.domain.model.ScheduledMessage
import com.example.domain.model.ScheduledMessageStatus
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Coordinates durable scheduled SMS storage (Room) and execution (WorkManager).
 * Delivery timing uses WorkManager OneTimeWorkRequest and is therefore approximate
 * under OEM battery optimization or Doze mode.
 */
class ScheduledMessageManager(
    private val context: Context,
    private val dao: ScheduledMessageDao
) {
    companion object {
        private const val TAG = "ScheduledMsgManager"
        private const val UNIQUE_PREFIX = "nova_scheduled_sms_"
    }

    fun observeAll(): Flow<List<ScheduledMessage>> = dao.observeAll().map { rows ->
        rows.map { it.toDomain() }
    }

    fun observePendingCount(): Flow<Int> = dao.observePending().map { it.size }

    suspend fun schedule(
        threadId: Long,
        recipientAddress: String,
        displayName: String,
        body: String,
        scheduledAtMs: Long,
        subscriptionId: Int = -1
    ): Long = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val id = dao.insert(
            ScheduledMessageEntity(
                threadId = threadId,
                recipientAddress = recipientAddress.trim(),
                displayName = displayName.ifBlank { recipientAddress.trim() },
                body = body.trim(),
                scheduledAtMs = scheduledAtMs,
                subscriptionId = subscriptionId,
                status = ScheduledMessageStatus.PENDING.name,
                createdAtMs = now,
                updatedAtMs = now
            )
        )
        enqueueWork(id = id, scheduledAtMs = scheduledAtMs, replace = true)
        id
    }

    suspend fun reschedule(id: Long, newTimeMs: Long, newBody: String) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        dao.reschedule(id = id, scheduledAtMs = newTimeMs, body = newBody.trim(), updatedAt = now)
        enqueueWork(id = id, scheduledAtMs = newTimeMs, replace = true)
    }

    suspend fun cancel(id: Long) = withContext(Dispatchers.IO) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork("$UNIQUE_PREFIX$id")
        }.onFailure { SafeLogger.w(TAG, "Failed cancelling scheduled work", it) }
        dao.updateStatus(
            id = id,
            status = ScheduledMessageStatus.CANCELLED.name,
            errorReason = null,
            updatedAt = System.currentTimeMillis()
        )
    }

    suspend fun deleteEntry(id: Long) = withContext(Dispatchers.IO) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork("$UNIQUE_PREFIX$id")
        }
        dao.deleteById(id)
    }

    suspend fun recoverPendingWork() = withContext(Dispatchers.IO) {
        try {
            val pending = dao.getPending()
            pending.forEach { entity ->
                enqueueWork(id = entity.id, scheduledAtMs = entity.scheduledAtMs, replace = false)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SafeLogger.w(TAG, "Failed recovering scheduled SMS work", t)
        }
    }

    private suspend fun enqueueWork(id: Long, scheduledAtMs: Long, replace: Boolean) {
        val delayMs = (scheduledAtMs - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<ScheduledSmsWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(ScheduledSmsWorker.KEY_SCHEDULED_ID to id))
            .addTag("nova_scheduled_sms")
            .build()

        runCatching {
            val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context)
                .enqueueUniqueWork("$UNIQUE_PREFIX$id", policy, request)
            dao.setWorkRequestId(id, request.id.toString(), System.currentTimeMillis())
        }.onFailure { SafeLogger.e(TAG, "Failed enqueuing WorkManager scheduled SMS", it) }
    }
}

private fun ScheduledMessageEntity.toDomain(): ScheduledMessage = ScheduledMessage(
    id = id,
    threadId = threadId,
    recipientAddress = recipientAddress,
    displayName = displayName,
    body = body,
    scheduledAtMs = scheduledAtMs,
    subscriptionId = subscriptionId,
    status = runCatching { ScheduledMessageStatus.valueOf(status) }
        .getOrDefault(ScheduledMessageStatus.PENDING),
    workRequestId = workRequestId,
    errorReason = errorReason,
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs
)
