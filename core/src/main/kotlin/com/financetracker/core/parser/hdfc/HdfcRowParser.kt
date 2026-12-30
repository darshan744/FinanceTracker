package com.financetracker.core.parser.hdfc

import com.financetracker.core.model.BalanceMismatch
import com.financetracker.core.model.Direction
import com.financetracker.core.model.ParsedStatement
import com.financetracker.core.model.ParsedTransaction
import com.financetracker.core.model.PaymentChannel
import com.financetracker.core.model.StatementParseResult
import com.financetracker.core.model.StatementRowIssue
import java.time.DateTimeException
import java.time.LocalDate

/**
 * Shared, format-agnostic HDFC statement column matching, row validation,
 * integer-paise amount parsing, channel classification, and balance reconciliation.
 *
 * Reused by both [HdfcDelimitedParser] and [HdfcExcelParser] so validation rules
 * never drift between text and spreadsheet imports.
 */
internal object HdfcRowParser {

    data class HeaderColumns(
        val columnCount: Int,
        val dateIndex: Int,
        val narrationIndex: Int,
        val valueDateIndex: Int?,
        val debitIndex: Int,
        val creditIndex: Int,
        val referenceIndex: Int?,
        val closingBalanceIndex: Int,
    )

    data class IndexedTransaction(
        val lineNumber: Int,
        val transaction: ParsedTransaction,
    )

    sealed interface RowResult {
        data class Parsed(val transaction: ParsedTransaction) : RowResult
        data class Invalid(val issue: StatementRowIssue) : RowResult
    }

    fun matchHeaderColumns(headerCells: List<String>): HeaderColumns? {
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

        return HeaderColumns(
            columnCount = headerCells.size,
            dateIndex = dateIndex,
            narrationIndex = narrationIndex,
            valueDateIndex = valueDateIndex,
            debitIndex = debitIndex,
            creditIndex = creditIndex,
            referenceIndex = referenceIndex,
            closingBalanceIndex = closingBalanceIndex,
        )
    }

    fun parseRow(
        lineNumber: Int,
        fields: List<String>,
        columns: HeaderColumns,
    ): RowResult {
        val dateRaw = fields.getOrNull(columns.dateIndex)?.trim().orEmpty()
        val date = parseDate(dateRaw)
            ?: return RowResult.Invalid(
                StatementRowIssue(lineNumber, "Invalid transaction date: '$dateRaw'.")
            )

        val valueDate = if (columns.valueDateIndex != null) {
            val valueDateRaw = fields.getOrNull(columns.valueDateIndex)?.trim().orEmpty()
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
        val narration = fields.getOrNull(columns.narrationIndex)?.trim().orEmpty()
        if (narration.isEmpty()) {
            return RowResult.Invalid(StatementRowIssue(lineNumber, "Narration is empty."))
        }

        val rawReference = columns.referenceIndex?.let { fields.getOrNull(it)?.trim() }.orEmpty()
        val referenceNumber = if (rawReference == "-") "" else rawReference

        val debitRaw = fields.getOrNull(columns.debitIndex)?.trim().orEmpty()
        val creditRaw = fields.getOrNull(columns.creditIndex)?.trim().orEmpty()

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

        val closingRaw = fields.getOrNull(columns.closingBalanceIndex)?.trim().orEmpty()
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

    fun finalizeStatement(
        bankName: String,
        formatName: String,
        parsedRows: List<IndexedTransaction>,
        issues: List<StatementRowIssue>,
    ): StatementParseResult {
        if (issues.isNotEmpty()) {
            return StatementParseResult.ParseFailure(
                reason = "Statement contains ${issues.size} invalid row(s); nothing was imported.",
                issues = issues,
            )
        }

        if (parsedRows.isEmpty()) {
            return StatementParseResult.ParseFailure(
                "Statement header found, but no transactions were present."
            )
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

    fun reconcileBalances(rows: List<IndexedTransaction>): List<BalanceMismatch> {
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

    fun computeOpeningBalancePaise(first: ParsedTransaction): Long {
        return when (first.direction) {
            Direction.DEBIT -> first.closingBalancePaise + first.amountPaise
            Direction.CREDIT -> first.closingBalancePaise - first.amountPaise
        }
    }

    fun isFooterText(trimmedText: String): Boolean {
        val upper = trimmedText.uppercase()
        return trimmedText.startsWith("***") ||
            trimmedText.startsWith("---") ||
            trimmedText.startsWith("===") ||
            upper.startsWith("STATEMENT SUMMARY") ||
            upper.startsWith("OPENING BALANCE") ||
            upper.startsWith("GENERATED ON") ||
            upper.startsWith("END OF STATEMENT")
    }

    fun looksLikeDatePrefix(trimmedText: String): Boolean {
        return DATE_PREFIX_REGEX.containsMatchIn(trimmedText)
    }

    fun parseOptionalPositiveAmount(raw: String): Long? {
        if (raw.isEmpty() || raw == "-") return 0L
        return parseAmountToPaise(raw, allowNegative = false)
    }

    /**
     * Converts a decimal rupee string (e.g. `"1,00,000.50"`) into integer paise (`10000050L`).
     * Never uses `Double` or `Float`, avoiding binary rounding errors.
     */
    fun parseAmountToPaise(raw: String, allowNegative: Boolean): Long? {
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

    fun parseDate(raw: String): LocalDate? {
        val trimmed = raw.trim()
        val match = DATE_REGEX.matchEntire(trimmed) ?: return null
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
    fun classifyChannel(narration: String): PaymentChannel {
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

    private fun normalizeHeaderName(raw: String): String {
        return raw.lowercase().replace(NON_ALNUM_REGEX, "")
    }

    private val DATE_HEADERS = setOf("date", "txndate", "transactiondate")
    private val NARRATION_HEADERS = setOf("narration", "description")
    private val VALUE_DATE_HEADERS = setOf("valuedat", "valuedt", "valuedate")
    private val DEBIT_HEADERS = setOf("debitamount", "withdrawalamt", "debit", "withdrawal")
    private val CREDIT_HEADERS = setOf("creditamount", "depositamt", "credit", "deposit")
    private val REFERENCE_HEADERS = setOf("chqrefnumber", "chqrefno", "refnumber", "referencenumber")
    private val CLOSING_BALANCE_HEADERS = setOf("closingbalance", "balance")

    private val MANDATE_KEYWORDS = listOf(
        "AUTOPAY",
        "AUTO PAY",
        "MANDATE",
        "EMANDATE",
        "E-MANDATE",
        "RECURRING",
    )
    private val AUTO_DEBIT_PREFIXES = listOf("ACH D-", "ACH-", "ACH ", "NACH", "ECS", "SI-", "SI ")
    private val AUTO_DEBIT_KEYWORDS = listOf("AUTO DEBIT", "AUTODEBIT")

    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")
    private val DATE_REGEX = Regex("""^(\d{2})[/-](\d{2})[/-](\d{2}|\d{4})$""")
    private val DATE_PREFIX_REGEX = Regex("""^"?\d{2}[/-]\d{2}[/-]\d{2,4}""")
    private val AMOUNT_REGEX = Regex("""^(\d+)(?:\.(\d{1,2}))?$""")
}
