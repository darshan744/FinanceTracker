package com.financetracker.core.split

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SplitValidatorTest {

    @Test
    fun `accepts splits whose integer paise sum exactly matches transaction`() {
        val result = SplitValidator.validate(
            transactionAmountPaise = 50_000L,
            splits = listOf(
                SplitDraft(categoryId = 1L, amountPaise = 30_000L),
                SplitDraft(categoryId = 2L, amountPaise = 20_000L),
            ),
        )
        assertEquals(SplitValidationResult.Valid, result)
    }

    @Test
    fun `rejects empty splits, zero amounts, and mismatched totals`() {
        assertInstanceOf(
            SplitValidationResult.Invalid::class.java,
            SplitValidator.validate(10_000L, emptyList()),
        )
        assertInstanceOf(
            SplitValidationResult.Invalid::class.java,
            SplitValidator.validate(
                10_000L,
                listOf(SplitDraft(1L, 10_000L), SplitDraft(2L, 0L)),
            ),
        )
        assertInstanceOf(
            SplitValidationResult.Invalid::class.java,
            SplitValidator.validate(
                10_000L,
                listOf(SplitDraft(1L, 6_000L), SplitDraft(2L, 3_999L)),
            ),
        )
    }

    @Test
    fun `parses user-entered rupee amounts into paise`() {
        assertEquals(25_050L, SplitValidator.parseRupeesToPaise("250.5"))
        assertEquals(100_000L, SplitValidator.parseRupeesToPaise("₹1,000.00"))
        assertEquals(500L, SplitValidator.parseRupeesToPaise("5"))
        assertNull(SplitValidator.parseRupeesToPaise("-10"))
        assertNull(SplitValidator.parseRupeesToPaise("10.123"))
        assertNull(SplitValidator.parseRupeesToPaise("abc"))
    }
}
