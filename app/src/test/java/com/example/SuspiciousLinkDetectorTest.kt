package com.example

import com.example.domain.security.SuspiciousLinkDetector
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SuspiciousLinkDetectorTest {

    @Test
    fun `flags IP host punycode at-trick shortener with urgency and insecure http urgency`() {
        assertTrue(SuspiciousLinkDetector.hasSuspiciousLink("Check http://192.168.1.1/login now"))
        assertTrue(SuspiciousLinkDetector.hasSuspiciousLink("Sign in at https://xn--pple-43d.com/auth"))
        assertTrue(SuspiciousLinkDetector.hasSuspiciousLink("Go to https://trusted.com@evil.example/reset"))
        assertTrue(SuspiciousLinkDetector.hasSuspiciousLink("URGENT: Your account is suspended. Verify at https://bit.ly/3abc"))
        assertTrue(SuspiciousLinkDetector.hasSuspiciousLink("Your parcel customs fee is due immediately http://track-fee.example/pay"))
    }

    @Test
    fun `does not flag normal HTTPS links or shortener without urgency`() {
        assertFalse(SuspiciousLinkDetector.hasSuspiciousLink("See our meeting notes at https://docs.google.com/document/d/123"))
        assertFalse(SuspiciousLinkDetector.hasSuspiciousLink("Check out this recipe https://bit.ly/yum123"))
        assertFalse(SuspiciousLinkDetector.hasSuspiciousLink("Plain text message with no URL"))
        assertFalse(SuspiciousLinkDetector.hasSuspiciousLink("short"))
    }
}
