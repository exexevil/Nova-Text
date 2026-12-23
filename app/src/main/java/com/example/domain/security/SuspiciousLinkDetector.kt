package com.example.domain.security

/**
 * Lightweight, 100% on-device heuristic check to surface a restrained warning on incoming SMS
 * containing likely phishing/suspicious links. No network requests, no logging of SMS content.
 */
object SuspiciousLinkDetector {

    private val urlRegex = Regex("""https?://([^\s/]+)(/[^\s]*)?""", RegexOption.IGNORE_CASE)
    private val ipv4Regex = Regex("""^\d{1,3}(\.\d{1,3}){3}(:\d+)?$""")

    private val shorteners = setOf(
        "bit.ly", "tinyurl.com", "t.co", "is.gd", "rb.gy", "cutt.ly",
        "ow.ly", "shorturl.at", "goo.gl", "tiny.cc"
    )

    private val urgencyKeywords = listOf(
        "urgent", "suspend", "suspended", "verify", "locked", "expire",
        "immediately", "penalty", "refund", "kyc", "account", "parcel",
        "customs", "claim", "prize", "winner"
    )

    fun hasSuspiciousLink(body: String): Boolean {
        if (body.length < 10) return false
        val matches = urlRegex.findAll(body).toList()
        if (matches.isEmpty()) return false

        val lower = body.lowercase()
        val hasUrgency = urgencyKeywords.any { it in lower }

        return matches.any { match ->
            val host = match.groupValues.getOrNull(1)?.lowercase()?.trimEnd('.').orEmpty()
            val isIpHost = ipv4Regex.matches(host)
            val isPunycode = host.contains("xn--")
            val isShortenerWithUrgency = hasUrgency && shorteners.any { host == it || host.endsWith(".$it") }
            val hasAtTrick = host.contains("@")
            val isInsecureLogin = match.value.startsWith("http://", ignoreCase = true) && hasUrgency
            isIpHost || isPunycode || isShortenerWithUrgency || hasAtTrick || isInsecureLogin
        }
    }
}
