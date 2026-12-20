package com.modlab.sandbox.engine.sandbox.pkg

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ElfDynamicDependencyReaderTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `reads DT_NEEDED entries from a minimal arm64 elf`() {
        val file = File(tempDir, "libbili_core.so").apply {
            writeBytes(buildElfNeedingLibrary("libbytehook.so"))
        }

        assertEquals(setOf("libbytehook.so"), ElfDynamicDependencyReader.readNeededLibraries(file))
    }

    @Test
    fun `non elf or truncated input yields no dependencies`() {
        val textFile = File(tempDir, "libnotelf.so").apply { writeText("not an elf") }
        val truncated = File(tempDir, "libtruncated.so").apply {
            writeBytes(ByteArray(16))
        }

        assertTrue(ElfDynamicDependencyReader.readNeededLibraries(textFile).isEmpty())
        assertTrue(ElfDynamicDependencyReader.readNeededLibraries(truncated).isEmpty())
        assertTrue(ElfDynamicDependencyReader.readNeededLibraries(File(tempDir, "missing.so").apply { }).isEmpty())
    }
}
