package com.example

import com.example.data.sms.PhoneNumberHelper
import com.example.ui.components.DateFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class PhoneNumberAndFormatterTest {

    @Test
    fun normalizesPhoneNumbersCleanly() {
        assertEquals("+15551234567", PhoneNumberHelper.normalize("+1 (555) 123-4567"))
        assertEquals("GOOGLE", PhoneNumberHelper.normalize("google"))
    }

    @Test
    fun matchesSameNumberWithDifferentCountryCodeFormatting() {
        assertTrue(PhoneNumberHelper.sameNumber("+1 555-234-5678", "5552345678"))
        assertFalse(PhoneNumberHelper.sameNumber("555-234-5678", "555-999-0000"))
    }

    @Test
    fun validatesRecipientProperly() {
        assertTrue(PhoneNumberHelper.isValidRecipient("+15551234567"))
        assertTrue(PhoneNumberHelper.isValidRecipient("16216"))
        assertFalse(PhoneNumberHelper.isValidRecipient(""))
        assertFalse(PhoneNumberHelper.isValidRecipient("12"))
        assertFalse(PhoneNumberHelper.isValidRecipient("not-a-number"))
    }

    @Test
    fun formatsYesterdayAndTodaySeparators() {
        val nowCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 22, 14, 0, 0)
        }
        val yesterdayCal = (nowCal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, -1)
        }
        assertEquals("Today", DateFormatter.formatDateSeparator(nowCal.timeInMillis, nowCal.timeInMillis))
        assertEquals("Yesterday", DateFormatter.formatDateSeparator(yesterdayCal.timeInMillis, nowCal.timeInMillis))
        assertEquals("Yesterday", DateFormatter.formatConversationTime(yesterdayCal.timeInMillis, nowCal.timeInMillis))
    }
}
