package com.modlab.sandbox.engine.sandbox.pkg

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal ELF64/LE reader for `DT_NEEDED` entries. Used to decide whether a conflicting guest hook
 * library (`libbytehook.so`, `libshadowhook.so`) is a hard dependency of another extracted library
 * and therefore must not be purged.
 */
internal object ElfDynamicDependencyReader {
    private const val ELF_HEADER_SIZE = 64
    private const val PROGRAM_HEADER_SIZE = 56
    private const val DYNAMIC_ENTRY_SIZE = 16
    private const val PT_LOAD = 1
    private const val PT_DYNAMIC = 2
    private const val DT_NULL = 0L
    private const val DT_NEEDED = 1L
    private const val DT_STRTAB = 5L
    private const val MAX_STRING_LENGTH = 512

    private data class LoadSegment(val vaddr: Long, val offset: Long, val fileSize: Long)

    private data class ProgramHeaderScan(
        val dynamicOffset: Long,
        val dynamicSize: Long,
        val loadSegments: List<LoadSegment>,
    )

    private data class DynamicSectionScan(val stringTableVaddr: Long, val neededOffsets: List<Long>)

    fun readNeededLibraries(file: File): Set<String> = runCatching {
        if (!file.isFile || file.length() < ELF_HEADER_SIZE) return emptySet()
        RandomAccessFile(file, "r").use { raf ->
            val header = readBuffer(raf, 0, ELF_HEADER_SIZE)
            if (!isSupportedElf(header)) return emptySet()
            val phScan = parseProgramHeaders(raf, header) ?: return emptySet()
            val dynScan = parseDynamicEntries(raf, phScan.dynamicOffset, phScan.dynamicSize) ?: return emptySet()
            val stringTableOffset =
                vaddrToFileOffset(dynScan.stringTableVaddr, phScan.loadSegments) ?: return emptySet()
            dynScan.neededOffsets.mapNotNullTo(LinkedHashSet()) { neededOffset ->
                readCString(raf, stringTableOffset + neededOffset)?.takeIf { it.isNotBlank() }
            }
        }
    }.getOrDefault(emptySet())

    private fun parseProgramHeaders(raf: RandomAccessFile, header: ByteBuffer): ProgramHeaderScan? {
        val programHeaderOffset = header.getLong(32)
        val programHeaderEntrySize = header.getShort(54).toInt()
        val programHeaderCount = header.getShort(56).toInt()
        if (programHeaderEntrySize != PROGRAM_HEADER_SIZE || programHeaderCount <= 0) return null

        var dynamicOffset = -1L
        var dynamicSize = 0L
        val loadSegments = ArrayList<LoadSegment>()
        for (index in 0 until programHeaderCount) {
            val offset = programHeaderOffset + index.toLong() * programHeaderEntrySize
            val ph = readBuffer(raf, offset, PROGRAM_HEADER_SIZE)
            when (ph.getInt(0)) {
                PT_LOAD -> loadSegments.add(
                    LoadSegment(
                        vaddr = ph.getLong(16),
                        offset = ph.getLong(8),
                        fileSize = ph.getLong(32),
                    ),
                )

                PT_DYNAMIC -> {
                    dynamicOffset = ph.getLong(8)
                    dynamicSize = ph.getLong(32)
                }
            }
        }
        return if (dynamicOffset >= 0 && dynamicSize > 0) {
            ProgramHeaderScan(dynamicOffset, dynamicSize, loadSegments)
        } else {
            null
        }
    }

    private fun parseDynamicEntries(
        raf: RandomAccessFile,
        dynamicOffset: Long,
        dynamicSize: Long,
    ): DynamicSectionScan? {
        var stringTableVaddr = -1L
        val neededOffsets = ArrayList<Long>()
        val entryCount = (dynamicSize / DYNAMIC_ENTRY_SIZE).toInt()
        for (index in 0 until entryCount) {
            val entry = readBuffer(raf, dynamicOffset + index.toLong() * DYNAMIC_ENTRY_SIZE, DYNAMIC_ENTRY_SIZE)
            val tag = entry.getLong(0)
            val value = entry.getLong(8)
            if (tag == DT_NULL) break
            when (tag) {
                DT_NEEDED -> neededOffsets.add(value)
                DT_STRTAB -> stringTableVaddr = value
            }
        }
        return if (stringTableVaddr >= 0 && neededOffsets.isNotEmpty()) {
            DynamicSectionScan(stringTableVaddr, neededOffsets)
        } else {
            null
        }
    }

    private fun readBuffer(raf: RandomAccessFile, offset: Long, size: Int): ByteBuffer {
        val bytes = ByteArray(size)
        raf.seek(offset)
        raf.readFully(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun isSupportedElf(header: ByteBuffer): Boolean = header.get(0).toInt() == 0x7F &&
        header.get(1).toInt() == 'E'.code &&
        header.get(2).toInt() == 'L'.code &&
        header.get(3).toInt() == 'F'.code &&
        header.get(4).toInt() == 2 &&
        header.get(5).toInt() == 1

    private fun vaddrToFileOffset(vaddr: Long, segments: List<LoadSegment>): Long? =
        segments.firstOrNull { vaddr >= it.vaddr && vaddr < it.vaddr + it.fileSize }
            ?.let { it.offset + (vaddr - it.vaddr) }

    private fun readCString(raf: RandomAccessFile, offset: Long): String? = runCatching {
        raf.seek(offset)
        val builder = StringBuilder()
        var value = raf.read()
        while (value > 0 && builder.length < MAX_STRING_LENGTH) {
            builder.append(value.toChar())
            value = raf.read()
        }
        builder.toString()
    }.getOrNull()
}
