package com.financetracker.core.parser.hdfc

import com.financetracker.core.model.StatementParseResult
import com.financetracker.core.model.StatementRowIssue
import com.financetracker.core.parser.BinaryStatementParser
import com.financetracker.core.parser.excel.ExcelValueFormatter
import com.financetracker.core.parser.excel.Ole2CompoundFileReader
import com.financetracker.core.parser.excel.Ole2FormatException
import com.financetracker.core.parser.excel.SpreadsheetReadResult
import com.financetracker.core.parser.excel.SpreadsheetRow
import com.financetracker.core.parser.excel.SpreadsheetSheet
import com.financetracker.core.parser.excel.XlsReader
import com.financetracker.core.parser.excel.XlsxReader

/**
 * Parser for HDFC Bank Excel statements in both `.xlsx` (OOXML) and `.xls` (BIFF8) formats.
 *
 * Scans worksheets in order for an HDFC header row, handles real-world quirks
 * such as leading metadata rows, `********` divider rows above and below the
 * table, repeated headers, wrapped narration continuation rows, Excel serial
 * dates, and cached formula balances, then delegates all validation and running
 * balance reconciliation to [HdfcRowParser].
 */
class HdfcExcelParser : BinaryStatementParser {
    override val bankName: String = "HDFC Bank"
    override val formatName: String = "Excel (.xls/.xlsx)"

    override fun canParse(bytes: ByteArray): Boolean {
        if (!isExcelContainer(bytes)) return false
        val readResult = readWorkbook(bytes) as? SpreadsheetReadResult.Success ?: return false
        return findMatchingSheet(readResult.sheets) != null
    }

    override fun parse(bytes: ByteArray): StatementParseResult {
        if (bytes.isEmpty()) {
            return StatementParseResult.ParseFailure("Statement file is empty.")
        }

        if (!isExcelContainer(bytes)) {
            return StatementParseResult.ParseFailure(
                "File is not a recognized Excel (.xls or .xlsx) workbook."
            )
        }

        val formatLabel = detectFormatLabel(bytes)
        val sheets = when (val readResult = readWorkbook(bytes)) {
            is SpreadsheetReadResult.Failure -> {
                return StatementParseResult.ParseFailure(readResult.reason)
            }
            is SpreadsheetReadResult.Success -> readResult.sheets
        }

        val match = findMatchingSheet(sheets)
            ?: return StatementParseResult.ParseFailure(
                "Could not find an HDFC statement header row in this Excel workbook."
            )

        return parseMatchedSheet(match, formatLabel)
    }

    /**
     * Checks whether raw bytes begin with an `.xlsx` (ZIP) or `.xls`/encrypted (OLE2) signature.
     */
    internal fun isExcelContainer(bytes: ByteArray): Boolean {
        return ExcelValueFormatter.isZipSignature(bytes) || ExcelValueFormatter.isOle2Signature(bytes)
    }

    private fun detectFormatLabel(bytes: ByteArray): String {
        return if (ExcelValueFormatter.isZipSignature(bytes)) "Excel (.xlsx)" else "Excel (.xls)"
    }

    private fun readWorkbook(bytes: ByteArray): SpreadsheetReadResult {
        if (ExcelValueFormatter.isZipSignature(bytes)) {
            return XlsxReader.read(bytes)
        }

        if (ExcelValueFormatter.isOle2Signature(bytes)) {
            // Password-protected .xlsx files also use an OLE2 wrapper.
            val isEncryptedOffice = try {
                val ole = Ole2CompoundFileReader.open(bytes)
                ole.hasStream("EncryptedPackage") || ole.hasStream("EncryptionInfo")
            } catch (_: Ole2FormatException) {
                false
            }
            if (isEncryptedOffice) {
                return SpreadsheetReadResult.Failure(
                    "This Excel file is password-protected. Please remove the password and try again."
                )
            }
            return XlsReader.read(bytes)
        }

        return SpreadsheetReadResult.Failure("File is not a recognized Excel (.xls or .xlsx) workbook.")
    }

    private fun findMatchingSheet(sheets: List<SpreadsheetSheet>): MatchedSheet? {
        for (sheet in sheets) {
            for (rowIndex in sheet.rows.indices) {
                val row = sheet.rows[rowIndex]
                val columns = HdfcRowParser.matchHeaderColumns(row.cells)
                if (columns != null) {
                    return MatchedSheet(
                        sheet = sheet,
                        headerRowIndex = rowIndex,
                        columns = columns,
                    )
                }
            }
        }
        return null
    }

    private fun parseMatchedSheet(match: MatchedSheet, formatLabel: String): StatementParseResult {
        val rows = match.sheet.rows
        val columns = match.columns
        val parsedRows = mutableListOf<HdfcRowParser.IndexedTransaction>()
        val issues = mutableListOf<StatementRowIssue>()

        for (index in (match.headerRowIndex + 1) until rows.size) {
            val row = rows[index]
            val firstNonBlank = row.cells.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (firstNonBlank.isEmpty()) continue

            // HDFC .xls exports place a "********" divider row immediately below the header
            // and again before "STATEMENT SUMMARY :-". Skip leading dividers before row 1,
            // and stop once data rows have started (or upon explicit summary footers).
            if (isDividerRow(firstNonBlank)) {
                if (parsedRows.isEmpty() && issues.isEmpty()) continue
                break
            }
            if (HdfcRowParser.isFooterText(firstNonBlank)) break

            // Skip repeated page headers in multi-page exported spreadsheets.
            if (HdfcRowParser.matchHeaderColumns(row.cells) != null) continue

            // Wrapped continuation row: text appears only in the narration column.
            val continuationText = extractContinuationNarration(row, columns, parsedRows)
            if (continuationText != null) {
                val previous = parsedRows.last()
                parsedRows[parsedRows.lastIndex] = previous.copy(
                    transaction = previous.transaction.copy(
                        narration = "${previous.transaction.narration} $continuationText"
                    )
                )
                continue
            }

            when (val result = HdfcRowParser.parseRow(row.rowNumber, row.cells, columns)) {
                is HdfcRowParser.RowResult.Parsed -> {
                    parsedRows.add(HdfcRowParser.IndexedTransaction(row.rowNumber, result.transaction))
                }
                is HdfcRowParser.RowResult.Invalid -> issues.add(result.issue)
            }
        }

        return HdfcRowParser.finalizeStatement(
            bankName = bankName,
            formatName = formatLabel,
            parsedRows = parsedRows,
            issues = issues,
        )
    }

    private fun isDividerRow(firstNonBlank: String): Boolean {
        return firstNonBlank.startsWith("***") ||
            firstNonBlank.startsWith("---") ||
            firstNonBlank.startsWith("===")
    }

    private fun extractContinuationNarration(
        row: SpreadsheetRow,
        columns: HdfcRowParser.HeaderColumns,
        parsedRows: List<HdfcRowParser.IndexedTransaction>,
    ): String? {
        if (parsedRows.isEmpty()) return null

        val nonBlankIndices = row.cells.indices.filter { row.cells[it].isNotBlank() }
        if (nonBlankIndices.isEmpty()) return null

        // Only treat as a narration continuation if no date, amount, or balance column is filled
        // and the text itself does not start with a date prefix.
        val structuralIndices = buildSet {
            add(columns.dateIndex)
            columns.valueDateIndex?.let(::add)
            add(columns.debitIndex)
            add(columns.creditIndex)
            add(columns.closingBalanceIndex)
        }

        if (nonBlankIndices.any { it in structuralIndices }) return null

        val narrationOnly = nonBlankIndices.size == 1 && nonBlankIndices.single() == columns.narrationIndex
        if (!narrationOnly) return null

        val text = row.cells[columns.narrationIndex].trim()
        return if (HdfcRowParser.looksLikeDatePrefix(text)) null else text
    }

    private data class MatchedSheet(
        val sheet: SpreadsheetSheet,
        val headerRowIndex: Int,
        val columns: HdfcRowParser.HeaderColumns,
    )
}
