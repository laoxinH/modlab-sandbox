package com.modlab.sandbox.engine.sandbox.pkg

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

data class NativeLibExtractionResult(
    val extractedFiles: List<File>,
    val all16KbAligned: Boolean,
    val unalignedLibraries: List<String>,
    val skippedConflictingLibraries: List<String> = emptyList(),
)

data class PageAlignmentReport(
    val checkedLibraryCount: Int,
    val all16KbAligned: Boolean,
    val unalignedLibraries: List<String>,
)

/**
 * Extracts `arm64-v8a` native libraries from base/split APKs and verifies ELF 16KB (`0x4000`) alignment.
 */
class NativeLibExtractor {
    fun extractArm64Libraries(
        apkFiles: List<File>,
        outputDir: File,
        packageName: String,
    ): AppResult<NativeLibExtractionResult> {
        if (apkFiles.isEmpty()) {
            return AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_NO_APK_INPUT,
                    message = "No APK files supplied for native library extraction",
                ),
            )
        }
        return try {
            performExtraction(apkFiles, outputDir, packageName)
        } catch (ex: IOException) {
            AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_EXTRACT_IO_FAILED,
                    message = "Failed to extract arm64-v8a native libraries: ${ex.message}",
                    cause = ex,
                ),
            )
        }
    }

    fun inspectDirectoryAlignment(libDirs: List<File>): PageAlignmentReport {
        val soFiles = libDirs
            .filter { it.isDirectory }
            .flatMap { dir -> dir.listFiles { f -> f.isFile && f.name.endsWith(".so") }?.toList().orEmpty() }
        val unaligned = soFiles.filterNot { isElf16KbAligned(it) }.map { it.name }.sorted()
        return PageAlignmentReport(
            checkedLibraryCount = soFiles.size,
            all16KbAligned = unaligned.isEmpty(),
            unalignedLibraries = unaligned,
        )
    }

    /**
     * Streams ELF64 `PT_LOAD` program headers directly from arm64-v8a `.so` entries inside
     * installed base/split APK ZIP archives without extracting libraries to disk (`extractNativeLibs=false`).
     */
    fun inspectApkArchiveAlignment(apkFiles: List<File>): PageAlignmentReport {
        val checkedNames = LinkedHashSet<String>()
        val unaligned = LinkedHashSet<String>()
        apkFiles.filter { it.isFile && it.canRead() }.forEach { apk ->
            inspectSingleApkArchive(apk, checkedNames, unaligned)
        }
        return PageAlignmentReport(
            checkedLibraryCount = checkedNames.size,
            all16KbAligned = unaligned.isEmpty(),
            unalignedLibraries = unaligned.sorted(),
        )
    }

    fun isElf16KbAligned(file: File): Boolean {
        if (!file.isFile || file.length() < ELF64_HEADER_SIZE) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                checkElf64LoadSegments(raf)
            }
        } catch (_: IOException) {
            false
        }
    }

    internal fun isElf16KbAligned(stream: InputStream): Boolean = try {
        checkElf64LoadSegmentsStream(stream)
    } catch (_: IOException) {
        false
    }

    private fun performExtraction(
        apkFiles: List<File>,
        outputDir: File,
        packageName: String,
    ): AppResult<NativeLibExtractionResult> {
        val state = ExtractionAccumulator()
        for (apk in apkFiles) {
            val error = extractFromSingleApk(apk, outputDir, packageName, state)
            if (error != null) return AppResult.Failure(error)
        }
        return if (!state.foundArm64 && state.foundUnsupportedAbi) {
            AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_ABI_UNSUPPORTED,
                    message = "APK contains native libraries without ${SandboxPathLayout.PRIMARY_ABI} support",
                    context = mapOf("requiredAbi" to SandboxPathLayout.PRIMARY_ABI),
                ),
            )
        } else {
            AppResult.Success(
                NativeLibExtractionResult(
                    extractedFiles = state.extracted,
                    all16KbAligned = state.unaligned.isEmpty(),
                    unalignedLibraries = state.unaligned.sorted(),
                    skippedConflictingLibraries = state.skippedConflicting.sorted(),
                ),
            )
        }
    }

    /**
     * Purges any previously extracted host-conflicting native hook libraries from [libDir]
     * (e.g. `libshadowhook.so`, `libbytehook.so`) so guests cannot load a duplicate hook engine
     * and trigger `SIGTRAP` by double-hooking `linker64`.
     */
    fun purgeConflictingLibraries(libDir: File): List<String> {
        if (!libDir.isDirectory) return emptyList()
        return CONFLICTING_HOST_HOOK_LIBS.mapNotNull { soName ->
            val file = File(libDir, soName)
            if (file.isFile) {
                file.setWritable(true)
                if (file.delete()) soName else null
            } else {
                null
            }
        }.sorted()
    }

    /**
     * Hardens previously extracted `.so` files in [libDir] to read-only (`r-x`, non-writable) so
     * Android 17+ (`SDK >= 37`) never emits `Attempt to load writable file` warnings or rejects
     * `dlopen` on future Android releases.
     */
    fun hardenExtractedLibrariesReadOnly(libDir: File): Int {
        if (!libDir.isDirectory) return 0
        var hardenedCount = 0
        libDir.listFiles { f -> f.isFile && f.name.endsWith(".so") }?.forEach { soFile ->
            if (soFile.canWrite()) {
                hardenReadOnlyLibraryFile(soFile)
                hardenedCount++
            }
        }
        return hardenedCount
    }

    private fun extractFromSingleApk(
        apk: File,
        outputDir: File,
        packageName: String,
        state: ExtractionAccumulator,
    ): EngineError.Package? {
        if (!apk.isFile || !apk.canRead()) {
            return EngineError.Package(
                packageName = packageName,
                code = CODE_APK_UNREADABLE,
                message = "APK is missing or unreadable: ${apk.path}",
            )
        }
        ZipFile(apk).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.isDirectory && entry.name.startsWith("lib/") && entry.name.endsWith(".so")) {
                    handleLibEntry(zip, entry, outputDir, state)
                }
            }
        }
        return null
    }

    private fun handleLibEntry(
        zip: ZipFile,
        entry: java.util.zip.ZipEntry,
        outputDir: File,
        state: ExtractionAccumulator,
    ) {
        if (!entry.name.startsWith(ARM64_LIB_PREFIX)) {
            state.foundUnsupportedAbi = true
            return
        }
        val soName = entry.name.removePrefix(ARM64_LIB_PREFIX)
        if (soName.isEmpty() || soName.contains('/') || soName.contains("..")) return

        state.foundArm64 = true
        if (soName in CONFLICTING_HOST_HOOK_LIBS) {
            state.skippedConflicting.add(soName)
            val existing = File(outputDir, soName)
            if (existing.isFile) {
                existing.setWritable(true)
                existing.delete()
            }
            return
        }
        outputDir.mkdirs()
        val outFile = File(outputDir, soName)
        if (outFile.exists()) {
            outFile.setWritable(true)
        }
        zip.getInputStream(entry).use { input ->
            outFile.outputStream().use { output -> input.copyTo(output) }
        }
        hardenReadOnlyLibraryFile(outFile)
        state.extracted.add(outFile)
        if (!isElf16KbAligned(outFile)) {
            state.unaligned.add(soName)
        }
    }

    private class ExtractionAccumulator {
        var foundArm64: Boolean = false
        var foundUnsupportedAbi: Boolean = false
        val extracted = mutableListOf<File>()
        val unaligned = mutableListOf<String>()
        val skippedConflicting = LinkedHashSet<String>()
    }

    private fun inspectSingleApkArchive(apk: File, checkedNames: MutableSet<String>, unaligned: MutableSet<String>) {
        try {
            ZipFile(apk).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val soName = arm64LibraryNameOrNull(entry) ?: continue
                    checkedNames.add(soName)
                    val aligned = zip.getInputStream(entry).use { input -> isElf16KbAligned(input) }
                    if (!aligned) unaligned.add(soName)
                }
            }
        } catch (_: IOException) {
            // Skip unreadable or non-ZIP inputs without crashing diagnostics probes.
        }
    }

    private fun arm64LibraryNameOrNull(entry: java.util.zip.ZipEntry): String? {
        if (entry.isDirectory || !entry.name.startsWith(ARM64_LIB_PREFIX) || !entry.name.endsWith(".so")) {
            return null
        }
        val soName = entry.name.removePrefix(ARM64_LIB_PREFIX)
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

    companion object {
        const val PAGE_SIZE_16KB = 16_384L

        internal fun hardenReadOnlyLibraryFile(file: File) {
            file.setReadable(true, false)
            file.setExecutable(true, false)
            file.setWritable(false, false)
            file.setReadOnly()
        }
        const val CODE_NO_APK_INPUT = "ENG_PKG_NO_APK"
        const val CODE_APK_UNREADABLE = "ENG_PKG_APK_UNREADABLE"
        const val CODE_EXTRACT_IO_FAILED = "ENG_PKG_LIB_EXTRACT"
        const val CODE_ABI_UNSUPPORTED = "ENG_PKG_ABI_UNSUPPORTED"

        val CONFLICTING_HOST_HOOK_LIBS: Set<String> = setOf(
            "libshadowhook.so",
            "libshadowhook_nothing.so",
            "libbytehook.so",
        )

        private const val ARM64_LIB_PREFIX = "lib/${SandboxPathLayout.PRIMARY_ABI}/"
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
}
