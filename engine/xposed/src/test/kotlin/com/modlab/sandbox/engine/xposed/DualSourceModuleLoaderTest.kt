package com.modlab.sandbox.engine.xposed

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.ModuleScope
import com.modlab.sandbox.core.model.ModuleSource
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class DualSourceModuleLoaderTest {
    @Test
    fun `discovers modern API 102 and legacy API 82-93 host modules and rejects API 100`(@TempDir tempDir: Path) {
        val hostProvider = mockk<HostPackageProvider>()
        every { hostProvider.listInstalledPackages() } returns AppResult.Success(buildMixedHostRecords(tempDir))

        val report = assertInstanceOf(
            AppResult.Success::class.java,
            DualSourceModuleLoader(hostProvider).discoverHostModules(),
        ).data as HostModuleDiscoveryReport

        assertEquals(3, report.discovered.size)
        assertEquals(
            setOf("com.host.mod", "com.range.mod", "com.legacy.mod", "com.regular.app", "com.old.mod"),
            report.installedHostPackages,
        )
        assertEquals(1, report.parseFailures.size)
        assertEquals("com.old.mod", report.parseFailures.single().packageName)
        assertEquals(XposedModuleMetadataParser.CODE_UNSUPPORTED_API, report.parseFailures.single().errorCode)

        val modern = report.discovered.first { it.module.packageName == "com.host.mod" }
        assertEquals("Host Mod", modern.module.name)
        assertEquals(ModuleSource.HOST_INSTALLED, modern.module.source)
        assertEquals(102, modern.module.apiVersion)
        assertEquals(false, modern.metadata.isLegacy)

        val rangeMod = report.discovered.first { it.module.packageName == "com.range.mod" }
        assertEquals("Range Mod", rangeMod.module.name)
        assertEquals(ModuleSource.HOST_INSTALLED, rangeMod.module.source)
        assertEquals(102, rangeMod.module.apiVersion)
        assertEquals(100, rangeMod.metadata.minApiVersion)
        assertEquals(102, rangeMod.metadata.targetApiVersion)
        assertEquals(false, rangeMod.metadata.isLegacy)

        val legacy = report.discovered.first { it.module.packageName == "com.legacy.mod" }
        assertEquals("Legacy Label", legacy.module.name)
        assertEquals(ModuleSource.HOST_INSTALLED, legacy.module.source)
        assertEquals(93, legacy.module.apiVersion)
        assertEquals(true, legacy.module.isLegacyApi)
        assertEquals(true, legacy.metadata.isLegacy)
    }

    private fun buildMixedHostRecords(tempDir: Path): List<InstalledPackageRecord> {
        val validApk = XposedModuleMetadataParserTest.writeZip(
            tempDir.resolve("host-valid.apk").toFile(),
            mapOf(
                XposedModuleMetadataParser.ENTRY_MODULE_PROP to "minApiVersion=102\nname=Host Mod",
                XposedModuleMetadataParser.ENTRY_JAVA_INIT to "com.host.mod.Entry",
                XposedModuleMetadataParser.ENTRY_SCOPE_LIST to "com.guest.app",
            ),
        )
        val legacyInitApk = XposedModuleMetadataParserTest.writeZip(
            tempDir.resolve("host-legacy-82.apk").toFile(),
            mapOf(XposedModuleMetadataParser.ENTRY_LEGACY_XPOSED_INIT to "com.legacy.mod.MainHook"),
        )
        val regularApk = XposedModuleMetadataParserTest.writeZip(
            tempDir.resolve("regular.apk").toFile(),
            mapOf("AndroidManifest.xml" to "stub"),
        )
        val api100Apk = XposedModuleMetadataParserTest.writeZip(
            tempDir.resolve("api100.apk").toFile(),
            mapOf(
                XposedModuleMetadataParser.ENTRY_MODULE_PROP to "minApiVersion=100",
                XposedModuleMetadataParser.ENTRY_JAVA_INIT to "com.old.Entry",
            ),
        )
        val rangeApk = XposedModuleMetadataParserTest.writeZip(
            tempDir.resolve("host-range-100-102.apk").toFile(),
            mapOf(
                XposedModuleMetadataParser.ENTRY_MODULE_PROP to
                    "minApiVersion=100\ntargetApiVersion=102\nname=Range Mod",
                XposedModuleMetadataParser.ENTRY_JAVA_INIT to "com.range.mod.Entry",
                XposedModuleMetadataParser.ENTRY_SCOPE_LIST to "com.guest.app",
            ),
        )
        return listOf(
            InstalledPackageRecord("com.host.mod", "Host Label", "1.2.0", validApk.absolutePath),
            InstalledPackageRecord("com.range.mod", "Range Label", "1.0.0", rangeApk.absolutePath),
            InstalledPackageRecord("com.legacy.mod", "Legacy Label", "2.0.0", legacyInitApk.absolutePath),
            InstalledPackageRecord("com.regular.app", "Regular", "1.0.0", regularApk.absolutePath),
            InstalledPackageRecord("com.old.mod", "Unsupported 100", "0.9.0", api100Apk.absolutePath),
        )
    }

    @Test
    fun `inspects locally imported apk as LOCAL_IMPORTED`(@TempDir tempDir: Path) {
        val localApk = XposedModuleMetadataParserTest.writeZip(
            tempDir.resolve("local-mod.apk").toFile(),
            mapOf(
                XposedModuleMetadataParser.ENTRY_MODULE_PROP to "minApiVersion=102\nversion=3.4.5",
                XposedModuleMetadataParser.ENTRY_JAVA_INIT to "com.local.mod.Entry",
            ),
        )
        val loader = DualSourceModuleLoader(HostPackageProvider { AppResult.Success(emptyList()) })

        val result = loader.inspectLocalApk(
            apkFile = localApk,
            packageName = "com.local.mod",
            displayName = "Imported Mod",
            isEnabled = true,
        )

        val discovered = assertInstanceOf(AppResult.Success::class.java, result).data as DiscoveredXposedModule
        assertEquals(ModuleSource.LOCAL_IMPORTED, discovered.module.source)
        assertEquals("Imported Mod", discovered.module.name)
        assertEquals("3.4.5", discovered.module.versionName)
        assertEquals(true, discovered.module.isEnabled)
    }

    @Test
    fun `filters modules by enabled flag explicit scopes userId and staticScope`(@TempDir tempDir: Path) {
        val loader = DualSourceModuleLoader(HostPackageProvider { AppResult.Success(emptyList()) })
        val dynamicApk = createScopedApk(tempDir, "dyn.apk", staticScope = false, scope = "com.default.only")
        val staticApk = createScopedApk(tempDir, "static.apk", staticScope = true, scope = "com.static.target")

        val dynamicEnabled = inspectModule(loader, dynamicApk, "com.dyn.enabled", enabled = true)
        val dynamicDisabled = inspectModule(loader, dynamicApk, "com.dyn.disabled", enabled = false)
        val staticEnabled = inspectModule(loader, staticApk, "com.stat.enabled", enabled = true)

        val scopes = listOf(
            ModuleScope("com.dyn.enabled", "com.target.app", userId = 0),
            ModuleScope("com.dyn.disabled", "com.target.app", userId = 0),
            ModuleScope("com.stat.enabled", "com.target.app", userId = 0),
            ModuleScope("com.dyn.enabled", "com.other.user", userId = 1),
        )

        val forTarget = loader.filterForTargetPackage(
            modules = listOf(dynamicEnabled, dynamicDisabled, staticEnabled),
            explicitScopes = scopes,
            targetPackageName = "com.target.app",
            userId = 0,
        )
        assertEquals(listOf("com.dyn.enabled"), forTarget.map { it.module.packageName })

        val forStaticTarget = loader.filterForTargetPackage(
            modules = listOf(dynamicEnabled, staticEnabled),
            explicitScopes = scopes,
            targetPackageName = "com.static.target",
            userId = 0,
        )
        assertEquals(listOf("com.stat.enabled"), forStaticTarget.map { it.module.packageName })
    }

    private fun inspectModule(
        loader: DualSourceModuleLoader,
        apk: java.io.File,
        packageName: String,
        enabled: Boolean,
    ): DiscoveredXposedModule =
        (loader.inspectLocalApk(apk, packageName, isEnabled = enabled) as AppResult.Success).data

    private fun createScopedApk(tempDir: Path, fileName: String, staticScope: Boolean, scope: String) =
        XposedModuleMetadataParserTest.writeZip(
            tempDir.resolve(fileName).toFile(),
            mapOf(
                XposedModuleMetadataParser.ENTRY_MODULE_PROP to "minApiVersion=102\nstaticScope=$staticScope",
                XposedModuleMetadataParser.ENTRY_JAVA_INIT to "com.mod.Entry",
                XposedModuleMetadataParser.ENTRY_SCOPE_LIST to scope,
            ),
        )
}
