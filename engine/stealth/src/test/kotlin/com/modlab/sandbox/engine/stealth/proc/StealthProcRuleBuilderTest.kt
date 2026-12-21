package com.modlab.sandbox.engine.stealth.proc

import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.stealth.path.StealthVirtualCodePath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StealthProcRuleBuilderTest {
    @Test
    fun `build returns disabled empty spec when master switch or proc hiding is off`() {
        val defaultOff = StealthProcRuleBuilder.build(
            policy = StealthPolicy(enabled = false, hideProcMapsAndMountInfo = true),
            guestPackageName = "com.example.guest",
            hostPackageName = "com.modlab.sandbox",
            sandboxRoot = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox",
            userId = 0,
        )
        val subToggleOff = StealthProcRuleBuilder.build(
            policy = StealthPolicy(enabled = true, hideProcMapsAndMountInfo = false),
            guestPackageName = "com.example.guest",
            hostPackageName = "com.modlab.sandbox",
            sandboxRoot = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox",
            userId = 0,
        )

        assertFalse(defaultOff.enabled)
        assertTrue(defaultOff.hideTokens.isEmpty())
        assertTrue(defaultOff.pathRewrites.isEmpty())
        assertTrue(defaultOff.reverseReadlinkRewrites.isEmpty())
        assertEquals(StealthProcSpec.DISABLED, defaultOff)
        assertEquals(StealthProcSpec.DISABLED, subToggleOff)
    }

    @Test
    fun `build populates hide tokens process short name and fallback dir`() {
        val spec = StealthProcRuleBuilder.build(
            policy = StealthPolicy(enabled = true, hideProcMapsAndMountInfo = true),
            guestPackageName = "com.coolapk.market",
            hostPackageName = "com.modlab.sandbox",
            sandboxRoot = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/",
            userId = 0,
            virtualCodeDir = "/data/app/~~virtual==/com.coolapk.market-u0/",
        )

        assertTrue(spec.enabled)
        assertEquals(
            listOf(
                "libmodlab_io",
                "libmodlab_xposed",
                "liblsplant",
                "libshadowhook",
                "libbytehook",
                "libxdl",
                "com.modlab.sandbox",
                "/modlab_sandbox/modules/",
            ),
            spec.hideTokens,
        )
        assertEquals(".coolapk.market", spec.processShortName)
        assertEquals(StealthProcRuleBuilder.TASK_COMM_MAX_LENGTH, spec.processShortName.length)
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/cache/com.coolapk.market",
            spec.tempFallbackDir,
        )
    }

    @Test
    fun `build populates path rewrites and reverse readlink rewrites`() {
        val expectedRoot = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox"
        val guest = "com.coolapk.market"
        val expectedVirtual = "/data/app/~~virtual==/com.coolapk.market-u0"

        val spec = StealthProcRuleBuilder.build(
            policy = StealthPolicy(enabled = true, hideProcMapsAndMountInfo = true),
            guestPackageName = guest,
            hostPackageName = "com.modlab.sandbox",
            sandboxRoot = "$expectedRoot/",
            userId = 0,
            virtualCodeDir = "$expectedVirtual/",
        )

        val expectedDataAliasRoot = "/data/data/com.modlab.sandbox/files/modlab_sandbox"
        assertEquals(
            listOf(
                "$expectedRoot/users/0/app/$guest" to expectedVirtual,
                "$expectedDataAliasRoot/users/0/app/$guest" to expectedVirtual,
                "$expectedRoot/users/0/lib/arm64-v8a/$guest" to "$expectedVirtual/lib/arm64",
                "$expectedDataAliasRoot/users/0/lib/arm64-v8a/$guest" to "$expectedVirtual/lib/arm64",
                "$expectedRoot/users/0/data/$guest" to "/data/user/0/$guest",
                "$expectedDataAliasRoot/users/0/data/$guest" to "/data/user/0/$guest",
                "/data/user/0/com.modlab.sandbox" to "/data/user/0/$guest",
                "/data/data/com.modlab.sandbox" to "/data/user/0/$guest",
                "/data/user_de/0/com.modlab.sandbox" to "/data/user_de/0/$guest",
            ),
            spec.pathRewrites,
        )
        assertEquals(
            listOf(
                "$expectedRoot/users/0/data/$guest" to "/data/user/0/$guest",
                "$expectedDataAliasRoot/users/0/data/$guest" to "/data/user/0/$guest",
                "$expectedRoot/users/0/data_de/$guest" to "/data/user_de/0/$guest",
                "$expectedDataAliasRoot/users/0/data_de/$guest" to "/data/user_de/0/$guest",
                "$expectedRoot/users/0/external/Android/data/$guest" to "/storage/emulated/0/Android/data/$guest",
                "$expectedDataAliasRoot/users/0/external/Android/data/$guest" to
                    "/storage/emulated/0/Android/data/$guest",
                "$expectedRoot/users/0/external/Android/obb/$guest" to "/storage/emulated/0/Android/obb/$guest",
                "$expectedDataAliasRoot/users/0/external/Android/obb/$guest" to
                    "/storage/emulated/0/Android/obb/$guest",
                "$expectedRoot/users/0/app/$guest" to expectedVirtual,
                "$expectedDataAliasRoot/users/0/app/$guest" to expectedVirtual,
                "$expectedRoot/users/0/lib/arm64-v8a/$guest" to "$expectedVirtual/lib/arm64",
                "$expectedDataAliasRoot/users/0/lib/arm64-v8a/$guest" to "$expectedVirtual/lib/arm64",
                "/data/user/0/com.modlab.sandbox" to "/data/user/0/$guest",
                "/data/data/com.modlab.sandbox" to "/data/user/0/$guest",
                "/data/user_de/0/com.modlab.sandbox" to "/data/user_de/0/$guest",
            ),
            spec.reverseReadlinkRewrites,
        )
    }

    @Test
    fun `build rewrites host install paths in maps but keeps fd readlink on real backing files`() {
        val hostSource = "/data/app/~~host==/com.modlab.sandbox-host/base.apk"
        val hostNative = "/data/app/~~host==/com.modlab.sandbox-host/lib/arm64"
        val guestSource = "/data/app/~~guest==/com.coolapk.market-guest/base.apk"
        val guestNative = "/data/app/~~guest==/com.coolapk.market-guest/lib/arm64"
        val sandboxRoot = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox"
        val spec = StealthProcRuleBuilder.build(
            policy = StealthPolicy(enabled = true, hideProcMapsAndMountInfo = true),
            guestPackageName = "com.coolapk.market",
            hostPackageName = "com.modlab.sandbox",
            sandboxRoot = sandboxRoot,
            userId = 0,
            hostSourceDir = hostSource,
            hostNativeLibDir = hostNative,
            guestSourceDir = guestSource,
            guestNativeLibDir = guestNative,
        )

        assertTrue(spec.pathRewrites.contains(hostSource to guestSource))
        assertTrue(spec.pathRewrites.contains(hostNative to guestNative))
        assertTrue(spec.pathRewrites.contains("$sandboxRoot/users/0/lib/arm64-v8a/com.coolapk.market" to guestNative))
        assertTrue(
            spec.pathRewrites.contains(
                "/data/data/com.modlab.sandbox/files/modlab_sandbox/users/0/lib/arm64-v8a/com.coolapk.market" to
                    guestNative,
            ),
        )
        assertTrue(spec.pathRewrites.contains("/data/user/0/com.modlab.sandbox" to "/data/user/0/com.coolapk.market"))
        assertTrue(spec.pathRewrites.contains("/data/data/com.modlab.sandbox" to "/data/user/0/com.coolapk.market"))
        assertFalse(spec.reverseReadlinkRewrites.contains(hostSource to guestSource))
        assertFalse(spec.reverseReadlinkRewrites.contains(hostNative to guestNative))
        assertTrue(
            spec.reverseReadlinkRewrites.contains(
                "/data/user/0/com.modlab.sandbox" to "/data/user/0/com.coolapk.market",
            ),
        )
    }

    @Test
    fun `build aligns proc rewrites with unified real VisibleCodePaths when lib dir is safe`() {
        val sandboxRoot = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox"
        val hostSource = "/data/app/~~host==/com.modlab.sandbox-host/base.apk"
        val hostLib = "/data/app/~~host==/com.modlab.sandbox-host/lib/arm64"
        val realAppDir = "/data/app/~~real==/com.example.app-real=="
        val realApk = "$realAppDir/base.apk"
        val realLib = "$realAppDir/lib/arm64"

        val safeVisible = StealthVirtualCodePath.resolveVisiblePaths(
            packageName = "com.example.app",
            userId = 0,
            realInstallSourceDir = realApk,
            realInstallNativeLibDir = realLib,
            realNativeLibDirSafe = true,
            fileExists = { it == realApk },
            dirHasNativeLibs = { it == realLib },
        )
        val safeSpec = StealthProcRuleBuilder.build(
            policy = StealthPolicy(enabled = true, hideProcMapsAndMountInfo = true),
            guestPackageName = "com.example.app",
            hostPackageName = "com.modlab.sandbox",
            sandboxRoot = sandboxRoot,
            userId = 0,
            hostSourceDir = hostSource,
            hostNativeLibDir = hostLib,
            visibleCodePaths = safeVisible,
        )
        assertTrue(safeSpec.pathRewrites.contains("$sandboxRoot/users/0/app/com.example.app" to realAppDir))
        assertTrue(safeSpec.pathRewrites.contains("$sandboxRoot/users/0/lib/arm64-v8a/com.example.app" to realLib))
        assertTrue(safeSpec.pathRewrites.contains(hostSource to realApk))
        assertTrue(safeSpec.pathRewrites.contains(hostLib to realLib))
    }

    @Test
    fun `build aligns proc rewrites with synthetic safe lib dir when realNativeLibDirSafe is false`() {
        val sandboxRoot = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox"
        val hostSource = "/data/app/~~host==/com.modlab.sandbox-host/base.apk"
        val hostLib = "/data/app/~~host==/com.modlab.sandbox-host/lib/arm64"
        val realAppDir = "/data/app/~~real==/com.example.app-real=="
        val realApk = "$realAppDir/base.apk"
        val realLib = "$realAppDir/lib/arm64"

        val unsafeLibVisible = StealthVirtualCodePath.resolveVisiblePaths(
            packageName = "com.example.app",
            userId = 0,
            realInstallSourceDir = realApk,
            realInstallNativeLibDir = realLib,
            realNativeLibDirSafe = false,
            fileExists = { it == realApk },
            dirHasNativeLibs = { true },
        )
        val unsafeSpec = StealthProcRuleBuilder.build(
            policy = StealthPolicy(enabled = true, hideProcMapsAndMountInfo = true),
            guestPackageName = "com.example.app",
            hostPackageName = "com.modlab.sandbox",
            sandboxRoot = sandboxRoot,
            userId = 0,
            hostSourceDir = hostSource,
            hostNativeLibDir = hostLib,
            visibleCodePaths = unsafeLibVisible,
        )
        val synthLib = StealthVirtualCodePath.virtualNativeLibDir("com.example.app", 0)
        assertTrue(unsafeSpec.pathRewrites.contains(hostSource to realApk))
        assertTrue(unsafeSpec.pathRewrites.contains(hostLib to synthLib))
        assertTrue(unsafeSpec.pathRewrites.contains("$sandboxRoot/users/0/lib/arm64-v8a/com.example.app" to synthLib))
        assertFalse(unsafeSpec.pathRewrites.any { it.second == realLib })
    }

    @Test
    fun `build derives deterministic virtualCodeDir when omitted and preserves short names`() {
        val spec = StealthProcRuleBuilder.build(
            policy = StealthPolicy(enabled = true),
            guestPackageName = "com.demo.app",
            hostPackageName = "com.modlab.sandbox",
            sandboxRoot = "/sandbox",
            userId = 2,
            virtualCodeDir = null,
        )

        assertEquals("com.demo.app", spec.processShortName)
        val virtualAppDir = StealthVirtualCodePath.virtualAppDir("com.demo.app", 2)
        assertTrue(
            spec.pathRewrites.contains(
                "/sandbox/users/2/app/com.demo.app" to virtualAppDir,
            ),
        )
        assertTrue(
            spec.pathRewrites.contains(
                "/sandbox/users/2/lib/arm64-v8a/com.demo.app" to "$virtualAppDir/lib/arm64",
            ),
        )
        assertEquals("/sandbox/users/2/cache/com.demo.app", spec.tempFallbackDir)
    }
}
