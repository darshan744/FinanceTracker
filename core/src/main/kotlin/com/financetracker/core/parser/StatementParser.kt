package com.financetracker.core.parser

import com.financetracker.core.model.StatementParseResult

/**
 * Common contract implemented by every bank and text file format parser.
 *
 * Keeping each parser behind this small interface means adding another bank
 * or format later (for example, HDFC PDF) does not touch existing parsers.
 */
interface StatementParser {
    /** Display name of the bank, e.g. `"HDFC Bank"`. */
    val bankName: String

    /** Display name of the file format, e.g. `"Delimited Text"`. */
    val formatName: String

    /**
     * Quick check to decide whether this parser recognizes the file header.
     * Should be fast and side-effect free.
     */
    fun canParse(content: String): Boolean

    /**
     * Parses and validates the entire statement content.
     * Returns [StatementParseResult.Success] only if every row parses cleanly
     * and the running closing balances reconcile.
     */
    fun parse(content: String): StatementParseResult
}

/**
 * Contract for parsers that inspect raw binary bytes (such as `.xls` and `.xlsx`
 * workbooks, or unified format dispatchers).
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
