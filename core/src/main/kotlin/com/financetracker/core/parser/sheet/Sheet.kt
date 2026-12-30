package com.financetracker.core.parser.sheet

/** One row as text cells. [rowNumber] is 1-based, for error messages. */
data class SheetRow(val rowNumber: Int, val cells: List<String>)

/** A worksheet, or a whole delimited file. [delimiter] is null for Excel sheets. */
data class Sheet(val rows: List<SheetRow>, val delimiter: Char? = null)

class SheetLoadException(message: String, cause: Throwable? = null) : Exception(message, cause)
