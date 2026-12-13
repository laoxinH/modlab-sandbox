package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.StealthPolicy
import com.modlab.sandbox.engine.nativeio.IoRuleSnapshot
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.nativeio.ProcStealthConfig
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeccompBootstrapStepTest {
    private class RecordingNativeIoClient : NativeIoEngineClient {
        var seccompInstallCalls = 0
        var lastSeccompCmdline: String? = null
        var lastProcConfig: ProcStealthConfig? = null

        override fun initialize(debug: Boolean): AppResult<Unit> = AppResult.Success(Unit)
        override fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit> = AppResult.Success(Unit)
        override fun enableInterception(): AppResult<Unit> = AppResult.Success(Unit)

        override fun configureProcStealth(config: ProcStealthConfig): AppResult<Unit> {
            lastProcConfig = config
            return AppResult.Success(Unit)
        }

        override fun installSeccompHook(guestCmdline: String, debug: Boolean): AppResult<Unit> {
            seccompInstallCalls++
            lastSeccompCmdline = guestCmdline
            return AppResult.Success(Unit)
        }

        override fun status(): NativeIoStatus = NativeIoStatus(
            libraryLoaded = true,
            initialized = true,
            interceptionEnabled = true,
            backendName = "LSPLT",
            activeHookCount = 33,
            ruleCount = 8,
            seccompInstalled = seccompInstallCalls > 0,
        )
    }

    @Test
    fun `does not install seccomp hook by default when interceptRawSyscall is disabled`() {
        val client = RecordingNativeIoClient()
        val step = DefaultNativeIoBootstrapStep(client)
        val request = buildRequest(StealthPolicy(enabled = true, interceptRawSyscall = false))

        val res = step.initializeAndActivate(request)
        val status = (assertInstanceOf(AppResult.Success::class.java, res).data) as NativeIoStatus
        assertEquals(0, client.seccompInstallCalls)
        assertFalse(status.seccompInstalled)
        assertEquals("com.example.packed", client.lastProcConfig?.processCmdline)
    }

    @Test
    fun `installs seccomp hook strictly when stealth enabled and interceptRawSyscall is opted in`() {
        val client = RecordingNativeIoClient()
        val step = DefaultNativeIoBootstrapStep(client)
        val request = buildRequest(StealthPolicy(enabled = true, interceptRawSyscall = true))

        val res = step.initializeAndActivate(request)
        val status = (assertInstanceOf(AppResult.Success::class.java, res).data) as NativeIoStatus
        assertEquals(1, client.seccompInstallCalls)
        assertEquals("com.example.packed", client.lastSeccompCmdline)
        assertTrue(status.seccompInstalled)
    }

    @Test
    fun `does not install seccomp hook when stealth master switch is off`() {
        val client = RecordingNativeIoClient()
        val step = DefaultNativeIoBootstrapStep(client)
        val request = buildRequest(StealthPolicy(enabled = false, interceptRawSyscall = true))

        val res = step.initializeAndActivate(request)
        assertInstanceOf(AppResult.Success::class.java, res)
        assertEquals(0, client.seccompInstallCalls)
    }

    private fun buildRequest(stealthPolicy: StealthPolicy): GuestBootstrapRequest {
        val sandboxRoot = "/data/user/0/com.modlab.sandbox/files/modlab_sandbox"
        val record = VirtualPackageRecord(
            packageName = "com.example.packed",
            label = "Packed",
            versionName = "1.0",
            versionCode = 1L,
            baseApkPath = "$sandboxRoot/users/0/app/com.example.packed/base.apk",
            nativeLibDir = "$sandboxRoot/users/0/lib/arm64-v8a/com.example.packed",
        )
        return GuestBootstrapRequest(
            hostPackageName = "com.modlab.sandbox",
            packageRecord = record,
            slotIndex = 0,
            sandboxRoot = sandboxRoot,
            stealthPolicy = stealthPolicy,
        )
    }
}
