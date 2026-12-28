package com.financetracker.core.parser.hdfc

import com.financetracker.core.model.BalanceMismatch
import com.financetracker.core.model.Direction
import com.financetracker.core.model.ParsedStatement
import com.financetracker.core.model.ParsedTransaction
import com.financetracker.core.model.PaymentChannel
import com.financetracker.core.model.StatementParseResult
import com.financetracker.core.model.StatementRowIssue
import com.financetracker.core.parser.StatementParser
import java.time.DateTimeException
import java.time.LocalDate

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

        val parsedRows = mutableListOf<IndexedTransaction>()
        val issues = mutableListOf<StatementRowIssue>()

        for (index in (header.lineIndex + 1) until lines.size) {
            val lineNumber = index + 1 // 1-based line number for human-readable errors
            val rawLine = lines[index]
            val trimmedLine = rawLine.trim()

            if (trimmedLine.isEmpty()) continue
            if (isFooterLine(trimmedLine)) break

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

            val rowResult = parseRow(lineNumber, normalizedFields, header)
            when (rowResult) {
                is RowResult.Parsed -> parsedRows.add(IndexedTransaction(lineNumber, rowResult.transaction))
                is RowResult.Invalid -> issues.add(rowResult.issue)
            }
        }

        if (issues.isNotEmpty()) {
            return StatementParseResult.ParseFailure(
                reason = "Statement contains ${issues.size} invalid row(s); nothing was imported.",
                issues = issues,
            )
        }

        if (parsedRows.isEmpty()) {
            return StatementParseResult.ParseFailure("Statement header found, but no transactions were present.")
        }

        val openingBalancePaise = computeOpeningBalancePaise(parsedRows.first().transaction)
        val mismatches = reconcileBalances(parsedRows)
        if (mismatches.isNotEmpty()) {
            return StatementParseResult.BalanceMismatchFailure(
                mismatches = mismatches,
                parsedRowCount = parsedRows.size,
            )
        }

        val transactions = parsedRows.map { it.transaction }
        return StatementParseResult.Success(
            ParsedStatement(
                bankName = bankName,
                formatName = formatName,
                transactions = transactions,
                openingBalancePaise = openingBalancePaise,
                closingBalancePaise = transactions.last().closingBalancePaise,
            )
        )
    }

    private fun parseRow(
        lineNumber: Int,
        rawFields: List<String>,
        header: HeaderInfo,
    ): RowResult {
        val alignedFields = alignFields(rawFields, header)
            ?: return RowResult.Invalid(
                StatementRowIssue(
                    lineNumber = lineNumber,
                    reason = "Expected ${header.columnCount} columns, got ${rawFields.size}.",
                )
            )

        val dateRaw = alignedFields[header.dateIndex].trim()
        val date = parseDate(dateRaw)
            ?: return RowResult.Invalid(
                StatementRowIssue(lineNumber, "Invalid transaction date: '$dateRaw'.")
            )

        val valueDate = if (header.valueDateIndex != null) {
            val valueDateRaw = alignedFields[header.valueDateIndex].trim()
            if (valueDateRaw.isEmpty()) {
                date
            } else {
                parseDate(valueDateRaw)
                    ?: return RowResult.Invalid(
                        StatementRowIssue(lineNumber, "Invalid value date: '$valueDateRaw'.")
                    )
            }
        } else {
            date
        }

        // Preserve original narration text; only trim surrounding cell whitespace.
        val narration = alignedFields[header.narrationIndex].trim()
        if (narration.isEmpty()) {
            return RowResult.Invalid(StatementRowIssue(lineNumber, "Narration is empty."))
        }

        val rawReference = header.referenceIndex?.let { alignedFields[it].trim() }.orEmpty()
        val referenceNumber = if (rawReference == "-") "" else rawReference

        val debitRaw = alignedFields[header.debitIndex].trim()
        val creditRaw = alignedFields[header.creditIndex].trim()

        val debitPaise = parseOptionalPositiveAmount(debitRaw)
            ?: return RowResult.Invalid(
                StatementRowIssue(lineNumber, "Invalid debit amount: '$debitRaw'.")
            )
        val creditPaise = parseOptionalPositiveAmount(creditRaw)
            ?: return RowResult.Invalid(
                StatementRowIssue(lineNumber, "Invalid credit amount: '$creditRaw'.")
            )

        val (amountPaise, direction) = when {
            debitPaise > 0L && creditPaise > 0L -> return RowResult.Invalid(
                StatementRowIssue(lineNumber, "Both debit and credit amounts are populated.")
            )
            debitPaise == 0L && creditPaise == 0L -> return RowResult.Invalid(
                StatementRowIssue(lineNumber, "Neither debit nor credit amount is populated.")
            )
            debitPaise > 0L -> debitPaise to Direction.DEBIT
            else -> creditPaise to Direction.CREDIT
        }

        val closingRaw = alignedFields[header.closingBalanceIndex].trim()
        val closingBalancePaise = parseAmountToPaise(closingRaw, allowNegative = true)
            ?: return RowResult.Invalid(
                StatementRowIssue(lineNumber, "Invalid closing balance: '$closingRaw'.")
            )

        return RowResult.Parsed(
            ParsedTransaction(
                date = date,
                valueDate = valueDate,
                narration = narration,
                referenceNumber = referenceNumber,
                amountPaise = amountPaise,
                direction = direction,
                closingBalancePaise = closingBalancePaise,
                channel = classifyChannel(narration),
            )
        )
    }

    /**
     * Reconciles running balances from row 2 onward using each row's exact source line number.
     */
    private fun reconcileBalances(rows: List<IndexedTransaction>): List<BalanceMismatch> {
        val mismatches = mutableListOf<BalanceMismatch>()
        for (i in 1 until rows.size) {
            val previous = rows[i - 1].transaction
            val currentRow = rows[i]
            val current = currentRow.transaction
            val delta = when (current.direction) {
                Direction.CREDIT -> current.amountPaise
                Direction.DEBIT -> -current.amountPaise
            }
            val expectedClosing = previous.closingBalancePaise + delta
            if (expectedClosing != current.closingBalancePaise) {
                mismatches.add(
                    BalanceMismatch(
                        lineNumber = currentRow.lineNumber,
                        transactionDate = current.date,
                        expectedClosingPaise = expectedClosing,
                        actualClosingPaise = current.closingBalancePaise,
                    )
                )
            }
        }
        return mismatches
    }

    private fun computeOpeningBalancePaise(first: ParsedTransaction): Long {
        return when (first.direction) {
            Direction.DEBIT -> first.closingBalancePaise + first.amountPaise
            Direction.CREDIT -> first.closingBalancePaise - first.amountPaise
        }
    }

    /**
     * Re-joins excess comma-separated tokens back into the Narration column.
     *
     * HDFC's delimited text export sometimes writes unquoted commas inside a narration
     * (for example: `UPI-TEA, SNACKS CORNER-...`), which pushes later columns right.
     */
    private fun alignFields(rawFields: List<String>, header: HeaderInfo): List<String>? {
        if (rawFields.size == header.columnCount) return rawFields
        if (rawFields.size < header.columnCount) return null
        if (header.delimiter != ',') return null

        val extraCount = rawFields.size - header.columnCount
        val mergeStart = header.narrationIndex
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

                val header = matchHeaderColumns(index, delimiter, headerCells, hasTrailingEmpty)
                if (header != null) return header
            }
        }
        return null
    }

    private fun matchHeaderColumns(
        lineIndex: Int,
        delimiter: Char,
        headerCells: List<String>,
        hasTrailingEmptyColumn: Boolean,
    ): HeaderInfo? {
        val normalized = headerCells.map(::normalizeHeaderName)

        val dateIndex = normalized.indexOfFirst { it in DATE_HEADERS }
        val narrationIndex = normalized.indexOfFirst { it in NARRATION_HEADERS }
        val debitIndex = normalized.indexOfFirst { it in DEBIT_HEADERS }
        val creditIndex = normalized.indexOfFirst { it in CREDIT_HEADERS }
        val closingBalanceIndex = normalized.indexOfFirst { it in CLOSING_BALANCE_HEADERS }

        if (
            dateIndex < 0 ||
            narrationIndex < 0 ||
            debitIndex < 0 ||
            creditIndex < 0 ||
            closingBalanceIndex < 0
        ) {
            return null
        }

        val valueDateIndex = normalized.indexOfFirst { it in VALUE_DATE_HEADERS }.takeIf { it >= 0 }
        val referenceIndex = normalized.indexOfFirst { it in REFERENCE_HEADERS }.takeIf { it >= 0 }

        return HeaderInfo(
            lineIndex = lineIndex,
            delimiter = delimiter,
            columnCount = headerCells.size,
            hasTrailingEmptyColumn = hasTrailingEmptyColumn,
            dateIndex = dateIndex,
            narrationIndex = narrationIndex,
            valueDateIndex = valueDateIndex,
            debitIndex = debitIndex,
            creditIndex = creditIndex,
            referenceIndex = referenceIndex,
            closingBalanceIndex = closingBalanceIndex,
        )
    }

    private fun looksLikeRepeatedHeader(rawLine: String, header: HeaderInfo): Boolean {
        if (!rawLine.contains(header.delimiter)) return false
        val cells = splitDelimitedLine(rawLine, header.delimiter) ?: return false
        val trimmedCells = stripOptionalTrailingEmpty(cells, header)
        if (trimmedCells.size != header.columnCount) return false
        return matchHeaderColumns(-1, header.delimiter, trimmedCells, false) != null
    }

    private fun stripOptionalTrailingEmpty(cells: List<String>, header: HeaderInfo): List<String> {
        return if (
            header.hasTrailingEmptyColumn &&
            cells.size == header.columnCount + 1 &&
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
        rows: List<IndexedTransaction>,
    ): Boolean {
        if (rows.isEmpty()) return false
        if (fieldCount >= header.columnCount) return false
        return !DATE_PREFIX_REGEX.containsMatchIn(trimmedLine)
    }

    private fun isFooterLine(trimmedLine: String): Boolean {
        val upper = trimmedLine.uppercase()
        return trimmedLine.startsWith("***") ||
            trimmedLine.startsWith("---") ||
            trimmedLine.startsWith("===") ||
            upper.startsWith("STATEMENT SUMMARY") ||
            upper.startsWith("OPENING BALANCE") ||
            upper.startsWith("GENERATED ON") ||
            upper.startsWith("END OF STATEMENT")
    }

    private fun normalizeLines(content: String): List<String> {
        return content
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
    }

    private fun normalizeHeaderName(raw: String): String {
        return raw.lowercase().replace(NON_ALNUM_REGEX, "")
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

    private fun parseOptionalPositiveAmount(raw: String): Long? {
        if (raw.isEmpty() || raw == "-") return 0L
        return parseAmountToPaise(raw, allowNegative = false)
    }

    /**
     * Converts a decimal rupee string (e.g. `"1,00,000.50"`) into integer paise (`10000050L`).
     * Never uses `Double` or `Float`, avoiding binary rounding errors.
     */
    internal fun parseAmountToPaise(raw: String, allowNegative: Boolean): Long? {
        val cleaned = raw.trim().replace(",", "")
        if (cleaned.isEmpty()) return null

        val isNegative = cleaned.startsWith("-")
        if (isNegative && !allowNegative) return null

        val unsigned = if (isNegative) cleaned.substring(1) else cleaned
        val match = AMOUNT_REGEX.matchEntire(unsigned) ?: return null

        val rupeesPart = match.groupValues[1].toLongOrNull() ?: return null
        val fractionRaw = match.groupValues[2]
        val paisePart = when (fractionRaw.length) {
            0 -> 0L
            1 -> fractionRaw.toLong() * 10L
            2 -> fractionRaw.toLong()
            else -> return null
        }

        if (rupeesPart > (Long.MAX_VALUE - paisePart) / 100L) return null
        val total = rupeesPart * 100L + paisePart
        return if (isNegative) -total else total
    }

    private fun parseDate(raw: String): LocalDate? {
        val match = DATE_REGEX.matchEntire(raw.trim()) ?: return null
        val day = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val yearText = match.groupValues[3]
        val year = if (yearText.length == 2) {
            2000 + (yearText.toIntOrNull() ?: return null)
        } else {
            yearText.toIntOrNull() ?: return null
        }

        return try {
            LocalDate.of(year, month, day)
        } catch (_: DateTimeException) {
            null
        }
    }

    /**
     * Classifies a transaction's payment channel from its narration.
     * Built for UPI-only usage plus occasional automatic loan payments.
     */
    internal fun classifyChannel(narration: String): PaymentChannel {
        val upper = narration.trim().uppercase()
        val isUpi = upper.startsWith("UPI-") || upper.startsWith("UPI/") || upper.startsWith("UPI ")
        val isMandate = MANDATE_KEYWORDS.any { upper.contains(it) }

        return when {
            isUpi && isMandate -> PaymentChannel.UPI_AUTOPAY
            isUpi -> PaymentChannel.UPI
            AUTO_DEBIT_PREFIXES.any { upper.startsWith(it) } ||
                AUTO_DEBIT_KEYWORDS.any { upper.contains(it) } -> PaymentChannel.AUTO_DEBIT
            else -> PaymentChannel.OTHER
        }
    }

    private data class HeaderInfo(
        val lineIndex: Int,
        val delimiter: Char,
        val columnCount: Int,
        val hasTrailingEmptyColumn: Boolean,
        val dateIndex: Int,
        val narrationIndex: Int,
        val valueDateIndex: Int?,
        val debitIndex: Int,
        val creditIndex: Int,
        val referenceIndex: Int?,
        val closingBalanceIndex: Int,
    )

    private data class IndexedTransaction(
        val lineNumber: Int,
        val transaction: ParsedTransaction,
    )

    private sealed interface RowResult {
        data class Parsed(val transaction: ParsedTransaction) : RowResult
        data class Invalid(val issue: StatementRowIssue) : RowResult
    }

    private companion object {
        val SUPPORTED_DELIMITERS = listOf(',', '\t')

        val DATE_HEADERS = setOf("date", "txndate", "transactiondate")
        val NARRATION_HEADERS = setOf("narration", "description")
        val VALUE_DATE_HEADERS = setOf("valuedat", "valuedt", "valuedate")
        val DEBIT_HEADERS = setOf("debitamount", "withdrawalamt", "debit", "withdrawal")
        val CREDIT_HEADERS = setOf("creditamount", "depositamt", "credit", "deposit")
        val REFERENCE_HEADERS = setOf("chqrefnumber", "chqrefno", "refnumber", "referencenumber")
        val CLOSING_BALANCE_HEADERS = setOf("closingbalance", "balance")

        val MANDATE_KEYWORDS = listOf(
            "AUTOPAY",
            "AUTO PAY",
            "MANDATE",
            "EMANDATE",
            "E-MANDATE",
            "RECURRING",
        )
        val AUTO_DEBIT_PREFIXES = listOf("ACH D-", "ACH-", "ACH ", "NACH", "ECS", "SI-", "SI ")
        val AUTO_DEBIT_KEYWORDS = listOf("AUTO DEBIT", "AUTODEBIT")

        val NON_ALNUM_REGEX = Regex("[^a-z0-9]")
        val DATE_REGEX = Regex("""^(\d{2})[/-](\d{2})[/-](\d{2}|\d{4})$""")
        val DATE_PREFIX_REGEX = Regex("""^"?\d{2}[/-]\d{2}[/-]\d{2,4}""")
        val AMOUNT_REGEX = Regex("""^(\d+)(?:\.(\d{1,2}))?$""")
    }
}
