package com.modlab.sandbox.engine.stealth.path

import com.modlab.sandbox.core.model.StealthPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StealthVirtualCodePathTest {
    @Test
    fun `calculates deterministic virtual app apk and native lib paths`() {
        val appDir = StealthVirtualCodePath.virtualAppDir("com.example.app", 0)
        assertTrue(Regex("/data/app/~~[A-Za-z0-9_-]{13}==/com\\.example\\.app-[A-Za-z0-9_-]{18}==").matches(appDir))
        assertEquals(appDir, StealthVirtualCodePath.virtualAppDir("com.example.app", 0))
        assertEquals("$appDir/base.apk", StealthVirtualCodePath.virtualBaseApkPath("com.example.app", 0))
        assertEquals(
            StealthVirtualCodePath.virtualAppDir("com.example.app", 3) + "/lib/arm64",
            StealthVirtualCodePath.virtualNativeLibDir("com.example.app", 3),
        )
        assertTrue(appDir != StealthVirtualCodePath.virtualAppDir("com.example.app", 1))
    }

    @Test
    fun `extraIoRedirectPairs places longer native lib prefix before app dir and normalizes paths`() {
        val pairs = StealthVirtualCodePath.extraIoRedirectPairs(
            packageName = "com.example.app",
            userId = 1,
            realAppDir = "/sandbox/users/1/app/com.example.app/",
            realNativeLibDir = "/sandbox/users/1/lib/arm64-v8a/com.example.app/",
        )

        val virtualDir = StealthVirtualCodePath.virtualAppDir("com.example.app", 1)
        assertEquals(
            listOf(
                "$virtualDir/lib/arm64" to "/sandbox/users/1/lib/arm64-v8a/com.example.app",
                virtualDir to "/sandbox/users/1/app/com.example.app",
            ),
            pairs,
        )
    }

    @Test
    fun `policy aware helpers respect isCodePathSpoofingActive`() {
        val disabledPolicy = StealthPolicy(enabled = true, spoofProcessAndCodePath = false)
        val activePolicy = StealthPolicy(enabled = true, spoofProcessAndCodePath = true)

        assertNull(StealthVirtualCodePath.resolveVirtualAppDir(disabledPolicy, "com.example.app", 0))
        assertTrue(
            StealthVirtualCodePath.extraIoRedirectPairs(
                policy = disabledPolicy,
                packageName = "com.example.app",
                userId = 0,
                realAppDir = "/real/app",
                realNativeLibDir = "/real/lib",
            ).isEmpty(),
        )
        assertEquals(
            StealthVirtualCodePath.virtualAppDir("com.example.app", 0),
            StealthVirtualCodePath.resolveVirtualAppDir(activePolicy, "com.example.app", 0),
        )
        assertEquals(
            2,
            StealthVirtualCodePath.extraIoRedirectPairs(
                policy = activePolicy,
                packageName = "com.example.app",
                userId = 0,
                realAppDir = "/real/app",
                realNativeLibDir = "/real/lib",
            ).size,
        )
    }

    @Test
    fun `resolveVisiblePaths uses real install layout without IO redirect when safe`() {
        val realAppDir = "/data/app/~~RealToken==/com.example.app-RealPkg=="
        val realApk = "$realAppDir/base.apk"
        val realSplit = "$realAppDir/split_config.arm64_v8a.apk"
        val realLib = "$realAppDir/lib/arm64"

        val visible = StealthVirtualCodePath.resolveVisiblePaths(
            packageName = "com.example.app",
            userId = 0,
            fallbackSplitApkPaths = listOf("/sandbox/users/0/app/com.example.app/split_config.arm64_v8a.apk"),
            realInstallSourceDir = realApk,
            realInstallSplitDirs = listOf(realSplit),
            realInstallNativeLibDir = realLib,
            realNativeLibDirSafe = true,
            fileExists = { it == realApk || it == realSplit },
            dirHasNativeLibs = { it == realLib },
        )

        assertTrue(visible.usesRealInstallLayout)
        assertTrue(visible.usesRealNativeLibDir)
        assertEquals(realAppDir, visible.appDir)
        assertEquals(realApk, visible.baseApkPath)
        assertEquals(listOf(realSplit), visible.splitApkPaths)
        assertEquals(realLib, visible.nativeLibDir)
        assertTrue(
            StealthVirtualCodePath.extraIoRedirectPairs(
                visible = visible,
                sandboxAppDir = "/sandbox/users/0/app/com.example.app",
                sandboxNativeLibDir = "/sandbox/users/0/lib/arm64-v8a/com.example.app",
            ).isEmpty(),
        )
    }

    @Test
    fun `resolveVisiblePaths falls back to safe virtual nativeLibDir when realNativeLibDirSafe is false`() {
        val realAppDir = "/data/app/~~RealToken==/com.example.bili-RealPkg=="
        val realApk = "$realAppDir/base.apk"
        val realLib = "$realAppDir/lib/arm64"

        val visible = StealthVirtualCodePath.resolveVisiblePaths(
            packageName = "com.example.bili",
            userId = 0,
            realInstallSourceDir = realApk,
            realInstallNativeLibDir = realLib,
            realNativeLibDirSafe = false,
            fileExists = { it == realApk },
            dirHasNativeLibs = { true },
        )

        val expectedSynthLib = StealthVirtualCodePath.virtualNativeLibDir("com.example.bili", 0)
        assertTrue(visible.usesRealInstallLayout)
        assertFalse(visible.usesRealNativeLibDir)
        assertEquals(realApk, visible.baseApkPath)
        assertEquals(expectedSynthLib, visible.nativeLibDir)
        assertEquals(
            listOf(expectedSynthLib to "/sandbox/users/0/lib/arm64-v8a/com.example.bili"),
            StealthVirtualCodePath.extraIoRedirectPairs(
                visible = visible,
                sandboxAppDir = "/sandbox/users/0/app/com.example.bili",
                sandboxNativeLibDir = "/sandbox/users/0/lib/arm64-v8a/com.example.bili",
            ),
        )
    }

    @Test
    fun `resolveVisiblePaths uses full synthetic layout and IO redirects when real install absent`() {
        val visible = StealthVirtualCodePath.resolveVisiblePaths(
            packageName = "com.example.saf",
            userId = 0,
            fallbackSplitApkPaths = listOf("/sandbox/users/0/app/com.example.saf/split_config.arm64_v8a.apk"),
            realInstallSourceDir = "",
            realInstallNativeLibDir = "",
        )

        val expectedAppDir = StealthVirtualCodePath.virtualAppDir("com.example.saf", 0)
        val expectedLibDir = StealthVirtualCodePath.virtualNativeLibDir("com.example.saf", 0)
        assertFalse(visible.usesRealInstallLayout)
        assertFalse(visible.usesRealNativeLibDir)
        assertEquals(expectedAppDir, visible.appDir)
        assertEquals("$expectedAppDir/base.apk", visible.baseApkPath)
        assertEquals(listOf("$expectedAppDir/split_config.arm64_v8a.apk"), visible.splitApkPaths)
        assertEquals(expectedLibDir, visible.nativeLibDir)
        assertEquals(
            listOf(
                expectedLibDir to "/sandbox/users/0/lib/arm64-v8a/com.example.saf",
                expectedAppDir to "/sandbox/users/0/app/com.example.saf",
            ),
            StealthVirtualCodePath.extraIoRedirectPairs(
                visible = visible,
                sandboxAppDir = "/sandbox/users/0/app/com.example.saf",
                sandboxNativeLibDir = "/sandbox/users/0/lib/arm64-v8a/com.example.saf",
            ),
        )
    }

    @Test
    fun `rejects invalid package name or negative user id`() {
        assertThrows(IllegalArgumentException::class.java) {
            StealthVirtualCodePath.virtualAppDir("   ", 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            StealthVirtualCodePath.virtualAppDir("com.example.app", -1)
        }
    }
}
