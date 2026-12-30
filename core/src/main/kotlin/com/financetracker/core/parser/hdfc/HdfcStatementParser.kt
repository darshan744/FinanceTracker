package com.financetracker.core.parser.hdfc

import com.financetracker.core.model.StatementParseResult
import com.financetracker.core.model.StatementRowIssue
import com.financetracker.core.parser.BinaryStatementParser
import com.financetracker.core.parser.sheet.CsvLoader
import com.financetracker.core.parser.sheet.ExcelLoader
import com.financetracker.core.parser.sheet.Sheet
import com.financetracker.core.parser.sheet.SheetLoadException
import com.financetracker.core.parser.sheet.SheetRow

/**
 * HDFC statement parser for delimited text, `.xls` and `.xlsx`.
 * Libraries read the file; this class only applies HDFC's table layout.
 * The format is chosen from the file's first bytes, not its name.
 */
class HdfcStatementParser : BinaryStatementParser {
    override val bankName: String = "HDFC Bank"
    override val formatName: String = "Delimited Text / Excel (.xls/.xlsx)"

    override fun canParse(bytes: ByteArray): Boolean =
        try {
            findTable(bytes) != null
        } catch (_: SheetLoadException) {
            false
        }

    override fun parse(bytes: ByteArray): StatementParseResult {
        if (bytes.isEmpty()) return StatementParseResult.ParseFailure("Statement file is empty.")

        val table = try {
            findTable(bytes)
        } catch (e: SheetLoadException) {
            return StatementParseResult.ParseFailure(e.message ?: "Could not read the file.")
        } ?: return StatementParseResult.ParseFailure(
            "Could not find an HDFC statement header row."
        )
        return parseTable(table)
    }

    private fun findTable(bytes: ByteArray): Table? {
        if (bytes.isEmpty()) return null
        if (isExcel(bytes)) {
            val format = if (bytes[0] == 'P'.code.toByte()) "Excel (.xlsx)" else "Excel (.xls)"
            return ExcelLoader.load(bytes).firstNotNullOfOrNull { findHeader(it, format) }
        }

        var failure: SheetLoadException? = null
        for (delimiter in listOf(',', '\t')) {
            try {
                findHeader(CsvLoader.load(bytes, delimiter), "Delimited Text")?.let { return it }
            } catch (e: SheetLoadException) {
                failure = e
            }
        }
        failure?.let { throw it }
        return null
    }

    /** `.xlsx` files start with the ZIP signature, `.xls` with the OLE2 signature. */
    private fun isExcel(bytes: ByteArray): Boolean =
        startsWith(bytes, 0x50, 0x4B, 0x03, 0x04) || startsWith(bytes, 0xD0, 0xCF, 0x11, 0xE0)

    private fun startsWith(bytes: ByteArray, vararg signature: Int): Boolean =
        bytes.size >= signature.size && signature.indices.all { bytes[it] == signature[it].toByte() }

    private fun findHeader(sheet: Sheet, format: String): Table? {
        sheet.rows.forEachIndexed { index, row ->
            val cells = row.cells.dropLastWhile { it.isBlank() }
            val columns = HdfcRowParser.matchHeaderColumns(cells)
            if (columns != null) return Table(sheet, index, columns, format)
        }
        return null
    }

    private fun parseTable(table: Table): StatementParseResult {
        val columns = table.columns
        val delimiter = table.sheet.delimiter
        val parsed = mutableListOf<HdfcRowParser.IndexedTransaction>()
        val issues = mutableListOf<StatementRowIssue>()

        for (row in table.sheet.rows.drop(table.headerIndex + 1)) {
            val first = row.cells.firstOrNull { it.isNotBlank() }?.trim() ?: continue

            // A "****" divider may sit under the header; after the data it ends the table.
            val isDivider = first.startsWith("***") || first.startsWith("---") || first.startsWith("===")
            if (isDivider && parsed.isEmpty() && issues.isEmpty()) continue
            if (HdfcRowParser.isFooterText(first)) break
            if (HdfcRowParser.matchHeaderColumns(row.cells.dropLastWhile { it.isBlank() }) != null) continue

            val continuation = continuationText(row, table)
            if (continuation != null && parsed.isNotEmpty()) {
                val last = parsed.last()
                parsed[parsed.lastIndex] = last.copy(
                    transaction = last.transaction.copy(
                        narration = "${last.transaction.narration} $continuation"
                    )
                )
                continue
            }

            val cells = if (delimiter == null) row.cells else alignColumns(row.cells, columns, delimiter)
            if (cells == null) {
                issues.add(
                    StatementRowIssue(
                        row.rowNumber,
                        "Expected ${columns.columnCount} columns, got ${row.cells.size}.",
                    )
                )
                continue
            }

            when (val result = HdfcRowParser.parseRow(row.rowNumber, cells, columns)) {
                is HdfcRowParser.RowResult.Parsed ->
                    parsed.add(HdfcRowParser.IndexedTransaction(row.rowNumber, result.transaction))
                is HdfcRowParser.RowResult.Invalid -> issues.add(result.issue)
            }
        }

        return HdfcRowParser.finalizeStatement(bankName, table.format, parsed, issues)
    }

    /** Text of a wrapped narration line, or null if [row] is a normal row. */
    private fun continuationText(row: SheetRow, table: Table): String? {
        val columns = table.columns
        val delimiter = table.sheet.delimiter
        val text = if (delimiter == null) {
            val filled = row.cells.indices.filter { row.cells[it].isNotBlank() }
            if (filled != listOf(columns.narrationIndex)) return null
            row.cells[columns.narrationIndex].trim()
        } else {
            if (row.cells.size >= columns.columnCount) return null
            row.cells.joinToString(delimiter.toString()).trim()
        }
        return text.takeUnless { HdfcRowParser.looksLikeDatePrefix(it) }
    }

    /**
     * Fixes what no CSV library can: HDFC may leave commas in a narration unquoted,
     * which creates extra columns. Those are joined back into the narration.
     * Returns null if the row has too few columns, or extra ones in a tab file.
     */
    private fun alignColumns(
        raw: List<String>,
        columns: HdfcRowParser.HeaderColumns,
        delimiter: Char,
    ): List<String>? {
        var cells = raw
        // Ignore trailing delimiters.
        while (cells.size > columns.columnCount && cells.last().isBlank()) cells = cells.dropLast(1)

        val extra = cells.size - columns.columnCount
        if (extra == 0) return cells
        if (extra < 0 || delimiter != ',') return null

        val start = columns.narrationIndex
        val end = start + extra + 1
        return cells.subList(0, start) +
            cells.subList(start, end).joinToString(",") +
            cells.subList(end, cells.size)
    }

    private class Table(
        val sheet: Sheet,
        val headerIndex: Int,
        val columns: HdfcRowParser.HeaderColumns,
        val format: String,
    )
}
