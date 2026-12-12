package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativeIoErrorMapperAndControllerTest {
    @Test
    fun `error mapper maps all structured native error codes to EngineError NativeIo`() {
        val expectedMappings = listOf(
            NativeIoStatusCode.ERR_LIBRARY_NOT_LOADED to "ENG_IO_LOAD",
            NativeIoStatusCode.ERR_NOT_INITIALIZED to "ENG_IO_UNINIT",
            NativeIoStatusCode.ERR_INVALID_ARGUMENT to "ENG_IO_INVALID_ARG",
            NativeIoStatusCode.ERR_HOOK_INSTALL_FAILED to "ENG_IO_HOOK_INSTALL",
            NativeIoStatusCode.ERR_HOOK_UNINSTALL_FAILED to "ENG_IO_HOOK_UNINSTALL",
            NativeIoStatusCode.ERR_RULE_SYNC_FAILED to "ENG_IO_RULE_SYNC",
            NativeIoStatusCode.ERR_OUT_OF_MEMORY to "ENG_IO_OOM",
            NativeIoStatusCode.ERR_BACKEND_UNSUPPORTED to "ENG_IO_UNSUPPORTED",
            NativeIoStatusCode.ERR_POSIX_ENOSYS to "ENG_IO_UNSUPPORTED",
            -7 to "ENG_IO_BACKEND",
            -9999 to "ENG_IO_UNKNOWN",
        )

        expectedMappings.forEach { (statusCode, expectedCode) ->
            val mapped = NativeIoErrorMapper.mapError(operation = "testOp", statusCode = statusCode)
            assertEquals(expectedCode, mapped.code)
            assertEquals(statusCode, mapped.nativeErrorCode)
            assertEquals("testOp", mapped.operation)
            assertEquals(statusCode.toString(), mapped.context["statusCode"])
        }
    }

    @Test
    fun `controller returns load failure with cause when library is unavailable`() {
        val linkError = UnsatisfiedLinkError("libmodlab_io.so missing")
        val controller = NativeIoController(
            FakeNativeIoGateway(isLibraryLoaded = false, loadFailure = linkError),
        )

        val initResult = controller.initialize(debug = true)
        val failure = assertInstanceOf(AppResult.Failure::class.java, initResult)
        val error = assertInstanceOf(EngineError.NativeIo::class.java, failure.error)
        assertEquals("ENG_IO_LOAD", error.code)
        assertEquals(NativeIoStatusCode.ERR_LIBRARY_NOT_LOADED, error.nativeErrorCode)
        assertSame(linkError, error.cause)
        assertEquals(NativeIoController.UNAVAILABLE_BACKEND, controller.activeBackendName())
        assertFalse(controller.status().libraryLoaded)
    }

    @Test
    fun `controller coordinates lifecycle rule sync and status reporting`() {
        val gateway = FakeNativeIoGateway(isLibraryLoaded = true)
        val controller = NativeIoController(gateway)
        val snapshot = IoRuleSnapshot(
            rules = listOf(IoRedirectRule("/data/data/com.demo", "/sandbox/demo")),
            sandboxRoots = setOf("/sandbox"),
            exemptPrefixes = setOf("/sdcard/Pictures"),
        )

        assertInstanceOf(AppResult.Success::class.java, controller.initialize(debug = false))
        assertInstanceOf(AppResult.Success::class.java, controller.syncRules(snapshot))
        assertInstanceOf(AppResult.Success::class.java, controller.setInterceptionEnabled(true))
        assertInstanceOf(AppResult.Success::class.java, controller.refreshLoadedLibraries())

        assertEquals(listOf("/data/data/com.demo"), gateway.lastSources)
        assertEquals(listOf("/sandbox/demo"), gateway.lastTargets)
        assertEquals(listOf("/sandbox"), gateway.lastRoots)
        assertEquals(listOf("/sdcard/Pictures"), gateway.lastExempts)

        val status = controller.status()
        assertTrue(status.libraryLoaded)
        assertTrue(status.initialized)
        assertTrue(status.interceptionEnabled)
        assertEquals("BYTEHOOK", status.backendName)
        assertEquals(10, status.activeHookCount)
        assertEquals(1, status.ruleCount)

        assertInstanceOf(AppResult.Success::class.java, controller.setInterceptionEnabled(false))
        assertInstanceOf(AppResult.Success::class.java, controller.clearRules())
        assertEquals(0, controller.status().ruleCount)
        assertFalse(controller.status().interceptionEnabled)
    }

    @Test
    fun `controller translates hook install and unsupported backend failures`() {
        val gateway = FakeNativeIoGateway(
            isLibraryLoaded = true,
            initReturnCode = NativeIoStatusCode.ERR_BACKEND_UNSUPPORTED,
            enableReturnCode = NativeIoStatusCode.ERR_HOOK_INSTALL_FAILED,
        )
        val controller = NativeIoController(gateway)

        val initFailure = assertInstanceOf(AppResult.Failure::class.java, controller.initialize(false))
        assertEquals(
            "ENG_IO_UNSUPPORTED",
            assertInstanceOf(EngineError.NativeIo::class.java, initFailure.error).code,
        )

        val enableFailure = assertInstanceOf(
            AppResult.Failure::class.java,
            controller.setInterceptionEnabled(true),
        )
        assertEquals(
            "ENG_IO_HOOK_INSTALL",
            assertInstanceOf(EngineError.NativeIo::class.java, enableFailure.error).code,
        )
    }

    @Test
    fun `controller validates and forwards proc stealth configuration and process short name`() {
        val gateway = FakeNativeIoGateway(isLibraryLoaded = true)
        val controller = NativeIoController(gateway)
        val rawConfig = ProcStealthConfig(
            hideTokens = listOf(" libmodlab_io ", "libmodlab_io", ""),
            pathRewrites = listOf("/sandbox/app/" to "/data/app/~~virtual==/com.demo-u0/"),
            reverseReadlinkRewrites = listOf("/sandbox/data/" to "/data/user/0/com.demo/"),
            processShortName = "com.example.very.long.guest.pkg",
            tempFallbackDir = "/sandbox/tmp/",
        )

        assertInstanceOf(AppResult.Success::class.java, controller.configureProcStealth(rawConfig))
        val pushed = requireNotNull(gateway.lastStealthConfig)
        assertEquals(listOf("libmodlab_io"), pushed.hideTokens)
        assertEquals(listOf("/sandbox/app" to "/data/app/~~virtual==/com.demo-u0"), pushed.pathRewrites)
        assertEquals(listOf("/sandbox/data" to "/data/user/0/com.demo"), pushed.reverseReadlinkRewrites)
        assertEquals(".long.guest.pkg", pushed.processShortName)
        assertEquals("/sandbox/tmp", pushed.tempFallbackDir)

        assertInstanceOf(AppResult.Success::class.java, controller.setProcessShortName("com.example.very.long.guest"))
        assertEquals("ample.very.long.guest".takeLast(15), gateway.lastProcessShortName)

        assertInstanceOf(AppResult.Success::class.java, controller.clearProcStealth())
        assertTrue(gateway.stealthCleared)

        val badName = controller.setProcessShortName("   ")
        val failure = assertInstanceOf(AppResult.Failure::class.java, badName)
        assertEquals("ENG_IO_INVALID_ARG", assertInstanceOf(EngineError.NativeIo::class.java, failure.error).code)
    }

    private class FakeNativeIoGateway(
        override val isLibraryLoaded: Boolean,
        override val loadFailure: Throwable? = null,
        private val initReturnCode: Int = NativeIoStatusCode.OK,
        private val enableReturnCode: Int = NativeIoStatusCode.OK,
    ) : NativeIoGateway {
        private var initialized = false
        private var enabled = false
        private var activeHooks = 0
        private var rulesCount = 0

        var lastSources: List<String> = emptyList()
        var lastTargets: List<String> = emptyList()
        var lastRoots: List<String> = emptyList()
        var lastExempts: List<String> = emptyList()
        var lastStealthConfig: ProcStealthConfig? = null
        var stealthCleared: Boolean = false
        var lastProcessShortName: String? = null

        override fun init(debug: Boolean): Int {
            if (initReturnCode == NativeIoStatusCode.OK) {
                initialized = true
            }
            return initReturnCode
        }

        override fun syncRules(
            sourcePrefixes: Array<String>,
            targetPrefixes: Array<String>,
            sandboxRoots: Array<String>,
            exemptPrefixes: Array<String>,
        ): Int {
            lastSources = sourcePrefixes.toList()
            lastTargets = targetPrefixes.toList()
            lastRoots = sandboxRoots.toList()
            lastExempts = exemptPrefixes.toList()
            rulesCount = sourcePrefixes.size
            return NativeIoStatusCode.OK
        }

        override fun clearRules(): Int {
            rulesCount = 0
            return NativeIoStatusCode.OK
        }

        override fun setInterceptionEnabled(enabled: Boolean): Int {
            if (enabled && enableReturnCode != NativeIoStatusCode.OK) {
                return enableReturnCode
            }
            this.enabled = enabled
            this.activeHooks = if (enabled) 10 else 0
            return NativeIoStatusCode.OK
        }

        override fun refreshLoadedLibraries(): Int = NativeIoStatusCode.OK

        override fun configureProcStealth(config: ProcStealthConfig): Int {
            lastStealthConfig = config
            stealthCleared = false
            return NativeIoStatusCode.OK
        }

        override fun clearProcStealth(): Int {
            stealthCleared = true
            return NativeIoStatusCode.OK
        }

        override fun setProcessShortName(name: String): Int {
            lastProcessShortName = name
            return NativeIoStatusCode.OK
        }

        override fun backendName(): String = "BYTEHOOK"

        override fun isInitialized(): Boolean = initialized

        override fun isInterceptionEnabled(): Boolean = enabled

        override fun activeHookCount(): Int = activeHooks

        override fun ruleCount(): Int = rulesCount
    }
}
