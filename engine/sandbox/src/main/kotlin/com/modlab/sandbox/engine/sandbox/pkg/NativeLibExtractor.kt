package com.modlab.sandbox.engine.sandbox.pkg

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

data class NativeLibExtractionResult(
    val extractedFiles: List<File>,
    val all16KbAligned: Boolean,
    val unalignedLibraries: List<String>,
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
                ),
            )
        }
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
        outputDir.mkdirs()
        val outFile = File(outputDir, soName)
        zip.getInputStream(entry).use { input ->
            outFile.outputStream().use { output -> input.copyTo(output) }
        }
        outFile.setReadable(true, false)
        outFile.setExecutable(true, false)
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
        const val CODE_NO_APK_INPUT = "ENG_PKG_NO_APK"
        const val CODE_APK_UNREADABLE = "ENG_PKG_APK_UNREADABLE"
        const val CODE_EXTRACT_IO_FAILED = "ENG_PKG_LIB_EXTRACT"
        const val CODE_ABI_UNSUPPORTED = "ENG_PKG_ABI_UNSUPPORTED"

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
    }
}
