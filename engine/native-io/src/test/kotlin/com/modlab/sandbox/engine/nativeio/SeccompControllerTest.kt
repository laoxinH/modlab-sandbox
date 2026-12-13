package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeccompControllerTest {
    private class StubSeccompGateway(
        override val isLibraryLoaded: Boolean = true,
        private val installCode: Int = NativeIoStatusCode.OK,
        private val stats: SeccompSyscallStats = SeccompSyscallStats(),
        private val events: String = "",
    ) : NativeIoGateway {
        override val loadFailure: Throwable? = null
        var lastCmdline: String? = null
        var lastDebug: Boolean? = null

        override fun init(debug: Boolean): Int = NativeIoStatusCode.OK
        override fun syncRules(
            sourcePrefixes: Array<String>,
            targetPrefixes: Array<String>,
            sandboxRoots: Array<String>,
            exemptPrefixes: Array<String>,
        ): Int = NativeIoStatusCode.OK

        override fun clearRules(): Int = NativeIoStatusCode.OK
        override fun setInterceptionEnabled(enabled: Boolean): Int = NativeIoStatusCode.OK
        override fun refreshLoadedLibraries(): Int = NativeIoStatusCode.OK
        override fun configureProcStealth(config: ProcStealthConfig): Int = NativeIoStatusCode.OK
        override fun clearProcStealth(): Int = NativeIoStatusCode.OK
        override fun setProcessShortName(name: String): Int = NativeIoStatusCode.OK

        override fun installSeccompHook(guestCmdline: String, debug: Boolean): Int {
            lastCmdline = guestCmdline
            lastDebug = debug
            return installCode
        }

        override fun seccompStats(): SeccompSyscallStats = stats
        override fun dumpSeccompEvents(): String = events
        override fun backendName(): String = "LSPLT"
        override fun isInitialized(): Boolean = true
        override fun isInterceptionEnabled(): Boolean = true
        override fun activeHookCount(): Int = 33
        override fun ruleCount(): Int = 8
    }

    @Test
    fun `installSeccompHook forwards trimmed cmdline and status exposes seccomp counters`() {
        val gateway = StubSeccompGateway(
            installCode = NativeIoStatusCode.OK,
            stats = SeccompSyscallStats(
                installed = true,
                trapCount = 12L,
                redirectCount = 3L,
                procVirtualizedCount = 5L,
                allowlistRangeCount = 4,
            ),
            events = "nr=56,f=2,p=/proc/self/maps",
        )
        val controller = NativeIoController(gateway)

        val installResult = controller.installSeccompHook("  com.example.packed  ", debug = true)
        assertInstanceOf(AppResult.Success::class.java, installResult)
        assertEquals("com.example.packed", gateway.lastCmdline)
        assertEquals(true, gateway.lastDebug)

        val status = controller.status()
        assertTrue(status.seccompInstalled)
        assertEquals(12L, status.seccompTrapCount)
        assertEquals(3L, status.seccompRedirectCount)
        assertEquals(5L, status.seccompProcVirtualizedCount)
        assertEquals("nr=56,f=2,p=/proc/self/maps", controller.dumpSeccompEvents())
    }

    @Test
    fun `installSeccompHook maps native install failure to EngineError NativeIo`() {
        val gateway = StubSeccompGateway(installCode = NativeIoStatusCode.ERR_HOOK_INSTALL_FAILED)
        val controller = NativeIoController(gateway)

        val result = controller.installSeccompHook("com.example.app", debug = false)
        val failure = assertInstanceOf(AppResult.Failure::class.java, result)
        assertInstanceOf(EngineError.NativeIo::class.java, failure.error)
        assertFalse(controller.status().seccompInstalled)
    }
}
