package com.financetracker.core.parser.hdfc

import com.financetracker.core.model.Direction
import com.financetracker.core.model.PaymentChannel
import com.financetracker.core.model.StatementParseResult
import org.apache.poi.hssf.record.crypto.Biff8EncryptionKey
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.poifs.crypt.EncryptionInfo
import org.apache.poi.poifs.crypt.EncryptionMode
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.time.LocalDate

class HdfcExcelParserTest {

    private val parser = HdfcExcelParser()

    @ParameterizedTest
    @ValueSource(strings = ["xlsx", "xls"])
    fun `parses realistic HDFC statement with metadata, dividers, formulas, dates, and wrapped narration`(format: String) {
        val bytes = buildFullHdfcWorkbook(format, useAlternateLayout = false)
        assertTrue(parser.canParse(bytes))

        val success = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(bytes))
        val statement = success.statement

        assertEquals("HDFC Bank", statement.bankName)
        assertEquals(if (format == "xlsx") "Excel (.xlsx)" else "Excel (.xls)", statement.formatName)
        assertEquals(9, statement.transactions.size)
        assertEquals(5_000_000L, statement.openingBalancePaise) // ₹50,000.00
        assertEquals(7_481_450L, statement.closingBalancePaise) // ₹74,814.50

        val salary = statement.transactions[0]
        assertEquals(LocalDate.of(2026, 12, 1), salary.date)
        assertEquals(Direction.CREDIT, salary.direction)
        assertEquals(5_000_000L, salary.amountPaise)
        assertEquals("NEFT2612010001", salary.referenceNumber)
        assertEquals(10_000_000L, salary.closingBalancePaise)
        assertEquals(PaymentChannel.OTHER, salary.channel)

        // Identical same-day chai payments are preserved distinctly
        val chaiPayments = statement.transactions.filter {
            it.date == LocalDate.of(2026, 12, 2) && it.amountPaise == 2_000L
        }
        assertEquals(2, chaiPayments.size)
        assertEquals("0000633600000001", chaiPayments[0].referenceNumber)
        assertEquals("0000633600000002", chaiPayments[1].referenceNumber)

        // Numeric date & amount + hyphen/comma narration preserved accurately
        val teaSnacks = statement.transactions[3]
        assertEquals(LocalDate.of(2026, 12, 3), teaSnacks.date)
        assertEquals("UPI-TEA, SNACKS CORNER-teasnacks@okicici-ICIC0000222-633700000003", teaSnacks.narration)
        assertEquals(14_550L, teaSnacks.amountPaise)
        assertEquals(9_981_450L, teaSnacks.closingBalancePaise)

        // Wrapped continuation line appended to previous narration
        val rohan = statement.transactions[7]
        assertEquals(
            "UPI-FRIEND ROHAN-rohan@oksbi-SBIN0000444-634100000007 DINNER SPLIT",
            rohan.narration,
        )
        assertEquals(50_000L, rohan.amountPaise)
        assertEquals(8_331_450L, rohan.closingBalancePaise)

        // Channel classification matches delimited parser
        assertEquals(PaymentChannel.UPI, statement.transactions[1].channel)
        assertEquals(PaymentChannel.UPI_AUTOPAY, statement.transactions[5].channel)
        assertEquals(PaymentChannel.UPI, statement.transactions[6].channel)
        assertEquals(PaymentChannel.AUTO_DEBIT, statement.transactions[8].channel)
    }

    @ParameterizedTest
    @ValueSource(strings = ["xlsx", "xls"])
    fun `parses alternate HDFC column layout with leading offset and hyphen references`(format: String) {
        val bytes = buildFullHdfcWorkbook(format, useAlternateLayout = true, columnOffset = 1)
        val success = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(bytes))
        val txns = success.statement.transactions

        assertEquals(3, txns.size)
        assertEquals(2_000_000L, success.statement.openingBalancePaise)
        assertEquals(1_617_950L, success.statement.closingBalancePaise)
        assertEquals("", txns[0].referenceNumber) // "-" normalized to ""
        assertEquals(PaymentChannel.UPI, txns[0].channel)
        assertEquals(PaymentChannel.UPI_AUTOPAY, txns[1].channel)
        assertEquals(Direction.CREDIT, txns[2].direction)
    }

    @ParameterizedTest
    @ValueSource(strings = ["xlsx", "xls"])
    fun `finds HDFC statement table on second worksheet in multi-sheet workbook`(format: String) {
        val bytes = createWorkbook(format) { wb ->
            val cover = wb.createSheet("Summary")
            cover.createRow(0).createCell(0).setCellValue("Account Summary Cover Sheet")
            cover.createRow(1).createCell(0).setCellValue("Not a transaction table")

            val data = wb.createSheet("Transactions")
            writeHeader(data, 0)
            writeRow(data, 1, "01/12/26", "UPI-CHAI-chai@okaxis-1", "01/12/26", 20.0, null, "REF1", 980.0)
            writeRow(data, 2, "02/12/26", "UPI-COFFEE-coffee@okaxis-2", "02/12/26", 80.0, null, "REF2", 900.0)
        }

        assertTrue(parser.canParse(bytes))
        val success = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(bytes))
        assertEquals(2, success.statement.transactions.size)
        assertEquals(100_000L, success.statement.openingBalancePaise)
        assertEquals(90_000L, success.statement.closingBalancePaise)
    }

    @ParameterizedTest
    @ValueSource(strings = ["xlsx", "xls"])
    fun `reports exact 1-based Excel row number on balance mismatch`(format: String) {
        val bytes = createWorkbook(format) { wb ->
            val sheet = wb.createSheet("Stmt")
            sheet.createRow(0).createCell(0).setCellValue("HDFC BANK LTD.")
            sheet.createRow(1).createCell(0).setCellValue("Account No : 00001234")
            // Row 3 (index 2): Header
            writeHeader(sheet, 2)
            // Row 4 (index 3): Divider
            sheet.createRow(3).createCell(0).setCellValue("********")
            // Row 5 (index 4): Txn 1
            writeRow(sheet, 4, "01/12/26", "UPI-CAFE-cafe@okaxis-1", "01/12/26", 100.0, null, "REF1", 900.0)
            // Row 6 (index 5): Wrapped narration
            sheet.createRow(5).createCell(1).setCellValue("EXTRA DETAIL")
            // Row 7 (index 6): Repeated header
            writeHeader(sheet, 6)
            // Row 8 (index 7): Txn 2 with mismatched closing balance (expected 850.00, actual 840.00)
            writeRow(sheet, 7, "02/12/26", "UPI-SHOP-shop@okaxis-2", "02/12/26", 50.0, null, "REF2", 840.0)
        }

        val failure = assertInstanceOf(StatementParseResult.BalanceMismatchFailure::class.java, parser.parse(bytes))
        assertEquals(2, failure.parsedRowCount)
        val mismatch = failure.mismatches.single()
        assertEquals(8, mismatch.lineNumber) // Exact Excel row 8!
        assertEquals(LocalDate.of(2026, 12, 2), mismatch.transactionDate)
        assertEquals(85_000L, mismatch.expectedClosingPaise)
        assertEquals(84_000L, mismatch.actualClosingPaise)
    }

    @ParameterizedTest
    @ValueSource(strings = ["xlsx", "xls"])
    fun `rejects invalid rows with exact Excel row numbers`(format: String) {
        // Invalid calendar date
        val badDate = createWorkbook(format) { wb ->
            val s = wb.createSheet("Stmt")
            writeHeader(s, 0)
            writeRow(s, 1, "31/02/26", "UPI-TEST-test@okaxis-1", "31/02/26", 10.0, null, "R1", 990.0)
        }
        val dateFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(badDate))
        assertEquals(2, dateFailure.issues.single().lineNumber)
        assertTrue(dateFailure.issues.single().reason.contains("date", ignoreCase = true))

        // Both debit and credit populated
        val both = createWorkbook(format) { wb ->
            val s = wb.createSheet("Stmt")
            writeHeader(s, 0)
            writeRow(s, 1, "01/12/26", "UPI-TEST-test@okaxis-1", "01/12/26", 10.0, 5.0, "R1", 995.0)
        }
        val bothFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(both))
        assertTrue(bothFailure.issues.single().reason.contains("Both debit and credit", ignoreCase = true))

        // Neither debit nor credit populated
        val neither = createWorkbook(format) { wb ->
            val s = wb.createSheet("Stmt")
            writeHeader(s, 0)
            writeRow(s, 1, "01/12/26", "UPI-TEST-test@okaxis-1", "01/12/26", null, null, "R1", 1000.0)
        }
        val neitherFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(neither))
        assertTrue(neitherFailure.issues.single().reason.contains("Neither debit nor credit", ignoreCase = true))

        // Negative debit amount
        val negDebit = createWorkbook(format) { wb ->
            val s = wb.createSheet("Stmt")
            writeHeader(s, 0)
            writeRow(s, 1, "01/12/26", "UPI-TEST-test@okaxis-1", "01/12/26", -10.0, null, "R1", 990.0)
        }
        val negFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(negDebit))
        assertTrue(negFailure.issues.single().reason.contains("debit", ignoreCase = true))

        // Malformed 3-decimal amount
        val threeDecimals = createWorkbook(format) { wb ->
            val s = wb.createSheet("Stmt")
            writeHeader(s, 0)
            writeRow(s, 1, "01/12/26", "UPI-TEST-test@okaxis-1", "01/12/26", 12.345, null, "R1", 987.65)
        }
        val decFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(threeDecimals))
        assertEquals(2, decFailure.issues.single().lineNumber)

        // Empty narration
        val emptyNarration = createWorkbook(format) { wb ->
            val s = wb.createSheet("Stmt")
            writeHeader(s, 0)
            writeRow(s, 1, "01/12/26", "   ", "01/12/26", 10.0, null, "R1", 990.0)
        }
        val narrFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(emptyNarration))
        assertTrue(narrFailure.issues.single().reason.contains("narration", ignoreCase = true))

        // Header-only sheet
        val headerOnly = createWorkbook(format) { wb ->
            val s = wb.createSheet("Stmt")
            writeHeader(s, 0)
        }
        val emptyFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(headerOnly))
        assertTrue(emptyFailure.reason.contains("no transactions", ignoreCase = true))
    }

    @ParameterizedTest
    @ValueSource(strings = ["xlsx", "xls"])
    fun `parses Mac Excel 1904 date system statements accurately`(format: String) {
        val bytes = createWorkbook(format) { wb ->
            when (wb) {
                is HSSFWorkbook -> {
                    val rec = wb.internalWorkbook.findFirstRecordBySid(org.apache.poi.hssf.record.DateWindow1904Record.sid)
                        as org.apache.poi.hssf.record.DateWindow1904Record
                    rec.windowing = 1
                }
                is XSSFWorkbook -> wb.ctWorkbook.addNewWorkbookPr().date1904 = true
            }
            val s = wb.createSheet("Stmt")
            val dateStyle = wb.createCellStyle().apply {
                dataFormat = wb.creationHelper.createDataFormat().getFormat("dd/mm/yy")
            }
            writeHeader(s, 0)
            val row = s.createRow(1)
            row.createCell(0).apply {
                setCellValue(DateUtil.getExcelDate(LocalDate.of(2026, 12, 18), true))
                cellStyle = dateStyle
            }
            row.createCell(1).setCellValue("UPI-BAKERY-bakery@okicici-1")
            row.createCell(2).apply {
                setCellValue(DateUtil.getExcelDate(LocalDate.of(2026, 12, 18), true))
                cellStyle = dateStyle
            }
            row.createCell(3).setCellValue(120.0)
            row.createCell(5).setCellValue("REF1904")
            row.createCell(6).setCellValue(880.0)
        }

        val success = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(bytes))
        assertEquals(LocalDate.of(2026, 12, 18), success.statement.transactions.single().date)
        assertEquals(12_000L, success.statement.transactions.single().amountPaise)
    }

    @Test
    fun `parses large XLS statement with SST CONTINUE record splits`() {
        val txnCount = 260
        var runningBalancePaise = 10_000_000L // ₹1,00,000.00
        val bytes = HSSFWorkbook().use { wb ->
            val s = wb.createSheet("LargeStmt")
            writeHeader(s, 0)
            for (i in 1..txnCount) {
                val amountPaise = 100_00L + (i * 50L) // ₹100.50, ₹101.00, ...
                runningBalancePaise -= amountPaise
                val narration = "UPI-MERCHANT ${i.toString().padStart(3, '0')}-m$i@okaxis-UTIB0000111-${900000000000L + i}-NOTE-" + "A".repeat(45)
                writeRow(
                    s,
                    i,
                    "01/12/26",
                    narration,
                    "01/12/26",
                    amountPaise / 100.0,
                    null,
                    "0000${900000000000L + i}",
                    runningBalancePaise / 100.0,
                )
            }
            ByteArrayOutputStream().also { wb.write(it) }.toByteArray()
        }

        val success = assertInstanceOf(StatementParseResult.Success::class.java, parser.parse(bytes))
        assertEquals(txnCount, success.statement.transactions.size)
        assertEquals(10_000_000L, success.statement.openingBalancePaise)
        assertEquals(runningBalancePaise, success.statement.closingBalancePaise)
    }

    @Test
    fun `rejects unrelated Excel workbook, password-protected files, and non-Excel bytes`() {
        val unrelated = createWorkbook("xlsx") { wb ->
            val s = wb.createSheet("Contacts")
            s.createRow(0).createCell(0).setCellValue("Name")
            s.createRow(0).createCell(1).setCellValue("Phone")
            s.createRow(1).createCell(0).setCellValue("Alice")
            s.createRow(1).createCell(1).setCellValue("9999999999")
        }
        assertFalse(parser.canParse(unrelated))
        val unrelatedFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(unrelated))
        assertTrue(unrelatedFailure.reason.contains("header", ignoreCase = true))

        assertFalse(parser.canParse(ByteArray(0)))
        assertFalse(parser.canParse("Date,Narration,Value Dat,Debit Amount,Credit Amount,Chq/Ref Number,Closing Balance".toByteArray()))

        // Password-protected XLS
        val encryptedXls = try {
            Biff8EncryptionKey.setCurrentUserPassword("pw123")
            createWorkbook("xls") { wb ->
                writeHeader(wb.createSheet("Stmt"), 0)
            }
        } finally {
            Biff8EncryptionKey.setCurrentUserPassword(null)
        }
        val xlsPwFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(encryptedXls))
        assertTrue(xlsPwFailure.reason.contains("password", ignoreCase = true))

        // Password-protected XLSX
        val plainXlsx = createWorkbook("xlsx") { wb -> writeHeader(wb.createSheet("Stmt"), 0) }
        val encryptedXlsx = POIFSFileSystem().use { fs ->
            val encryptor = EncryptionInfo(EncryptionMode.agile).encryptor
            encryptor.confirmPassword("pw123")
            encryptor.getDataStream(fs).use { it.write(plainXlsx) }
            ByteArrayOutputStream().also { fs.writeFilesystem(it) }.toByteArray()
        }
        val xlsxPwFailure = assertInstanceOf(StatementParseResult.ParseFailure::class.java, parser.parse(encryptedXlsx))
        assertTrue(xlsxPwFailure.reason.contains("password", ignoreCase = true))
    }

    // ---- Test workbook builders ----

    private fun buildFullHdfcWorkbook(
        format: String,
        useAlternateLayout: Boolean,
        columnOffset: Int = 0,
    ): ByteArray = createWorkbook(format) { wb ->
        val dateStyle = wb.createCellStyle().apply {
            dataFormat = wb.creationHelper.createDataFormat().getFormat("dd/mm/yy")
        }
        val moneyStyle = wb.createCellStyle().apply {
            dataFormat = wb.creationHelper.createDataFormat().getFormat("#,##,##0.00")
        }
        val s = wb.createSheet("HDFC Statement")
        s.createRow(0).createCell(columnOffset).setCellValue("HDFC BANK LTD. - SAMPLE STATEMENT (MADE-UP DATA)")
        s.createRow(1).createCell(columnOffset).setCellValue("Account No : 00000000001234")
        s.createRow(2).createCell(columnOffset).setCellValue("Period : 01/12/2026 To 31/12/2026")
        s.createRow(4).createCell(columnOffset).setCellValue("********")

        if (!useAlternateLayout) {
            writeHeader(s, 5, columnOffset)
            s.createRow(6).createCell(columnOffset).setCellValue("********")

            // Mix of text dates, Excel numeric date cells, text comma amounts, numeric amounts, and formula balances
            val r7 = s.createRow(7)
            r7.createCell(columnOffset + 0).setCellValue("01/12/26")
            r7.createCell(columnOffset + 1).setCellValue("NEFT CR-HDFC0009999-ACME TECHNOLOGIES SALARY NOV 2026")
            r7.createCell(columnOffset + 2).setCellValue("01/12/26")
            r7.createCell(columnOffset + 4).setCellValue(50000.0)
            r7.createCell(columnOffset + 5).setCellValue("NEFT2612010001")
            r7.createCell(columnOffset + 6).apply { setCellValue(100000.0); cellStyle = moneyStyle }

            val r8 = s.createRow(8)
            r8.createCell(columnOffset + 0).apply {
                setCellValue(DateUtil.getExcelDate(LocalDate.of(2026, 12, 2), false))
                cellStyle = dateStyle
            }
            r8.createCell(columnOffset + 1).setCellValue("UPI-CHAI STALL-chaistall@okaxis-UTIB0000111-633600000001")
            r8.createCell(columnOffset + 2).setCellValue("02/12/26")
            r8.createCell(columnOffset + 3).setCellValue(20.0)
            r8.createCell(columnOffset + 5).setCellValue("0000633600000001")
            r8.createCell(columnOffset + 6).cellFormula = "G8-D9+E9"

            val r9 = s.createRow(9)
            r9.createCell(columnOffset + 0).setCellValue("02/12/26")
            r9.createCell(columnOffset + 1).setCellValue("UPI-CHAI STALL-chaistall@okaxis-UTIB0000111-633600000002")
            r9.createCell(columnOffset + 2).setCellValue("02/12/26")
            r9.createCell(columnOffset + 3).setCellValue(20.0)
            r9.createCell(columnOffset + 5).setCellValue("0000633600000002")
            r9.createCell(columnOffset + 6).cellFormula = "G9-D10+E10"

            val r10 = s.createRow(10)
            r10.createCell(columnOffset + 0).apply {
                setCellValue(DateUtil.getExcelDate(LocalDate.of(2026, 12, 3), false))
                cellStyle = dateStyle
            }
            r10.createCell(columnOffset + 1).setCellValue("UPI-TEA, SNACKS CORNER-teasnacks@okicici-ICIC0000222-633700000003")
            r10.createCell(columnOffset + 2).apply {
                setCellValue(DateUtil.getExcelDate(LocalDate.of(2026, 12, 3), false))
                cellStyle = dateStyle
            }
            r10.createCell(columnOffset + 3).setCellValue(145.5)
            r10.createCell(columnOffset + 5).setCellValue("0000633700000003")
            r10.createCell(columnOffset + 6).cellFormula = "G10-D11+E11"

            val r11 = s.createRow(11)
            r11.createCell(columnOffset + 0).setCellValue("04/12/26")
            r11.createCell(columnOffset + 1).setCellValue("UPI-SUPERMART GROCERY-supermart@paytm-PYTM0123456-633800000004")
            r11.createCell(columnOffset + 2).setCellValue("04/12/26")
            r11.createCell(columnOffset + 3).setCellValue("1,250.00")
            r11.createCell(columnOffset + 5).setCellValue("0000633800000004")
            r11.createCell(columnOffset + 6).setCellValue("98,564.50")

            val r12 = s.createRow(12)
            r12.createCell(columnOffset + 0).setCellValue("05/12/26")
            r12.createCell(columnOffset + 1).setCellValue("UPI-AUTOPAY-HOME LOAN EMI-homeloan@okhdfcbank-HDFC0000333-633900000005")
            r12.createCell(columnOffset + 2).setCellValue("05/12/26")
            r12.createCell(columnOffset + 3).setCellValue("15,000.00")
            r12.createCell(columnOffset + 5).setCellValue("0000633900000005")
            r12.createCell(columnOffset + 6).setCellValue("83,564.50")

            // Repeated header row (multi-page export)
            writeHeader(s, 13, columnOffset)

            val r14 = s.createRow(14)
            r14.createCell(columnOffset + 0).setCellValue("06/12/26")
            r14.createCell(columnOffset + 1).setCellValue("UPI-REV-SUPERMART GROCERY-supermart@paytm-PYTM0123456-634000000006")
            r14.createCell(columnOffset + 2).setCellValue("06/12/26")
            r14.createCell(columnOffset + 4).setCellValue(250.0)
            r14.createCell(columnOffset + 5).setCellValue("0000634000000006")
            r14.createCell(columnOffset + 6).setCellValue(83814.5)

            val r15 = s.createRow(15)
            r15.createCell(columnOffset + 0).setCellValue("07/12/26")
            r15.createCell(columnOffset + 1).setCellValue("UPI-FRIEND ROHAN-rohan@oksbi-SBIN0000444-634100000007")
            r15.createCell(columnOffset + 2).setCellValue("07/12/26")
            r15.createCell(columnOffset + 3).setCellValue(500.0)
            r15.createCell(columnOffset + 5).setCellValue("0000634100000007")
            r15.createCell(columnOffset + 6).setCellValue(83314.5)

            // Wrapped continuation narration row
            s.createRow(16).createCell(columnOffset + 1).setCellValue("DINNER SPLIT")

            val r17 = s.createRow(17)
            r17.createCell(columnOffset + 0).setCellValue("10/12/26")
            r17.createCell(columnOffset + 1).setCellValue("ACH D- DEMO FINANCE CORP-LN000987654")
            r17.createCell(columnOffset + 2).setCellValue("10/12/26")
            r17.createCell(columnOffset + 3).setCellValue("8,500.00")
            r17.createCell(columnOffset + 5).setCellValue("ACH2612100008")
            r17.createCell(columnOffset + 6).setCellValue("74,814.50")

            s.createRow(18).createCell(columnOffset).setCellValue("********")
            s.createRow(19).createCell(columnOffset).setCellValue("STATEMENT SUMMARY :- Opening Balance 50000.00")
        } else {
            val header = s.createRow(5)
            listOf("Date", "Narration", "Chq./Ref.No.", "Value Dt", "Withdrawal Amt.", "Deposit Amt.", "Closing Balance")
                .forEachIndexed { idx, label -> header.createCell(columnOffset + idx).setCellValue(label) }

            s.createRow(6).apply {
                createCell(columnOffset + 0).setCellValue("01/12/2026")
                createCell(columnOffset + 1).setCellValue("UPI-KIRANA STORE-kirana@okaxis-UTIB0000999-7001")
                createCell(columnOffset + 2).setCellValue("-")
                createCell(columnOffset + 3).setCellValue("01/12/2026")
                createCell(columnOffset + 4).setCellValue(320.5)
                createCell(columnOffset + 6).setCellValue("19,679.50")
            }
            s.createRow(7).apply {
                createCell(columnOffset + 0).setCellValue("03/12/2026")
                createCell(columnOffset + 1).setCellValue("UPI-MANDATE-BIKE LOAN-bikeloan@oksbi-SBIN0000888-7002")
                createCell(columnOffset + 2).setCellValue(7002.0)
                createCell(columnOffset + 3).setCellValue("03/12/2026")
                createCell(columnOffset + 4).setCellValue("4,500.00")
                createCell(columnOffset + 6).setCellValue("15,179.50")
            }
            s.createRow(8).apply {
                createCell(columnOffset + 0).setCellValue("05/12/2026")
                createCell(columnOffset + 1).setCellValue("UPI-FRIEND ANITA-anita@okhdfcbank-HDFC0000777-7003")
                createCell(columnOffset + 2).setCellValue("000000007003")
                createCell(columnOffset + 3).setCellValue("05/12/2026")
                createCell(columnOffset + 5).setCellValue("1,000.00")
                createCell(columnOffset + 6).setCellValue("16,179.50")
            }
        }

        wb.creationHelper.createFormulaEvaluator().evaluateAll()
    }

    private fun writeHeader(sheet: org.apache.poi.ss.usermodel.Sheet, rowIndex: Int, colOffset: Int = 0) {
        val row = sheet.createRow(rowIndex)
        listOf("Date", "Narration", "Value Dat", "Debit Amount", "Credit Amount", "Chq/Ref Number", "Closing Balance")
            .forEachIndexed { idx, label -> row.createCell(colOffset + idx).setCellValue(label) }
    }

    private fun writeRow(
        sheet: org.apache.poi.ss.usermodel.Sheet,
        rowIndex: Int,
        date: String,
        narration: String,
        valueDate: String,
        debit: Double?,
        credit: Double?,
        ref: String,
        closing: Double,
    ) {
        val row = sheet.createRow(rowIndex)
        row.createCell(0).setCellValue(date)
        row.createCell(1).setCellValue(narration)
        row.createCell(2).setCellValue(valueDate)
        if (debit != null) row.createCell(3).setCellValue(debit)
        if (credit != null) row.createCell(4).setCellValue(credit)
        row.createCell(5).setCellValue(ref)
        row.createCell(6).setCellValue(closing)
    }

    private fun createWorkbook(format: String, build: (Workbook) -> Unit): ByteArray {
        val wb: Workbook = if (format == "xlsx") XSSFWorkbook() else HSSFWorkbook()
        return wb.use {
            build(it)
            ByteArrayOutputStream().also { out -> it.write(out) }.toByteArray()
        }
    }
}
