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
    fun `parses legacy api 82-93 apk with assets xposed_init including BOM and comments`(@TempDir tempDir: Path) {
        val bom = "\uFEFF"
        val apk = writeZip(
            tempDir.resolve("legacy-api82.apk").toFile(),
            mapOf(
                XposedModuleMetadataParser.ENTRY_LEGACY_XPOSED_INIT to """
                    $bom# legacy entry list
                    com.legacy.mod.MainHook
                    com.legacy.mod.ExtraHook # inline comment
                    com.legacy.mod.MainHook
                """.trimIndent(),
            ),
        )

        val result = parser.parseApk(apk, "com.legacy.mod")

        val metadata = assertInstanceOf(AppResult.Success::class.java, result).data as XposedModuleMetadata
        assertTrue(metadata.isLegacy)
        assertEquals(82, metadata.minApiVersion)
        assertEquals(93, metadata.targetApiVersion)
        assertFalse(metadata.staticScope)
        assertEquals(listOf("com.legacy.mod.MainHook", "com.legacy.mod.ExtraHook"), metadata.entryClasses)
        assertTrue(metadata.defaultScopes.isEmpty())
    }

    @Test
    fun `rejects apk missing module prop and non-empty assets xposed_init`(@TempDir tempDir: Path) {
        val regularApk = writeZip(
            tempDir.resolve("regular-app.apk").toFile(),
            mapOf("AndroidManifest.xml" to "stub"),
        )
        val regularResult = parser.parseApk(regularApk, "com.regular.app")
        val regularFailure = assertInstanceOf(AppResult.Failure::class.java, regularResult)
        val regularError = assertInstanceOf(EngineError.Xposed::class.java, regularFailure.error)
        assertEquals(XposedModuleMetadataParser.CODE_MISSING_MODULE_PROP, regularError.code)
        assertEquals("com.regular.app", regularError.modulePackage)

        val emptyLegacyApk = writeZip(
            tempDir.resolve("empty-legacy.apk").toFile(),
            mapOf(XposedModuleMetadataParser.ENTRY_LEGACY_XPOSED_INIT to "# comment only\n   "),
        )
        val emptyResult = parser.parseApk(emptyLegacyApk, "com.empty.legacy")
        assertEquals(
            XposedModuleMetadataParser.CODE_MISSING_MODULE_PROP,
            assertInstanceOf(AppResult.Failure::class.java, emptyResult).error.code,
        )
    }

    @Test
    fun `accepts libxposed API range overlapping 101-102 such as 100-102 and 101-103`() {
        for ((minApi, targetApi) in listOf(100 to 102, 100 to 101, 101 to 103)) {
            val result = parser.parseRawContent(
                modulePropText = "minApiVersion=$minApi\ntargetApiVersion=$targetApi\nstaticScope=true",
                javaInitText = "com.example.mod.Entry",
                scopeListText = "com.target.app",
                packageNameHint = "com.example.range.$minApi.$targetApi",
            )
            val metadata = assertInstanceOf(AppResult.Success::class.java, result).data as XposedModuleMetadata
            assertEquals(minApi, metadata.minApiVersion)
            assertEquals(targetApi, metadata.targetApiVersion)
            assertTrue(metadata.staticScope)
            assertFalse(metadata.isLegacy)
        }
    }

    @Test
    fun `rejects unsupported api versions including api 82 api 100 and api 103`(@TempDir tempDir: Path) {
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

        for ((minApi, targetApi) in listOf("100" to "100", "82" to "102")) {
            val result = parser.parseRawContent(
                modulePropText = "minApiVersion=$minApi\ntargetApiVersion=$targetApi",
                javaInitText = "com.example.Mod",
                scopeListText = null,
                packageNameHint = "com.bad.range.$minApi.$targetApi",
            )
            assertEquals(
                XposedModuleMetadataParser.CODE_UNSUPPORTED_API,
                assertInstanceOf(AppResult.Failure::class.java, result).error.code,
            )
        }

        for ((minApi, targetApi) in listOf("102" to "100", "100" to "notANumber")) {
            val result = parser.parseRawContent(
                modulePropText = "minApiVersion=$minApi\ntargetApiVersion=$targetApi",
                javaInitText = "com.example.Mod",
                scopeListText = null,
                packageNameHint = "com.invalid.range.$minApi.$targetApi",
            )
            assertEquals(
                XposedModuleMetadataParser.CODE_INVALID_API_VERSION,
                assertInstanceOf(AppResult.Failure::class.java, result).error.code,
            )
        }

        // Even if assets/xposed_init exists, an explicit module.prop with minApiVersion=100 is still rejected.
        val api100Apk = writeZip(
            tempDir.resolve("api100-with-init.apk").toFile(),
            mapOf(
                XposedModuleMetadataParser.ENTRY_MODULE_PROP to "minApiVersion=100",
                XposedModuleMetadataParser.ENTRY_JAVA_INIT to "com.bad.api100.ModernEntry",
                XposedModuleMetadataParser.ENTRY_LEGACY_XPOSED_INIT to "com.bad.api100.LegacyEntry",
            ),
        )
        assertEquals(
            XposedModuleMetadataParser.CODE_UNSUPPORTED_API,
            assertInstanceOf(AppResult.Failure::class.java, parser.parseApk(api100Apk, "com.bad.api100")).error.code,
        )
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
