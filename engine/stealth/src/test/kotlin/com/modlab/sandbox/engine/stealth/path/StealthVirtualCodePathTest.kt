package com.modlab.sandbox.engine.stealth.path

import com.modlab.sandbox.core.model.StealthPolicy
import org.junit.jupiter.api.Assertions.assertEquals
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
    fun `rejects invalid package name or negative user id`() {
        assertThrows(IllegalArgumentException::class.java) {
            StealthVirtualCodePath.virtualAppDir("   ", 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            StealthVirtualCodePath.virtualAppDir("com.example.app", -1)
        }
    }
}
