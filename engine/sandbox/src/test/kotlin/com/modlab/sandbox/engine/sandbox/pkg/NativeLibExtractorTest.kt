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

    @Test
    fun `skips conflicting host hook libraries while extracting normal business libraries`(@TempDir tempDir: File) {
        val apk = File(tempDir, "bili.apk")
        createZip(
            apk,
            mapOf(
                "lib/arm64-v8a/libbili_core.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "lib/arm64-v8a/libijk.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "lib/arm64-v8a/libshadowhook.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "lib/arm64-v8a/libshadowhook_nothing.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "lib/arm64-v8a/libbytehook.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
            ),
        )
        val outDir = File(tempDir, "lib/arm64-v8a")
        outDir.mkdirs()
        File(outDir, "libshadowhook.so").writeBytes(byteArrayOf(1, 2, 3))

        val result = extractor.extractArm64Libraries(listOf(apk), outDir, "tv.danmaku.bili")
        val extraction = assertInstanceOf(AppResult.Success::class.java, result).data as NativeLibExtractionResult

        assertEquals(listOf("libbili_core.so", "libijk.so"), extraction.extractedFiles.map { it.name }.sorted())
        assertEquals(
            listOf("libbytehook.so", "libshadowhook.so", "libshadowhook_nothing.so"),
            extraction.skippedConflictingLibraries,
        )
        assertFalse(File(outDir, "libshadowhook.so").exists())
        assertFalse(File(outDir, "libbytehook.so").exists())
        assertTrue(File(outDir, "libbili_core.so").isFile)
    }

    @Test
    fun `purgeConflictingLibraries removes stale hook libraries without touching business libraries`(
        @TempDir tempDir: File,
    ) {
        val libDir = File(tempDir, "lib/arm64-v8a").apply { mkdirs() }
        File(libDir, "libshadowhook.so").writeBytes(byteArrayOf(1))
        File(libDir, "libbytehook.so").writeBytes(byteArrayOf(2))
        File(libDir, "libijk.so").writeBytes(byteArrayOf(3))

        val purged = extractor.purgeConflictingLibraries(libDir)

        assertEquals(listOf("libbytehook.so", "libshadowhook.so"), purged)
        assertFalse(File(libDir, "libshadowhook.so").exists())
        assertFalse(File(libDir, "libbytehook.so").exists())
        assertTrue(File(libDir, "libijk.so").isFile)
    }

    @Test
    fun `extracted native libraries are read-only and support safe overwrite and legacy hardening`(
        @TempDir tempDir: File,
    ) {
        val apk = File(tempDir, "readonly.apk")
        createZip(
            apk,
            mapOf("lib/arm64-v8a/libguest.so" to buildMinimalArm64Elf(pageAlign = 16_384L)),
        )
        val outDir = File(tempDir, "lib/arm64-v8a")

        val first = extractor.extractArm64Libraries(listOf(apk), outDir, "com.example.app")
        assertInstanceOf(AppResult.Success::class.java, first)
        val soFile = File(outDir, "libguest.so")
        assertTrue(soFile.isFile)
        assertFalse(soFile.canWrite(), "Extracted .so must be read-only for Android 17+ compliance")

        // Re-extracting over an existing read-only .so must succeed and re-harden read-only.
        val second = extractor.extractArm64Libraries(listOf(apk), outDir, "com.example.app")
        assertInstanceOf(AppResult.Success::class.java, second)
        assertFalse(soFile.canWrite())

        // Legacy writable .so files in libDir must be hardened on hydration.
        val legacyWritable = File(outDir, "liblegacy_writable.so").apply {
            writeBytes(buildMinimalArm64Elf(pageAlign = 16_384L))
            setWritable(true)
        }
        assertTrue(legacyWritable.canWrite())
        assertEquals(1, extractor.hardenExtractedLibrariesReadOnly(outDir))
        assertFalse(legacyWritable.canWrite())
        assertEquals(0, extractor.hardenExtractedLibrariesReadOnly(outDir))
    }

    @Test
    fun `purge keeps a conflicting hook library required by a sibling DT_NEEDED`(@TempDir tempDir: File) {
        val libDir = File(tempDir, "lib/arm64-v8a").apply { mkdirs() }
        File(libDir, "libbili_core.so").writeBytes(buildElfNeedingLibrary("libbytehook.so"))
        File(libDir, "libbytehook.so").writeBytes(byteArrayOf(2))
        File(libDir, "libshadowhook.so").writeBytes(byteArrayOf(3))

        val purged = extractor.purgeConflictingLibraries(libDir)

        assertEquals(listOf("libshadowhook.so"), purged)
        assertTrue(File(libDir, "libbytehook.so").isFile)
        assertFalse(File(libDir, "libshadowhook.so").exists())
    }

    @Test
    fun `extraction preserves a required hook library and purges the unreferenced one`(@TempDir tempDir: File) {
        val apk = File(tempDir, "bili.apk")
        createZip(
            apk,
            mapOf(
                "lib/arm64-v8a/libbili_core.so" to buildElfNeedingLibrary("libbytehook.so"),
                "lib/arm64-v8a/libbytehook.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "lib/arm64-v8a/libshadowhook.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "lib/arm64-v8a/libijk.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
            ),
        )
        val outDir = File(tempDir, "lib/arm64-v8a")

        val result = extractor.extractArm64Libraries(listOf(apk), outDir, "tv.danmaku.bili")
        val extraction = assertInstanceOf(AppResult.Success::class.java, result).data as NativeLibExtractionResult

        assertEquals(
            listOf("libbili_core.so", "libbytehook.so", "libijk.so"),
            extraction.extractedFiles.map { it.name }.sorted(),
        )
        assertEquals(listOf("libshadowhook.so"), extraction.skippedConflictingLibraries)
        assertTrue(File(outDir, "libbytehook.so").isFile)
        assertFalse(File(outDir, "libshadowhook.so").exists())
    }

    @Test
    fun `hydrate repair restores a purged hook library required by an existing guest library`(@TempDir tempDir: File) {
        val libDir = File(tempDir, "lib/arm64-v8a").apply { mkdirs() }
        File(libDir, "libbili_core.so").writeBytes(buildElfNeedingLibrary("libbytehook.so"))
        val apk = File(tempDir, "bili.apk")
        createZip(
            apk,
            mapOf("lib/arm64-v8a/libbytehook.so" to buildMinimalArm64Elf(pageAlign = 16_384L)),
        )

        val restored = extractor.ensureRequiredConflictingLibraries(listOf(apk), libDir)

        assertEquals(listOf("libbytehook.so"), restored)
        assertTrue(File(libDir, "libbytehook.so").isFile)
    }

    @Test
    fun `never extracts, retains, or restores libshadowhook even when declared in DT_NEEDED`(@TempDir tempDir: File) {
        val libDir = File(tempDir, "lib/arm64-v8a").apply { mkdirs() }
        File(libDir, "libguest_core.so").writeBytes(buildElfNeedingLibrary("libbytehook.so"))
        File(libDir, "libshadowhook.so").writeBytes(buildMinimalArm64Elf(pageAlign = 16_384L))
        File(libDir, "libshadowhook_nothing.so").writeBytes(buildMinimalArm64Elf(pageAlign = 16_384L))
        val apk = File(tempDir, "guest.apk")
        createZip(
            apk,
            mapOf(
                "lib/arm64-v8a/libbytehook.so" to buildElfNeedingLibrary("libshadowhook.so"),
                "lib/arm64-v8a/libshadowhook.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
                "lib/arm64-v8a/libshadowhook_nothing.so" to buildMinimalArm64Elf(pageAlign = 16_384L),
            ),
        )

        val purged = extractor.purgeConflictingLibraries(libDir)
        assertEquals(listOf("libshadowhook.so", "libshadowhook_nothing.so"), purged)
        assertFalse(File(libDir, "libshadowhook.so").exists())
        assertFalse(File(libDir, "libshadowhook_nothing.so").exists())

        val restored = extractor.ensureRequiredConflictingLibraries(listOf(apk), libDir)
        assertEquals(listOf("libbytehook.so"), restored)
        assertTrue(File(libDir, "libbytehook.so").isFile)
        assertFalse(File(libDir, "libshadowhook.so").exists())
        assertFalse(File(libDir, "libshadowhook_nothing.so").exists())
    }

    @Test
    fun `purge keeps hook library required only by an external downloaded plugin`(@TempDir tempDir: File) {
        val libDir = File(tempDir, "lib/arm64-v8a").apply { mkdirs() }
        File(libDir, "libbytehook.so").writeBytes(byteArrayOf(2))
        File(libDir, "libshadowhook.so").writeBytes(byteArrayOf(3))
        val pluginLibDir = File(tempDir, "data/files/pangle_p/com.byted.live.lite/version-1/lib").apply { mkdirs() }
        File(pluginLibDir, "libv_repair.so").writeBytes(buildElfNeedingLibrary("libbytehook.so"))

        val purged = extractor.purgeConflictingLibraries(libDir, listOf(File(tempDir, "data")))

        assertEquals(listOf("libshadowhook.so"), purged)
        assertTrue(File(libDir, "libbytehook.so").isFile)
        assertFalse(File(libDir, "libshadowhook.so").exists())
    }

    @Test
    fun `hydrate repair adopts a hook library shipped beside an external plugin`(@TempDir tempDir: File) {
        val libDir = File(tempDir, "lib/arm64-v8a").apply { mkdirs() }
        val pluginLibDir = File(tempDir, "data/files/pangle_p/com.byted.live.lite/version-1/lib").apply { mkdirs() }
        File(pluginLibDir, "libv_repair.so").writeBytes(buildElfNeedingLibrary("libbytehook.so"))
        File(pluginLibDir, "libbytehook.so").writeBytes(buildMinimalArm64Elf(pageAlign = 16_384L))

        val restored = extractor.ensureRequiredConflictingLibraries(
            apkFiles = emptyList(),
            libDir = libDir,
            externalDependencyRoots = listOf(File(tempDir, "data")),
        )

        assertEquals(listOf("libbytehook.so"), restored)
        assertTrue(File(libDir, "libbytehook.so").isFile)
        assertFalse(File(libDir, "libbytehook.so").canWrite())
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
