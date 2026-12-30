package com.financetracker.core.parser.excel

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/**
 * Pure-Kotlin reader for legacy binary Excel 97–2003 (`.xls` / BIFF8) workbooks.
 *
 * Sits on top of [Ole2CompoundFileReader] with zero third-party or Android
 * dependencies. Handles `SST` with `CONTINUE` record splitting (including
 * compressed/UTF-16LE encoding switches mid-string), `LABELSST`, `LABEL`,
 * `RSTRING`, `NUMBER`, `RK`, `MULRK`, `FORMULA` + cached `STRING`, `BOOLERR`,
 * `FORMAT`, `XF`, `DATEMODE` (1900/1904), `CODEPAGE`, and `BOUNDSHEET`.
 */
object XlsReader {
    private const val BIFF_VERSION_8 = 0x0600

    private const val SUBSTREAM_WORKBOOK_GLOBALS = 0x0005
    private const val SUBSTREAM_WORKSHEET = 0x0010

    // BIFF8 record IDs (MS-XLS)
    private const val REC_FORMULA = 0x0006
    private const val REC_EOF = 0x000A
    private const val REC_DATEMODE = 0x0022
    private const val REC_FILEPASS = 0x002F
    private const val REC_CONTINUE = 0x003C
    private const val REC_CODEPAGE = 0x0042
    private const val REC_BOUNDSHEET = 0x0085
    private const val REC_MULRK = 0x00BD
    private const val REC_RSTRING = 0x00D6
    private const val REC_XF = 0x00E0
    private const val REC_SST = 0x00FC
    private const val REC_LABELSST = 0x00FD
    private const val REC_NUMBER = 0x0203
    private const val REC_LABEL = 0x0204
    private const val REC_BOOLERR = 0x0205
    private const val REC_STRING = 0x0207
    private const val REC_SHRFMLA = 0x04BC
    private const val REC_ARRAY = 0x0221
    private const val REC_TABLE = 0x0236
    private const val REC_RK = 0x027E
    private const val REC_FORMAT = 0x041E
    private const val REC_BOF = 0x0809

    private const val MAX_SST_STRINGS = 1_000_000
    private const val MAX_ROWS_PER_SHEET = 500_000

    fun read(bytes: ByteArray): SpreadsheetReadResult {
        if (bytes.isEmpty()) {
            return SpreadsheetReadResult.Failure("Spreadsheet file is empty.")
        }
        if (!ExcelValueFormatter.isOle2Signature(bytes)) {
            return SpreadsheetReadResult.Failure("File is not a valid binary .xls workbook.")
        }

        val ole = try {
            Ole2CompoundFileReader.open(bytes)
        } catch (e: Ole2FormatException) {
            return SpreadsheetReadResult.Failure("Invalid or corrupted .xls file: ${e.message}")
        }

        if (ole.hasStream("EncryptedPackage") || ole.hasStream("EncryptionInfo")) {
            return SpreadsheetReadResult.Failure(
                "This Excel file is password-protected. Please remove the password and try again."
            )
        }

        val workbookStream = try {
            ole.readStream("Workbook") ?: ole.readStream("Book")
        } catch (e: Ole2FormatException) {
            return SpreadsheetReadResult.Failure("Invalid or corrupted .xls stream: ${e.message}")
        } ?: return SpreadsheetReadResult.Failure("The .xls file does not contain a Workbook stream.")

        return try {
            parseWorkbookStream(workbookStream)
        } catch (e: BiffFormatException) {
            SpreadsheetReadResult.Failure(e.message ?: "Failed to parse .xls workbook.")
        }
    }

    private fun parseWorkbookStream(stream: ByteArray): SpreadsheetReadResult {
        val records = readRecords(stream, startOffset = 0)
        if (records.isEmpty() || records[0].id != REC_BOF) {
            return SpreadsheetReadResult.Failure("The .xls Workbook stream does not start with a BOF record.")
        }

        val firstBof = ByteBuffer.wrap(records[0].data).order(ByteOrder.LITTLE_ENDIAN)
        if (firstBof.capacity() < 4) {
            return SpreadsheetReadResult.Failure("Truncated BOF record in .xls workbook.")
        }
        val biffVersion = firstBof.getShort(0).toInt() and 0xFFFF
        val substreamType = firstBof.getShort(2).toInt() and 0xFFFF
        if (biffVersion != BIFF_VERSION_8) {
            return SpreadsheetReadResult.Failure(
                "Unsupported legacy Excel BIFF version (0x${biffVersion.toString(16)}). Please re-save as Excel 97-2003 (.xls) or .xlsx."
            )
        }
        if (substreamType != SUBSTREAM_WORKBOOK_GLOBALS) {
            return SpreadsheetReadResult.Failure("Unexpected .xls substream type.")
        }

        var use1904Epoch = false
        var codepageCharset: Charset = Charsets.ISO_8859_1
        val customFormats = HashMap<Int, String>()
        val xfFormatIds = ArrayList<Int>()
        val boundSheets = ArrayList<BoundSheet>()
        var sharedStrings: List<String> = emptyList()

        var i = 1
        while (i < records.size) {
            val rec = records[i]
            when (rec.id) {
                REC_FILEPASS -> {
                    return SpreadsheetReadResult.Failure(
                        "This .xls file is password-protected. Please remove the password and try again."
                    )
                }
                REC_EOF -> break
                REC_DATEMODE -> {
                    if (rec.data.size >= 2) {
                        val mode = readU16(rec.data, 0)
                        use1904Epoch = mode == 1
                    }
                }
                REC_CODEPAGE -> {
                    if (rec.data.size >= 2) {
                        codepageCharset = charsetForCodepage(readU16(rec.data, 0))
                    }
                }
                REC_FORMAT -> {
                    if (rec.data.size >= 5) {
                        val formatId = readU16(rec.data, 0)
                        val formatText = readBiff8UnicodeString16(rec.data, 2, codepageCharset)
                        if (formatText != null) {
                            customFormats[formatId] = formatText
                        }
                    }
                }
                REC_XF -> {
                    if (rec.data.size >= 4) {
                        xfFormatIds.add(readU16(rec.data, 2))
                    }
                }
                REC_BOUNDSHEET -> {
                    if (rec.data.size >= 8) {
                        val bofOffset = readI32(rec.data, 0)
                        val sheetType = rec.data[5].toInt() and 0xFF
                        // Type 0x00 = worksheet (skip charts, dialogs, macros)
                        if (sheetType == 0x00) {
                            val name = readBiff8UnicodeString8(rec.data, 6, codepageCharset)
                                .orEmpty()
                                .ifBlank { "Sheet${boundSheets.size + 1}" }
                            boundSheets.add(BoundSheet(name = name, bofOffset = bofOffset))
                        }
                    }
                }
                REC_SST -> {
                    val spans = mutableListOf(rec.data)
                    while (i + 1 < records.size && records[i + 1].id == REC_CONTINUE) {
                        i++
                        spans.add(records[i].data)
                    }
                    sharedStrings = parseSst(spans, codepageCharset)
                }
            }
            i++
        }

        if (boundSheets.isEmpty()) {
            return SpreadsheetReadResult.Failure("The .xls workbook contains no worksheets.")
        }

        val dateStyleFlags = BooleanArray(xfFormatIds.size) { idx ->
            ExcelValueFormatter.isDateFormat(xfFormatIds[idx], customFormats)
        }

        val sheets = boundSheets.mapNotNull { sheetRef ->
            if (sheetRef.bofOffset < 0 || sheetRef.bofOffset >= stream.size) return@mapNotNull null
            val rows = parseWorksheet(
                stream = stream,
                startOffset = sheetRef.bofOffset,
                sharedStrings = sharedStrings,
                dateStyleFlags = dateStyleFlags,
                use1904Epoch = use1904Epoch,
                codepageCharset = codepageCharset,
            )
            SpreadsheetSheet(name = sheetRef.name, rows = rows)
        }

        return if (sheets.isEmpty()) {
            SpreadsheetReadResult.Failure("The .xls workbook contains no readable worksheets.")
        } else {
            SpreadsheetReadResult.Success(sheets)
        }
    }

    private fun parseWorksheet(
        stream: ByteArray,
        startOffset: Int,
        sharedStrings: List<String>,
        dateStyleFlags: BooleanArray,
        use1904Epoch: Boolean,
        codepageCharset: Charset,
    ): List<SpreadsheetRow> {
        val records = readRecords(stream, startOffset = startOffset, stopAtEof = true)
        if (records.isEmpty() || records[0].id != REC_BOF) return emptyList()
        if (records[0].data.size >= 4) {
            val substreamType = readU16(records[0].data, 2)
            if (substreamType != SUBSTREAM_WORKSHEET) return emptyList()
        }

        val rowMap = sortedMapOf<Int, MutableList<String>>()
        var pendingFormulaRow = -1
        var pendingFormulaCol = -1

        fun putCell(row: Int, col: Int, value: String) {
            if (value.isEmpty() || row < 0 || col < 0 || col > 16_383) return
            val existing = rowMap[row]
            val target = if (existing != null) {
                existing
            } else {
                if (rowMap.size >= MAX_ROWS_PER_SHEET) {
                    throw BiffFormatException("Worksheet exceeds maximum supported row count.")
                }
                ArrayList<String>().also { rowMap[row] = it }
            }
            while (target.size <= col) target.add("")
            target[col] = value
        }

        fun isDateXf(xfIndex: Int): Boolean {
            return xfIndex >= 0 && xfIndex < dateStyleFlags.size && dateStyleFlags[xfIndex]
        }

        var i = 1
        while (i < records.size) {
            val rec = records[i]
            val data = rec.data

            // Clear pending formula STRING target if an unrelated record appears.
            if (
                pendingFormulaRow >= 0 &&
                rec.id != REC_STRING &&
                rec.id != REC_SHRFMLA &&
                rec.id != REC_ARRAY &&
                rec.id != REC_TABLE &&
                rec.id != REC_CONTINUE
            ) {
                pendingFormulaRow = -1
                pendingFormulaCol = -1
            }

            when (rec.id) {
                REC_EOF -> break
                REC_LABELSST -> {
                    if (data.size >= 10) {
                        val row = readU16(data, 0)
                        val col = readU16(data, 2)
                        val sstIndex = readI32(data, 6)
                        if (sstIndex >= 0 && sstIndex < sharedStrings.size) {
                            putCell(row, col, sharedStrings[sstIndex])
                        }
                    }
                }
                REC_LABEL, REC_RSTRING -> {
                    if (data.size >= 8) {
                        val row = readU16(data, 0)
                        val col = readU16(data, 2)
                        val text = readBiff8UnicodeString16(data, 6, codepageCharset).orEmpty()
                        putCell(row, col, text)
                    }
                }
                REC_NUMBER -> {
                    if (data.size >= 14) {
                        val row = readU16(data, 0)
                        val col = readU16(data, 2)
                        val xf = readU16(data, 4)
                        val value = readF64(data, 6)
                        val formatted = if (isDateXf(xf)) {
                            ExcelValueFormatter.formatDateCell(value, use1904Epoch)
                        } else {
                            ExcelValueFormatter.formatNumberCell(value)
                        }
                        putCell(row, col, formatted)
                    }
                }
                REC_RK -> {
                    if (data.size >= 10) {
                        val row = readU16(data, 0)
                        val col = readU16(data, 2)
                        val xf = readU16(data, 4)
                        val value = decodeRk(readI32(data, 6))
                        val formatted = if (isDateXf(xf)) {
                            ExcelValueFormatter.formatDateCell(value, use1904Epoch)
                        } else {
                            ExcelValueFormatter.formatNumberCell(value)
                        }
                        putCell(row, col, formatted)
                    }
                }
                REC_MULRK -> {
                    if (data.size >= 6) {
                        val row = readU16(data, 0)
                        val colFirst = readU16(data, 2)
                        val colLast = readU16(data, data.size - 2)
                        var offset = 4
                        var col = colFirst
                        while (col <= colLast && offset + 6 <= data.size - 2) {
                            val xf = readU16(data, offset)
                            val value = decodeRk(readI32(data, offset + 2))
                            val formatted = if (isDateXf(xf)) {
                                ExcelValueFormatter.formatDateCell(value, use1904Epoch)
                            } else {
                                ExcelValueFormatter.formatNumberCell(value)
                            }
                            putCell(row, col, formatted)
                            offset += 6
                            col++
                        }
                    }
                }
                REC_FORMULA -> {
                    if (data.size >= 14) {
                        val row = readU16(data, 0)
                        val col = readU16(data, 2)
                        val xf = readU16(data, 4)
                        val b12 = data[12].toInt() and 0xFF
                        val b13 = data[13].toInt() and 0xFF
                        if (b12 == 0xFF && b13 == 0xFF) {
                            when (data[6].toInt() and 0xFF) {
                                0x00 -> { // String cached in following STRING (0x0207) record
                                    pendingFormulaRow = row
                                    pendingFormulaCol = col
                                }
                                0x01 -> { // Boolean
                                    val boolVal = (data[8].toInt() and 0xFF) != 0
                                    putCell(row, col, if (boolVal) "TRUE" else "FALSE")
                                }
                                0x02 -> { // Error
                                    putCell(row, col, ExcelValueFormatter.formatErrorCode(data[8].toInt() and 0xFF))
                                }
                                0x03 -> Unit // Empty string
                            }
                        } else {
                            val value = readF64(data, 6)
                            val formatted = if (isDateXf(xf)) {
                                ExcelValueFormatter.formatDateCell(value, use1904Epoch)
                            } else {
                                ExcelValueFormatter.formatNumberCell(value)
                            }
                            putCell(row, col, formatted)
                        }
                    }
                }
                REC_STRING -> {
                    if (pendingFormulaRow >= 0 && pendingFormulaCol >= 0) {
                        val spans = mutableListOf(data)
                        while (i + 1 < records.size && records[i + 1].id == REC_CONTINUE) {
                            i++
                            spans.add(records[i].data)
                        }
                        val reader = BiffSpanReader(spans, codepageCharset)
                        val text = reader.readUnicodeString16()
                        putCell(pendingFormulaRow, pendingFormulaCol, text)
                        pendingFormulaRow = -1
                        pendingFormulaCol = -1
                    }
                }
                REC_BOOLERR -> {
                    if (data.size >= 8) {
                        val row = readU16(data, 0)
                        val col = readU16(data, 2)
                        val valueByte = data[6].toInt() and 0xFF
                        val isError = (data[7].toInt() and 0xFF) != 0
                        val text = if (isError) {
                            ExcelValueFormatter.formatErrorCode(valueByte)
                        } else {
                            if (valueByte != 0) "TRUE" else "FALSE"
                        }
                        putCell(row, col, text)
                    }
                }
            }
            i++
        }

        return rowMap.entries.mapNotNull { (rowIdx, cells) ->
            val lastNonEmpty = cells.indexOfLast { it.isNotBlank() }
            if (lastNonEmpty < 0) return@mapNotNull null
            SpreadsheetRow(
                rowNumber = rowIdx + 1, // 1-based Excel row number
                cells = cells.subList(0, lastNonEmpty + 1).toList(),
            )
        }
    }

    private fun parseSst(spans: List<ByteArray>, codepageCharset: Charset): List<String> {
        val reader = BiffSpanReader(spans, codepageCharset)
        if (reader.totalBytes < 8) return emptyList()
        reader.readI32() // cstTotal
        val uniqueCount = reader.readI32()
        if (uniqueCount < 0 || uniqueCount > MAX_SST_STRINGS) {
            throw BiffFormatException("Invalid SST unique string count: $uniqueCount.")
        }

        val strings = ArrayList<String>(uniqueCount.coerceAtMost(4096))
        repeat(uniqueCount) {
            if (!reader.hasRemaining()) return strings
            strings.add(reader.readUnicodeString16())
        }
        return strings
    }

    private fun readRecords(
        stream: ByteArray,
        startOffset: Int,
        stopAtEof: Boolean = false,
    ): List<BiffRecord> {
        val records = ArrayList<BiffRecord>()
        var offset = startOffset
        while (offset + 4 <= stream.size) {
            val id = readU16(stream, offset)
            val length = readU16(stream, offset + 2)
            val payloadStart = offset + 4
            if (payloadStart + length > stream.size) {
                throw BiffFormatException("Truncated BIFF8 record (0x${id.toString(16)}) at offset $offset.")
            }
            val payload = stream.copyOfRange(payloadStart, payloadStart + length)
            records.add(BiffRecord(id, payload))
            offset = payloadStart + length
            if (stopAtEof && id == REC_EOF) break
        }
        return records
    }

    internal fun decodeRk(rk: Int): Double {
        val div100 = (rk and 0x01) != 0
        val isInt = (rk and 0x02) != 0
        val base = if (isInt) {
            (rk shr 2).toDouble()
        } else {
            val highBits = (rk and 0xFFFF_FFFC.toInt()).toLong() shl 32
            java.lang.Double.longBitsToDouble(highBits)
        }
        return if (div100) base / 100.0 else base
    }

    private fun readBiff8UnicodeString16(data: ByteArray, offset: Int, charset: Charset): String? {
        if (offset + 3 > data.size) return null
        val reader = BiffSpanReader(listOf(data.copyOfRange(offset, data.size)), charset)
        return try {
            reader.readUnicodeString16()
        } catch (_: BiffFormatException) {
            null
        }
    }

    private fun readBiff8UnicodeString8(data: ByteArray, offset: Int, charset: Charset): String? {
        if (offset + 2 > data.size) return null
        val cch = data[offset].toInt() and 0xFF
        val flags = data[offset + 1].toInt() and 0xFF
        val isUtf16 = (flags and 0x01) != 0
        val start = offset + 2
        val byteLen = if (isUtf16) cch * 2 else cch
        if (start + byteLen > data.size) return null
        return if (isUtf16) {
            String(data, start, byteLen, Charsets.UTF_16LE)
        } else {
            String(data, start, byteLen, charset)
        }
    }

    private fun charsetForCodepage(codepage: Int): Charset {
        val name = when (codepage) {
            1250 -> "windows-1250"
            1251 -> "windows-1251"
            1252 -> "windows-1252"
            1253 -> "windows-1253"
            1254 -> "windows-1254"
            1255 -> "windows-1255"
            1256 -> "windows-1256"
            1257 -> "windows-1257"
            1258 -> "windows-1258"
            28591 -> "ISO-8859-1"
            65001 -> "UTF-8"
            else -> return Charsets.ISO_8859_1
        }
        return try {
            Charset.forName(name)
        } catch (_: Exception) {
            Charsets.ISO_8859_1
        }
    }

    private fun readU16(data: ByteArray, offset: Int): Int {
        return (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readI32(data: ByteArray, offset: Int): Int {
        return (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun readF64(data: ByteArray, offset: Int): Double {
        return ByteBuffer.wrap(data, offset, 8).order(ByteOrder.LITTLE_ENDIAN).double
    }

    private data class BiffRecord(val id: Int, val data: ByteArray)
    private data class BoundSheet(val name: String, val bofOffset: Int)

    /**
     * Reads BIFF8 values seamlessly across a primary record payload and any
     * immediately following `CONTINUE` (`0x003C`) record payloads.
     */
    private class BiffSpanReader(
        private val spans: List<ByteArray>,
        private val singleByteCharset: Charset,
    ) {
        private var spanIndex = 0
        private var pos = 0

        val totalBytes: Int = spans.sumOf { it.size }

        fun hasRemaining(): Boolean {
            advanceIfNeeded()
            return spanIndex < spans.size
        }

        private fun advanceIfNeeded() {
            while (spanIndex < spans.size && pos >= spans[spanIndex].size) {
                spanIndex++
                pos = 0
            }
        }

        private fun readU8(): Int {
            advanceIfNeeded()
            if (spanIndex >= spans.size) {
                throw BiffFormatException("Unexpected end of BIFF8 record data.")
            }
            return spans[spanIndex][pos++].toInt() and 0xFF
        }

        fun readU16(): Int {
            val b0 = readU8()
            val b1 = readU8()
            return b0 or (b1 shl 8)
        }

        fun readI32(): Int {
            val b0 = readU8()
            val b1 = readU8()
            val b2 = readU8()
            val b3 = readU8()
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        fun skip(count: Int) {
            var remaining = count
            while (remaining > 0) {
                advanceIfNeeded()
                if (spanIndex >= spans.size) {
                    throw BiffFormatException("Unexpected end of BIFF8 record data while skipping bytes.")
                }
                val available = spans[spanIndex].size - pos
                val step = minOf(available, remaining)
                pos += step
                remaining -= step
            }
        }

        /**
         * Reads a BIFF8 `XLUnicodeRichExtendedString` with a 16-bit character count.
         * Correctly reads the fresh compression flag byte (`grbit`) whenever a string's
         * character data crosses into a `CONTINUE` record boundary.
         */
        fun readUnicodeString16(): String {
            val charCount = readU16()
            val flags = readU8()
            var isUtf16 = (flags and 0x01) != 0
            val hasExt = (flags and 0x04) != 0
            val hasRich = (flags and 0x08) != 0

            val richRunCount = if (hasRich) readU16() else 0
            val extByteSize = if (hasExt) readI32() else 0
            if (extByteSize < 0) {
                throw BiffFormatException("Invalid extended string length in BIFF8 record.")
            }

            val builder = StringBuilder(charCount)
            var charsRemaining = charCount
            while (charsRemaining > 0) {
                if (pos >= spans[spanIndex].size) {
                    advanceIfNeeded()
                    if (spanIndex >= spans.size) {
                        throw BiffFormatException("Unexpected end of BIFF8 string data.")
                    }
                    // Every CONTINUE chunk that resumes string characters begins with a new grbit byte.
                    val contFlags = readU8()
                    isUtf16 = (contFlags and 0x01) != 0
                }

                val availableBytes = spans[spanIndex].size - pos
                if (isUtf16) {
                    val charsHere = minOf(charsRemaining, availableBytes / 2)
                    if (charsHere == 0) {
                        throw BiffFormatException("Misaligned UTF-16 character at BIFF8 CONTINUE boundary.")
                    }
                    val byteLen = charsHere * 2
                    builder.append(String(spans[spanIndex], pos, byteLen, Charsets.UTF_16LE))
                    pos += byteLen
                    charsRemaining -= charsHere
                } else {
                    val charsHere = minOf(charsRemaining, availableBytes)
                    builder.append(String(spans[spanIndex], pos, charsHere, singleByteCharset))
                    pos += charsHere
                    charsRemaining -= charsHere
                }
            }

            if (richRunCount > 0) skip(richRunCount * 4)
            if (extByteSize > 0) skip(extByteSize)
            return builder.toString()
        }
    }
}

private class BiffFormatException(message: String) : Exception(message)
