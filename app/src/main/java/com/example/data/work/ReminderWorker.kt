package com.example.data.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.NovaApplication
import com.example.domain.model.ReminderStatus
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException

/**
 * Fires local notification reminders scheduled for specific messages or threads.
 */
class ReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val TAG = "ReminderWorker"
        const val KEY_REMINDER_ID = "message_reminder_id"
    }

    override suspend fun doWork(): Result {
        val reminderId = inputData.getLong(KEY_REMINDER_ID, -1L)
        if (reminderId <= 0L) return Result.failure()

        val app = applicationContext as? NovaApplication ?: return Result.failure()
        val dao = app.container.database.messageReminderDao()
        val entry = dao.getById(reminderId) ?: return Result.success()
        if (entry.status != ReminderStatus.PENDING.name) {
            return Result.success()
        }

        return try {
            val settings = app.container.settingsRepository.current()
            app.container.notificationManager.showReminderNotification(
                reminderId = entry.id,
                threadId = entry.threadId,
                senderDisplay = entry.senderDisplay,
                snippet = entry.snippet,
                settings = settings
            )
            dao.updateStatus(entry.id, ReminderStatus.TRIGGERED.name)
            Result.success()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "ReminderWorker failed", t)
            Result.retry()
        }
    }
}
