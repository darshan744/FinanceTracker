package com.financetracker.core.parser.excel

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal pure-Kotlin reader for Microsoft Compound File Binary Format (OLE2 / CFBF).
 *
 * Supports version 3 (512-byte sectors) and version 4 (4096-byte sectors),
 * DIFAT chains, FAT chains, mini-FAT / mini-stream reads, and cycle protection
 * against corrupted files.
 */
internal class Ole2CompoundFileReader private constructor(
    private val data: ByteArray,
    private val sectorSize: Int,
    private val miniSectorSize: Int,
    private val miniStreamCutoff: Int,
    private val fat: IntArray,
    private val miniFat: IntArray,
    private val miniStream: ByteArray,
    private val entries: List<DirectoryEntry>,
) {

    fun hasStream(name: String): Boolean {
        return entries.any { it.objectType == TYPE_STREAM && it.name.equals(name, ignoreCase = true) }
    }

    fun readStream(name: String, maxBytes: Int = MAX_STREAM_SIZE_BYTES): ByteArray? {
        val entry = entries.firstOrNull {
            it.objectType == TYPE_STREAM && it.name.equals(name, ignoreCase = true)
        } ?: return null

        if (entry.streamSize < 0L || entry.streamSize > maxBytes.toLong()) {
            throw Ole2FormatException("Stream '$name' exceeds maximum supported size.")
        }
        val expectedSize = entry.streamSize.toInt()
        if (expectedSize == 0) return ByteArray(0)

        return if (expectedSize < miniStreamCutoff && entry.objectType != TYPE_ROOT) {
            readMiniStreamChain(entry.startSector, expectedSize)
        } else {
            readSectorChain(entry.startSector, expectedSize)
        }
    }

    private fun readSectorChain(startSector: Int, expectedSize: Int?): ByteArray {
        val out = java.io.ByteArrayOutputStream(expectedSize ?: sectorSize)
        val visited = HashSet<Int>()
        var sector = startSector

        while (sector != END_OF_CHAIN && sector != FREE_SECTOR) {
            if (sector < 0 || sector >= fat.size) {
                throw Ole2FormatException("Corrupted OLE2 sector chain (index $sector).")
            }
            if (!visited.add(sector)) {
                throw Ole2FormatException("Cyclic OLE2 sector chain detected.")
            }

            val offset = sectorOffset(sector)
            if (offset < 0 || offset + sectorSize > data.size) {
                throw Ole2FormatException("OLE2 sector $sector extends past end of file.")
            }

            val remaining = if (expectedSize != null) expectedSize - out.size() else sectorSize
            if (remaining <= 0) break
            val toWrite = minOf(sectorSize, remaining)
            out.write(data, offset, toWrite)

            if (out.size() > MAX_STREAM_SIZE_BYTES) {
                throw Ole2FormatException("OLE2 stream exceeds maximum supported size.")
            }
            sector = fat[sector]
        }

        val result = out.toByteArray()
        if (expectedSize != null && result.size < expectedSize) {
            throw Ole2FormatException("Unexpected EOF while reading OLE2 stream.")
        }
        return result
    }

    private fun readMiniStreamChain(startSector: Int, expectedSize: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(expectedSize)
        val visited = HashSet<Int>()
        var sector = startSector

        while (sector != END_OF_CHAIN && sector != FREE_SECTOR) {
            if (sector < 0 || sector >= miniFat.size) {
                throw Ole2FormatException("Corrupted OLE2 mini-FAT chain (index $sector).")
            }
            if (!visited.add(sector)) {
                throw Ole2FormatException("Cyclic OLE2 mini-FAT chain detected.")
            }

            val offset = sector.toLong() * miniSectorSize.toLong()
            if (offset < 0L || offset + miniSectorSize.toLong() > miniStream.size.toLong()) {
                throw Ole2FormatException("OLE2 mini-sector $sector extends past mini-stream.")
            }

            val remaining = expectedSize - out.size()
            if (remaining <= 0) break
            out.write(miniStream, offset.toInt(), minOf(miniSectorSize, remaining))
            sector = miniFat[sector]
        }

        val result = out.toByteArray()
        if (result.size < expectedSize) {
            throw Ole2FormatException("Unexpected EOF while reading OLE2 mini-stream.")
        }
        return result
    }

    private fun sectorOffset(sectorIndex: Int): Int {
        val offset = (sectorIndex.toLong() + 1L) * sectorSize.toLong()
        if (offset < 0L || offset > Int.MAX_VALUE) {
            throw Ole2FormatException("OLE2 sector offset out of range.")
        }
        return offset.toInt()
    }

    private data class DirectoryEntry(
        val name: String,
        val objectType: Int,
        val startSector: Int,
        val streamSize: Long,
    )

    companion object {
        private const val HEADER_SIZE = 512
        private const val DIFAT_IN_HEADER_COUNT = 109
        private const val DIR_ENTRY_SIZE = 128

        private const val TYPE_ROOT = 5
        private const val TYPE_STREAM = 2

        private const val FREE_SECTOR = -1          // 0xFFFFFFFF
        private const val END_OF_CHAIN = -2         // 0xFFFFFFFE

        private const val MAX_STREAM_SIZE_BYTES = 32 * 1024 * 1024 // 32 MB safety limit

        fun open(bytes: ByteArray): Ole2CompoundFileReader {
            if (!ExcelValueFormatter.isOle2Signature(bytes) || bytes.size < HEADER_SIZE) {
                throw Ole2FormatException("Not a valid OLE2 compound document.")
            }

            val header = ByteBuffer.wrap(bytes, 0, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            val majorVersion = header.getShort(26).toInt() and 0xFFFF
            val sectorShift = header.getShort(30).toInt() and 0xFFFF
            val miniSectorShift = header.getShort(32).toInt() and 0xFFFF

            if (sectorShift !in 9..12) {
                throw Ole2FormatException("Unsupported OLE2 sector shift: $sectorShift.")
            }
            if (miniSectorShift !in 4..8) {
                throw Ole2FormatException("Unsupported OLE2 mini-sector shift: $miniSectorShift.")
            }

            val sectorSize = 1 shl sectorShift
            val miniSectorSize = 1 shl miniSectorShift
            if (bytes.size < sectorSize) {
                throw Ole2FormatException("Truncated OLE2 header.")
            }

            val numFatSectors = header.getInt(44)
            val firstDirSector = header.getInt(48)
            val miniStreamCutoff = header.getInt(56)
            val firstMiniFatSector = header.getInt(60)
            val numMiniFatSectors = header.getInt(64)
            val firstDifatSector = header.getInt(68)
            val numDifatSectors = header.getInt(72)

            if (numFatSectors <= 0 || numFatSectors > 65_536) {
                throw Ole2FormatException("Invalid OLE2 FAT sector count: $numFatSectors.")
            }

            // Collect FAT sector IDs from header DIFAT + chained DIFAT sectors.
            val fatSectorIds = ArrayList<Int>(numFatSectors)
            for (i in 0 until DIFAT_IN_HEADER_COUNT) {
                val sid = header.getInt(76 + i * 4)
                if (sid >= 0) fatSectorIds.add(sid)
            }

            var difatSector = firstDifatSector
            var difatRemaining = numDifatSectors
            val visitedDifat = HashSet<Int>()
            val entriesPerDifatSector = (sectorSize / 4) - 1
            while (difatSector >= 0 && difatRemaining > 0) {
                if (!visitedDifat.add(difatSector)) {
                    throw Ole2FormatException("Cyclic OLE2 DIFAT chain detected.")
                }
                val offset = sectorOffsetStatic(difatSector, sectorSize)
                if (offset < 0 || offset + sectorSize > bytes.size) {
                    throw Ole2FormatException("OLE2 DIFAT sector extends past end of file.")
                }
                val buf = ByteBuffer.wrap(bytes, offset, sectorSize).slice().order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until entriesPerDifatSector) {
                    val sid = buf.getInt(i * 4)
                    if (sid >= 0) fatSectorIds.add(sid)
                }
                difatSector = buf.getInt(entriesPerDifatSector * 4)
                difatRemaining--
            }

            // Build FAT table from all FAT sectors.
            val entriesPerSector = sectorSize / 4
            val fatCount = minOf(fatSectorIds.size, numFatSectors)
            val fat = IntArray(fatCount * entriesPerSector) { FREE_SECTOR }
            for (i in 0 until fatCount) {
                val sid = fatSectorIds[i]
                val offset = sectorOffsetStatic(sid, sectorSize)
                if (offset < 0 || offset + sectorSize > bytes.size) {
                    throw Ole2FormatException("OLE2 FAT sector $sid extends past end of file.")
                }
                val buf = ByteBuffer.wrap(bytes, offset, sectorSize).slice().order(ByteOrder.LITTLE_ENDIAN)
                val base = i * entriesPerSector
                for (j in 0 until entriesPerSector) {
                    fat[base + j] = buf.getInt(j * 4)
                }
            }

            val readerBootstrap = Ole2CompoundFileReader(
                data = bytes,
                sectorSize = sectorSize,
                miniSectorSize = miniSectorSize,
                miniStreamCutoff = if (miniStreamCutoff > 0) miniStreamCutoff else 4096,
                fat = fat,
                miniFat = IntArray(0),
                miniStream = ByteArray(0),
                entries = emptyList(),
            )

            // Parse Directory stream.
            val dirBytes = readerBootstrap.readSectorChain(firstDirSector, expectedSize = null)
            val entries = parseDirectoryEntries(dirBytes, majorVersion)

            // Parse Mini-FAT stream (if present).
            val miniFat = if (firstMiniFatSector >= 0 && numMiniFatSectors > 0) {
                val miniFatBytes = readerBootstrap.readSectorChain(firstMiniFatSector, expectedSize = null)
                val buf = ByteBuffer.wrap(miniFatBytes).order(ByteOrder.LITTLE_ENDIAN)
                val count = miniFatBytes.size / 4
                IntArray(count) { idx -> buf.getInt(idx * 4) }
            } else {
                IntArray(0)
            }

            // Parse Root Entry's mini-stream container (if present).
            val rootEntry = entries.firstOrNull { it.objectType == TYPE_ROOT }
            val miniStream = if (rootEntry != null && rootEntry.startSector >= 0 && rootEntry.streamSize > 0L) {
                if (rootEntry.streamSize > MAX_STREAM_SIZE_BYTES.toLong()) {
                    throw Ole2FormatException("OLE2 mini-stream exceeds maximum supported size.")
                }
                readerBootstrap.readSectorChain(rootEntry.startSector, rootEntry.streamSize.toInt())
            } else {
                ByteArray(0)
            }

            return Ole2CompoundFileReader(
                data = bytes,
                sectorSize = sectorSize,
                miniSectorSize = miniSectorSize,
                miniStreamCutoff = if (miniStreamCutoff > 0) miniStreamCutoff else 4096,
                fat = fat,
                miniFat = miniFat,
                miniStream = miniStream,
                entries = entries,
            )
        }

        private fun sectorOffsetStatic(sectorIndex: Int, sectorSize: Int): Int {
            val offset = (sectorIndex.toLong() + 1L) * sectorSize.toLong()
            if (offset < 0L || offset > Int.MAX_VALUE) return -1
            return offset.toInt()
        }

        private fun parseDirectoryEntries(dirBytes: ByteArray, majorVersion: Int): List<DirectoryEntry> {
            val count = dirBytes.size / DIR_ENTRY_SIZE
            val entries = ArrayList<DirectoryEntry>(count)

            for (i in 0 until count) {
                val base = i * DIR_ENTRY_SIZE
                val buf = ByteBuffer.wrap(dirBytes, base, DIR_ENTRY_SIZE).slice().order(ByteOrder.LITTLE_ENDIAN)
                val objectType = buf.get(66).toInt() and 0xFF
                if (objectType == 0) continue // Unknown / unused entry

                val nameByteLen = buf.getShort(64).toInt() and 0xFFFF
                val validNameLen = nameByteLen.coerceIn(0, 64)
                val charCount = maxOf(0, (validNameLen - 2) / 2) // Exclude trailing UTF-16 null terminator
                val chars = CharArray(charCount) { c ->
                    (buf.getShort(c * 2).toInt() and 0xFFFF).toChar()
                }
                val name = String(chars)

                val startSector = buf.getInt(116)
                val streamSize = if (majorVersion >= 4) {
                    buf.getLong(120)
                } else {
                    buf.getInt(120).toLong() and 0xFFFF_FFFFL
                }

                entries.add(
                    DirectoryEntry(
                        name = name,
                        objectType = objectType,
                        startSector = startSector,
                        streamSize = streamSize,
                    )
                )
            }
            return entries
        }
    }
}

internal class Ole2FormatException(message: String) : Exception(message)
