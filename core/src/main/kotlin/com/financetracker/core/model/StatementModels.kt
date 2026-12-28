package com.financetracker.core.model

import java.time.LocalDate

/**
 * Money direction for a bank statement row.
 *
 * In Kotlin, an `enum class` represents a fixed set of constants.
 */
enum class Direction {
    DEBIT,
    CREDIT,
}

/**
 * How a transaction moved money.
 *
 * Tailored for UPI-only banking plus occasional automatic loan payments
 * (cash and credit cards are intentionally out of scope).
 */
enum class PaymentChannel {
    /** Standard peer-to-peer or merchant UPI transfer. */
    UPI,

    /** Recurring UPI AutoPay mandate execution (e.g., loan EMI or subscription). */
    UPI_AUTOPAY,

    /** Bank-level automatic debit (e.g., ACH/NACH/ECS/SI loan EMI). */
    AUTO_DEBIT,

    /** Any other bank entry (salary NEFT, bank interest, charges, etc.). */
    OTHER,
}

/**
 * One parsed row from a bank statement.
 *
 * All money values are stored as integer paise (`Long`), never floating point,
 * so ₹12.50 is represented as `1250L`.
 *
 * A `data class` in Kotlin automatically generates `equals`, `hashCode`,
 * `toString`, and `copy` — great for immutable value objects and tests.
 */
data class ParsedTransaction(
    val date: LocalDate,
    val valueDate: LocalDate,
    val narration: String,
    val referenceNumber: String,
    val amountPaise: Long,
    val direction: Direction,
    val closingBalancePaise: Long,
    val channel: PaymentChannel,
) {
    init {
        require(amountPaise > 0L) {
            "Transaction amount must be positive paise, got $amountPaise"
        }
    }
}

/**
 * Describes a single row-level formatting or validation error.
 */
data class StatementRowIssue(
    val lineNumber: Int,
    val reason: String,
)

/**
 * Describes a row whose closing balance did not match the previous balance
 * adjusted by this row's debit or credit amount.
 */
data class BalanceMismatch(
    val lineNumber: Int,
    val transactionDate: LocalDate,
    val expectedClosingPaise: Long,
    val actualClosingPaise: Long,
)

/**
 * A validated statement ready for downstream duplicate checking and import.
 */
data class ParsedStatement(
    val bankName: String,
    val formatName: String,
    val transactions: List<ParsedTransaction>,
    val openingBalancePaise: Long,
    val closingBalancePaise: Long,
)

/**
 * Result of parsing a statement file.
 *
 * A `sealed interface` lets Kotlin enforce exhaustive `when` checks:
 * callers must handle success, row/format failures, AND balance mismatches.
 * A file that fails validation is rejected completely — never partially imported.
 */
sealed interface StatementParseResult {
    data class Success(val statement: ParsedStatement) : StatementParseResult

    data class BalanceMismatchFailure(
        val mismatches: List<BalanceMismatch>,
        val parsedRowCount: Int,
    ) : StatementParseResult

    data class ParseFailure(
        val reason: String,
        val issues: List<StatementRowIssue> = emptyList(),
    ) : StatementParseResult
}
