package com.modlab.sandbox.engine.sandbox.pkg

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Builds a minimal ELF64/LE shared object with one `DT_NEEDED` entry. The only PT_LOAD maps the
 * whole file at vaddr 0, so DT_STRTAB can be resolved without a real linker.
 */
internal fun buildElfNeedingLibrary(neededName: String, pageAlign: Long = 16_384L): ByteArray {
    val headerSize = 64
    val programHeaderSize = 56
    val programHeaderCount = 2
    val dynamicOffset = headerSize + programHeaderSize * programHeaderCount
    val dynamicEntrySize = 16
    val dynamicSize = dynamicEntrySize * 4
    val stringTableOffset = dynamicOffset + dynamicSize
    val stringTable = "\u0000$neededName\u0000".toByteArray(Charsets.UTF_8)
    val totalSize = stringTableOffset + stringTable.size
    val buffer = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)

    buffer.put(0, 0x7F)
    buffer.put(1, 'E'.code.toByte())
    buffer.put(2, 'L'.code.toByte())
    buffer.put(3, 'F'.code.toByte())
    buffer.put(4, 2) // ELFCLASS64
    buffer.put(5, 1) // ELFDATA2LSB
    buffer.putShort(18, 183) // EM_AARCH64
    buffer.putLong(32, headerSize.toLong()) // e_phoff
    buffer.putShort(54, programHeaderSize.toShort()) // e_phentsize
    buffer.putShort(56, programHeaderCount.toShort()) // e_phnum

    // PT_LOAD: file offset 0 == vaddr 0, covers the whole file.
    buffer.putInt(64, 1)
    buffer.putLong(64 + 8, 0L)
    buffer.putLong(64 + 16, 0L)
    buffer.putLong(64 + 32, totalSize.toLong())
    buffer.putLong(64 + 40, totalSize.toLong())
    buffer.putLong(64 + 48, pageAlign)

    // PT_DYNAMIC.
    val dynamicHeaderOffset = 64 + programHeaderSize
    buffer.putInt(dynamicHeaderOffset, 2)
    buffer.putLong(dynamicHeaderOffset + 8, dynamicOffset.toLong())
    buffer.putLong(dynamicHeaderOffset + 16, dynamicOffset.toLong())
    buffer.putLong(dynamicHeaderOffset + 32, dynamicSize.toLong())
    buffer.putLong(dynamicHeaderOffset + 40, dynamicSize.toLong())
    buffer.putLong(dynamicHeaderOffset + 48, 8L)

    buffer.putLong(dynamicOffset, 1L) // DT_NEEDED
    buffer.putLong(dynamicOffset + 8, 1L) // offset of name in dynstr
    buffer.putLong(dynamicOffset + 16, 5L) // DT_STRTAB
    buffer.putLong(dynamicOffset + 24, stringTableOffset.toLong())
    buffer.putLong(dynamicOffset + 32, 10L) // DT_STRSZ
    buffer.putLong(dynamicOffset + 40, stringTable.size.toLong())
    buffer.putLong(dynamicOffset + 48, 0L) // DT_NULL

    stringTable.copyInto(buffer.array(), stringTableOffset)
    return buffer.array()
}
