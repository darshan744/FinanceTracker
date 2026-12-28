package com.financetracker.core.merchant

/**
 * Identity extracted from a raw bank narration.
 *
 * Per `docs/Design.md`, [vpa] (the exact UPI ID) is preferred over [cleanedName]
 * because display names get truncated and two shops can share one.
 */
data class ExtractedIdentity(
    val vpa: String?,
    val cleanedName: String?,
) {
    /** Stable grouping key for the Review queue. */
    fun reviewGroupKey(): String = when {
        !vpa.isNullOrBlank() -> "vpa:${vpa.lowercase()}"
        !cleanedName.isNullOrBlank() -> "name:${cleanedName.uppercase()}"
        else -> "unknown"
    }

    /** Human-friendly label shown as the title of a Review group card. */
    fun displayLabel(): String = when {
        !cleanedName.isNullOrBlank() -> cleanedName
        !vpa.isNullOrBlank() -> vpa
        else -> "Unknown Counterparty"
    }
}

/**
 * Extracts UPI VPA and cleaned counterparty name from HDFC statement narrations.
 *
 * Never treats bank handles (`@okaxis`) or payment aggregators (`RAZORPAY`, `PAYU`)
 * alone as a merchant identity.
 */
object UpiIdentityExtractor {

    fun extract(narration: String): ExtractedIdentity {
        val trimmed = narration.trim()
        if (trimmed.isEmpty()) return ExtractedIdentity(vpa = null, cleanedName = null)

        val vpa = extractVpa(trimmed)
        val cleanedName = extractCleanedName(trimmed, vpa)

        return ExtractedIdentity(
            vpa = vpa,
            cleanedName = cleanedName?.takeIf { it.isNotBlank() },
        )
    }

    fun normalizeVpa(raw: String): String = raw.trim().lowercase()

    fun normalizeName(raw: String): String = raw
        .trim()
        .replace(MULTI_SPACE_REGEX, " ")
        .uppercase()

    private fun extractVpa(narration: String): String? {
        val match = VPA_REGEX.find(narration) ?: return null
        val candidate = match.groupValues[1].lowercase()
        val atIndex = candidate.indexOf('@')
        if (atIndex <= 0 || atIndex == candidate.lastIndex) return null
        // Ignore obvious email-like domains ending in common web TLDs only? No — keep valid VPAs;
        // bank handles never contain spaces and always have a non-empty local part before '@'.
        return candidate
    }

    private fun extractCleanedName(narration: String, vpa: String?): String? {
        val upper = narration.uppercase()
        val segments = upper
            .split(SEGMENT_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val candidates = segments.filter { segment ->
            when {
                segment in IGNORED_PREFIX_SEGMENTS -> false
                segment in AGGREGATOR_ONLY_NAMES -> false
                vpa != null && segment.equals(vpa, ignoreCase = true) -> false
                vpa != null && segment.contains('@') -> false
                IFSC_REGEX.matches(segment) -> false
                PURE_DIGITS_REGEX.matches(segment) -> false
                LOAN_ACCOUNT_REGEX.matches(segment) -> false
                segment.length < 2 -> false
                else -> true
            }
        }

        val best = candidates.firstOrNull() ?: return null
        val cleaned = best
            .replace(TRAILING_NOISE_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

        if (cleaned.isEmpty() || cleaned in AGGREGATOR_ONLY_NAMES) return null
        return cleaned
    }

    // Matches VPAs like `chaistall@okaxis`, `supermart@paytm`, `9876543210@ybl`
    // Handles HDFC `-` and `/` delimiters on both sides without swallowing the IFSC suffix.
    private val VPA_REGEX = Regex("""(?<![A-Za-z0-9._])([A-Za-z0-9._]+@[A-Za-z][A-Za-z0-9]{1,})(?![A-Za-z0-9])""")
    private val SEGMENT_SPLIT_REGEX = Regex("""[-/]+""")
    private val IFSC_REGEX = Regex("""^[A-Z]{4}0[A-Z0-9]{6}$""")
    private val PURE_DIGITS_REGEX = Regex("""^\d+$""")
    private val LOAN_ACCOUNT_REGEX = Regex("""^LN\d{4,}$""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val TRAILING_NOISE_REGEX = Regex("""[\s.,;:]+$""")

    private val IGNORED_PREFIX_SEGMENTS = setOf(
        "UPI",
        "AUTOPAY",
        "AUTO PAY",
        "MANDATE",
        "EMANDATE",
        "E",
        "REV",
        "REVERSAL",
        "NEFT",
        "NEFT CR",
        "NEFT DR",
        "IMPS",
        "RTGS",
        "ACH",
        "ACH D",
        "ACH CR",
        "NACH",
        "ECS",
        "SI",
        "CR",
        "DR",
    )

    private val AGGREGATOR_ONLY_NAMES = setOf(
        "RAZORPAY",
        "RAZORPAYSOFTWARE",
        "PAYU",
        "PAYTM",
        "PHONEPE",
        "GPAY",
        "GOOGLEPAY",
        "CASHFREE",
        "BILLDESK",
        "CCAVENUE",
        "ONE97",
    )
}
