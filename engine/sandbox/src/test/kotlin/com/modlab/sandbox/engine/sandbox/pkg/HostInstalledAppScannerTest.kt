package com.modlab.sandbox.engine.sandbox.pkg

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.HostInstalledApp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HostInstalledAppScannerTest {
    private val samplePackages = listOf(
        RawHostPackage(
            packageName = "com.modlab.sandbox",
            label = "ModLab Sandbox",
            versionName = "1.0.0",
            versionCode = 1L,
            sourceApkPath = "/data/app/host/base.apk",
        ),
        RawHostPackage(
            packageName = "com.android.overlay.res",
            label = "Overlay",
            versionName = "1.0",
            versionCode = 1L,
            sourceApkPath = "/product/overlay/overlay.apk",
            isSystemApp = true,
            hasLauncherActivity = false,
        ),
        RawHostPackage(
            packageName = "com.android.settings",
            label = "Settings",
            versionName = "17",
            versionCode = 37L,
            sourceApkPath = "/system/priv-app/Settings/Settings.apk",
            isSystemApp = true,
            hasLauncherActivity = true,
        ),
        RawHostPackage(
            packageName = "ru.zdevs.zarchiver.pro",
            label = "ZArchiver Pro",
            versionName = "1.0.10",
            versionCode = 1010L,
            sourceApkPath = "/data/app/zarchiver/base.apk",
            splitApkPaths = listOf("/data/app/zarchiver/split_config.arm64_v8a.apk"),
            isSystemApp = false,
        ),
        RawHostPackage(
            packageName = "io.github.vvb2060.keyattestation",
            label = "Key Attestation",
            versionName = "1.8.4",
            versionCode = 184L,
            sourceApkPath = "/data/app/key/base.apk",
            isSystemApp = false,
        ),
        RawHostPackage(
            packageName = "com.example.xposed.plugin",
            label = "Sample Xposed Plugin",
            versionName = "2.0.0",
            versionCode = 200L,
            sourceApkPath = "/data/app/plugin/base.apk",
            isSystemApp = false,
            isXposedModule = true,
        ),
    )

    private val scanner = HostInstalledAppScanner(
        hostPackageName = "com.modlab.sandbox",
        packageSource = object : HostPackageSource {
            override fun listInstalledPackages(): AppResult<List<RawHostPackage>> = AppResult.Success(samplePackages)

            override fun findInstalledPackage(packageName: String): AppResult<RawHostPackage?> =
                AppResult.Success(samplePackages.firstOrNull { it.packageName == packageName })
        },
    )

    @Test
    fun `scan excludes host self, non-launcher overlays, and filters system apps while sorting unimported first`() {
        val userOnly = assertInstanceOf(
            AppResult.Success::class.java,
            scanner.scan(
                includeSystemApps = false,
                installedSandboxPackages = setOf("io.github.vvb2060.keyattestation"),
            ),
        ).data as List<*>
        val apps = userOnly.filterIsInstance<HostInstalledApp>()
        assertEquals(
            listOf("ru.zdevs.zarchiver.pro", "io.github.vvb2060.keyattestation"),
            apps.map { it.packageName },
        )
        assertFalse(apps[0].isAlreadyInSandbox)
        assertTrue(apps[0].hasSplitApks)
        assertTrue(apps[1].isAlreadyInSandbox)

        val withSystem = (
            scanner.scan(
                includeSystemApps = true,
                installedSandboxPackages = setOf("io.github.vvb2060.keyattestation"),
            ) as AppResult.Success
            ).data
        assertEquals(
            listOf("com.android.settings", "ru.zdevs.zarchiver.pro", "io.github.vvb2060.keyattestation"),
            withSystem.map { it.packageName },
        )
    }

    @Test
    fun `scan flags newer host packages as updatable without downgrading equal or newer sandbox copies`() {
        val apps = (
            scanner.scan(
                includeSystemApps = false,
                installedSandboxPackages = setOf("ru.zdevs.zarchiver.pro", "io.github.vvb2060.keyattestation"),
                installedSandboxVersionCodes = mapOf(
                    "ru.zdevs.zarchiver.pro" to 900L,
                    "io.github.vvb2060.keyattestation" to 184L,
                ),
            ) as AppResult.Success
            ).data
        val zarchiver = apps.first { it.packageName == "ru.zdevs.zarchiver.pro" }
        val keyAttestation = apps.first { it.packageName == "io.github.vvb2060.keyattestation" }
        assertTrue(zarchiver.hasUpdate)
        assertEquals(900L, zarchiver.sandboxVersionCode)
        assertFalse(keyAttestation.hasUpdate)
        assertEquals(184L, keyAttestation.sandboxVersionCode)
    }

    @Test
    fun `scan excludes Xposed modules and explicit excludedPackages by default`() {
        val defaultScan = (
            scanner.scan(
                includeSystemApps = false,
                installedSandboxPackages = emptySet(),
                excludedPackages = setOf("io.github.vvb2060.keyattestation"),
            ) as AppResult.Success
            ).data
        assertEquals(listOf("ru.zdevs.zarchiver.pro"), defaultScan.map { it.packageName })

        val includeModules = (
            scanner.scan(
                includeSystemApps = false,
                installedSandboxPackages = emptySet(),
                excludeXposedModules = false,
            ) as AppResult.Success
            ).data
        assertTrue(includeModules.any { it.packageName == "com.example.xposed.plugin" })
    }

    @Test
    fun `resolvePackage rejects self-import and missing packages with structured EngineError Package`() {
        val selfErr = assertInstanceOf(AppResult.Failure::class.java, scanner.resolvePackage("com.modlab.sandbox"))
        val selfPkgErr = assertInstanceOf(EngineError.Package::class.java, selfErr.error)
        assertEquals(HostInstalledAppScanner.CODE_CANNOT_IMPORT_HOST, selfPkgErr.code)

        val missingErr = assertInstanceOf(AppResult.Failure::class.java, scanner.resolvePackage("com.missing.app"))
        val missingPkgErr = assertInstanceOf(EngineError.Package::class.java, missingErr.error)
        assertEquals(HostInstalledAppScanner.CODE_HOST_PACKAGE_NOT_FOUND, missingPkgErr.code)

        val found = (scanner.resolvePackage("ru.zdevs.zarchiver.pro") as AppResult.Success).data
        assertEquals(listOf("/data/app/zarchiver/split_config.arm64_v8a.apk"), found.splitApkPaths)
    }
}
