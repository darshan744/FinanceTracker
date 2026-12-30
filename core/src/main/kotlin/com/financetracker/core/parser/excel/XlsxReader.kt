package com.financetracker.core.parser.excel

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Pure-Kotlin reader for OOXML `.xlsx` workbooks.
 *
 * Uses only JDK/Android built-in `ZipInputStream` and `SAXParserFactory` (zero
 * third-party dependencies, zero `java.awt` or StAX calls), with zip-bomb and
 * XXE protections.
 */
object XlsxReader {
    private const val MAX_ZIP_ENTRIES = 512
    private const val MAX_SINGLE_ENTRY_BYTES = 32 * 1024 * 1024 // 32 MB
    private const val MAX_TOTAL_UNCOMPRESSED_BYTES = 64 * 1024 * 1024 // 64 MB
    private const val MAX_SHARED_STRINGS = 1_000_000
    private const val MAX_ROWS_PER_SHEET = 500_000

    fun read(bytes: ByteArray): SpreadsheetReadResult {
        if (bytes.isEmpty()) {
            return SpreadsheetReadResult.Failure("Spreadsheet file is empty.")
        }

        // Password-protected .xlsx files are stored inside an OLE2 container.
        if (ExcelValueFormatter.isOle2Signature(bytes)) {
            return try {
                val ole = Ole2CompoundFileReader.open(bytes)
                if (ole.hasStream("EncryptedPackage") || ole.hasStream("EncryptionInfo")) {
                    SpreadsheetReadResult.Failure(
                        "This .xlsx file is password-protected. Please remove the password and try again."
                    )
                } else {
                    SpreadsheetReadResult.Failure("File is an OLE2 document, not an .xlsx workbook.")
                }
            } catch (e: Ole2FormatException) {
                SpreadsheetReadResult.Failure("Invalid or corrupted Excel file: ${e.message}")
            }
        }

        if (!ExcelValueFormatter.isZipSignature(bytes)) {
            return SpreadsheetReadResult.Failure("File is not a valid .xlsx workbook.")
        }

        val entries = try {
            readRelevantZipEntries(bytes)
        } catch (e: SpreadsheetReadException) {
            return SpreadsheetReadResult.Failure(e.message ?: "Could not read .xlsx archive.")
        } catch (_: ZipException) {
            return SpreadsheetReadResult.Failure("The .xlsx file is corrupted or incomplete.")
        } catch (_: IllegalArgumentException) {
            return SpreadsheetReadResult.Failure("The .xlsx file is corrupted or uses an unsupported archive encoding.")
        }

        val workbookXml = entries["xl/workbook.xml"]
            ?: return SpreadsheetReadResult.Failure("The .xlsx file is missing workbook metadata (xl/workbook.xml).")

        return try {
            val workbookInfo = parseWorkbook(workbookXml)
            val relsMap = entries["xl/_rels/workbook.xml.rels"]?.let(::parseWorkbookRels).orEmpty()
            val sharedStrings = entries["xl/sharedstrings.xml"]?.let(::parseSharedStrings).orEmpty()
            val styleInfo = entries["xl/styles.xml"]?.let(::parseStyles) ?: StyleInfo.EMPTY

            val resolvedSheets = resolveSheetTargets(workbookInfo.sheets, relsMap, entries)
            if (resolvedSheets.isEmpty()) {
                return SpreadsheetReadResult.Failure("The .xlsx workbook contains no readable worksheets.")
            }

            val sheets = resolvedSheets.mapNotNull { target ->
                val sheetXml = entries[target.normalizedPath] ?: return@mapNotNull null
                val rows = parseWorksheet(
                    xmlBytes = sheetXml,
                    sharedStrings = sharedStrings,
                    styleInfo = styleInfo,
                    use1904Epoch = workbookInfo.use1904Epoch,
                )
                SpreadsheetSheet(name = target.name, rows = rows)
            }

            if (sheets.isEmpty()) {
                SpreadsheetReadResult.Failure("The .xlsx workbook contains no readable worksheets.")
            } else {
                SpreadsheetReadResult.Success(sheets)
            }
        } catch (e: SpreadsheetReadException) {
            SpreadsheetReadResult.Failure(e.message ?: "Failed to parse .xlsx XML content.")
        } catch (e: Exception) {
            SpreadsheetReadResult.Failure("Failed to parse .xlsx workbook: ${e.message ?: "invalid XML"}")
        }
    }

    private fun readRelevantZipEntries(bytes: ByteArray): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        var entryCount = 0
        var totalBytes = 0L
        val buffer = ByteArray(8 * 1024)

        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw SpreadsheetReadException("The .xlsx archive contains too many entries.")
                }

                if (!entry.isDirectory) {
                    val normalizedName = normalizeZipPath(entry.name)
                    if (isRelevantEntry(normalizedName)) {
                        val out = ByteArrayOutputStream()
                        var entryBytes = 0L
                        while (true) {
                            val read = zis.read(buffer)
                            if (read < 0) break
                            entryBytes += read
                            totalBytes += read
                            if (entryBytes > MAX_SINGLE_ENTRY_BYTES) {
                                throw SpreadsheetReadException("An XML part inside the .xlsx file is too large.")
                            }
                            if (totalBytes > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                                throw SpreadsheetReadException("The uncompressed .xlsx contents exceed safety limits.")
                            }
                            out.write(buffer, 0, read)
                        }
                        result[normalizedName] = stripUtf8Bom(out.toByteArray())
                    }
                }
                zis.closeEntry()
            }
        }
        return result
    }

    private fun isRelevantEntry(lowerPath: String): Boolean {
        return lowerPath == "xl/workbook.xml" ||
            lowerPath == "xl/_rels/workbook.xml.rels" ||
            lowerPath == "xl/sharedstrings.xml" ||
            lowerPath == "xl/styles.xml" ||
            (lowerPath.startsWith("xl/worksheets/") && lowerPath.endsWith(".xml"))
    }

    private fun normalizeZipPath(raw: String): String {
        return raw.replace('\\', '/').trimStart('/').lowercase()
    }

    private fun resolveSheetTargets(
        sheets: List<WorkbookSheetRef>,
        relsMap: Map<String, String>,
        entries: Map<String, ByteArray>,
    ): List<ResolvedSheetTarget> {
        val fromRels = sheets.mapNotNull { ref ->
            val target = relsMap[ref.relId] ?: return@mapNotNull null
            val normalized = resolveTargetPath(target) ?: return@mapNotNull null
            val matchedPath = when {
                entries.containsKey(normalized) -> normalized
                else -> {
                    val rootRelative = resolveRootRelativePath(target)
                    if (rootRelative != null && entries.containsKey(rootRelative)) rootRelative else null
                }
            } ?: return@mapNotNull null
            ResolvedSheetTarget(name = ref.name, normalizedPath = matchedPath)
        }
        if (fromRels.isNotEmpty()) return fromRels

        // Fallback if rels file is omitted or non-standard: read all worksheet XML entries sorted.
        return entries.keys
            .filter { it.startsWith("xl/worksheets/") && it.endsWith(".xml") }
            .sorted()
            .mapIndexed { idx, path ->
                val name = sheets.getOrNull(idx)?.name ?: "Sheet${idx + 1}"
                ResolvedSheetTarget(name = name, normalizedPath = path)
            }
    }

    private fun resolveTargetPath(rawTarget: String): String? {
        val slashTarget = rawTarget.replace('\\', '/').trim()
        if (slashTarget.isEmpty() || slashTarget.contains("://")) return null

        val combined = if (slashTarget.startsWith("/")) {
            slashTarget.trimStart('/')
        } else {
            "xl/$slashTarget"
        }

        val segments = ArrayDeque<String>()
        for (part in combined.split('/')) {
            when {
                part.isEmpty() || part == "." -> continue
                part == ".." -> {
                    if (segments.isEmpty()) return null // Reject path traversal
                    segments.removeLast()
                }
                else -> segments.addLast(part)
            }
        }
        return segments.joinToString("/").lowercase()
    }

    private fun resolveRootRelativePath(rawTarget: String): String? {
        val slashTarget = rawTarget.replace('\\', '/').trim().trimStart('/')
        if (slashTarget.isEmpty() || slashTarget.contains("://")) return null

        val segments = ArrayDeque<String>()
        for (part in slashTarget.split('/')) {
            when {
                part.isEmpty() || part == "." -> continue
                part == ".." -> return null
                else -> segments.addLast(part)
            }
        }
        return segments.joinToString("/").lowercase()
    }

    private fun parseWorkbook(xmlBytes: ByteArray): WorkbookInfo {
        var use1904 = false
        val sheets = mutableListOf<WorkbookSheetRef>()

        parseXml(
            xmlBytes,
            object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                    when (elementName(localName, qName)) {
                        "workbookPr" -> {
                            val attr = findAttr(attrs, "date1904")
                            if (attr == "1" || attr.equals("true", ignoreCase = true)) {
                                use1904 = true
                            }
                        }
                        "sheet" -> {
                            val name = findAttr(attrs, "name").orEmpty().ifBlank { "Sheet${sheets.size + 1}" }
                            val relId = findAttrByLocalOrSuffix(attrs, "id") ?: return
                            sheets.add(WorkbookSheetRef(name = name, relId = relId))
                        }
                    }
                }
            }
        )

        return WorkbookInfo(use1904Epoch = use1904, sheets = sheets)
    }

    private fun parseWorkbookRels(xmlBytes: ByteArray): Map<String, String> {
        val rels = LinkedHashMap<String, String>()
        parseXml(
            xmlBytes,
            object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                    if (elementName(localName, qName) != "Relationship") return
                    val id = findAttr(attrs, "Id") ?: return
                    val target = findAttr(attrs, "Target") ?: return
                    val targetMode = findAttr(attrs, "TargetMode")
                    if (targetMode.equals("External", ignoreCase = true)) return
                    rels[id] = target
                }
            }
        )
        return rels
    }

    private fun parseSharedStrings(xmlBytes: ByteArray): List<String> {
        val strings = ArrayList<String>()

        parseXml(
            xmlBytes,
            object : DefaultHandler() {
                private var inSi = false
                private var inPhonetic = false
                private var inText = false
                private val current = StringBuilder()

                override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                    when (elementName(localName, qName)) {
                        "si" -> {
                            inSi = true
                            current.setLength(0)
                        }
                        "rPh" -> if (inSi) inPhonetic = true
                        "t" -> if (inSi && !inPhonetic) inText = true
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inText) {
                        current.append(ch, start, length)
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    when (elementName(localName, qName)) {
                        "t" -> inText = false
                        "rPh" -> inPhonetic = false
                        "si" -> {
                            if (inSi) {
                                if (strings.size >= MAX_SHARED_STRINGS) {
                                    throw SpreadsheetReadException("Shared string table exceeds safety limit.")
                                }
                                strings.add(current.toString())
                                inSi = false
                            }
                        }
                    }
                }
            }
        )

        return strings
    }

    private fun parseStyles(xmlBytes: ByteArray): StyleInfo {
        val customFormats = HashMap<Int, String>()
        val cellXfFormatIds = ArrayList<Int>()

        parseXml(
            xmlBytes,
            object : DefaultHandler() {
                private var inNumFmts = false
                private var inCellXfs = false

                override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                    when (elementName(localName, qName)) {
                        "numFmts" -> inNumFmts = true
                        "numFmt" -> if (inNumFmts) {
                            val id = findAttr(attrs, "numFmtId")?.toIntOrNull()
                            val code = findAttr(attrs, "formatCode")
                            if (id != null && code != null) {
                                customFormats[id] = code
                            }
                        }
                        "cellXfs" -> inCellXfs = true
                        "xf" -> if (inCellXfs) {
                            val numFmtId = findAttr(attrs, "numFmtId")?.toIntOrNull() ?: 0
                            cellXfFormatIds.add(numFmtId)
                        }
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    when (elementName(localName, qName)) {
                        "numFmts" -> inNumFmts = false
                        "cellXfs" -> inCellXfs = false
                    }
                }
            }
        )

        val dateStyleIndices = BooleanArray(cellXfFormatIds.size) { idx ->
            ExcelValueFormatter.isDateFormat(cellXfFormatIds[idx], customFormats)
        }
        return StyleInfo(dateStyleIndices)
    }

    private fun parseWorksheet(
        xmlBytes: ByteArray,
        sharedStrings: List<String>,
        styleInfo: StyleInfo,
        use1904Epoch: Boolean,
    ): List<SpreadsheetRow> {
        val rows = ArrayList<SpreadsheetRow>()

        parseXml(
            xmlBytes,
            object : DefaultHandler() {
                private var inRow = false
                private var currentRowNumber = 0
                private var lastColIndex = -1
                private val rowCells = ArrayList<String>()

                private var inCell = false
                private var cellType = ""
                private var cellStyleIndex = -1
                private var cellColIndex = 0
                private var hasValueTag = false
                private var hasInlineText = false

                private var inValue = false
                private var inInlineStr = false
                private var inPhonetic = false
                private var inText = false
                private val textBuffer = StringBuilder()

                override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
                    when (elementName(localName, qName)) {
                        "row" -> {
                            inRow = true
                            val rowAttr = findAttr(attrs, "r")?.toIntOrNull()
                            currentRowNumber = rowAttr ?: (currentRowNumber + 1)
                            lastColIndex = -1
                            rowCells.clear()
                        }
                        "c" -> if (inRow) {
                            inCell = true
                            cellType = findAttr(attrs, "t").orEmpty()
                            cellStyleIndex = findAttr(attrs, "s")?.toIntOrNull() ?: -1
                            val ref = findAttr(attrs, "r").orEmpty()
                            cellColIndex = ExcelValueFormatter.parseColumnIndex(ref) ?: (lastColIndex + 1)
                            lastColIndex = cellColIndex
                            hasValueTag = false
                            hasInlineText = false
                            textBuffer.setLength(0)
                        }
                        "v" -> if (inCell) {
                            inValue = true
                            hasValueTag = true
                            textBuffer.setLength(0)
                        }
                        "is" -> if (inCell) {
                            inInlineStr = true
                            hasInlineText = true
                            textBuffer.setLength(0)
                        }
                        "rPh" -> if (inInlineStr) inPhonetic = true
                        "t" -> if (inInlineStr && !inPhonetic) inText = true
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inValue || inText) {
                        textBuffer.append(ch, start, length)
                    }
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    when (elementName(localName, qName)) {
                        "v" -> inValue = false
                        "t" -> inText = false
                        "rPh" -> inPhonetic = false
                        "is" -> inInlineStr = false
                        "c" -> if (inCell) {
                            val raw = textBuffer.toString()
                            val cellValue = resolveCellValue(
                                type = cellType,
                                raw = raw,
                                hasValueTag = hasValueTag,
                                hasInlineText = hasInlineText,
                                isDateStyle = styleInfo.isDateStyle(cellStyleIndex),
                                sharedStrings = sharedStrings,
                                use1904Epoch = use1904Epoch,
                            )
                            if (cellValue.isNotEmpty()) {
                                while (rowCells.size <= cellColIndex) {
                                    rowCells.add("")
                                }
                                rowCells[cellColIndex] = cellValue
                            }
                            inCell = false
                        }
                        "row" -> if (inRow) {
                            val lastNonEmpty = rowCells.indexOfLast { it.isNotBlank() }
                            if (lastNonEmpty >= 0) {
                                if (rows.size >= MAX_ROWS_PER_SHEET) {
                                    throw SpreadsheetReadException("Worksheet exceeds maximum supported row count.")
                                }
                                rows.add(
                                    SpreadsheetRow(
                                        rowNumber = currentRowNumber,
                                        cells = rowCells.subList(0, lastNonEmpty + 1).toList(),
                                    )
                                )
                            }
                            inRow = false
                        }
                    }
                }
            }
        )

        return rows
    }

    private fun resolveCellValue(
        type: String,
        raw: String,
        hasValueTag: Boolean,
        hasInlineText: Boolean,
        isDateStyle: Boolean,
        sharedStrings: List<String>,
        use1904Epoch: Boolean,
    ): String {
        return when (type) {
            "s" -> {
                if (!hasValueTag || raw.isBlank()) return ""
                val idx = raw.trim().toIntOrNull()
                    ?: throw SpreadsheetReadException("Invalid shared string index '$raw' in worksheet.")
                sharedStrings.getOrNull(idx)
                    ?: throw SpreadsheetReadException("Shared string index $idx is out of bounds.")
            }
            "inlineStr" -> if (hasInlineText) raw else ""
            "str" -> if (hasValueTag) raw else ""
            "b" -> when (raw.trim()) {
                "1", "true", "TRUE" -> "TRUE"
                "0", "false", "FALSE" -> "FALSE"
                else -> raw
            }
            "e" -> raw.trim()
            "d" -> if (hasValueTag) ExcelValueFormatter.formatIsoDateCell(raw) else ""
            else -> if (hasValueTag) ExcelValueFormatter.formatNumericText(raw, isDateStyle, use1904Epoch) else ""
        }
    }

    private fun parseXml(xmlBytes: ByteArray, handler: DefaultHandler) {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        // Best-effort XXE hardening compatible with both JDK Xerces and Android Expat.
        setFeatureQuietly(factory, "http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeatureQuietly(factory, "http://xml.org/sax/features/external-general-entities", false)
        setFeatureQuietly(factory, "http://xml.org/sax/features/external-parameter-entities", false)
        setFeatureQuietly(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        try {
            factory.isXIncludeAware = false
        } catch (_: UnsupportedOperationException) {
            // Android's Expat parser does not support XInclude configuration.
        }

        val parser = factory.newSAXParser()
        val xmlReader = parser.xmlReader
        xmlReader.contentHandler = handler
        xmlReader.setEntityResolver { _, _ -> InputSource(java.io.StringReader("")) }
        xmlReader.parse(InputSource(ByteArrayInputStream(xmlBytes)))
    }

    private fun setFeatureQuietly(factory: SAXParserFactory, name: String, value: Boolean) {
        try {
            factory.setFeature(name, value)
        } catch (_: Exception) {
            // Some XML parsers on Android do not recognize Xerces-specific feature URIs.
        }
    }

    private fun elementName(localName: String?, qName: String?): String {
        if (!localName.isNullOrEmpty()) return localName
        return qName.orEmpty().substringAfter(':')
    }

    private fun findAttr(attrs: Attributes, name: String): String? {
        for (i in 0 until attrs.length) {
            val local = attrs.getLocalName(i)
            val qName = attrs.getQName(i)
            if (local == name || qName == name) {
                return attrs.getValue(i)
            }
        }
        return null
    }

    private fun findAttrByLocalOrSuffix(attrs: Attributes, localName: String): String? {
        for (i in 0 until attrs.length) {
            val local = attrs.getLocalName(i)
            val qName = attrs.getQName(i)
            if (local == localName || qName == localName || qName.endsWith(":$localName")) {
                return attrs.getValue(i)
            }
        }
        return null
    }

    private fun stripUtf8Bom(bytes: ByteArray): ByteArray {
        return if (
            bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            bytes.copyOfRange(3, bytes.size)
        } else {
            bytes
        }
    }

    private data class WorkbookSheetRef(val name: String, val relId: String)
    private data class WorkbookInfo(val use1904Epoch: Boolean, val sheets: List<WorkbookSheetRef>)
    private data class ResolvedSheetTarget(val name: String, val normalizedPath: String)

    private class StyleInfo(private val dateStyleIndices: BooleanArray) {
        fun isDateStyle(styleIndex: Int): Boolean {
            return styleIndex >= 0 && styleIndex < dateStyleIndices.size && dateStyleIndices[styleIndex]
        }

        companion object {
            val EMPTY = StyleInfo(BooleanArray(0))
        }
    }
}

private class SpreadsheetReadException(message: String) : Exception(message)
