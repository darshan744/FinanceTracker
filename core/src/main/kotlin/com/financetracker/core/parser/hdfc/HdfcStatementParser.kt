package com.financetracker.core.parser.hdfc

import com.financetracker.core.model.StatementParseResult
import com.financetracker.core.parser.BinaryStatementParser

/**
 * Unified entry point for parsing HDFC statements across delimited text
 * (`.txt`, `.csv`, `.tsv`) and binary Excel (`.xls`, `.xlsx`) files.
 *
 * Format selection is based strictly on file magic bytes rather than filename
 * extension so Android Storage Access Framework URIs without extensions — and
 * bank exports that mislabel delimited text with `.xls` — parse reliably.
 */
class HdfcStatementParser(
    private val excelParser: HdfcExcelParser = HdfcExcelParser(),
    private val delimitedParser: HdfcDelimitedParser = HdfcDelimitedParser(),
) : BinaryStatementParser {
    override val bankName: String = "HDFC Bank"
    override val formatName: String = "Delimited Text / Excel (.xls/.xlsx)"

    override fun canParse(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        return if (excelParser.isExcelContainer(bytes)) {
            excelParser.canParse(bytes)
        } else {
            delimitedParser.canParse(bytes.toString(Charsets.UTF_8))
        }
    }

    override fun parse(bytes: ByteArray): StatementParseResult {
        if (bytes.isEmpty()) {
            return StatementParseResult.ParseFailure("Statement file is empty.")
        }

        // Route binary Excel containers straight to HdfcExcelParser so corrupted
        // or password-protected spreadsheets return crisp errors instead of being
        // decoded as garbled UTF-8 text.
        if (excelParser.isExcelContainer(bytes)) {
            return excelParser.parse(bytes)
        }

        val content = bytes.toString(Charsets.UTF_8)
        if (!delimitedParser.canParse(content)) {
            return StatementParseResult.ParseFailure(
                "File does not look like an HDFC delimited text or Excel (.xls/.xlsx) statement."
            )
        }
        return delimitedParser.parse(content)
    }
}
