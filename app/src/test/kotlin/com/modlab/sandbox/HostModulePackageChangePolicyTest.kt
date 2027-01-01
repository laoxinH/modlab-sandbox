package com.modlab.sandbox

import android.content.Intent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HostModulePackageChangePolicyTest {
    @Test
    fun `ignores ordinary app install and replacing remove events`() = runTest {
        assertFalse(
            HostModulePackageChangePolicy.shouldTriggerSync(
                action = Intent.ACTION_PACKAGE_ADDED,
                packageName = "com.ordinary.app",
                hostPackageName = "com.modlab.sandbox",
                isReplacing = false,
                isKnownModule = { false },
                hasXposedModuleProp = { false },
            ),
        )
        assertFalse(
            HostModulePackageChangePolicy.shouldTriggerSync(
                action = Intent.ACTION_PACKAGE_REMOVED,
                packageName = "com.known.module",
                hostPackageName = "com.modlab.sandbox",
                isReplacing = true,
                isKnownModule = { true },
                hasXposedModuleProp = { false },
            ),
        )
    }

    @Test
    fun `triggers sync for known module changes and newly installed api 102 modules`() = runTest {
        assertTrue(
            HostModulePackageChangePolicy.shouldTriggerSync(
                action = Intent.ACTION_PACKAGE_REPLACED,
                packageName = "com.known.module",
                hostPackageName = "com.modlab.sandbox",
                isReplacing = true,
                isKnownModule = { true },
                hasXposedModuleProp = { false },
            ),
        )
        assertTrue(
            HostModulePackageChangePolicy.shouldTriggerSync(
                action = Intent.ACTION_PACKAGE_ADDED,
                packageName = "com.brand.new.module",
                hostPackageName = "com.modlab.sandbox",
                isReplacing = false,
                isKnownModule = { false },
                hasXposedModuleProp = { true },
            ),
        )
        assertTrue(
            HostModulePackageChangePolicy.shouldTriggerSync(
                action = Intent.ACTION_PACKAGE_REMOVED,
                packageName = "com.known.module",
                hostPackageName = "com.modlab.sandbox",
                isReplacing = false,
                isKnownModule = { true },
                hasXposedModuleProp = { false },
            ),
        )
    }

    @Test
    fun `detects modern module_prop and legacy assets xposed_init metadata in host APKs`(@TempDir tempDir: Path) {
        val modernApk = writeApk(
            tempDir.resolve("modern.apk").toFile(),
            mapOf("META-INF/xposed/module.prop" to "minApiVersion=102"),
        )
        val legacyApk = writeApk(
            tempDir.resolve("legacy.apk").toFile(),
            mapOf("assets/xposed_init" to "\uFEFF# comment\ncom.legacy.Entry\n"),
        )
        val emptyLegacyApk = writeApk(
            tempDir.resolve("empty-legacy.apk").toFile(),
            mapOf("assets/xposed_init" to "# only comment\n   "),
        )
        val ordinaryApk = writeApk(
            tempDir.resolve("ordinary.apk").toFile(),
            mapOf("AndroidManifest.xml" to "stub"),
        )

        assertTrue(HostModulePackageChangeReceiver.hasXposedMetadataInApk(modernApk))
        assertTrue(HostModulePackageChangeReceiver.hasXposedMetadataInApk(legacyApk))
        assertFalse(HostModulePackageChangeReceiver.hasXposedMetadataInApk(emptyLegacyApk))
        assertFalse(HostModulePackageChangeReceiver.hasXposedMetadataInApk(ordinaryApk))
        assertFalse(HostModulePackageChangeReceiver.hasXposedMetadataInApk(tempDir.resolve("missing.apk").toFile()))
    }

    private fun writeApk(target: File, entries: Map<String, String>): File {
        ZipOutputStream(target.outputStream()).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return target
    }
}
