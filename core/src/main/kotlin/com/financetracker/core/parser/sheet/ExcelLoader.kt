package com.financetracker.core.parser.sheet

import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.apache.poi.EncryptedDocumentException
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.WorkbookFactory

/** Loads `.xls` and `.xlsx` workbooks using Apache POI. */
object ExcelLoader {
    private val DATE_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    fun load(bytes: ByteArray): List<Sheet> {
        val type = if (bytes[0] == 'P'.code.toByte()) ".xlsx" else ".xls"
        try {
            WorkbookFactory.create(ByteArrayInputStream(bytes)).use { workbook ->
                return (0 until workbook.numberOfSheets).map { index ->
                    val rows = workbook.getSheetAt(index).map { row ->
                        // lastCellNum is -1 for a row with no cells.
                        val cells = (0 until row.lastCellNum.toInt().coerceAtLeast(0))
                            .map { column -> text(row.getCell(column)) }
                        SheetRow(row.rowNum + 1, cells)
                    }
                    Sheet(rows)
                }
            }
        } catch (e: EncryptedDocumentException) {
            throw SheetLoadException(
                "This $type file is password-protected. Please remove the password and try again.", e
            )
        } catch (e: Exception) {
            // POI reports damaged files with many different unchecked exceptions.
            throw SheetLoadException("Could not read the $type file. It may be damaged.", e)
        }
    }

    private fun text(cell: Cell?): String {
        if (cell == null) return ""
        val type = if (cell.cellType == CellType.FORMULA) cell.cachedFormulaResultType else cell.cellType
        return when (type) {
            CellType.STRING -> cell.stringCellValue
            CellType.NUMERIC ->
                if (DateUtil.isCellDateFormatted(cell)) {
                    cell.dateCellValue.toInstant().atZone(ZoneId.systemDefault()).toLocalDate().format(DATE_FORMAT)
                } else {
                    // Plain digits: no "4.1E11" for references. Six decimals removes floating-point
                    // noise but keeps a real third decimal, so the amount check can reject it.
                    BigDecimal.valueOf(cell.numericCellValue)
                        .setScale(6, RoundingMode.HALF_UP)
                        .stripTrailingZeros()
                        .toPlainString()
                }
            CellType.BOOLEAN -> cell.booleanCellValue.toString()
            else -> ""
        }
    }
}
