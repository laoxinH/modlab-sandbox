package com.modlab.sandbox.engine.xposed

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class XposedModuleMetadataParserTest {
    private val parser = XposedModuleMetadataParser()

    @Test
    fun `parses valid API 102 module apk with prop init and scope`(@TempDir tempDir: Path) {
        val apk = writeZip(
            tempDir.resolve("valid-module.apk").toFile(),
            mapOf(
                XposedModuleMetadataParser.ENTRY_MODULE_PROP to """
                    minApiVersion=102
                    targetApiVersion=102
                    staticScope=true
                    name=Demo Hook
                    version=2.1.0
                """.trimIndent(),
                XposedModuleMetadataParser.ENTRY_JAVA_INIT to """
                    # Main entry
                    com.example.mod.MainModule
                    com.example.mod.SecondaryModule # inline comment
                    com.example.mod.MainModule
                """.trimIndent(),
                XposedModuleMetadataParser.ENTRY_SCOPE_LIST to """
                    # Target apps
                    com.target.alpha
                    com.target.beta
                """.trimIndent(),
            ),
        )

        val result = parser.parseApk(apk, "com.example.mod")

        val metadata = assertInstanceOf(AppResult.Success::class.java, result).data as XposedModuleMetadata
        assertEquals(102, metadata.minApiVersion)
        assertEquals(102, metadata.targetApiVersion)
        assertTrue(metadata.staticScope)
        assertEquals(listOf("com.example.mod.MainModule", "com.example.mod.SecondaryModule"), metadata.entryClasses)
        assertEquals(listOf("com.target.alpha", "com.target.beta"), metadata.defaultScopes)
        assertEquals("Demo Hook", metadata.properties["name"])
    }

    @Test
    fun `rejects apk missing module prop as legacy or non-xposed`(@TempDir tempDir: Path) {
        val apk = writeZip(
            tempDir.resolve("legacy-api82.apk").toFile(),
            mapOf("assets/xposed_init" to "de.robv.android.xposed.LegacyMod"),
        )

        val result = parser.parseApk(apk, "com.legacy.mod")

        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        val error = assertInstanceOf(EngineError.Xposed::class.java, failure.error)
        assertEquals("ENG_XP_MISSING_MODULE_PROP", error.code)
        assertEquals("com.legacy.mod", error.modulePackage)
    }

    @Test
    fun `rejects unsupported api versions including api 82 api 100 and api 103`() {
        for (badApi in listOf(82, 100, 103)) {
            val result = parser.parseRawContent(
                modulePropText = "minApiVersion=$badApi",
                javaInitText = "com.example.Mod",
                scopeListText = null,
                packageNameHint = "com.bad.api$badApi",
            )
            val failure = assertInstanceOf(AppResult.Failure::class.java, result)
            val error = assertInstanceOf(EngineError.Xposed::class.java, failure.error)
            assertEquals("ENG_XP_UNSUPPORTED_API", error.code)
        }
    }

    @Test
    fun `rejects module with empty java_init list`() {
        val result = parser.parseRawContent(
            modulePropText = "minApiVersion=102\nstaticScope=false",
            javaInitText = "# only comments\n   ",
            scopeListText = "com.target.app",
            packageNameHint = "com.empty.init",
        )

        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        val error = assertInstanceOf(EngineError.Xposed::class.java, failure.error)
        assertEquals("ENG_XP_MISSING_ENTRY_CLASS", error.code)
    }

    @Test
    fun `returns structured error for unreadable or corrupt apk`(@TempDir tempDir: Path) {
        val missing = tempDir.resolve("missing.apk").toFile()
        val missingResult = parser.parseApk(missing, "com.missing")
        assertEquals(
            "ENG_XP_APK_UNREADABLE",
            assertInstanceOf(AppResult.Failure::class.java, missingResult).error.code,
        )

        val corrupt = tempDir.resolve("corrupt.apk").toFile().apply { writeText("not-a-zip") }
        val corruptResult = parser.parseApk(corrupt, "com.corrupt")
        val corruptError = assertInstanceOf(AppResult.Failure::class.java, corruptResult).error
        assertEquals("ENG_XP_APK_CORRUPT", corruptError.code)
        assertFalse(corruptError.message.isBlank())
    }

    @Test
    fun `strips UTF-8 BOM from module prop java_init and scope list`(@TempDir tempDir: Path) {
        val bom = "\uFEFF"
        val apk = writeZip(
            tempDir.resolve("bom-module.apk").toFile(),
            mapOf(
                XposedModuleMetadataParser.ENTRY_MODULE_PROP to
                    "${bom}minApiVersion=102\ntargetApiVersion=102\nname=BOM Mod",
                XposedModuleMetadataParser.ENTRY_JAVA_INIT to "${bom}com.example.bom.Entry",
                XposedModuleMetadataParser.ENTRY_SCOPE_LIST to "${bom}com.target.bom",
            ),
        )

        val result = parser.parseApk(apk, "com.example.bom")
        val metadata = assertInstanceOf(AppResult.Success::class.java, result).data as XposedModuleMetadata
        assertEquals(102, metadata.minApiVersion)
        assertEquals(102, metadata.targetApiVersion)
        assertEquals("BOM Mod", metadata.properties["name"])
        assertEquals(listOf("com.example.bom.Entry"), metadata.entryClasses)
        assertEquals(listOf("com.target.bom"), metadata.defaultScopes)
    }

    companion object {
        fun writeZip(targetFile: File, entries: Map<String, String>): File {
            ZipOutputStream(targetFile.outputStream()).use { zos ->
                for ((path, content) in entries) {
                    zos.putNextEntry(ZipEntry(path))
                    zos.write(content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
            return targetFile
        }
    }
}
