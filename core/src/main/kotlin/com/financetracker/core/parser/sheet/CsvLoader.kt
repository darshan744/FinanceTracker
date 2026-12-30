package com.financetracker.core.parser.sheet

import java.io.IOException
import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVParser

/** Loads comma- or tab-delimited text using Apache Commons CSV. */
object CsvLoader {
    fun load(bytes: ByteArray, delimiter: Char): Sheet {
        val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val format = CSVFormat.DEFAULT.builder()
            .setDelimiter(delimiter)
            .setIgnoreEmptyLines(false)
            .build()
        try {
            CSVParser.parse(text, format).use { parser ->
                val rows = mutableListOf<SheetRow>()
                var previousEndLine = 0L
                for (record in parser) {
                    // A quoted field may span lines, so report the line where the record starts.
                    rows.add(SheetRow((previousEndLine + 1).toInt(), record.toList()))
                    previousEndLine = parser.currentLineNumber
                }
                return Sheet(rows, delimiter)
            }
        } catch (e: IOException) {
            throw SheetLoadException("Could not read the text file (check for an unclosed quote): ${e.message}", e)
        } catch (e: RuntimeException) {
            // Iteration wraps read errors in an unchecked exception.
            throw SheetLoadException("Could not read the text file (check for an unclosed quote): ${e.message}", e)
        }
    }
}
