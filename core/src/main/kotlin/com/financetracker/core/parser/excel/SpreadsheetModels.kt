package com.financetracker.core.parser.excel

import java.math.BigDecimal
import java.math.MathContext
import java.time.DateTimeException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.floor

/**
 * One non-empty row extracted from a spreadsheet worksheet.
 *
 * [rowNumber] is 1-based to match Excel's visible row labels so parse failures
 * and balance mismatch errors point to the exact row the user sees.
 */
data class SpreadsheetRow(
    val rowNumber: Int,
    val cells: List<String>,
)

/**
 * One worksheet extracted from an `.xls` or `.xlsx` workbook.
 */
data class SpreadsheetSheet(
    val name: String,
    val rows: List<SpreadsheetRow>,
)

/**
 * Result of reading a binary Excel workbook into cell text rows.
 */
sealed interface SpreadsheetReadResult {
    data class Success(val sheets: List<SpreadsheetSheet>) : SpreadsheetReadResult
    data class Failure(val reason: String) : SpreadsheetReadResult
}

/**
 * Shared Excel serial-date, date-format detection, and numeric-cell helpers.
 *
 * Pure JDK/Kotlin with zero Android or third-party dependencies.
 */
internal object ExcelValueFormatter {
    private val DATE_OUTPUT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    // In Excel's 1900 date system:
    //   serial 1  = 1900-01-01 (1899-12-31 + 1)
    //   serial 59 = 1900-02-28
    //   serial 60 = non-existent 1900-02-29 (Lotus 1-2-3 leap-year bug)
    //   serial 61 = 1900-03-01 (1899-12-30 + 61)
    private val EPOCH_1899_12_31: LocalDate = LocalDate.of(1899, 12, 31)
    private val EPOCH_1899_12_30: LocalDate = LocalDate.of(1899, 12, 30)
    private val EPOCH_1904_01_01: LocalDate = LocalDate.of(1904, 1, 1)

    // Excel built-in date/datetime number format IDs (ECMA-376 §18.8.30).
    // Excludes pure time formats (18-21, 45-47) so times aren't misread as 1900 dates.
    private val BUILTIN_DATE_FORMAT_IDS: Set<Int> = setOf(
        14, 15, 16, 17, 22,
        27, 28, 29, 30, 31, 32, 33, 34, 35, 36,
        50, 51, 52, 53, 54, 55, 56, 57, 58,
    )

    // 15 significant digits matches Excel's own numeric precision and eliminates
    // cached formula IEEE-754 drift (e.g. 99814.49999999999 -> "99814.5") while
    // keeping genuine 3-decimal amounts (e.g. 12.345) intact for strict rejection.
    private val EXCEL_MATH_CONTEXT = MathContext(15)

    private val BRACKET_SECTION_REGEX = Regex("""\[[^\]]*]""")
    private val QUOTED_LITERAL_REGEX = Regex(""""[^"]*"""")
    private val ESCAPED_CHAR_REGEX = Regex("""\\.""")
    private val COLOR_OR_LOCALE_CLEAN_REGEX = Regex("""_.""")
    private val STAR_FILL_REGEX = Regex("""\*.""")

    /**
     * Checks magic bytes for a ZIP container (`.xlsx` / OOXML).
     */
    fun isZipSignature(bytes: ByteArray): Boolean {
        return bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (
                (bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()) ||
                    (bytes[2] == 0x05.toByte() && bytes[3] == 0x06.toByte()) ||
                    (bytes[2] == 0x07.toByte() && bytes[3] == 0x08.toByte())
                )
    }

    /**
     * Checks magic bytes for an OLE2 / Compound File Binary Format container
     * (`.xls` BIFF8, or password-protected `.xlsx`).
     */
    fun isOle2Signature(bytes: ByteArray): Boolean {
        return bytes.size >= 8 &&
            bytes[0] == 0xD0.toByte() &&
            bytes[1] == 0xCF.toByte() &&
            bytes[2] == 0x11.toByte() &&
            bytes[3] == 0xE0.toByte() &&
            bytes[4] == 0xA1.toByte() &&
            bytes[5] == 0xB1.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0xE1.toByte()
    }

    fun isDateFormat(numFmtId: Int, customFormats: Map<Int, String>): Boolean {
        if (numFmtId in BUILTIN_DATE_FORMAT_IDS) return true
        val formatCode = customFormats[numFmtId] ?: return false
        return isCustomDateFormatCode(formatCode)
    }

    internal fun isCustomDateFormatCode(formatCode: String): Boolean {
        val positiveSection = formatCode.substringBefore(';')
        val stripped = positiveSection
            .replace(QUOTED_LITERAL_REGEX, "")
            .replace(BRACKET_SECTION_REGEX, "")
            .replace(ESCAPED_CHAR_REGEX, "")
            .replace(COLOR_OR_LOCALE_CLEAN_REGEX, "")
            .replace(STAR_FILL_REGEX, "")
            .lowercase()

        if (stripped.isBlank()) return false

        // Reject pure time formats like "hh:mm:ss" or "h:mm AM/PM".
        // 'd' or 'y' always indicate a calendar date; 'm' indicates month when
        // not part of an hours/minutes/seconds format.
        if (stripped.contains('d') || stripped.contains('y')) return true
        if (stripped.contains('m') && !stripped.contains('h') && !stripped.contains('s')) return true
        return false
    }

    fun excelSerialToLocalDate(serial: Double, use1904Epoch: Boolean): LocalDate? {
        if (!serial.isFinite() || serial < 0.0) return null
        val wholeDays = floor(serial).toLong()
        if (wholeDays > 2_958_465L) return null // Beyond year 9999

        return try {
            if (use1904Epoch) {
                EPOCH_1904_01_01.plusDays(wholeDays)
            } else {
                when {
                    wholeDays < 1L -> null
                    wholeDays == 60L -> null // Excel's bogus 1900-02-29
                    wholeDays < 60L -> EPOCH_1899_12_31.plusDays(wholeDays)
                    else -> EPOCH_1899_12_30.plusDays(wholeDays)
                }
            }
        } catch (_: DateTimeException) {
            null
        }
    }

    fun formatDateCell(serial: Double, use1904Epoch: Boolean): String {
        val date = excelSerialToLocalDate(serial, use1904Epoch) ?: return formatNumberCell(serial)
        return date.format(DATE_OUTPUT_FORMAT)
    }

    /**
     * Converts an ISO-8601 date/datetime string (from OOXML `t="d"` cells) into `dd/MM/yyyy`.
     */
    fun formatIsoDateCell(raw: String): String {
        val datePart = raw.trim().substringBefore('T').substringBefore(' ')
        return try {
            LocalDate.parse(datePart).format(DATE_OUTPUT_FORMAT)
        } catch (_: DateTimeException) {
            raw.trim()
        }
    }

    /**
     * Formats a raw Excel numeric value into plain decimal text without scientific
     * notation or trailing `.0`.
     */
    fun formatNumberCell(value: Double): String {
        if (!value.isFinite()) return ""
        if (value == 0.0) return "0"
        return BigDecimal(value, EXCEL_MATH_CONTEXT).stripTrailingZeros().toPlainString()
    }

    /**
     * Formats a numeric text string from OOXML `<v>` (e.g. `"1.23E5"` or `"99814.49999999999"`).
     */
    fun formatNumericText(raw: String, isDateStyle: Boolean, use1904Epoch: Boolean): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val asDouble = trimmed.toDoubleOrNull() ?: return trimmed
        if (!asDouble.isFinite()) return ""

        if (isDateStyle) {
            return formatDateCell(asDouble, use1904Epoch)
        }

        // Preserve exact integer strings (e.g., 16+ digit Chq/Ref numbers) without
        // round-tripping through IEEE-754 double when no exponent is present.
        if (trimmed.all { it.isDigit() } || (trimmed.startsWith('-') && trimmed.drop(1).all { it.isDigit() })) {
            return trimmed
        }

        return try {
            BigDecimal(trimmed).round(EXCEL_MATH_CONTEXT).stripTrailingZeros().toPlainString()
        } catch (_: NumberFormatException) {
            formatNumberCell(asDouble)
        }
    }

    /**
     * Converts an Excel cell reference like `"AB12"` to a 0-based column index (`27`).
     * Returns `null` if the reference does not start with column letters.
     */
    fun parseColumnIndex(cellRef: String): Int? {
        if (cellRef.isEmpty()) return null
        var index = 0
        var sawLetter = false
        for (ch in cellRef) {
            val upper = ch.uppercaseChar()
            if (upper in 'A'..'Z') {
                sawLetter = true
                index = index * 26 + (upper - 'A' + 1)
                if (index > 16_384) return null // Max Excel column count (XFD)
            } else {
                break
            }
        }
        return if (sawLetter) index - 1 else null
    }

    /**
     * Converts a BIFF error code byte into its Excel display token.
     */
    fun formatErrorCode(code: Int): String = when (code) {
        0x00 -> "#NULL!"
        0x07 -> "#DIV/0!"
        0x0F -> "#VALUE!"
        0x17 -> "#REF!"
        0x1D -> "#NAME?"
        0x24 -> "#NUM!"
        0x2A -> "#N/A"
        else -> "#ERR!"
    }
}
