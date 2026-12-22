package com.example

import com.example.domain.otp.OtpDetectionEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtpDetectionEngineTest {

    private val engine = OtpDetectionEngine()

    @Test
    fun detectsStandardSixDigitOtp() {
        val result = engine.detect("Your verification code is 482910. Do not share this code with anyone.", "GOOGLE")
        assertTrue(result.isOtp)
        assertEquals("482910", result.code)
        assertTrue(result.confidence >= OtpDetectionEngine.DEFAULT_THRESHOLD)
    }

    @Test
    fun detectsFourDigitLoginPin() {
        val result = engine.detect("Use 7391 as your one-time password to sign in. Valid for 5 minutes.", "ACME")
        assertTrue(result.isOtp)
        assertEquals("7391", result.code)
    }

    @Test
    fun detectsEightDigitAuthenticationCode() {
        val result = engine.detect("Your authentication code: 84729103", "SECURE")
        assertTrue(result.isOtp)
        assertEquals("84729103", result.code)
    }

    @Test
    fun detectsWebOtpFormat() {
        val result = engine.detect("Your login code for Example.\n\n@example.com #592041", "EXMPL")
        assertTrue(result.isOtp)
        assertEquals("592041", result.code)
        assertTrue(result.confidence >= 0.95f)
    }

    @Test
    fun detectsGooglePrefixFormat() {
        val result = engine.detect("G-492018 is your Google verification code.", "Google")
        assertTrue(result.isOtp)
        assertEquals("492018", result.code)
    }

    @Test
    fun detectsHyphenatedSixDigitCode() {
        val result = engine.detect("Your confirmation code is 314-926. Never share it.", "BANK")
        assertTrue(result.isOtp)
        assertEquals("314926", result.code)
    }

    @Test
    fun detectsBengaliMixedOtpMessage() {
        val result = engine.detect("আপনার লগইন ওটিপি কোড হলো 583214। কারো সাথে শেয়ার করবেন না।", "bKash")
        assertTrue(result.isOtp)
        assertEquals("583214", result.code)
    }

    @Test
    fun detectsBengaliDigitOtpAndNormalizesToAscii() {
        val result = engine.detect("আপনার ভেরিফিকেশন কোডঃ ৭৪৮২৯১। মেয়াদ ৩ মিনিট।", "NAGAD")
        assertTrue(result.isOtp)
        assertEquals("748291", result.code)
    }

    @Test
    fun rejectsPhoneNumberMessage() {
        val result = engine.detect("Hey call me back at 555-234-8910 or 01712345678 tonight!", "+15550001111")
        assertFalse(result.isOtp)
        assertNull(result.code)
    }

    @Test
    fun rejectsTransactionAmountAndBalance() {
        val result = engine.detect("You have paid $1250.00 at Store. Your available balance is $4890.50.", "BANK")
        assertFalse(result.isOtp)
    }

    @Test
    fun rejectsBengaliTransactionAmount() {
        val result = engine.detect("আপনি ২৫০০ টাকা পাঠিয়েছেন। বর্তমান ব্যালেন্স ৮৯৪০ টাকা।", "bKash")
        assertFalse(result.isOtp)
    }

    @Test
    fun rejectsOrderReferenceAndTrackingId() {
        val result = engine.detect("Order #483920 confirmed! Tracking ref: 983412. Delivery on 12/05/2026.", "SHOP")
        assertFalse(result.isOtp)
    }

    @Test
    fun rejectsDateAndYearOnly() {
        val result = engine.detect("Your appointment is scheduled on 2026-12-25 at 10:30 AM.", "CLINIC")
        assertFalse(result.isOtp)
    }

    @Test
    fun picksOtpOverExpiryDurationAndAmount() {
        val result = engine.detect(
            "Payment of USD 4999 requires verification. Your OTP is 652904. Valid for 10 minutes.",
            "CARD"
        )
        assertTrue(result.isOtp)
        assertEquals("652904", result.code)
    }

    @Test
    fun strictModeFiltersAmbiguousMessages() {
        val weak = "Your pin: 2026"
        val strictResult = engine.detect(weak, sender = "+15551234567", strictMode = true)
        assertFalse(strictResult.isOtp)
    }
}
