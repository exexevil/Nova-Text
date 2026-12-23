package com.example.domain.security

import com.example.domain.model.InboxCategory
import com.example.domain.model.OtpDetectionResult

/**
 * Deterministic, 100% on-device local rule classifier for conversation categories.
 * Zero network calls, zero ML telemetry.
 */
object MessageClassifier {

    private val transactionKeywords = Regex(
        pattern = "\\b(debited|credited|account|acct|a/c|upi|neft|imps|rtgs|txnid|transaction|payment|paid|spent|balance|avl\\s*bal|invoice|receipt|order\\s+(?:confirmed|shipped|delivered|#)|emi|card\\s+ending|withdrawn|atm|refund\\s+processed|statement)\\b",
        option = RegexOption.IGNORE_CASE
    )

    private val currencyPattern = Regex(
        pattern = "(?:\\$|€|£|₹|USD|EUR|GBP|INR)\\s?\\d[\\d,]*(?:\\.\\d{1,2})?",
        option = RegexOption.IGNORE_CASE
    )

    private val promoKeywords = Regex(
        pattern = "\\b(off|discount|sale|offer|promo|coupon|voucher|cashback|free\\s+delivery|limited\\s+time|deal|subscribe|unsubscribe|stop\\s+to\\s+opt|reply\\s+stop|win\\s+now|flash\\s+sale|exclusive\\s+access|shop\\s+now)\\b",
        option = RegexOption.IGNORE_CASE
    )

    private val automatedSenderPattern = Regex(
        pattern = "^[A-Za-z0-9-]{3,14}$"
    )

    fun classify(
        snippet: String,
        sender: String,
        isOutgoing: Boolean,
        detectedOtp: OtpDetectionResult?,
        isKnownContact: Boolean = false
    ): InboxCategory {
        if (detectedOtp?.isOtp == true) {
            return InboxCategory.OTP
        }
        if (isOutgoing) {
            return InboxCategory.PERSONAL
        }
        val text = snippet.trim()
        if (text.isBlank()) {
            return InboxCategory.PERSONAL
        }

        val hasTransactionSignal = transactionKeywords.containsMatchIn(text)
        val hasCurrency = currencyPattern.containsMatchIn(text)
        if (hasTransactionSignal && (hasCurrency || text.length >= 24)) {
            return InboxCategory.TRANSACTIONS
        }
        if (hasCurrency && !isKnownContact && looksCommercialOrShortcode(sender)) {
            return InboxCategory.TRANSACTIONS
        }

        val promoHits = promoKeywords.findAll(text).count()
        if (promoHits >= 2 || (promoHits == 1 && !isKnownContact && looksCommercialOrShortcode(sender))) {
            return InboxCategory.PROMOTIONS
        }

        return InboxCategory.PERSONAL
    }

    private fun looksCommercialOrShortcode(sender: String): Boolean {
        val trimmed = sender.trim()
        if (trimmed.isEmpty()) return false
        val digitsOnly = trimmed.filter { it.isDigit() }
        if (digitsOnly.length in 4..6 && digitsOnly.length == trimmed.length) return true
        return trimmed.any { it.isLetter() } && automatedSenderPattern.matches(trimmed)
    }
}
