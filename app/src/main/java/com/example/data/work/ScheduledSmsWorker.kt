package com.example.data.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.NovaApplication
import com.example.data.sms.SendResult
import com.example.domain.model.ScheduledMessageStatus
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException

/**
 * Reliable WorkManager worker for scheduled SMS messages.
 * Uses an atomic Room claim (`claimForSending`) so duplicate WorkRequests or retries can
 * never transmit the same scheduled message twice.
 */
class ScheduledSmsWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val TAG = "ScheduledSmsWorker"
        const val KEY_SCHEDULED_ID = "scheduled_message_id"
    }

    override suspend fun doWork(): Result {
        val scheduledId = inputData.getLong(KEY_SCHEDULED_ID, -1L)
        if (scheduledId <= 0L) return Result.failure()

        val app = applicationContext as? NovaApplication ?: return Result.failure()
        val dao = app.container.database.scheduledMessageDao()
        val now = System.currentTimeMillis()

        // Atomic transition PENDING -> SENDING prevents duplicate delivery across restarts/workers
        val claimed = dao.claimForSending(scheduledId, now)
        if (claimed == 0) {
            return Result.success()
        }

        val item = dao.getById(scheduledId) ?: return Result.success()

        return try {
            val result = app.container.smsRepository.sendSms(
                recipient = item.recipientAddress,
                body = item.body,
                threadId = item.threadId,
                preferredSimSubId = item.subscriptionId.takeIf { it >= 0 }
            )
            when (result) {
                is SendResult.Sent -> {
                    dao.updateStatus(
                        id = scheduledId,
                        status = ScheduledMessageStatus.SENT.name,
                        errorReason = null,
                        updatedAt = System.currentTimeMillis()
                    )
                    Result.success()
                }
                is SendResult.Error -> {
                    dao.updateStatus(
                        id = scheduledId,
                        status = ScheduledMessageStatus.FAILED.name,
                        errorReason = result.reason,
                        updatedAt = System.currentTimeMillis()
                    )
                    val settings = app.container.settingsRepository.current()
                    app.container.notificationManager.showScheduledFailureNotification(
                        scheduledId = scheduledId,
                        threadId = item.threadId,
                        recipientDisplay = item.displayName.ifBlank { item.recipientAddress },
                        settings = settings
                    )
                    Result.failure()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Scheduled SMS send failed unexpectedly", t)
            dao.updateStatus(
                id = scheduledId,
                status = ScheduledMessageStatus.FAILED.name,
                errorReason = t.localizedMessage ?: "Failed to send scheduled SMS",
                updatedAt = System.currentTimeMillis()
            )
            Result.failure()
        }
    }
}
