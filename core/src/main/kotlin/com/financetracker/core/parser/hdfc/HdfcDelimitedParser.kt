package com.financetracker.core.parser.hdfc

import com.financetracker.core.model.PaymentChannel
import com.financetracker.core.model.StatementParseResult
import com.financetracker.core.model.StatementRowIssue
import com.financetracker.core.parser.StatementParser

/**
 * Parser for HDFC Bank NetBanking delimited text exports (comma- or tab-delimited).
 *
 * Handles:
 * - Metadata lines before the table header and summary/footer lines after it
 * - Both common HDFC column layouts (`Value Dat` / `Debit Amount` / `Credit Amount`
 *   and `Value Dt` / `Withdrawal Amt.` / `Deposit Amt.`)
 * - Unquoted commas inside the Narration column
 * - Quoted fields, including amounts with Indian or international commas (`"1,00,000.00"`)
 * - Wrapped narration continuation lines and repeated page headers
 * - UTF-8 Byte Order Mark (`\uFEFF`) added by some editors
 * - Strict integer paise parsing (no floating point)
 * - Running balance reconciliation across every row
 */
class HdfcDelimitedParser : StatementParser {
    override val bankName: String = "HDFC Bank"
    override val formatName: String = "Delimited Text"

    override fun canParse(content: String): Boolean {
        val lines = normalizeLines(content)
        return findHeader(lines) != null
    }

    override fun parse(content: String): StatementParseResult {
        if (content.isBlank()) {
            return StatementParseResult.ParseFailure("Statement file is empty.")
        }

        val lines = normalizeLines(content)
        val header = findHeader(lines)
            ?: return StatementParseResult.ParseFailure(
                "Could not find an HDFC delimited statement header row."
            )

        val parsedRows = mutableListOf<HdfcRowParser.IndexedTransaction>()
        val issues = mutableListOf<StatementRowIssue>()

        for (index in (header.lineIndex + 1) until lines.size) {
            val lineNumber = index + 1 // 1-based line number for human-readable errors
            val rawLine = lines[index]
            val trimmedLine = rawLine.trim()

            if (trimmedLine.isEmpty()) continue
            if (HdfcRowParser.isFooterText(trimmedLine)) break

            // Skip repeated column header lines from multi-page concatenated exports.
            if (looksLikeRepeatedHeader(rawLine, header)) continue

            val splitFields = splitDelimitedLine(rawLine, header.delimiter)
            if (splitFields == null) {
                issues.add(StatementRowIssue(lineNumber, "Unclosed quote in row."))
                continue
            }

            val normalizedFields = stripOptionalTrailingEmpty(splitFields, header)

            // Wrapped continuation line: append to previous transaction's narration.
            if (isWrappedContinuationLine(trimmedLine, normalizedFields.size, header, parsedRows)) {
                val previous = parsedRows.last()
                parsedRows[parsedRows.lastIndex] = previous.copy(
                    transaction = previous.transaction.copy(
                        narration = "${previous.transaction.narration} $trimmedLine"
                    )
                )
                continue
            }

            val alignedFields = alignFields(normalizedFields, header)
            if (alignedFields == null) {
                issues.add(
                    StatementRowIssue(
                        lineNumber = lineNumber,
                        reason = "Expected ${header.columns.columnCount} columns, got ${normalizedFields.size}.",
                    )
                )
                continue
            }

            when (val rowResult = HdfcRowParser.parseRow(lineNumber, alignedFields, header.columns)) {
                is HdfcRowParser.RowResult.Parsed -> {
                    parsedRows.add(HdfcRowParser.IndexedTransaction(lineNumber, rowResult.transaction))
                }
                is HdfcRowParser.RowResult.Invalid -> issues.add(rowResult.issue)
            }
        }

        return HdfcRowParser.finalizeStatement(
            bankName = bankName,
            formatName = formatName,
            parsedRows = parsedRows,
            issues = issues,
        )
    }

    /**
     * Re-joins excess comma-separated tokens back into the Narration column.
     *
     * HDFC's delimited text export sometimes writes unquoted commas inside a narration
     * (for example: `UPI-TEA, SNACKS CORNER-...`), which pushes later columns right.
     */
    private fun alignFields(rawFields: List<String>, header: HeaderInfo): List<String>? {
        val columnCount = header.columns.columnCount
        if (rawFields.size == columnCount) return rawFields
        if (rawFields.size < columnCount) return null
        if (header.delimiter != ',') return null

        val extraCount = rawFields.size - columnCount
        val mergeStart = header.columns.narrationIndex
        val mergeEndExclusive = mergeStart + extraCount + 1

        val prefix = rawFields.subList(0, mergeStart)
        val mergedNarration = rawFields.subList(mergeStart, mergeEndExclusive).joinToString(",")
        val suffix = rawFields.subList(mergeEndExclusive, rawFields.size)

        return prefix + mergedNarration + suffix
    }

    private fun findHeader(lines: List<String>): HeaderInfo? {
        for (index in lines.indices) {
            val line = lines[index]
            if (line.isBlank()) continue

            for (delimiter in SUPPORTED_DELIMITERS) {
                if (!line.contains(delimiter)) continue
                val rawCells = splitDelimitedLine(line, delimiter) ?: continue
                val hasTrailingEmpty = rawCells.size > 1 && rawCells.last().isBlank()
                val headerCells = if (hasTrailingEmpty) rawCells.dropLast(1) else rawCells

                val columns = HdfcRowParser.matchHeaderColumns(headerCells)
                if (columns != null) {
                    return HeaderInfo(
                        lineIndex = index,
                        delimiter = delimiter,
                        hasTrailingEmptyColumn = hasTrailingEmpty,
                        columns = columns,
                    )
                }
            }
        }
        return null
    }

    private fun looksLikeRepeatedHeader(rawLine: String, header: HeaderInfo): Boolean {
        if (!rawLine.contains(header.delimiter)) return false
        val cells = splitDelimitedLine(rawLine, header.delimiter) ?: return false
        val trimmedCells = stripOptionalTrailingEmpty(cells, header)
        if (trimmedCells.size != header.columns.columnCount) return false
        return HdfcRowParser.matchHeaderColumns(trimmedCells) != null
    }

    private fun stripOptionalTrailingEmpty(cells: List<String>, header: HeaderInfo): List<String> {
        return if (
            header.hasTrailingEmptyColumn &&
            cells.size == header.columns.columnCount + 1 &&
            cells.last().isBlank()
        ) {
            cells.dropLast(1)
        } else {
            cells
        }
    }

    private fun isWrappedContinuationLine(
        trimmedLine: String,
        fieldCount: Int,
        header: HeaderInfo,
        rows: List<HdfcRowParser.IndexedTransaction>,
    ): Boolean {
        if (rows.isEmpty()) return false
        if (fieldCount >= header.columns.columnCount) return false
        return !HdfcRowParser.looksLikeDatePrefix(trimmedLine)
    }

    private fun normalizeLines(content: String): List<String> {
        return content
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
    }

    /**
     * Parses a single delimited line while respecting RFC-4180 double quotes.
     * Returns `null` if a quoted field is never closed.
     */
    internal fun splitDelimitedLine(line: String, delimiter: Char): List<String>? {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0

        while (i < line.length) {
            val ch = line[i]
            when {
                inQuotes -> {
                    if (ch == '"') {
                        val nextIsQuote = i + 1 < line.length && line[i + 1] == '"'
                        if (nextIsQuote) {
                            current.append('"')
                            i++ // Skip escaped quote
                        } else {
                            inQuotes = false
                        }
                    } else {
                        current.append(ch)
                    }
                }
                ch == delimiter -> {
                    result.add(current.toString())
                    current.setLength(0)
                }
                ch == '"' && current.isBlank() -> {
                    current.setLength(0)
                    inQuotes = true
                }
                else -> current.append(ch)
            }
            i++
        }

        if (inQuotes) return null
        result.add(current.toString())
        return result
    }

    internal fun parseAmountToPaise(raw: String, allowNegative: Boolean): Long? =
        HdfcRowParser.parseAmountToPaise(raw, allowNegative)

    internal fun classifyChannel(narration: String): PaymentChannel =
        HdfcRowParser.classifyChannel(narration)

    private data class HeaderInfo(
        val lineIndex: Int,
        val delimiter: Char,
        val hasTrailingEmptyColumn: Boolean,
        val columns: HdfcRowParser.HeaderColumns,
    )

    private companion object {
        val SUPPORTED_DELIMITERS = listOf(',', '\t')
    }
}
