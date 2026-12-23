package com.example

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.example.data.sms.MmsPduBuilder
import com.example.data.sms.MultipartSmsStatusTracker
import com.example.domain.model.MessageStatus
import com.example.receiver.HeadlessSmsSendService
import com.example.receiver.MmsWapPushReceiver
import com.example.receiver.SmsDeliverReceiver
import com.example.receiver.SmsStatusReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReceiverSafetyAndMmsTest {

    @Test
    fun `multipart sms tracker only commits SENT or DELIVERED when all parts confirm`() {
        val tracker = MultipartSmsStatusTracker()

        assertNull(tracker.recordSentResult(100L, partIndex = 0, totalParts = 3, success = true))
        assertNull(tracker.recordSentResult(100L, partIndex = 1, totalParts = 3, success = true))
        assertEquals(
            MessageStatus.SENT,
            tracker.recordSentResult(100L, partIndex = 2, totalParts = 3, success = true)
        )

        // Single part failure immediately fails
        assertEquals(
            MessageStatus.FAILED,
            tracker.recordSentResult(101L, partIndex = 0, totalParts = 2, success = false)
        )

        // Delivery tracking requires all parts
        assertNull(tracker.recordDeliveryResult(200L, partIndex = 0, totalParts = 2, success = true))
        assertEquals(
            MessageStatus.DELIVERED,
            tracker.recordDeliveryResult(200L, partIndex = 1, totalParts = 2, success = true)
        )
    }

    @Test
    fun `mms pdu builder sanitizes recipients and compresses bitmap under limit`() {
        assertEquals("+15551234567", MmsPduBuilder.sanitizeRecipient("  +15551234567\r\n "))
        assertNull(MmsPduBuilder.sanitizeRecipient("invalid"))
        assertNull(MmsPduBuilder.sanitizeRecipient("   "))

        val bmp = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        try {
            val bytes = MmsPduBuilder.compressBitmapToLimit(bmp, maxBytes = 100_000)
            assertNotNull(bytes)
            assertTrue((bytes?.size ?: 0) in 1..100_000)
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun `receivers and headless service ignore malformed or empty intents safely`() {
        val context = ApplicationProvider.getApplicationContext<Application>()

        // Empty WAP push must return cleanly without crashing
        val wapReceiver = MmsWapPushReceiver()
        wapReceiver.onReceive(
            context,
            Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION).apply {
                type = "application/vnd.wap.mms-message"
            }
        )

        // Empty SMS_DELIVER intent without PDUs must return cleanly
        val smsReceiver = SmsDeliverReceiver()
        smsReceiver.onReceive(
            context,
            Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION)
        )

        // ACTION_MMS_SENT cleans up staged PDU file
        val stagedFile = File(context.cacheDir, "mms_out_test.pdu").apply {
            writeBytes(byteArrayOf(0x01, 0x02))
        }
        assertTrue(stagedFile.exists())
        val statusReceiver = SmsStatusReceiver()
        statusReceiver.onReceive(
            context,
            Intent(SmsStatusReceiver.ACTION_MMS_SENT).apply {
                putExtra(SmsStatusReceiver.EXTRA_STAGED_PDU_PATH, stagedFile.absolutePath)
            }
        )
        // Wait up to 5s for goAsyncSafely coroutine to run cleanup
        val deadline = System.currentTimeMillis() + 5_000L
        while (stagedFile.exists() && System.currentTimeMillis() < deadline) {
            Thread.sleep(25L)
        }
        assertFalse(stagedFile.exists())

        // Headless service with unexpected intent must not crash
        val serviceController = Robolectric.buildService(HeadlessSmsSendService::class.java)
        val service = serviceController.create().get()
        service.onStartCommand(Intent("unexpected"), 0, 1)
        serviceController.destroy()
    }
}
