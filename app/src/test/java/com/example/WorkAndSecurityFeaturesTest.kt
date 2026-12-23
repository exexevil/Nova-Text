package com.example

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.example.data.backup.BackupOperationResult
import com.example.data.backup.EncryptedBackupManager
import com.example.data.local.ConversationMetaEntity
import com.example.data.local.DraftEntity
import com.example.data.local.LocalBlockedEntity
import com.example.data.local.MessageReminderEntity
import com.example.data.local.NovaDatabase
import com.example.data.local.ScheduledMessageEntity
import com.example.data.local.SettingsRepository
import com.example.data.local.StarredMessageEntity
import com.example.data.work.ReminderWorker
import com.example.domain.model.InboxCategory
import com.example.domain.model.NovaSettings
import com.example.domain.model.OtpDetectionResult
import com.example.domain.model.ReminderStatus
import com.example.domain.model.ScheduledMessageStatus
import com.example.domain.model.ThemeMode
import com.example.domain.security.MessageClassifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.AEADBadTagException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WorkAndSecurityFeaturesTest {

    @Test
    fun `message classifier categorizes otp transactions promotions and personal accurately`() {
        assertEquals(
            InboxCategory.OTP,
            MessageClassifier.classify(
                snippet = "Your verification code is 492018",
                sender = "Bank",
                isOutgoing = false,
                detectedOtp = OtpDetectionResult(isOtp = true, code = "492018", confidence = 0.9f)
            )
        )
        assertEquals(
            InboxCategory.TRANSACTIONS,
            MessageClassifier.classify(
                snippet = "Your account was debited $48.20 at Coffee Roasters",
                sender = "CHASE",
                isOutgoing = false,
                detectedOtp = null
            )
        )
        assertEquals(
            InboxCategory.PROMOTIONS,
            MessageClassifier.classify(
                snippet = "Flash sale! Get 40% off with promo code SAVE40. Reply STOP to opt out",
                sender = "554433",
                isOutgoing = false,
                detectedOtp = null
            )
        )
        assertEquals(
            InboxCategory.PERSONAL,
            MessageClassifier.classify(
                snippet = "Are we still on for dinner at 7?",
                sender = "+15551234567",
                isOutgoing = false,
                detectedOtp = null,
                isKnownContact = true
            )
        )
    }

    @Test
    fun `encrypted backup round trip preserves metadata and rejects wrong passphrase or tampering`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, NovaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settingsRepo = SettingsRepository(context)
        val manager = EncryptedBackupManager(context, db, settingsRepo)

        try {
            // 1. Seed crypto sanity + URI round trip
            val secret = "hello nova secret".toByteArray()
            val blob = manager.encryptPayload(secret, "strong-pass".toCharArray(), iterations = 1_000)
            assertArrayEquals(secret, manager.decryptPayload(blob, "strong-pass".toCharArray()))

            var wrongRejected = false
            try {
                manager.decryptPayload(blob, "wrong-pass".toCharArray())
            } catch (_: AEADBadTagException) {
                wrongRejected = true
            }
            assertTrue(wrongRejected)

            // Tamper last byte -> AEAD tag check must fail
            val tampered = blob.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
            var tamperRejected = false
            try {
                manager.decryptPayload(tampered, "strong-pass".toCharArray())
            } catch (_: AEADBadTagException) {
                tamperRejected = true
            }
            assertTrue(tamperRejected)

            // 2. Full Room + Settings export -> wipe -> restore round-trip
            settingsRepo.restoreFromSettings(
                NovaSettings(
                    themeMode = ThemeMode.DARK,
                    smartCategoriesEnabled = false,
                    strictOtpMode = true
                )
            )
            db.conversationMetaDao().upsert(
                ConversationMetaEntity(threadId = 88L, isPinned = true, pinnedAt = 12345L)
            )
            db.starredMessageDao().insert(
                StarredMessageEntity(compositeKey = "sms:7", threadId = 88L, messageId = 7L, isMms = false, starredAt = 999L)
            )
            db.draftDao().upsert(
                DraftEntity(threadId = 88L, recipientAddress = "+15557778888", body = "Unsent text", updatedAt = 500L)
            )
            db.localBlockedDao().insert(
                LocalBlockedEntity(normalizedNumber = "+15559990000", displayNumber = "555-999-0000", blockedAt = 700L)
            )

            val backupFile = File(context.filesDir, "test_backup.novabk")
            val uri = android.net.Uri.fromFile(backupFile)
            val exportRes = manager.exportToUri(uri, "nova-test-pass")
            assertTrue(exportRes is BackupOperationResult.ExportSuccess)

            // Clear DB metadata before restore
            db.conversationMetaDao().delete(88L)
            db.starredMessageDao().delete("sms:7")
            db.draftDao().delete(88L)
            db.localBlockedDao().delete("+15559990000")
            settingsRepo.restoreFromSettings(NovaSettings(themeMode = ThemeMode.LIGHT))

            // Wrong passphrase fails cleanly without partial restore
            val badImport = manager.importFromUri(uri, "bad-pass")
            assertTrue(badImport is BackupOperationResult.Error)
            assertEquals(0, db.conversationMetaDao().getAll().size)

            // Correct passphrase restores everything
            val goodImport = manager.importFromUri(uri, "nova-test-pass")
            assertTrue(goodImport is BackupOperationResult.ImportSuccess)
            assertEquals(true, db.conversationMetaDao().getByThreadId(88L)?.isPinned)
            assertEquals(7L, db.starredMessageDao().get("sms:7")?.messageId)
            assertEquals("Unsent text", db.draftDao().getByThreadId(88L)?.body)
            assertEquals(1, db.localBlockedDao().getAll().size)
            assertEquals(ThemeMode.DARK, settingsRepo.current().themeMode)
            assertFalse(settingsRepo.current().smartCategoriesEnabled)
            backupFile.delete()
        } finally {
            db.close()
        }
    }

    @Test
    fun `scheduled sms atomic claim prevents duplicate execution and reminder worker marks triggered`(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<NovaApplication>()
        val dao = app.container.database.scheduledMessageDao()
        val schedId = dao.insert(
            ScheduledMessageEntity(
                threadId = 44L,
                recipientAddress = "+15554443333",
                displayName = "Alex",
                body = "Test scheduled",
                scheduledAtMs = System.currentTimeMillis() + 60_000L,
                subscriptionId = -1,
                status = ScheduledMessageStatus.PENDING.name,
                createdAtMs = 100L,
                updatedAtMs = 100L
            )
        )
        // First claim wins (1 row), duplicate claim gets 0 rows
        assertEquals(1, dao.claimForSending(schedId, 200L))
        assertEquals(0, dao.claimForSending(schedId, 201L))
        dao.deleteById(schedId)

        val remDao = app.container.database.messageReminderDao()
        val remId = remDao.insert(
            MessageReminderEntity(
                messageKey = "sms:500",
                threadId = 44L,
                senderDisplay = "Alex",
                snippet = "Follow up tomorrow",
                remindAtMs = System.currentTimeMillis(),
                status = ReminderStatus.PENDING.name,
                createdAtMs = 100L
            )
        )
        val worker = TestListenableWorkerBuilder<ReminderWorker>(app)
            .setInputData(workDataOf(ReminderWorker.KEY_REMINDER_ID to remId))
            .build()
        val workResult = worker.doWork()
        assertTrue(workResult is ListenableWorker.Result.Success)
        assertEquals(ReminderStatus.TRIGGERED.name, remDao.getById(remId)?.status)
        remDao.deleteById(remId)
    }
}
