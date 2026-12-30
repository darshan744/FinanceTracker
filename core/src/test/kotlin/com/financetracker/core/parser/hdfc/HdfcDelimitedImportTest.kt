package com.financetracker.core.parser.hdfc

import com.financetracker.core.model.Direction
import com.financetracker.core.model.PaymentChannel
import com.financetracker.core.model.StatementParseResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

/**
 * Unit tests for delimited files in [HdfcStatementParser] using only made-up sample statements.
 *
 * Notice backtick test names — Kotlin lets you write readable sentences
 * as test function names (supported cleanly by JUnit 5).
 */
class HdfcDelimitedImportTest {

    private val parser = HdfcStatementParser()

    private fun HdfcStatementParser.parse(text: String) = parse(text.toByteArray(Charsets.UTF_8))
    private fun HdfcStatementParser.canParse(text: String) = canParse(text.toByteArray(Charsets.UTF_8))

    private fun readFixture(name: String): String {
        val stream = checkNotNull(javaClass.getResourceAsStream("/$name")) {
            "Missing test fixture resource: /$name"
        }
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    @Test
    fun `canParse recognizes comma and tab HDFC exports`() {
        assertTrue(parser.canParse(readFixture("hdfc_sample_comma.txt")))
        assertTrue(parser.canParse(readFixture("hdfc_sample_tab.txt")))
    }

    @Test
    fun `canParse rejects unrelated files`() {
        assertFalse(parser.canParse(""))
        assertFalse(parser.canParse("Name,Age,City\nAlice,30,Bengaluru\n"))
        assertFalse(parser.canParse("Random note without any bank headers"))
    }

    @Test
    fun `parses comma sample with reconciled balances`() {
        val content = readFixture("hdfc_sample_comma.txt")
        val result = parser.parse(content)

        val success = assertInstanceOf(StatementParseResult.Success::class.java, result)
        val statement = success.statement

        assertEquals("HDFC Bank", statement.bankName)
        assertEquals("Delimited Text", statement.formatName)
        assertEquals(9, statement.transactions.size)
        assertEquals(5_000_000L, statement.openingBalancePaise) // ₹50,000.00
        assertEquals(7_481_450L, statement.closingBalancePaise) // ₹74,814.50

        val salary = statement.transactions.first()
        assertEquals(LocalDate.of(2026, 12, 1), salary.date)
        assertEquals(Direction.CREDIT, salary.direction)
        assertEquals(5_000_000L, salary.amountPaise)
        assertEquals("NEFT2612010001", salary.referenceNumber)
        assertEquals(10_000_000L, salary.closingBalancePaise)
        assertEquals(PaymentChannel.OTHER, salary.channel)
    }

    @Test
    fun `preserves identical same-day chai payments`() {
        val success = assertInstanceOf(
            StatementParseResult.Success::class.java,
            parser.parse(readFixture("hdfc_sample_comma.txt")),
        )

        val chaiPayments = success.statement.transactions.filter {
            it.date == LocalDate.of(2026, 12, 2) &&
                it.direction == Direction.DEBIT &&
                it.amountPaise == 2_000L // ₹20.00
        }

        assertEquals(2, chaiPayments.size)
        assertEquals("0000633600000001", chaiPayments[0].referenceNumber)
        assertEquals("0000633600000002", chaiPayments[1].referenceNumber)
        assertEquals(9_998_000L, chaiPayments[0].closingBalancePaise)
        assertEquals(9_996_000L, chaiPayments[1].closingBalancePaise)
    }

    @Test
    fun `reconstructs unquoted commas inside narration`() {
        val success = assertInstanceOf(
            StatementParseResult.Success::class.java,
            parser.parse(readFixture("hdfc_sample_comma.txt")),
        )

        val teaSnacks = success.statement.transactions[3]
        assertEquals(
            "UPI-TEA, SNACKS CORNER-teasnacks@okicici-ICIC0000222-633700000003",
            teaSnacks.narration,
        )
        assertEquals(14_550L, teaSnacks.amountPaise) // ₹145.50
        assertEquals(9_981_450L, teaSnacks.closingBalancePaise)
    }

    @Test
    fun `appends wrapped continuation line to previous narration`() {
        val success = assertInstanceOf(
            StatementParseResult.Success::class.java,
            parser.parse(readFixture("hdfc_sample_comma.txt")),
        )

        val rohan = success.statement.transactions[7]
        assertEquals(
            "UPI-FRIEND ROHAN-rohan@oksbi-SBIN0000444-634100000007 DINNER SPLIT",
            rohan.narration,
        )
        assertEquals(50_000L, rohan.amountPaise)
        assertEquals(8_331_450L, rohan.closingBalancePaise)
    }

    @Test
    fun `classifies UPI, UPI AutoPay, ACH auto-debit, and other channels`() {
        val success = assertInstanceOf(
            StatementParseResult.Success::class.java,
            parser.parse(readFixture("hdfc_sample_comma.txt")),
        )

        val txns = success.statement.transactions
        assertEquals(PaymentChannel.OTHER, txns[0].channel)        // NEFT salary
        assertEquals(PaymentChannel.UPI, txns[1].channel)          // Chai UPI
        assertEquals(PaymentChannel.UPI_AUTOPAY, txns[5].channel)  // Home loan UPI AutoPay
        assertEquals(PaymentChannel.UPI, txns[6].channel)          // Refund UPI credit
        assertEquals(PaymentChannel.AUTO_DEBIT, txns[8].channel)   // ACH loan EMI
    }

    @Test
    fun `parses alternate tab-delimited layout`() {
        val result = parser.parse(readFixture("hdfc_sample_tab.txt"))

        val success = assertInstanceOf(StatementParseResult.Success::class.java, result)
        val statement = success.statement

        assertEquals(3, statement.transactions.size)
        assertEquals(2_000_000L, statement.openingBalancePaise) // ₹20,000.00
        assertEquals(1_617_950L, statement.closingBalancePaise) // ₹16,179.50

        assertEquals("", statement.transactions[0].referenceNumber) // "-" normalized to ""
        assertEquals(PaymentChannel.UPI, statement.transactions[0].channel)
        assertEquals(PaymentChannel.UPI_AUTOPAY, statement.transactions[1].channel)
        assertEquals(Direction.CREDIT, statement.transactions[2].direction)
    }

    @Test
    fun `handles UTF-8 BOM at start of statement`() {
        val withBom = "\uFEFF" + readFixture("hdfc_sample_tab.txt")
        val success = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(withBom))
        assertEquals(3, success.statement.transactions.size)
    }

    @Test
    fun `parses Indian and international comma-grouped amounts into exact paise`() {
        assertEquals(10_000_050L, HdfcRowParser.parseAmountToPaise("1,00,000.50", allowNegative = false))
        assertEquals(10_000_050L, HdfcRowParser.parseAmountToPaise("100,000.50", allowNegative = false))
        assertEquals(10_050L, HdfcRowParser.parseAmountToPaise("100.5", allowNegative = false))
        assertEquals(10_000L, HdfcRowParser.parseAmountToPaise("100", allowNegative = false))
        assertEquals(-50_025L, HdfcRowParser.parseAmountToPaise("-500.25", allowNegative = true))
        assertNull(HdfcRowParser.parseAmountToPaise("-500.25", allowNegative = false))
        assertNull(HdfcRowParser.parseAmountToPaise("12.345", allowNegative = false))
        assertNull(HdfcRowParser.parseAmountToPaise("abc", allowNegative = false))
    }

    @Test
    fun `rejects statement when closing balance does not reconcile`() {
        val result = parser.parse(readFixture("hdfc_sample_bad_balance.txt"))

        val failure = assertInstanceOf(StatementParseResult.BalanceMismatchFailure::class.java, result)
        assertEquals(2, failure.parsedRowCount)
        assertEquals(1, failure.mismatches.size)

        val mismatch = failure.mismatches.single()
        assertEquals(3, mismatch.lineNumber)
        assertEquals(LocalDate.of(2026, 12, 2), mismatch.transactionDate)
        assertEquals(85_000L, mismatch.expectedClosingPaise) // ₹850.00
        assertEquals(84_000L, mismatch.actualClosingPaise)   // ₹840.00
    }

    @Test
    fun `reports exact line number for balance mismatch after repeated headers and wrapped lines`() {
        val sample = """
            Date,Narration,Value Dat,Debit Amount,Credit Amount,Chq/Ref Number,Closing Balance
            01/12/26,UPI-CAFE-cafe@okaxis-9001,01/12/26,100.00,,REF1,900.00
            EXTRA DETAIL LINE
            Date,Narration,Value Dat,Debit Amount,Credit Amount,Chq/Ref Number,Closing Balance
            02/12/26,UPI-SHOP-shop@okaxis-9002,02/12/26,50.00,,REF2,800.00
        """.trimIndent()

        val failure = assertInstanceOf(
            StatementParseResult.BalanceMismatchFailure::class.java,
            parser.parse(sample),
        )
        assertEquals(5, failure.mismatches.single().lineNumber)
        assertEquals(85_000L, failure.mismatches.single().expectedClosingPaise)
        assertEquals(80_000L, failure.mismatches.single().actualClosingPaise)
    }

    @Test
    fun `rejects empty input`() {
        val failure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse("   "))
        assertTrue(failure.issues.isEmpty())
    }

    @Test
    fun `rejects row with invalid calendar date`() {
        val sample = """
            Date,Narration,Value Dat,Debit Amount,Credit Amount,Chq/Ref Number,Closing Balance
            31/02/26,UPI-TEST-test@okaxis-1,31/02/26,10.00,,REF1,990.00
        """.trimIndent()

        val failure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(sample))
        assertEquals(1, failure.issues.size)
        assertEquals(2, failure.issues.single().lineNumber)
        assertTrue(failure.issues.single().reason.contains("date", ignoreCase = true))
    }

    @Test
    fun `rejects row with both debit and credit populated`() {
        val sample = """
            Date,Narration,Value Dat,Debit Amount,Credit Amount,Chq/Ref Number,Closing Balance
            01/12/26,UPI-TEST-test@okaxis-1,01/12/26,10.00,5.00,REF1,995.00
        """.trimIndent()

        val failure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(sample))
        assertEquals(2, failure.issues.single().lineNumber)
        assertTrue(failure.issues.single().reason.contains("Both debit and credit", ignoreCase = true))
    }

    @Test
    fun `rejects row with negative debit amount`() {
        val sample = """
            Date,Narration,Value Dat,Debit Amount,Credit Amount,Chq/Ref Number,Closing Balance
            01/12/26,UPI-TEST-test@okaxis-1,01/12/26,-10.00,,REF1,990.00
        """.trimIndent()

        val failure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(sample))
        assertEquals(2, failure.issues.single().lineNumber)
        assertTrue(failure.issues.single().reason.contains("debit", ignoreCase = true))
    }

    @Test
    fun `rejects row with unclosed quote`() {
        val sample = """
            Date,Narration,Value Dat,Debit Amount,Credit Amount,Chq/Ref Number,Closing Balance
            01/12/26,"UPI-BROKEN,01/12/26,10.00,,REF1,990.00
        """.trimIndent()

        val failure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(sample))
        assertTrue(failure.reason.contains("quote", ignoreCase = true))
    }

    @Test
    fun `rejects row with malformed amount`() {
        val sample = """
            Date,Narration,Value Dat,Debit Amount,Credit Amount,Chq/Ref Number,Closing Balance
            01/12/26,UPI-TEST-test@okaxis-1,01/12/26,TEN,,REF1,990.00
        """.trimIndent()

        val failure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(sample))
        assertEquals(2, failure.issues.single().lineNumber)
    }

    @Test
    fun `rejects header-only statement with zero transactions`() {
        val sample = "Date,Narration,Value Dat,Debit Amount,Credit Amount,Chq/Ref Number,Closing Balance\n"
        val failure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(sample))
        assertTrue(failure.reason.contains("no transactions", ignoreCase = true))
    }

    @Test
    fun `rejects non-HDFC content`() {
        val failure = assertInstanceOf(
            StatementParseResult.ParseFailure::class.java,
            parser.parse("Account,Amount,Note\nSavings,500,Lunch\n"),
        )
        assertTrue(failure.reason.contains("header", ignoreCase = true))
    }
}
