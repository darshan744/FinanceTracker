package com.financetracker.core.parser

import com.financetracker.core.model.StatementParseResult

/**
 * Common contract implemented by every bank and file format parser.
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
