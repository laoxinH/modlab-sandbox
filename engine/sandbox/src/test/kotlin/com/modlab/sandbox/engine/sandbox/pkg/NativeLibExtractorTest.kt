package com.modlab.sandbox.engine.sandbox.pkg

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NativeLibExtractorTest {
    private val extractor = NativeLibExtractor()

    @Test
    fun `extracts arm64-v8a libraries and verifies 16KB ELF alignment`(@TempDir tempDir: File) {
        val apk = File(tempDir, "base.apk")
        createZip(
            apk,
            mapOf(
                "lib/arm64-v8a/libaligned.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "lib/arm64-v8a/lib4k.so" to buildMinimalArm64Elf(pageAlign = 4_096L),
            ),
        )
        val outDir = File(tempDir, "lib/arm64-v8a")

        val result = extractor.extractArm64Libraries(listOf(apk), outDir, "com.example.game")
        val extraction = assertInstanceOf(AppResult.Success::class.java, result).data as NativeLibExtractionResult

        assertEquals(2, extraction.extractedFiles.size)
        assertFalse(extraction.all16KbAligned)
        assertEquals(listOf("lib4k.so"), extraction.unalignedLibraries)
        assertTrue(extractor.isElf16KbAligned(File(outDir, "libaligned.so")))
        assertFalse(extractor.isElf16KbAligned(File(outDir, "lib4k.so")))
    }

    @Test
    fun `rejects APK containing only non-arm64 native libraries`(@TempDir tempDir: File) {
        val apk = File(tempDir, "legacy.apk")
        createZip(
            apk,
            mapOf("lib/x86/liblegacy.so" to ByteArray(64)),
        )
        val outDir = File(tempDir, "lib/arm64-v8a")

        val result = extractor.extractArm64Libraries(listOf(apk), outDir, "com.example.legacy")
        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        val error = assertInstanceOf(EngineError.Package::class.java, failure.error)
        assertEquals(NativeLibExtractor.CODE_ABI_UNSUPPORTED, error.code)
    }

    @Test
    fun `succeeds cleanly for pure DEX APK without native libraries`(@TempDir tempDir: File) {
        val apk = File(tempDir, "dexonly.apk")
        createZip(apk, mapOf("classes.dex" to byteArrayOf(1, 2, 3, 4)))
        val outDir = File(tempDir, "lib/arm64-v8a")

        val result = extractor.extractArm64Libraries(listOf(apk), outDir, "com.example.dexonly")
        val extraction = assertInstanceOf(AppResult.Success::class.java, result).data as NativeLibExtractionResult
        assertTrue(extraction.extractedFiles.isEmpty())
        assertTrue(extraction.all16KbAligned)
    }

    @Test
    fun `inspectApkArchiveAlignment streams ELF LOAD alignment directly from APK ZIP`(@TempDir tempDir: File) {
        val alignedApk = File(tempDir, "aligned.apk")
        createZip(
            alignedApk,
            mapOf(
                "lib/arm64-v8a/libmodlab_io.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "lib/arm64-v8a/libmodlab_xposed.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "classes.dex" to byteArrayOf(1, 2, 3),
            ),
        )
        val okReport = extractor.inspectApkArchiveAlignment(listOf(alignedApk))
        assertEquals(2, okReport.checkedLibraryCount)
        assertTrue(okReport.all16KbAligned)
        assertTrue(okReport.unalignedLibraries.isEmpty())

        val mixedApk = File(tempDir, "mixed.apk")
        createZip(
            mixedApk,
            mapOf(
                "lib/arm64-v8a/libok.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "lib/arm64-v8a/lib4k.so" to buildMinimalArm64Elf(pageAlign = 4_096L),
            ),
        )
        val badReport = extractor.inspectApkArchiveAlignment(listOf(mixedApk))
        assertEquals(2, badReport.checkedLibraryCount)
        assertFalse(badReport.all16KbAligned)
        assertEquals(listOf("lib4k.so"), badReport.unalignedLibraries)
    }

    private fun createZip(dest: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(dest.outputStream()).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }

    private fun buildMinimalArm64Elf(pageAlign: Long): ByteArray {
        val totalSize = 64 + 56
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0, 0x7F)
        buf.put(1, 'E'.code.toByte())
        buf.put(2, 'L'.code.toByte())
        buf.put(3, 'F'.code.toByte())
        buf.put(4, 2) // ELFCLASS64
        buf.put(5, 1) // ELFDATA2LSB
        buf.putShort(18, 183) // EM_AARCH64
        buf.putLong(32, 64L) // e_phoff
        buf.putShort(54, 56) // e_phentsize
        buf.putShort(56, 1) // e_phnum
        // Program header at offset 64
        buf.putInt(64, 1) // PT_LOAD
        buf.putLong(64 + 48, pageAlign) // p_align
        return buf.array()
    }
}
