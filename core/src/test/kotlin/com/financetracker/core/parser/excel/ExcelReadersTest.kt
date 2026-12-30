package com.financetracker.core.parser.excel

import org.apache.poi.hssf.record.crypto.Biff8EncryptionKey
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.poifs.crypt.EncryptionInfo
import org.apache.poi.poifs.crypt.EncryptionMode
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExcelReadersTest {

    // ---- ExcelValueFormatter tests ----

    @Test
    fun `excelSerialToLocalDate handles 1900 epoch and Lotus leap year bug`() {
        assertEquals(LocalDate.of(1900, 1, 1), ExcelValueFormatter.excelSerialToLocalDate(1.0, false))
        assertEquals(LocalDate.of(1900, 2, 28), ExcelValueFormatter.excelSerialToLocalDate(59.0, false))
        assertNull(ExcelValueFormatter.excelSerialToLocalDate(60.0, false)) // Non-existent 1900-02-29
        assertEquals(LocalDate.of(1900, 3, 1), ExcelValueFormatter.excelSerialToLocalDate(61.0, false))

        val dec2026 = LocalDate.of(2026, 12, 1)
        val serial = DateUtil.getExcelDate(dec2026, false)
        assertEquals(dec2026, ExcelValueFormatter.excelSerialToLocalDate(serial, false))
        // Fractional time-of-day still resolves to the same calendar date
        assertEquals(dec2026, ExcelValueFormatter.excelSerialToLocalDate(serial + 0.75, false))
    }

    @Test
    fun `excelSerialToLocalDate handles 1904 Mac Excel epoch`() {
        assertEquals(LocalDate.of(1904, 1, 1), ExcelValueFormatter.excelSerialToLocalDate(0.0, true))
        val dec2026 = LocalDate.of(2026, 12, 15)
        val serial = DateUtil.getExcelDate(dec2026, true)
        assertEquals(dec2026, ExcelValueFormatter.excelSerialToLocalDate(serial, true))
    }

    @Test
    fun `excelSerialToLocalDate rejects invalid serials`() {
        assertNull(ExcelValueFormatter.excelSerialToLocalDate(0.0, false))
        assertNull(ExcelValueFormatter.excelSerialToLocalDate(-5.0, false))
        assertNull(ExcelValueFormatter.excelSerialToLocalDate(Double.NaN, false))
        assertNull(ExcelValueFormatter.excelSerialToLocalDate(Double.POSITIVE_INFINITY, false))
        assertNull(ExcelValueFormatter.excelSerialToLocalDate(9_999_999.0, false))
    }

    @Test
    fun `isCustomDateFormatCode distinguishes dates from times and currency`() {
        assertTrue(ExcelValueFormatter.isCustomDateFormatCode("dd/mm/yy"))
        assertTrue(ExcelValueFormatter.isCustomDateFormatCode("dd-mmm-yyyy"))
        assertTrue(ExcelValueFormatter.isCustomDateFormatCode("[$-409]d mmm yy;@"))
        assertTrue(ExcelValueFormatter.isCustomDateFormatCode("yyyy-mm-dd hh:mm"))
        assertTrue(ExcelValueFormatter.isCustomDateFormatCode("mmm-yy"))

        assertFalse(ExcelValueFormatter.isCustomDateFormatCode("hh:mm:ss"))
        assertFalse(ExcelValueFormatter.isCustomDateFormatCode("h:mm AM/PM"))
        assertFalse(ExcelValueFormatter.isCustomDateFormatCode("[h]:mm:ss"))
        assertFalse(ExcelValueFormatter.isCustomDateFormatCode("\"Date:\" 0.00"))
        assertFalse(ExcelValueFormatter.isCustomDateFormatCode("₹#,##0.00"))
        assertFalse(ExcelValueFormatter.isCustomDateFormatCode("[Red]-#,##0.00"))
        assertFalse(ExcelValueFormatter.isCustomDateFormatCode("General"))
    }

    @Test
    fun `parseColumnIndex converts Excel column letters accurately`() {
        assertEquals(0, ExcelValueFormatter.parseColumnIndex("A1"))
        assertEquals(1, ExcelValueFormatter.parseColumnIndex("B25"))
        assertEquals(25, ExcelValueFormatter.parseColumnIndex("Z1"))
        assertEquals(26, ExcelValueFormatter.parseColumnIndex("AA10"))
        assertEquals(27, ExcelValueFormatter.parseColumnIndex("ab12"))
        assertNull(ExcelValueFormatter.parseColumnIndex(""))
        assertNull(ExcelValueFormatter.parseColumnIndex("123"))
    }

    @Test
    fun `formatNumberCell and formatNumericText eliminate scientific notation and float drift`() {
        assertEquals("0", ExcelValueFormatter.formatNumberCell(0.0))
        assertEquals("100000", ExcelValueFormatter.formatNumberCell(100_000.0))
        assertEquals("99814.5", ExcelValueFormatter.formatNumberCell(99814.49999999999))
        assertEquals("99814.5", ExcelValueFormatter.formatNumericText("99814.49999999999", false, false))
        assertEquals("1234567890123456", ExcelValueFormatter.formatNumericText("1234567890123456", false, false))
        assertEquals("12.345", ExcelValueFormatter.formatNumericText("12.345", false, false))
        assertEquals("150000", ExcelValueFormatter.formatNumericText("1.5E5", false, false))
        assertEquals("01/12/2026", ExcelValueFormatter.formatIsoDateCell("2026-12-01T14:30:00Z"))
    }

    @Test
    fun `decodeRk handles all four BIFF8 RK encodings`() {
        // fInt=1, fX100=0: 42
        assertEquals(42.0, XlsReader.decodeRk((42 shl 2) or 0x02))
        // fInt=1, fX100=1: 12345 / 100 = 123.45
        assertEquals(123.45, XlsReader.decodeRk((12345 shl 2) or 0x03), 1e-9)
        // Negative int: -500
        assertEquals(-500.0, XlsReader.decodeRk((-500 shl 2) or 0x02))
        // fInt=0, fX100=0: IEEE-754 double 1000.0 upper 32 bits
        val rkFloat = (java.lang.Double.doubleToRawLongBits(1000.0) ushr 32).toInt() and 0xFFFF_FFFC.toInt()
        assertEquals(1000.0, XlsReader.decodeRk(rkFloat), 1e-9)
        // fInt=0, fX100=1: 1000.0 / 100 = 10.0
        assertEquals(10.0, XlsReader.decodeRk(rkFloat or 0x01), 1e-9)
    }

    // ---- XlsReader tests ----

    @Test
    fun `XlsReader reads strings, Unicode, numbers, formulas, booleans, errors, and dates`() {
        val bytes = HSSFWorkbook().use { wb ->
            val sheet = wb.createSheet("Data")
            val dateStyle = wb.createCellStyle().apply {
                dataFormat = wb.creationHelper.createDataFormat().getFormat("dd-mmm-yyyy")
            }

            val r0 = sheet.createRow(0)
            r0.createCell(0).setCellValue("Text ₹")
            r0.createCell(1).setCellValue(12345.5)
            r0.createCell(2).setCellValue(DateUtil.getExcelDate(LocalDate.of(2026, 12, 1), false))
            r0.getCell(2).cellStyle = dateStyle
            r0.createCell(3).setCellValue(true)
            r0.createCell(4).setCellErrorValue(org.apache.poi.ss.usermodel.FormulaError.DIV0.code)

            val r1 = sheet.createRow(2) // Row 3 (skips row 2)
            r1.createCell(0).cellFormula = "B1*2"
            r1.createCell(1).cellFormula = "CONCATENATE(\"UPI-\",\"CHAI\")"
            // Sparse cell at column E (index 4)
            r1.createCell(4).setCellValue(42.0)

            wb.creationHelper.createFormulaEvaluator().evaluateAll()

            ByteArrayOutputStream().also { wb.write(it) }.toByteArray()
        }

        val result = XlsReader.read(bytes)
        val success = assertInstanceOf(SpreadsheetReadResult.Success::class.java, result)
        assertEquals(1, success.sheets.size)
        assertEquals("Data", success.sheets[0].name)

        val rows = success.sheets[0].rows
        assertEquals(2, rows.size)
        assertEquals(1, rows[0].rowNumber)
        assertEquals(listOf("Text ₹", "12345.5", "01/12/2026", "TRUE", "#DIV/0!"), rows[0].cells)
        assertEquals(3, rows[1].rowNumber)
        assertEquals(listOf("24691", "UPI-CHAI", "", "", "42"), rows[1].cells)
    }

    @Test
    fun `XlsReader handles large SST spanning multiple BIFF8 CONTINUE records`() {
        val count = 250
        val expectedValues = (0 until count).map { idx ->
            val tag = if (idx % 2 == 0) "ASCII" else "UTF16-₹"
            "ROW_${idx.toString().padStart(3, '0')}_${tag}_" + "X".repeat(60)
        }

        val bytes = HSSFWorkbook().use { wb ->
            val sheet = wb.createSheet("LargeSST")
            expectedValues.forEachIndexed { idx, value ->
                sheet.createRow(idx).createCell(0).setCellValue(value)
            }
            ByteArrayOutputStream().also { wb.write(it) }.toByteArray()
        }

        val success = assertInstanceOf(SpreadsheetReadResult.Success::class.java, XlsReader.read(bytes))
        val rows = success.sheets.single().rows
        assertEquals(count, rows.size)
        expectedValues.forEachIndexed { idx, expected ->
            assertEquals(idx + 1, rows[idx].rowNumber)
            assertEquals(expected, rows[idx].cells.single())
        }
    }

    @Test
    fun `XlsReader reads 1904 epoch workbooks`() {
        val bytes = HSSFWorkbook().use { wb ->
            val rec = wb.internalWorkbook.findFirstRecordBySid(org.apache.poi.hssf.record.DateWindow1904Record.sid)
                as org.apache.poi.hssf.record.DateWindow1904Record
            rec.windowing = 1
            val sheet = wb.createSheet("Mac")
            val dateStyle = wb.createCellStyle().apply {
                dataFormat = wb.creationHelper.createDataFormat().getFormat("dd/mm/yyyy")
            }
            val cell = sheet.createRow(0).createCell(0)
            cell.setCellValue(DateUtil.getExcelDate(LocalDate.of(2026, 12, 20), true))
            cell.cellStyle = dateStyle
            ByteArrayOutputStream().also { wb.write(it) }.toByteArray()
        }

        val success = assertInstanceOf(SpreadsheetReadResult.Success::class.java, XlsReader.read(bytes))
        assertEquals("20/12/2026", success.sheets.single().rows.single().cells.single())
    }

    @Test
    fun `XlsReader rejects password-protected XLS files cleanly`() {
        val bytes = try {
            Biff8EncryptionKey.setCurrentUserPassword("secret")
            HSSFWorkbook().use { wb ->
                wb.createSheet("Protected").createRow(0).createCell(0).setCellValue("Hidden")
                ByteArrayOutputStream().also { wb.write(it) }.toByteArray()
            }
        } finally {
            Biff8EncryptionKey.setCurrentUserPassword(null)
        }

        val failure = assertInstanceOf(SpreadsheetReadResult.Failure::class.java, XlsReader.read(bytes))
        assertTrue(failure.reason.contains("password", ignoreCase = true), failure.reason)
    }

    @Test
    fun `XlsReader rejects empty, non-OLE2, and truncated files`() {
        assertInstanceOf(SpreadsheetReadResult.Failure::class.java, XlsReader.read(ByteArray(0)))
        assertInstanceOf(SpreadsheetReadResult.Failure::class.java, XlsReader.read("not excel".toByteArray()))
        val truncatedOle2 = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte(),
            0x00, 0x00,
        )
        assertInstanceOf(SpreadsheetReadResult.Failure::class.java, XlsReader.read(truncatedOle2))
    }

    // ---- XlsxReader tests ----

    @Test
    fun `XlsxReader reads shared strings, rich text, formulas, booleans, errors, and sparse dates`() {
        val bytes = XSSFWorkbook().use { wb ->
            val sheet = wb.createSheet("Statement")
            val dateStyle = wb.createCellStyle().apply {
                dataFormat = wb.creationHelper.createDataFormat().getFormat("dd/mm/yyyy")
            }

            val r0 = sheet.createRow(0)
            r0.createCell(0).setCellValue("Header ₹")
            val richText = wb.creationHelper.createRichTextString("UPI-TEA CORNER")
            r0.createCell(1).setCellValue(richText)
            r0.createCell(2).setCellValue(DateUtil.getExcelDate(LocalDate.of(2026, 12, 3), false))
            r0.getCell(2).cellStyle = dateStyle
            r0.createCell(3).setCellValue(false)
            r0.createCell(4).setCellErrorValue(org.apache.poi.ss.usermodel.FormulaError.NA.code)

            val r3 = sheet.createRow(3) // Row 4
            r3.createCell(1).cellFormula = "100+45.5"
            r3.createCell(2).cellFormula = "\"REF-\"&\"001\""
            r3.createCell(5).setCellValue("SparseColF")

            wb.creationHelper.createFormulaEvaluator().evaluateAll()

            ByteArrayOutputStream().also { wb.write(it) }.toByteArray()
        }

        val success = assertInstanceOf(SpreadsheetReadResult.Success::class.java, XlsxReader.read(bytes))
        val rows = success.sheets.single().rows
        assertEquals(2, rows.size)
        assertEquals(1, rows[0].rowNumber)
        assertEquals(listOf("Header ₹", "UPI-TEA CORNER", "03/12/2026", "FALSE", "#N/A"), rows[0].cells)
        assertEquals(4, rows[1].rowNumber)
        assertEquals(listOf("", "145.5", "REF-001", "", "", "SparseColF"), rows[1].cells)
    }

    @Test
    fun `XlsxReader handles inlineStr, phonetic runs, ISO dates, namespaces, BOM, and root-relative rels`() {
        val zipBytes = buildZip(
            mapOf(
                "xl/workbook.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <x:workbook xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <x:sheets>
                        <x:sheet name="Prefixed" sheetId="1" r:id="rId1"/>
                      </x:sheets>
                    </x:workbook>
                """.trimIndent(),
                "xl/_rels/workbook.xml.rels" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Target="xl/worksheets/sheet1.xml"/>
                    </Relationships>
                """.trimIndent(),
                "xl/sharedStrings.xml" to ("\uFEFF" + """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <x:sst xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <x:si>
                        <x:t>Kirana</x:t>
                        <x:rPh sb="0" eb="2"><x:t>PHONETIC</x:t></x:rPh>
                      </x:si>
                      <x:si>
                        <x:r><x:t xml:space="preserve">Tea </x:t></x:r>
                        <x:r><x:t>Shop</x:t></x:r>
                      </x:si>
                    </x:sst>
                """.trimIndent()),
                "xl/worksheets/sheet1.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <x:worksheet xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <x:sheetData>
                        <x:row r="2">
                          <x:c r="A2" t="s"><x:v>0</x:v></x:c>
                          <x:c r="B2" t="s"><x:v>1</x:v></x:c>
                          <x:c r="C2" t="inlineStr"><x:is><x:t>InlineVal</x:t><x:rPh><x:t>Skip</x:t></x:rPh></x:is></x:c>
                          <x:c r="D2" t="d"><x:v>2026-12-09</x:v></x:c>
                        </x:row>
                      </x:sheetData>
                    </x:worksheet>
                """.trimIndent(),
            )
        )

        val success = assertInstanceOf(SpreadsheetReadResult.Success::class.java, XlsxReader.read(zipBytes))
        assertEquals("Prefixed", success.sheets.single().name)
        val row = success.sheets.single().rows.single()
        assertEquals(2, row.rowNumber)
        assertEquals(listOf("Kirana", "Tea Shop", "InlineVal", "09/12/2026"), row.cells)
    }

    @Test
    fun `XlsxReader handles 1904 date system`() {
        val bytes = XSSFWorkbook().use { wb ->
            wb.ctWorkbook.addNewWorkbookPr().date1904 = true
            val sheet = wb.createSheet("Mac1904")
            val dateStyle = wb.createCellStyle().apply {
                dataFormat = wb.creationHelper.createDataFormat().getFormat("dd/mm/yyyy")
            }
            val cell = sheet.createRow(0).createCell(0)
            cell.setCellValue(DateUtil.getExcelDate(LocalDate.of(2026, 12, 25), true))
            cell.cellStyle = dateStyle
            ByteArrayOutputStream().also { wb.write(it) }.toByteArray()
        }

        val success = assertInstanceOf(SpreadsheetReadResult.Success::class.java, XlsxReader.read(bytes))
        assertEquals("25/12/2026", success.sheets.single().rows.single().cells.single())
    }

    @Test
    fun `XlsxReader rejects password-protected XLSX files cleanly`() {
        val plainXlsx = XSSFWorkbook().use { wb ->
            wb.createSheet("Secret").createRow(0).createCell(0).setCellValue("Confidential")
            ByteArrayOutputStream().also { wb.write(it) }.toByteArray()
        }

        val encryptedBytes = POIFSFileSystem().use { fs ->
            val info = EncryptionInfo(EncryptionMode.agile)
            val encryptor = info.encryptor
            encryptor.confirmPassword("topsecret")
            encryptor.getDataStream(fs).use { out ->
                out.write(plainXlsx)
            }
            ByteArrayOutputStream().also { fs.writeFilesystem(it) }.toByteArray()
        }

        val failure = assertInstanceOf(SpreadsheetReadResult.Failure::class.java, XlsxReader.read(encryptedBytes))
        assertTrue(failure.reason.contains("password", ignoreCase = true), failure.reason)
    }

    @Test
    fun `XlsxReader rejects XXE payloads, missing workbook xml, path traversal, and corrupt zips`() {
        val xxeZip = buildZip(
            mapOf(
                "xl/workbook.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                    <workbook><sheets><sheet name="&xxe;" sheetId="1" r:id="rId1"/></sheets></workbook>
                """.trimIndent(),
            )
        )
        assertInstanceOf(SpreadsheetReadResult.Failure::class.java, XlsxReader.read(xxeZip))

        val missingWorkbook = buildZip(mapOf("xl/worksheets/sheet1.xml" to "<worksheet/>"))
        assertInstanceOf(SpreadsheetReadResult.Failure::class.java, XlsxReader.read(missingWorkbook))

        val traversalZip = buildZip(
            mapOf(
                "xl/workbook.xml" to """
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                              xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets><sheet name="Evil" sheetId="1" r:id="rId1"/></sheets>
                    </workbook>
                """.trimIndent(),
                "xl/_rels/workbook.xml.rels" to """
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Target="../../etc/passwd"/>
                    </Relationships>
                """.trimIndent(),
            )
        )
        assertInstanceOf(SpreadsheetReadResult.Failure::class.java, XlsxReader.read(traversalZip))

        val manyEntriesZip = ByteArrayOutputStream().use { out ->
            ZipOutputStream(out).use { zos ->
                repeat(520) { i ->
                    zos.putNextEntry(ZipEntry("junk/$i.txt"))
                    zos.write("x".toByteArray())
                    zos.closeEntry()
                }
            }
            out.toByteArray()
        }
        val manyFailure = assertInstanceOf(SpreadsheetReadResult.Failure::class.java, XlsxReader.read(manyEntriesZip))
        assertTrue(manyFailure.reason.contains("too many entries", ignoreCase = true))

        val badZip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01, 0x02, 0x03)
        assertInstanceOf(SpreadsheetReadResult.Failure::class.java, XlsxReader.read(badZip))
    }

    private fun buildZip(entries: Map<String, String>): ByteArray {
        return ByteArrayOutputStream().use { out ->
            ZipOutputStream(out).use { zos ->
                for ((name, content) in entries) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
            out.toByteArray()
        }
    }
}
