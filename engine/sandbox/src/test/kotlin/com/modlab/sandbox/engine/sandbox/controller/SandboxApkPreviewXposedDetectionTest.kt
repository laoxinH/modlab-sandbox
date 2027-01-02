package com.modlab.sandbox.engine.sandbox.controller

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SandboxApkPreviewXposedDetectionTest {
    @Test
    fun `detects modern libxposed module prop marker`(@TempDir tempDir: File) {
        val apk = writeZip(tempDir, "modern.apk", mapOf("META-INF/xposed/module.prop" to "minApiVersion=102\n"))
        assertTrue(SandboxApkPreviewInspector.hasXposedArchiveMarker(apk))
    }

    @Test
    fun `detects non-empty legacy xposed init marker`(@TempDir tempDir: File) {
        val content = """
            # comment
            com.example.HookInit
        """.trimIndent()
        val apk = writeZip(tempDir, "legacy.apk", mapOf("assets/xposed_init" to content))
        assertTrue(SandboxApkPreviewInspector.hasXposedArchiveMarker(apk))
    }

    @Test
    fun `ignores empty or comment-only xposed init marker`(@TempDir tempDir: File) {
        val content = """

            # just comment

        """.trimIndent()
        val apk = writeZip(tempDir, "empty_init.apk", mapOf("assets/xposed_init" to content))
        assertFalse(SandboxApkPreviewInspector.hasXposedArchiveMarker(apk))
    }

    @Test
    fun `returns false for regular APK and missing or corrupt files`(@TempDir tempDir: File) {
        val regularApk = writeZip(tempDir, "regular.apk", mapOf("AndroidManifest.xml" to "dummy"))
        assertFalse(SandboxApkPreviewInspector.hasXposedArchiveMarker(regularApk))

        val missingApk = File(tempDir, "missing.apk")
        assertFalse(SandboxApkPreviewInspector.hasXposedArchiveMarker(missingApk))

        val corruptApk = File(tempDir, "corrupt.apk").apply { writeText("not a zip archive") }
        assertFalse(SandboxApkPreviewInspector.hasXposedArchiveMarker(corruptApk))
    }

    private fun writeZip(dir: File, name: String, entries: Map<String, String>): File = File(dir, name).also { file ->
        ZipOutputStream(file.outputStream()).use { zos ->
            entries.forEach { (path, content) ->
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
    }
}
