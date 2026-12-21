package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SandboxIoRuleBuilderTest {
    @Test
    fun `forGuestApp generates canonical Android 15 sandbox rules with anti recursion`() {
        val config = SandboxIoConfig(
            guestPackageName = "com.example.game",
            sandboxRootDir = "/data/user/0/com.modlab.sandbox/sandbox/",
            guestDataDir = "/data/user/0/com.modlab.sandbox/sandbox/user/0/com.example.game",
            guestDeDataDir = "/data/user/0/com.modlab.sandbox/sandbox/user_de/0/com.example.game",
            guestNativeLibDir = "/data/user/0/com.modlab.sandbox/sandbox/app/com.example.game/lib/arm64",
            guestExternalStorageDir = "/data/user/0/com.modlab.sandbox/sandbox/external/0",
            guestExternalDataDir = "/data/user/0/com.modlab.sandbox/sandbox/external/0/Android/data/com.example.game",
            profilesDir = "/data/user/0/com.modlab.sandbox/sandbox/profiles",
            procCmdlineFile = "/data/user/0/com.modlab.sandbox/sandbox/proc/1234/cmdline",
            userId = 0,
            hostPid = 1234,
            exemptPrefixes = setOf("/sdcard/Pictures"),
        )

        val result = SandboxIoRuleBuilder.forGuestApp(config)
        val snapshot = assertInstanceOf(AppResult.Success::class.java, result).data as IoRuleSnapshot
        val matcher = IoPathMatcher(snapshot)

        assertEquals(
            "/data/user/0/com.modlab.sandbox/sandbox/user/0/com.example.game/databases/main.db",
            matcher.resolve("/data/data/com.example.game/databases/main.db"),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/sandbox/user_de/0/com.example.game/prefs.xml",
            matcher.resolve("/data/user_de/0/com.example.game/prefs.xml"),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/sandbox/app/com.example.game/lib/arm64/libunity.so",
            matcher.resolve("/data/user/0/com.example.game/lib/libunity.so"),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/sandbox/proc/1234/cmdline",
            matcher.resolve("/proc/self/cmdline"),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/sandbox/proc/1234/cmdline",
            matcher.resolve("/proc/1234/cmdline"),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/sandbox/external/0/Android/data/com.example.game/cache/img",
            matcher.resolve("/storage/self/primary/Android/data/com.example.game/cache/img"),
        )
        assertFalse(matcher.isRedirected("/sdcard/Pictures/screenshot.png"))
        assertTrue(snapshot.sandboxRoots.contains("/data/user/0/com.modlab.sandbox/sandbox"))
        assertFalse(
            matcher.isRedirected(
                "/data/user/0/com.modlab.sandbox/sandbox/user/0/com.example.game/databases/main.db",
            ),
        )
    }

    @Test
    fun `forGuestApp hides standard root artifacts inside an empty sandbox namespace`() {
        val config = SandboxIoConfig(
            guestPackageName = "com.example.game",
            sandboxRootDir = "/data/user/0/com.modlab.sandbox/sandbox",
            guestDataDir = "/data/user/0/com.modlab.sandbox/sandbox/users/0/data/com.example.game",
            userId = 0,
            profilesDir = "/data/user/0/com.modlab.sandbox/sandbox/profiles",
        )

        val result = SandboxIoRuleBuilder.forGuestApp(config)
        val snapshot = assertInstanceOf(AppResult.Success::class.java, result).data as IoRuleSnapshot
        val matcher = IoPathMatcher(snapshot)

        assertEquals(
            "/data/user/0/com.modlab.sandbox/sandbox/deny/data_adb/modules/zygisk",
            matcher.resolve("/data/adb/modules/zygisk"),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/sandbox/deny/system_bin_su",
            matcher.resolve("/system/bin/su"),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/sandbox/deny/system_lib64_libxposed_art.so",
            matcher.resolve("/system/lib64/libxposed_art.so"),
        )
        // Segment-boundary matching must not swallow unrelated prefixes.
        assertFalse(matcher.isRedirected("/data/address/notes.txt"))
        assertFalse(matcher.isRedirected("/system/bin/sudo"))
        // Seccomp snapshot keeps at most 32 rules; every sandbox feature must fit.
        assertTrue(snapshot.rules.size <= 29, "unexpected rule count: ${snapshot.rules.size}")
    }

    @Test
    fun `forGuestApp rejects invalid package name and negative userId`() {
        val badPkg = SandboxIoRuleBuilder.forGuestApp(
            SandboxIoConfig(
                guestPackageName = "invalid/pkg",
                sandboxRootDir = "/sandbox",
                guestDataDir = "/sandbox/app",
            ),
        )
        val pkgFailure = assertInstanceOf(AppResult.Failure::class.java, badPkg)
        val pkgError = assertInstanceOf(EngineError.NativeIo::class.java, pkgFailure.error)
        assertEquals("ENG_IO_INVALID_ARG", pkgError.code)
        assertEquals(NativeIoStatusCode.ERR_INVALID_ARGUMENT, pkgError.nativeErrorCode)

        val badUser = SandboxIoRuleBuilder.forGuestApp(
            SandboxIoConfig(
                guestPackageName = "com.valid.app",
                sandboxRootDir = "/sandbox",
                guestDataDir = "/sandbox/app",
                userId = -1,
            ),
        )
        val userFailure = assertInstanceOf(AppResult.Failure::class.java, badUser)
        val userError = assertInstanceOf(EngineError.NativeIo::class.java, userFailure.error)
        assertEquals("ENG_IO_INVALID_ARG", userError.code)
    }

    @Test
    fun `fluent builder rejects non absolute paths`() {
        val result = SandboxIoRuleBuilder()
            .addRule("relative/src", "/sandbox/dst")
            .build()

        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        val error = assertInstanceOf(EngineError.NativeIo::class.java, failure.error)
        assertEquals("ENG_IO_INVALID_ARG", error.code)
        assertEquals(NativeIoStatusCode.ERR_INVALID_ARGUMENT, error.nativeErrorCode)
    }

    @Test
    fun `fluent builder sorts rules longest prefix first and includes targets in sandboxRoots`() {
        val result = SandboxIoRuleBuilder()
            .addRule("/data/data/com.a", "/sandbox/a")
            .addRule("/data/data/com.a/files/sub/", "/sandbox/a_sub/")
            .addSandboxRoot("/sandbox")
            .build()

        val snapshot = assertInstanceOf(AppResult.Success::class.java, result).data as IoRuleSnapshot
        assertEquals("/data/data/com.a/files/sub", snapshot.rules.first().sourcePrefix)
        assertEquals("/data/data/com.a", snapshot.rules.last().sourcePrefix)
        assertTrue(snapshot.sandboxRoots.containsAll(setOf("/sandbox", "/sandbox/a", "/sandbox/a_sub")))
    }

    @Test
    fun `forGuestApp redirects external Android obb paths across sdcard and storage aliases`() {
        val config = SandboxIoConfig(
            guestPackageName = "com.example.game",
            sandboxRootDir = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox",
            guestDataDir = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/data/com.example.game",
            guestExternalDataDir =
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/external/Android/data/com.example.game",
            guestExternalObbDir =
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/external/Android/obb/com.example.game",
            guestExternalStorageDir = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/external",
            userId = 0,
        )

        val result = SandboxIoRuleBuilder.forGuestApp(config)
        val snapshot = assertInstanceOf(AppResult.Success::class.java, result).data as IoRuleSnapshot
        val matcher = IoPathMatcher(snapshot)

        val expectedObb =
            "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/0/external/Android/obb/com.example.game/main.1.obb"
        assertEquals(
            expectedObb,
            matcher.resolve("/storage/emulated/0/Android/obb/com.example.game/main.1.obb"),
        )
        assertEquals(expectedObb, matcher.resolve("/sdcard/Android/obb/com.example.game/main.1.obb"))
        assertEquals(
            expectedObb,
            matcher.resolve("/storage/self/primary/Android/obb/com.example.game/main.1.obb"),
        )
    }
}
