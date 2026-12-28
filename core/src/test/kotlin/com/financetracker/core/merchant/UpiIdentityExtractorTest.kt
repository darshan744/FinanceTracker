package com.financetracker.core.merchant

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class UpiIdentityExtractorTest {

    @Test
    fun `extracts VPA and cleaned name from standard UPI narration`() {
        val identity = UpiIdentityExtractor.extract(
            "UPI-CHAI STALL-chaistall@okaxis-UTIB0000111-633600000001"
        )
        assertEquals("chaistall@okaxis", identity.vpa)
        assertEquals("CHAI STALL", identity.cleanedName)
        assertEquals("vpa:chaistall@okaxis", identity.reviewGroupKey())
    }

    @Test
    fun `preserves comma inside cleaned name and strips autopay prefix`() {
        val tea = UpiIdentityExtractor.extract(
            "UPI-TEA, SNACKS CORNER-teasnacks@okicici-ICIC0000222-633700000003"
        )
        assertEquals("teasnacks@okicici", tea.vpa)
        assertEquals("TEA, SNACKS CORNER", tea.cleanedName)

        val loan = UpiIdentityExtractor.extract(
            "UPI-AUTOPAY-HOME LOAN EMI-homeloan@okhdfcbank-HDFC0000333-633900000005"
        )
        assertEquals("homeloan@okhdfcbank", loan.vpa)
        assertEquals("HOME LOAN EMI", loan.cleanedName)
    }

    @Test
    fun `never uses payment aggregator alone as merchant name`() {
        val onlyAgg = UpiIdentityExtractor.extract(
            "UPI-PAYTM-9876543210@paytm-PYTM0123456-987654"
        )
        assertEquals("9876543210@paytm", onlyAgg.vpa)
        assertNull(onlyAgg.cleanedName)
        assertEquals("vpa:9876543210@paytm", onlyAgg.reviewGroupKey())

        val withMerchant = UpiIdentityExtractor.extract(
            "UPI-RAZORPAY-SWIGGY-swiggy@icici-ICIC0000111-123456"
        )
        assertEquals("swiggy@icici", withMerchant.vpa)
        assertEquals("SWIGGY", withMerchant.cleanedName)
    }

    @Test
    fun `extracts cleaned name from ACH loan auto-debit and NEFT salary`() {
        val ach = UpiIdentityExtractor.extract("ACH D- DEMO FINANCE CORP-LN000987654")
        assertNull(ach.vpa)
        assertEquals("DEMO FINANCE CORP", ach.cleanedName)
        assertEquals("name:DEMO FINANCE CORP", ach.reviewGroupKey())

        val neft = UpiIdentityExtractor.extract(
            "NEFT CR-HDFC0009999-ACME TECHNOLOGIES SALARY NOV 2026"
        )
        assertNull(neft.vpa)
        assertEquals("ACME TECHNOLOGIES SALARY NOV 2026", neft.cleanedName)
    }
}
