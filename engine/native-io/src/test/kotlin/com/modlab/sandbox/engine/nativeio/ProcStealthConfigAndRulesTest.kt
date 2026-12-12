package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProcStealthConfigAndRulesTest {
    @Test
    fun `normalized cleans deduplicates sorts longest prefix first and truncates short name`() {
        val raw = ProcStealthConfig(
            hideTokens = listOf(" libmodlab_io ", "", "libshadowhook", "libmodlab_io"),
            pathRewrites = listOf(
                "/sandbox/users/0/app/com.demo/" to "/data/app/~~virtual==/com.demo-u0/",
                "/sandbox/users/0/app/com.demo/lib/arm64/" to "/data/app/~~virtual==/com.demo-u0/lib/arm64/",
                "/same/path" to "/same/path",
            ),
            reverseReadlinkRewrites = listOf(
                "/sandbox/users/0/data/com.demo/" to "/data/user/0/com.demo/",
                "/sandbox/users/0/data/com.demo/cache/" to "/data/user/0/com.demo/cache/",
            ),
            processShortName = "  com.example.superlongpackagename  ",
            tempFallbackDir = "/sandbox/users/0/tmp//",
        )

        val result = raw.normalized()
        val normalized = assertInstanceOf(AppResult.Success::class.java, result).data as ProcStealthConfig

        assertEquals(listOf("libmodlab_io", "libshadowhook"), normalized.hideTokens)
        assertEquals(2, normalized.pathRewrites.size)
        assertEquals("/sandbox/users/0/app/com.demo/lib/arm64", normalized.pathRewrites.first().first)
        assertEquals("/sandbox/users/0/app/com.demo", normalized.pathRewrites.last().first)
        assertEquals("/sandbox/users/0/data/com.demo/cache", normalized.reverseReadlinkRewrites.first().first)
        assertEquals("longpackagename", normalized.processShortName)
        assertEquals(ProcStealthConfig.MAX_PROCESS_SHORT_NAME_LENGTH, normalized.processShortName.length)
        assertEquals("/sandbox/users/0/tmp", normalized.tempFallbackDir)
        assertArrayEquals(
            arrayOf(
                "/sandbox/users/0/app/com.demo/lib/arm64",
                "/data/app/~~virtual==/com.demo-u0/lib/arm64",
                "/sandbox/users/0/app/com.demo",
                "/data/app/~~virtual==/com.demo-u0",
            ),
            ProcStealthConfig.flattenPairs(normalized.pathRewrites),
        )
    }

    @Test
    fun `normalized rejects invalid rewrite paths temp fallback dir and control characters`() {
        val badPathRewrite = ProcStealthConfig(pathRewrites = listOf("   " to "/virtual"))
        assertInvalidArg(badPathRewrite.normalized())

        val badReadlink = ProcStealthConfig(reverseReadlinkRewrites = listOf("relative/src" to "/data/user/0/com.demo"))
        assertInvalidArg(badReadlink.normalized())

        val badTempDir = ProcStealthConfig(tempFallbackDir = "relative/tmp")
        assertInvalidArg(badTempDir.normalized())

        val badToken = ProcStealthConfig(hideTokens = listOf("libmodlab\ninjection"))
        assertInvalidArg(badToken.normalized())

        val badShortName = ProcStealthConfig(processShortName = "bad\nname")
        assertInvalidArg(badShortName.normalized())

        assertInvalidArg(ProcStealthConfig.validateProcessShortName("   "))
        assertInvalidArg(ProcStealthConfig.validateProcessShortName("bad\u0000name"))
    }

    @Test
    fun `SandboxIoRuleBuilder integrates extra virtual codePath rules with longest prefix and anti recursion`() {
        val virtualAppDir = "/data/app/~~virtual==/com.example.game-u2"
        val realAppDir = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/2/app/com.example.game"
        val realLibDir = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/2/lib/arm64-v8a/com.example.game"
        val config = SandboxIoConfig(
            guestPackageName = "com.example.game",
            sandboxRootDir = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox",
            guestDataDir = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox/users/2/data/com.example.game",
            guestNativeLibDir = realLibDir,
            userId = 2,
            extraRules = listOf(
                IoRedirectRule(sourcePrefix = virtualAppDir, targetPrefix = realAppDir),
                IoRedirectRule(sourcePrefix = "$virtualAppDir/lib/arm64", targetPrefix = realLibDir),
            ),
        )

        val result = SandboxIoRuleBuilder.forGuestApp(config)
        val snapshot = assertInstanceOf(AppResult.Success::class.java, result).data as IoRuleSnapshot
        val matcher = IoPathMatcher(snapshot)

        assertEquals(
            "$realAppDir/base.apk",
            matcher.resolve("$virtualAppDir/base.apk"),
        )
        assertEquals(
            "$realLibDir/libil2cpp.so",
            matcher.resolve("$virtualAppDir/lib/arm64/libil2cpp.so"),
        )
        assertTrue(snapshot.sandboxRoots.containsAll(setOf(realAppDir, realLibDir)))
        assertFalse(matcher.isRedirected("$realAppDir/base.apk"))
        assertFalse(matcher.isRedirected("$realLibDir/libil2cpp.so"))
    }

    private fun assertInvalidArg(result: AppResult<*>) {
        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        val error = assertInstanceOf(EngineError.NativeIo::class.java, failure.error)
        assertEquals("ENG_IO_INVALID_ARG", error.code)
        assertEquals(NativeIoStatusCode.ERR_INVALID_ARGUMENT, error.nativeErrorCode)
    }
}
