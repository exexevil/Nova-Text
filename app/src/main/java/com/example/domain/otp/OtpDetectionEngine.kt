package com.example.domain.otp

import com.example.domain.model.OtpDetectionResult
import java.util.Locale
import kotlin.math.min

/**
 * Local, privacy-preserving OTP detection engine.
 *
 * Uses weighted linguistic cues, structural proximity, sender context, and aggressive
 * false-positive penalties (amounts, balances, dates, phone numbers, order/ref IDs).
 * Runs 100% on-device with zero network calls and zero logging of SMS or OTP content.
 */
class OtpDetectionEngine {

    companion object {
        const val DEFAULT_THRESHOLD = 0.62f
        const val STRICT_THRESHOLD = 0.78f

        private val STRONG_ENGLISH_KEYWORDS = listOf(
            "one-time password",
            "one time password",
            "one-time passcode",
            "one time passcode",
            "one-time code",
            "one time code",
            "verification code",
            "verification pin",
            "authentication code",
            "security code",
            "confirmation code",
            "login code",
            "sign-in code",
            "sign in code",
            "signin code",
            "access code",
            "reset code",
            "activation code",
            "verify code",
            "confirm code",
            "otp"
        )

        private val MODERATE_ENGLISH_KEYWORDS = listOf(
            "passcode",
            "2fa",
            "mfa",
            "two-factor",
            "two factor",
            "verify your",
            "verification",
            "authenticate",
            "secret code",
            "code is",
            "code:",
            "pin is",
            "pin:",
            "use code"
        )

        private val BENGALI_STRONG_KEYWORDS = listOf(
            "ওটিপি",
            "ভেরিফিকেশন কোড",
            "নিরাপত্তা কোড",
            "গোপন কোড",
            "যাচাইকরণ কোড",
            "লগইন কোড",
            "কনফার্মেশন কোড",
            "পাসকোড",
            "ওয়ান টাইম পাসওয়ার্ড",
            "ওয়ান টাইম পাসওয়ার্ড"
        )

        private val BENGALI_MODERATE_KEYWORDS = listOf(
            "কোড",
            "পিন",
            "ভেরিফাই",
            "ব্যবহার করুন",
            "শেয়ার করবেন না",
            "শেয়ার করবেন না",
            "কারো সাথে"
        )

        private val SECURITY_ADVISORY_PHRASES = listOf(
            "do not share",
            "don't share",
            "never share",
            "do not disclose",
            "keep this confidential",
            "valid for",
            "expires in",
            "expire in",
            "if you did not request",
            "didn't request",
            "শেয়ার করবেন না",
            "শেয়ার করবেন না",
            "কাউকে দেবেন না",
            "মেয়াদ",
            "মেয়াদ"
        )

        private val FALSE_POSITIVE_AMOUNT_WORDS = listOf(
            "paid", "payment", "sent", "received", "debited", "credited", "charged",
            "amount", "total", "price", "cost", "fee", "bill", "salary", "cashback",
            "discount", "refund", "transfer", "transferred", "purchase", "withdraw",
            "withdrawal", "deposit", "deposited", "balance", "bal", "avl bal",
            "available balance", "current balance", "usd", "bdt", "inr", "eur", "gbp",
            "tk", "taka", "rs", "টাকা", "ব্যালেন্স", "পাঠানো", "পেয়েছেন", "পেয়েছেন",
            "খরচ", "জমা", "কেটে নেওয়া", "কেটে নেওয়া"
        )

        private val FALSE_POSITIVE_ID_WORDS = listOf(
            "order", "ref", "reference", "trx", "txn", "txnid", "invoice", "tracking",
            "track", "ticket", "booking", "pnr", "receipt", "policy", "account", "acct",
            "a/c", "card ending", "ending in", "ending with", "last 4", "customer id",
            "parcel", "shipment", "awb", "claim", "case", "complaint", "challan",
            "অর্ডার", "রেফারেন্স", "ট্রানজেকশন", "একাউন্ট", "হিসাব", "রসিদ"
        )

        private val FALSE_POSITIVE_PHONE_WORDS = listOf(
            "call", "dial", "helpline", "hotline", "support", "contact", "phone",
            "mobile", "tel", "whatsapp", "কল করুন", "যোগাযোগ"
        )

        private val CURRENCY_SYMBOL_REGEX = Regex("""[\$€£₹৳¥]""")
        private val CODE_CANDIDATE_REGEX = Regex("""(?<![A-Za-z0-9+/])(?<!\d[.,\-])(\d{4,8}|\d{3}[-\s]\d{3}|\d{4}[-\s]\d{4})(?![A-Za-z0-9+/])(?![.,]\d)""")
        private val WEB_OTP_REGEX = Regex("""@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\s+#(\d{4,8})\b""")
        private val HASH_CODE_REGEX = Regex("""(?i)\bG-(\d{6})\b""")
        private val DATE_LIKE_REGEX = Regex("""\b\d{1,2}[/\-.]\d{1,2}[/\-.]\d{2,4}\b|\b\d{4}[/\-.]\d{1,2}[/\-.]\d{1,2}\b""")
        private val TIME_LIKE_REGEX = Regex("""\b\d{1,2}:\d{2}(:\d{2})?\s*(am|pm)?\b""", RegexOption.IGNORE_CASE)
        private val PHONE_LIKE_REGEX = Regex("""(?:\+?\d{1,3}[\s\-]?)?(?:\(\d{2,4}\)[\s\-]?)?\d{3,4}[\s\-]\d{3,4}[\s\-]?\d{2,4}""")
        private val YEAR_RANGE_REGEX = Regex("""^(19|20)\d{2}$""")
        private val MONTH_WORD_REGEX = Regex("""\b(jan|january|feb|february|mar|march|apr|april|may|jun|june|jul|july|aug|august|sep|sept|september|oct|october|nov|november|dec|december)\b""", RegexOption.IGNORE_CASE)
        private val AMOUNT_ADJACENT_REGEX = Regex("""(?i)(?:[\$€£₹৳¥]|rs\.?|tk\.?|bdt|usd|inr|eur|gbp|টাকা)\s*\d[\d,.]*|\d[\d,.]*\s*(?:[\$€£₹৳¥]|rs\.?|tk\.?|bdt|usd|inr|eur|gbp|টাকা|%|off|only)""")
        private val ID_ADJACENT_REGEX = Regex("""(?i)\b(?:order|ref|reference|trx|txn|txnid|invoice|tracking|ticket|booking|pnr|policy|acct|account|a/c|ending\s+(?:in|with)|card\s+no\.?|id|no\.?|#)\s*[:#\-]?\s*(\d{4,12})""")
    }

    fun detect(
        messageBody: String,
        sender: String = "",
        strictMode: Boolean = false
    ): OtpDetectionResult {
        if (messageBody.isBlank() || messageBody.length < 4) {
            return OtpDetectionResult(isOtp = false)
        }

        // Normalize Bengali digits to ASCII while keeping original layout for proximity checks
        val normalizedBody = normalizeDigits(messageBody)
        val lowerBody = normalizedBody.lowercase(Locale.ROOT)
        val threshold = if (strictMode) STRICT_THRESHOLD else DEFAULT_THRESHOLD

        // Fast path: Standard Android WebOTP format (`@example.com #123456`)
        WEB_OTP_REGEX.find(normalizedBody)?.let { match ->
            val code = match.groupValues[1]
            return OtpDetectionResult(
                isOtp = true,
                code = code,
                confidence = 0.99f,
                matchedLabel = "WebOTP"
            )
        }

        // Fast path: Google-style `G-123456` verification codes
        HASH_CODE_REGEX.find(normalizedBody)?.let { match ->
            if (hasAnyKeyword(lowerBody, STRONG_ENGLISH_KEYWORDS) ||
                hasAnyKeyword(lowerBody, MODERATE_ENGLISH_KEYWORDS) ||
                lowerBody.contains("verification") ||
                lowerBody.contains("google")
            ) {
                return OtpDetectionResult(
                    isOtp = true,
                    code = match.groupValues[1],
                    confidence = 0.96f,
                    matchedLabel = "Verification code"
                )
            }
        }

        // Check global linguistic cues
        val strongEnMatch = STRONG_ENGLISH_KEYWORDS.firstOrNull { containsPhrase(lowerBody, it) }
        val modEnCount = MODERATE_ENGLISH_KEYWORDS.count { containsPhrase(lowerBody, it) }
        val strongBnMatch = BENGALI_STRONG_KEYWORDS.firstOrNull { lowerBody.contains(it) }
        val modBnCount = BENGALI_MODERATE_KEYWORDS.count { lowerBody.contains(it) }
        val hasSecurityAdvisory = SECURITY_ADVISORY_PHRASES.any { lowerBody.contains(it) }

        val hasAnyOtpSignal = strongEnMatch != null || strongBnMatch != null ||
            modEnCount > 0 || modBnCount > 0 || hasSecurityAdvisory

        if (!hasAnyOtpSignal) {
            return OtpDetectionResult(isOtp = false)
        }

        // Collect spans that look like dates, times, currency amounts, or explicit reference IDs
        val amountSpans = AMOUNT_ADJACENT_REGEX.findAll(normalizedBody).map { it.range }.toList()
        val idSpans = ID_ADJACENT_REGEX.findAll(normalizedBody).mapNotNull { it.groups[1]?.range }.toList()
        val dateSpans = DATE_LIKE_REGEX.findAll(normalizedBody).map { it.range }.toList()
        val timeSpans = TIME_LIKE_REGEX.findAll(normalizedBody).map { it.range }.toList()
        val phoneSpans = PHONE_LIKE_REGEX.findAll(normalizedBody)
            .filter { it.value.count(Char::isDigit) >= 9 }
            .map { it.range }
            .toList()

        // Find candidate numeric codes
        val candidates = CODE_CANDIDATE_REGEX.findAll(normalizedBody).toList()
        if (candidates.isEmpty()) {
            return OtpDetectionResult(isOtp = false)
        }

        val senderIsAlphanumeric = sender.isNotBlank() && sender.any { it.isLetter() }
        val senderIsShortCode = sender.isNotBlank() &&
            sender.all { it.isDigit() } &&
            sender.length in 3..7

        var bestCode: String? = null
        var bestScore = 0f

        for (match in candidates) {
            val raw = match.value
            val range = match.range
            val cleanCode = raw.filter { it.isDigit() }
            if (cleanCode.length !in 4..8) continue

            // Skip hyphenated/spaced numbers if they look like phone fragments
            if (raw.any { it == '-' || it == ' ' }) {
                val contextNear = windowAround(lowerBody, range, 28)
                val looksLikeOtp = strongEnMatch != null || strongBnMatch != null ||
                    contextNear.contains("code") || contextNear.contains("otp") ||
                    contextNear.contains("কোড")
                if (!looksLikeOtp) continue
            }

            // Hard exclusions
            if (overlapsAny(range, dateSpans) || overlapsAny(range, timeSpans) || overlapsAny(range, phoneSpans)) {
                continue
            }

            val windowBefore = lowerBody.substring(maxOf(0, range.first - 48), range.first)
            val windowAfter = lowerBody.substring(range.last + 1, min(lowerBody.length, range.last + 40))
            val nearby = "$windowBefore $windowAfter"

            var score = 0f

            // Positive keyword signals
            if (strongEnMatch != null || strongBnMatch != null) {
                score += 0.48f
            } else if (modEnCount >= 2 || modBnCount >= 2) {
                score += 0.34f
            } else if (modEnCount == 1 || modBnCount == 1) {
                score += 0.22f
            }

            if (hasSecurityAdvisory) {
                score += 0.16f
            }

            // Proximity boost: keyword right before or right after candidate
            val immediateBefore = windowBefore.takeLast(28)
            val immediateAfter = windowAfter.take(24)
            if (containsAnyCue(immediateBefore, STRONG_ENGLISH_KEYWORDS + BENGALI_STRONG_KEYWORDS + listOf("code", "otp", "pin", "passcode", "কোড", "পিন"))) {
                score += 0.22f
            } else if (containsAnyCue(immediateAfter, listOf("is your", "is the", "otp", "verification", "code", "কোড", "হলো আপনার", "আপনার ওটিপি"))) {
                score += 0.18f
            }

            // Pattern boost for standard assignment punctuation (`is 123456`, `: 123456`)
            if (Regex("""(?i)(?:is|:|=|use|enter)\s*$""").containsMatchIn(windowBefore.trimEnd())) {
                score += 0.10f
            }

            // Length preference (6 digits is most common OTP, 4/5/7/8 also supported)
            score += when (cleanCode.length) {
                6 -> 0.08f
                4, 5 -> 0.04f
                else -> 0.02f
            }

            // Sender heuristic
            if (senderIsAlphanumeric || senderIsShortCode) {
                score += 0.06f
            }

            // False-positive penalties
            if (overlapsAny(range, amountSpans)) {
                score -= 0.70f
            } else if (CURRENCY_SYMBOL_REGEX.containsMatchIn(immediateBefore.takeLast(8)) ||
                CURRENCY_SYMBOL_REGEX.containsMatchIn(immediateAfter.take(6))
            ) {
                score -= 0.65f
            }

            if (overlapsAny(range, idSpans)) {
                score -= 0.62f
            }

            if (cleanCode.length == 4 && YEAR_RANGE_REGEX.matches(cleanCode)) {
                val nearDateWord = MONTH_WORD_REGEX.containsMatchIn(nearby) ||
                    nearby.contains("year") || nearby.contains("born") ||
                    nearby.contains("copyright") || nearby.contains("©") ||
                    nearby.contains("since") || nearby.contains("on ")
                if (nearDateWord) {
                    score -= 0.55f
                } else if (strongEnMatch == null && strongBnMatch == null) {
                    score -= 0.28f
                }
            }

            // Check if immediate before/after contains amount or transaction wording without strong OTP label nearby
            val strongNearCandidate = containsAnyCue(nearby, STRONG_ENGLISH_KEYWORDS + BENGALI_STRONG_KEYWORDS)
            if (FALSE_POSITIVE_AMOUNT_WORDS.any { containsPhrase(immediateBefore, it) }) {
                score -= if (strongNearCandidate) 0.18f else 0.45f
            }
            if (FALSE_POSITIVE_ID_WORDS.any { containsPhrase(immediateBefore.takeLast(24), it) }) {
                score -= 0.50f
            }
            if (FALSE_POSITIVE_PHONE_WORDS.any { containsPhrase(immediateBefore.takeLast(22), it) }) {
                score -= 0.45f
            }

            // Explicit masking or decimals directly around candidate (`1234.56`)
            if (range.last + 1 < normalizedBody.length && normalizedBody[range.last + 1] == '.' &&
                range.last + 2 < normalizedBody.length && normalizedBody[range.last + 2].isDigit()
            ) {
                score -= 0.60f
            }

            // Repetitive dummy numbers like 0000 in balance sentences
            if (cleanCode.all { it == '0' } && !strongNearCandidate) {
                score -= 0.40f
            }

            // Expiration durations like "valid for 10 minutes" shouldn't beat the code
            if (Regex("""(?i)^\s*(?:min|mins|minute|minutes|sec|secs|second|seconds|hr|hrs|hour|hours|day|days|মিনিট|সেকেন্ড|ঘণ্টা)""").containsMatchIn(windowAfter)) {
                score -= 0.65f
            }

            val clamped = score.coerceIn(0f, 1f)
            if (clamped > bestScore) {
                bestScore = clamped
                bestCode = cleanCode
            }
        }

        val accepted = bestCode != null && bestScore >= threshold
        val matchedLabel = when {
            !accepted -> null
            strongBnMatch != null || modBnCount > 0 -> "OTP"
            strongEnMatch != null -> strongEnMatch.replaceFirstChar { it.titlecase(Locale.ROOT) }
            else -> "Verification code"
        }

        return if (accepted) {
            OtpDetectionResult(
                isOtp = true,
                code = bestCode,
                confidence = bestScore,
                matchedLabel = matchedLabel
            )
        } else {
            OtpDetectionResult(isOtp = false, confidence = bestScore)
        }
    }

    fun normalizeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val mapped = when (ch) {
                in '০'..'৯' -> ('0' + (ch - '০'))
                in '٠'..'٩' -> ('0' + (ch - '٠'))
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    private fun hasAnyKeyword(text: String, keywords: List<String>): Boolean =
        keywords.any { containsPhrase(text, it) }

    private fun containsAnyCue(text: String, cues: List<String>): Boolean =
        cues.any { containsPhrase(text, it) }

    private fun containsPhrase(text: String, phrase: String): Boolean {
        val isAscii = phrase.all { it.code < 128 }
        return if (isAscii) {
            val pattern = Regex("""(?<![a-z0-9])${Regex.escape(phrase)}(?![a-z0-9])""")
            pattern.containsMatchIn(text)
        } else {
            text.contains(phrase)
        }
    }

    private fun overlapsAny(range: IntRange, others: List<IntRange>): Boolean =
        others.any { other -> range.first <= other.last && other.first <= range.last }

    private fun windowAround(text: String, range: IntRange, pad: Int): String =
        text.substring(maxOf(0, range.first - pad), min(text.length, range.last + 1 + pad))
}
