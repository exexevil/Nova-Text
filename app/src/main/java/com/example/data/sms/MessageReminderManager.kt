package com.example.data.sms

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.data.local.MessageReminderDao
import com.example.data.local.MessageReminderEntity
import com.example.data.work.ReminderWorker
import com.example.domain.model.MessageReminder
import com.example.domain.model.ReminderStatus
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Schedules and manages local message reminder notifications via Room + WorkManager.
 */
class MessageReminderManager(
    private val context: Context,
    private val dao: MessageReminderDao
) {
    companion object {
        private const val TAG = "MessageReminderMgr"
        private const val UNIQUE_PREFIX = "nova_msg_reminder_"
    }

    fun observeActive(): Flow<List<MessageReminder>> = dao.observeActive().map { rows ->
        rows.map { it.toDomain() }
    }

    suspend fun scheduleReminder(
        messageKey: String,
        threadId: Long,
        senderDisplay: String,
        snippet: String,
        remindAtMs: Long
    ): Long = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val id = dao.insert(
            MessageReminderEntity(
                messageKey = messageKey,
                threadId = threadId,
                senderDisplay = senderDisplay.ifBlank { "Conversation" },
                snippet = snippet.take(160),
                remindAtMs = remindAtMs,
                status = ReminderStatus.PENDING.name,
                createdAtMs = now
            )
        )
        enqueueWork(id = id, remindAtMs = remindAtMs, replace = true)
        id
    }

    suspend fun dismiss(id: Long) = withContext(Dispatchers.IO) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork("$UNIQUE_PREFIX$id")
        }.onFailure { SafeLogger.w(TAG, "Failed cancelling reminder work", it) }
        dao.deleteById(id)
    }

    suspend fun recoverPendingReminders() = withContext(Dispatchers.IO) {
        try {
            val pending = dao.getPending()
            pending.forEach { entry ->
                enqueueWork(id = entry.id, remindAtMs = entry.remindAtMs, replace = false)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SafeLogger.w(TAG, "Failed recovering message reminders", t)
        }
    }

    private suspend fun enqueueWork(id: Long, remindAtMs: Long, replace: Boolean) {
        val delayMs = (remindAtMs - System.currentTimeMillis()).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(ReminderWorker.KEY_REMINDER_ID to id))
            .addTag("nova_message_reminder")
            .build()

        runCatching {
            val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context)
                .enqueueUniqueWork("$UNIQUE_PREFIX$id", policy, request)
            dao.setWorkRequestId(id, request.id.toString())
        }.onFailure { SafeLogger.e(TAG, "Failed enqueuing reminder work", it) }
    }
}

private fun MessageReminderEntity.toDomain(): MessageReminder = MessageReminder(
    id = id,
    messageKey = messageKey,
    threadId = threadId,
    senderDisplay = senderDisplay,
    snippet = snippet,
    remindAtMs = remindAtMs,
    status = runCatching { ReminderStatus.valueOf(status) }.getOrDefault(ReminderStatus.PENDING),
    workRequestId = workRequestId,
    createdAtMs = createdAtMs
)
