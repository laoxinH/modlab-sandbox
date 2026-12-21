package com.modlab.sandbox.engine.sandbox.pkg

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Verifies ELF64 `aarch64` `PT_LOAD` program header alignment (`p_align >= 16KB`).
 */
internal object Elf16KbAlignmentChecker {
    const val PAGE_SIZE_16KB = 16_384L

    fun isElf16KbAligned(file: File): Boolean {
        if (!file.isFile || file.length() < ELF64_HEADER_SIZE) return false
        return try {
            RandomAccessFile(file, "r").use { raf -> checkElf64LoadSegments(raf) }
        } catch (_: IOException) {
            false
        }
    }

    fun isElf16KbAligned(stream: InputStream): Boolean = try {
        checkElf64LoadSegmentsStream(stream)
    } catch (_: IOException) {
        false
    }

    fun inspectSingleApkArchive(
        apk: File,
        arm64LibPrefix: String,
        checkedNames: MutableSet<String>,
        unaligned: MutableSet<String>,
    ) {
        try {
            ZipFile(apk).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val soName = arm64LibraryNameOrNull(entry, arm64LibPrefix) ?: continue
                    checkedNames.add(soName)
                    val aligned = zip.getInputStream(entry).use { input -> isElf16KbAligned(input) }
                    if (!aligned) unaligned.add(soName)
                }
            }
        } catch (_: IOException) {
            // Skip unreadable or non-ZIP inputs without crashing diagnostics probes.
        }
    }

    private fun arm64LibraryNameOrNull(entry: ZipEntry, arm64LibPrefix: String): String? {
        if (entry.isDirectory || !entry.name.startsWith(arm64LibPrefix) || !entry.name.endsWith(".so")) {
            return null
        }
        val soName = entry.name.removePrefix(arm64LibPrefix)
        return soName.takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains("..") }
    }

    private fun checkElf64LoadSegmentsStream(stream: InputStream): Boolean {
        val headerBytes = ByteArray(ELF64_HEADER_SIZE)
        if (!readFullyOrFalse(stream, headerBytes) || !isArm64Elf64Header(headerBytes)) return false

        val header = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val phOff = header.getLong(ELF_PHOFF_OFFSET)
        val phEntSize = header.getShort(ELF_PHENTSIZE_OFFSET).toInt() and USHORT_MASK
        val phNum = header.getShort(ELF_PHNUM_OFFSET).toInt() and USHORT_MASK
        val tableBytes = phEntSize.toLong() * phNum
        val validLayout = phNum > 0 &&
            phEntSize >= ELF64_PHDR_MIN_SIZE &&
            phOff >= ELF64_HEADER_SIZE &&
            tableBytes <= MAX_PHDR_TABLE_BYTES
        return validLayout &&
            skipExact(stream, phOff - ELF64_HEADER_SIZE) &&
            verifyProgramHeadersFromStream(stream, phEntSize, phNum)
    }

    private fun verifyProgramHeadersFromStream(stream: InputStream, phEntSize: Int, phNum: Int): Boolean {
        val phBytes = ByteArray(phEntSize)
        var loadCount = 0
        for (index in 0 until phNum) {
            if (!readFullyOrFalse(stream, phBytes)) return false
            val buf = ByteBuffer.wrap(phBytes).order(ByteOrder.LITTLE_ENDIAN)
            if (buf.getInt(0) == PT_LOAD) {
                loadCount++
                if (buf.getLong(ELF64_PHDR_ALIGN_OFFSET) < PAGE_SIZE_16KB) return false
            }
        }
        return loadCount > 0
    }

    private fun readFullyOrFalse(stream: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val read = stream.read(buffer, offset, buffer.size - offset)
            if (read < 0) return false
            offset += read
        }
        return true
    }

    private fun skipExact(stream: InputStream, byteCount: Long): Boolean {
        var remaining = byteCount
        val scratch = ByteArray(SKIP_BUFFER_SIZE)
        while (remaining > 0L) {
            val chunk = minOf(remaining, scratch.size.toLong()).toInt()
            val read = stream.read(scratch, 0, chunk)
            if (read < 0) return false
            remaining -= read
        }
        return true
    }

    private fun checkElf64LoadSegments(raf: RandomAccessFile): Boolean {
        val headerBytes = ByteArray(ELF64_HEADER_SIZE)
        raf.readFully(headerBytes)
        if (!isArm64Elf64Header(headerBytes)) return false

        val header = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val phOff = header.getLong(ELF_PHOFF_OFFSET)
        val phEntSize = header.getShort(ELF_PHENTSIZE_OFFSET).toInt() and USHORT_MASK
        val phNum = header.getShort(ELF_PHNUM_OFFSET).toInt() and USHORT_MASK
        return phNum > 0 && phEntSize >= ELF64_PHDR_MIN_SIZE && verifyProgramHeaders(raf, phOff, phEntSize, phNum)
    }

    private fun isArm64Elf64Header(headerBytes: ByteArray): Boolean {
        val hasMagic = headerBytes[0] == ELF_MAGIC_0 &&
            headerBytes[1] == ELF_MAGIC_1 &&
            headerBytes[2] == ELF_MAGIC_2 &&
            headerBytes[3] == ELF_MAGIC_3
        val isElf64Le = headerBytes[ELF_CLASS_OFFSET] == ELF_CLASS_64 &&
            headerBytes[ELF_DATA_OFFSET] == ELF_DATA_LSB
        val machine = ByteBuffer.wrap(headerBytes)
            .order(ByteOrder.LITTLE_ENDIAN)
            .getShort(ELF_MACHINE_OFFSET)
            .toInt() and USHORT_MASK
        return hasMagic && isElf64Le && machine == EM_AARCH64
    }

    private fun verifyProgramHeaders(raf: RandomAccessFile, phOff: Long, phEntSize: Int, phNum: Int): Boolean {
        val phBytes = ByteArray(phEntSize)
        var loadCount = 0
        for (index in 0 until phNum) {
            val offset = phOff + index.toLong() * phEntSize
            if (offset + phEntSize > raf.length()) return false
            raf.seek(offset)
            raf.readFully(phBytes)
            val buf = ByteBuffer.wrap(phBytes).order(ByteOrder.LITTLE_ENDIAN)
            val pType = buf.getInt(0)
            if (pType == PT_LOAD) {
                loadCount++
                val pAlign = buf.getLong(ELF64_PHDR_ALIGN_OFFSET)
                if (pAlign < PAGE_SIZE_16KB) return false
            }
        }
        return loadCount > 0
    }

    private const val ELF64_HEADER_SIZE = 64
    private const val ELF64_PHDR_MIN_SIZE = 56
    private const val ELF64_PHDR_ALIGN_OFFSET = 48
    private const val ELF_MAGIC_0: Byte = 0x7F
    private const val ELF_MAGIC_1: Byte = 'E'.code.toByte()
    private const val ELF_MAGIC_2: Byte = 'L'.code.toByte()
    private const val ELF_MAGIC_3: Byte = 'F'.code.toByte()
    private const val ELF_CLASS_OFFSET = 4
    private const val ELF_DATA_OFFSET = 5
    private const val ELF_CLASS_64: Byte = 2
    private const val ELF_DATA_LSB: Byte = 1
    private const val ELF_MACHINE_OFFSET = 18
    private const val ELF_PHOFF_OFFSET = 32
    private const val ELF_PHENTSIZE_OFFSET = 54
    private const val ELF_PHNUM_OFFSET = 56
    private const val EM_AARCH64 = 183
    private const val PT_LOAD = 1
    private const val USHORT_MASK = 0xFFFF
    private const val MAX_PHDR_TABLE_BYTES = 1_048_576L
    private const val SKIP_BUFFER_SIZE = 4096
}
