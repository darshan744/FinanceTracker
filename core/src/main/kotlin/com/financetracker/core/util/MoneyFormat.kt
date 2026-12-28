package com.financetracker.core.util

/**
 * Formats integer paise into Indian-grouped rupee display strings (e.g. `10000050L` -> `"₹1,00,000.50"`).
 *
 * Uses pure integer math — never floating point.
 */
object MoneyFormat {
    fun formatInrPaise(paise: Long): String {
        val isNegative = paise < 0L
        val absPaise = if (isNegative) -paise else paise
        val rupees = absPaise / 100L
        val fraction = absPaise % 100L

        val formattedRupees = groupIndianDigits(rupees.toString())
        val fractionText = fraction.toString().padStart(2, '0')
        val sign = if (isNegative) "-" else ""
        return "${sign}₹$formattedRupees.$fractionText"
    }

    private fun groupIndianDigits(digits: String): String {
        if (digits.length <= 3) return digits
        val lastThree = digits.takeLast(3)
        val prefix = digits.dropLast(3)
        val groupedPrefix = prefix
            .reversed()
            .chunked(2)
            .joinToString(",")
            .reversed()
        return "$groupedPrefix,$lastThree"
    }
}
