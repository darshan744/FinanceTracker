package com.financetracker.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CoreUtilsTest {

    @Test
    fun `sha256 computes expected digest for known input`() {
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            Sha256.hex("hello"),
        )
    }

    @Test
    fun `formatInrPaise formats Indian digit groupings without floating point`() {
        assertEquals("₹0.00", MoneyFormat.formatInrPaise(0L))
        assertEquals("₹0.05", MoneyFormat.formatInrPaise(5L))
        assertEquals("₹20.00", MoneyFormat.formatInrPaise(2_000L))
        assertEquals("₹999.99", MoneyFormat.formatInrPaise(99_999L))
        assertEquals("₹1,250.50", MoneyFormat.formatInrPaise(125_050L))
        assertEquals("₹1,00,000.00", MoneyFormat.formatInrPaise(10_000_000L))
        assertEquals("₹12,34,567.89", MoneyFormat.formatInrPaise(123_456_789L))
        assertEquals("-₹500.25", MoneyFormat.formatInrPaise(-50_025L))
    }
}
