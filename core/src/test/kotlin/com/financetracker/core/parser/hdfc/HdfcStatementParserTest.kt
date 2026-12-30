package com.financetracker.core.parser.hdfc

import com.financetracker.core.dedupe.DedupeEngine
import com.financetracker.core.dedupe.ExistingTransactionKey
import com.financetracker.core.merchant.UpiIdentityExtractor
import com.financetracker.core.model.StatementParseResult
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream

/**
 * End-to-end tests for [HdfcStatementParser] across delimited text, `.xls`, and `.xlsx`,
 * including cross-format parity and downstream deduplication.
 */
class HdfcStatementParserTest {

    private val parser = HdfcStatementParser()

    private fun readFixtureBytes(name: String): ByteArray {
        val stream = checkNotNull(javaClass.getResourceAsStream("/$name")) {
            "Missing test fixture resource: /$name"
        }
        return stream.use { it.readBytes() }
    }

    @Test
    fun `dispatches delimited comma and tab text files properly`() {
        val commaBytes = readFixtureBytes("hdfc_sample_comma.txt")
        val tabBytes = readFixtureBytes("hdfc_sample_tab.txt")

        assertTrue(parser.canParse(commaBytes))
        assertTrue(parser.canParse(tabBytes))

        val comma = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(commaBytes))
        assertEquals("Delimited Text", comma.statement.formatName)
        assertEquals(9, comma.statement.transactions.size)

        val tab = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(tabBytes))
        assertEquals("Delimited Text", tab.statement.formatName)
        assertEquals(3, tab.statement.transactions.size)
    }

    @Test
    fun `produces identical transactions across txt, xls, and xlsx and deduplicates seamlessly`() {
        val txtBytes = readFixtureBytes("hdfc_sample_comma.txt")
        val txtSuccess = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(txtBytes))
        val expected = txtSuccess.statement

        val xlsBytes = buildWorkbookFromTransactions("xls", expected.transactions)
        val xlsxBytes = buildWorkbookFromTransactions("xlsx", expected.transactions)

        val xlsSuccess = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(xlsBytes))
        val xlsxSuccess = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(xlsxBytes))

        assertEquals("Excel (.xls)", xlsSuccess.statement.formatName)
        assertEquals("Excel (.xlsx)", xlsxSuccess.statement.formatName)

        // Exact cross-format parity across all parsed fields
        assertEquals(expected.openingBalancePaise, xlsSuccess.statement.openingBalancePaise)
        assertEquals(expected.closingBalancePaise, xlsSuccess.statement.closingBalancePaise)
        assertEquals(expected.transactions, xlsSuccess.statement.transactions)

        assertEquals(expected.openingBalancePaise, xlsxSuccess.statement.openingBalancePaise)
        assertEquals(expected.closingBalancePaise, xlsxSuccess.statement.closingBalancePaise)
        assertEquals(expected.transactions, xlsxSuccess.statement.transactions)

        // Verify downstream DedupeEngine recognizes every row from .xlsx as an exact duplicate of .xls
        val existingKeys = xlsSuccess.statement.transactions.mapIndexed { idx, txn ->
            ExistingTransactionKey(
                id = idx + 1L,
                accountId = 1L,
                date = txn.date,
                amountPaise = txn.amountPaise,
                direction = txn.direction,
                referenceNumber = txn.referenceNumber,
                closingBalancePaise = txn.closingBalancePaise,
            )
        }
        val plan = DedupeEngine().planImport(
            accountId = 1L,
            incoming = xlsxSuccess.statement.transactions,
            existing = existingKeys,
        )
        assertEquals(0, plan.newTransactions.size)
        assertEquals(expected.transactions.size, plan.exactDuplicates.size)
        assertEquals(0, plan.ambiguousMatches.size)

        // Verify UPI identity extraction still works cleanly on Excel-parsed narrations
        val chaiIdentity = UpiIdentityExtractor.extract(xlsxSuccess.statement.transactions[1].narration)
        assertEquals("chaistall@okaxis", chaiIdentity.vpa)
    }

    @Test
    fun `rejects empty, PDF, corrupted Excel, and non-HDFC payloads cleanly`() {
        assertFalse(parser.canParse(ByteArray(0)))
        assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(ByteArray(0)))

        val pdfBytes = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n".toByteArray(Charsets.UTF_8)
        assertFalse(parser.canParse(pdfBytes))
        assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(pdfBytes))

        val corruptXlsx = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x00, 0x00, 0x00)
        assertFalse(parser.canParse(corruptXlsx))
        val corruptXlsxFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(corruptXlsx))
        assertTrue(corruptXlsxFailure.reason.contains(".xlsx", ignoreCase = true), corruptXlsxFailure.reason)

        val corruptXls = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte(),
            0x01, 0x02,
        )
        assertFalse(parser.canParse(corruptXls))
        val corruptXlsFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(corruptXls))
        assertTrue(corruptXlsFailure.reason.contains(".xls", ignoreCase = true), corruptXlsFailure.reason)
    }

    private fun buildWorkbookFromTransactions(
        format: String,
        transactions: List<com.financetracker.core.model.ParsedTransaction>,
    ): ByteArray {
        val wb: Workbook = if (format == "xlsx") XSSFWorkbook() else HSSFWorkbook()
        val fmt = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")
        return wb.use {
            val s = it.createSheet("Statement")
            val header = s.createRow(0)
            listOf("Date", "Narration", "Value Dat", "Debit Amount", "Credit Amount", "Chq/Ref Number", "Closing Balance")
                .forEachIndexed { idx, label -> header.createCell(idx).setCellValue(label) }

            transactions.forEachIndexed { idx, txn ->
                val row = s.createRow(idx + 1)
                row.createCell(0).setCellValue(txn.date.format(fmt))
                row.createCell(1).setCellValue(txn.narration)
                row.createCell(2).setCellValue(txn.valueDate.format(fmt))
                when (txn.direction) {
                    com.financetracker.core.model.Direction.DEBIT -> row.createCell(3).setCellValue(txn.amountPaise / 100.0)
                    com.financetracker.core.model.Direction.CREDIT -> row.createCell(4).setCellValue(txn.amountPaise / 100.0)
                }
                row.createCell(5).setCellValue(txn.referenceNumber)
                row.createCell(6).setCellValue(txn.closingBalancePaise / 100.0)
            }
            ByteArrayOutputStream().also { out -> it.write(out) }.toByteArray()
        }
    }
}
