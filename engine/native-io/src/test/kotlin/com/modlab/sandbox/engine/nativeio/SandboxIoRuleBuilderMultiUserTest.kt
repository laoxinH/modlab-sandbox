package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SandboxIoRuleBuilderMultiUserTest {
    @Test
    fun `clone userId maps both host user 0 and clone userId paths into clone directory`() {
        val user2Root = "/data/user/0/com.modlab.sandbox/files/sandbox/users/2"
        val config = SandboxIoConfig(
            guestPackageName = "com.example.demo",
            sandboxRootDir = "/data/user/0/com.modlab.sandbox/files/sandbox",
            guestDataDir = "$user2Root/data/com.example.demo",
            guestDeDataDir = "$user2Root/data_de/com.example.demo",
            guestNativeLibDir = "$user2Root/lib/arm64-v8a/com.example.demo",
            guestExternalDataDir = "$user2Root/external/Android/data/com.example.demo",
            guestExternalStorageDir = "$user2Root/external",
            userId = 2,
            exemptPrefixes = setOf(
                "/sdcard/Download",
                "/storage/emulated/0/Download",
                "/storage/self/primary/Download",
                "/storage/emulated/2/Download",
            ),
        )

        val result = SandboxIoRuleBuilder.forGuestApp(config)
        val snapshot = assertInstanceOf(AppResult.Success::class.java, result).data as IoRuleSnapshot
        val matcher = IoPathMatcher(snapshot)

        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/sandbox/users/2/data/com.example.demo/shared_prefs/a.xml",
            matcher.resolve("/data/user/0/com.example.demo/shared_prefs/a.xml"),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/sandbox/users/2/data/com.example.demo/files/db",
            matcher.resolve("/data/user/2/com.example.demo/files/db"),
        )
        assertEquals(
            "/data/user/0/com.modlab.sandbox/files/sandbox/users/2/external/Android/data/com.example.demo/cache/c.bin",
            matcher.resolve("/storage/emulated/0/Android/data/com.example.demo/cache/c.bin"),
        )
        assertTrue(matcher.isRedirected("/sdcard/Android/data/com.example.demo/cache/c.bin"))
        assertTrue(matcher.isRedirected("/sdcard/Pictures/private.jpg"))

        assertFalse(matcher.isRedirected("/sdcard/Download/report.pdf"))
        assertFalse(matcher.isRedirected("/storage/emulated/0/Download/report.pdf"))
        assertFalse(matcher.isRedirected("/storage/emulated/2/Download/report.pdf"))
        assertFalse(matcher.isRedirected("/storage/self/primary/Download/report.pdf"))
    }
}
