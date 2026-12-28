package com.financetracker.core.split

/**
 * One category allocation inside a transaction.
 */
data class SplitDraft(
    val categoryId: Long?,
    val amountPaise: Long,
)

sealed interface SplitValidationResult {
    data object Valid : SplitValidationResult
    data class Invalid(val reason: String) : SplitValidationResult
}

/**
 * Pure Kotlin validation rules for transaction splits.
 *
 * Rules from `docs/Design.md`:
 * - Every transaction has at least one split, even if unsplit.
 * - Split amounts must add up to the exact transaction amount in integer paise.
 */
object SplitValidator {
    fun validate(
        transactionAmountPaise: Long,
        splits: List<SplitDraft>,
    ): SplitValidationResult {
        if (splits.isEmpty()) {
            return SplitValidationResult.Invalid("A transaction must have at least one split.")
        }
        if (splits.any { it.amountPaise <= 0L }) {
            return SplitValidationResult.Invalid("Every split amount must be greater than ₹0.00.")
        }

        val sum = splits.fold(0L) { acc, part ->
            if (acc > Long.MAX_VALUE - part.amountPaise) {
                return SplitValidationResult.Invalid("Split total overflows supported range.")
            }
            acc + part.amountPaise
        }

        if (sum != transactionAmountPaise) {
            return SplitValidationResult.Invalid(
                "Splits must add up to the exact transaction amount."
            )
        }

        return SplitValidationResult.Valid
    }

    /**
     * Parses a user-entered rupee string (e.g. `"250.5"`, `"1,000.00"`) into integer paise.
     * Never uses floating-point math.
     */
    fun parseRupeesToPaise(input: String): Long? {
        val cleaned = input.trim().replace(",", "").removePrefix("₹").trim()
        if (cleaned.isEmpty()) return null
        val match = AMOUNT_REGEX.matchEntire(cleaned) ?: return null
        val rupees = match.groupValues[1].toLongOrNull() ?: return null
        val frac = match.groupValues[2]
        val paise = when (frac.length) {
            0 -> 0L
            1 -> frac.toLong() * 10L
            2 -> frac.toLong()
            else -> return null
        }
        if (rupees > (Long.MAX_VALUE - paise) / 100L) return null
        return rupees * 100L + paise
    }

    private val AMOUNT_REGEX = Regex("""^(\d+)(?:\.(\d{1,2}))?$""")
}
