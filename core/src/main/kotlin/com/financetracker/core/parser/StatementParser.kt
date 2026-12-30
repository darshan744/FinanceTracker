package com.financetracker.core.parser

import com.financetracker.core.model.StatementParseResult

/**
 * Common contract for every bank statement parser. It takes raw bytes so one
 * contract covers text and workbook formats.
 */
interface BinaryStatementParser {
    /** Display name of the bank, e.g. `"HDFC Bank"`. */
    val bankName: String

    /** Display name of the file format, e.g. `"Excel (.xls/.xlsx)"`. */
    val formatName: String

    /**
     * Quick check to decide whether this parser recognizes the binary payload.
     * Should be fast and side-effect free.
     */
    fun canParse(bytes: ByteArray): Boolean

    /**
     * Parses and validates the entire statement payload.
     * Returns [StatementParseResult.Success] only if every row parses cleanly
     * and the running closing balances reconcile.
     */
    fun parse(bytes: ByteArray): StatementParseResult
}
