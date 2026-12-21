package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult

/** Internal JNI abstraction enabling pure JVM unit testing of [NativeIoController] error mapping. */
@Suppress("TooManyFunctions")
internal interface NativeIoGateway {
    val isLibraryLoaded: Boolean
    val loadFailure: Throwable?

    fun init(debug: Boolean): Int

    fun syncRules(
        sourcePrefixes: Array<String>,
        targetPrefixes: Array<String>,
        sandboxRoots: Array<String>,
        exemptPrefixes: Array<String>,
    ): Int

    fun configureIsolatedDeny(denyPrefixes: Array<String>, isolatedUid: Int = -1): Int = NativeIoStatusCode.OK

    fun clearRules(): Int

    fun setInterceptionEnabled(enabled: Boolean): Int

    fun refreshLoadedLibraries(): Int

    fun configureProcStealth(config: ProcStealthConfig): Int

    fun clearProcStealth(): Int

    fun setProcessShortName(name: String): Int

    fun setProcessDumpable(dumpable: Boolean): Int = NativeIoStatusCode.OK

    fun installSeccompHook(guestCmdline: String, debug: Boolean): Int = NativeIoStatusCode.ERR_BACKEND_UNSUPPORTED

    fun seccompStats(): SeccompSyscallStats = SeccompSyscallStats()

    fun dumpSeccompEvents(): String = ""

    fun backendName(): String

    fun isInitialized(): Boolean

    fun isInterceptionEnabled(): Boolean

    fun activeHookCount(): Int

    fun ruleCount(): Int
}

/** Testable controller translating native integer status codes into [AppResult] / [EngineError.NativeIo]. */
internal class NativeIoController(private val gateway: NativeIoGateway) {
    fun initialize(debug: Boolean): AppResult<Unit> = runNativeCall(
        operation = "PltHookBackend.Initialize",
        context = mapOf("debug" to debug.toString()),
    ) {
        gateway.init(debug)
    }

    fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit> = runNativeCall(
        operation = "PathRedirector.ReplaceRules",
        context = mapOf("ruleCount" to snapshot.rules.size.toString()),
    ) {
        val sources = Array(snapshot.rules.size) { index -> snapshot.rules[index].sourcePrefix }
        val targets = Array(snapshot.rules.size) { index -> snapshot.rules[index].targetPrefix }
        val roots = snapshot.sandboxRoots.toTypedArray()
        val exempts = snapshot.exemptPrefixes.toTypedArray()
        val status = gateway.syncRules(sources, targets, roots, exempts)
        if (status == NativeIoStatusCode.OK) {
            gateway.configureIsolatedDeny(snapshot.isolatedDenyPrefixes.toTypedArray(), snapshot.isolatedUid)
        } else {
            status
        }
    }

    fun clearRules(): AppResult<Unit> = runNativeCall(operation = "PathRedirector.ClearRules") {
        gateway.clearRules()
    }

    fun setInterceptionEnabled(enabled: Boolean): AppResult<Unit> = runNativeCall(
        operation = if (enabled) "PosixIoHooks.Enable" else "PosixIoHooks.Disable",
    ) {
        gateway.setInterceptionEnabled(enabled)
    }

    fun refreshLoadedLibraries(): AppResult<Unit> = runNativeCall(
        operation = "PltHookBackend.RefreshLoadedLibraries",
    ) {
        gateway.refreshLoadedLibraries()
    }

    fun configureProcStealth(config: ProcStealthConfig): AppResult<Unit> = when (val normalized = config.normalized()) {
        is AppResult.Failure -> normalized

        is AppResult.Success -> runNativeCall(
            operation = "ProcVirtualizer.Configure",
            context = mapOf(
                "hideTokenCount" to normalized.data.hideTokens.size.toString(),
                "rewriteCount" to normalized.data.pathRewrites.size.toString(),
            ),
        ) {
            gateway.configureProcStealth(normalized.data)
        }
    }

    fun clearProcStealth(): AppResult<Unit> = runNativeCall(operation = "ProcVirtualizer.Clear") {
        gateway.clearProcStealth()
    }

    fun setProcessShortName(name: String): AppResult<Unit> =
        when (val validated = ProcStealthConfig.validateProcessShortName(name)) {
            is AppResult.Failure -> validated

            is AppResult.Success -> runNativeCall(
                operation = "ProcVirtualizer.SetProcessShortName",
                context = mapOf("shortName" to validated.data),
            ) {
                gateway.setProcessShortName(validated.data)
            }
        }

    fun setProcessDumpable(dumpable: Boolean): AppResult<Unit> = runNativeCall(
        operation = "ProcVirtualizer.SetProcessDumpable",
        context = mapOf("dumpable" to dumpable.toString()),
    ) {
        gateway.setProcessDumpable(dumpable)
    }

    fun installSeccompHook(guestCmdline: String, debug: Boolean): AppResult<Unit> = runNativeCall(
        operation = "SeccompSyscallHook.Install",
        context = mapOf("guestCmdline" to guestCmdline.trim(), "debug" to debug.toString()),
    ) {
        gateway.installSeccompHook(guestCmdline.trim(), debug)
    }

    fun seccompStats(): SeccompSyscallStats =
        if (gateway.isLibraryLoaded) gateway.seccompStats() else SeccompSyscallStats()

    fun dumpSeccompEvents(): String = if (gateway.isLibraryLoaded) gateway.dumpSeccompEvents() else ""

    fun activeBackendName(): String = if (gateway.isLibraryLoaded) {
        gateway.backendName()
    } else {
        UNAVAILABLE_BACKEND
    }

    fun status(): NativeIoStatus = if (!gateway.isLibraryLoaded) {
        NativeIoStatus(
            libraryLoaded = false,
            initialized = false,
            interceptionEnabled = false,
            backendName = UNAVAILABLE_BACKEND,
            activeHookCount = 0,
            ruleCount = 0,
        )
    } else {
        val seccomp = gateway.seccompStats()
        NativeIoStatus(
            libraryLoaded = true,
            initialized = gateway.isInitialized(),
            interceptionEnabled = gateway.isInterceptionEnabled(),
            backendName = gateway.backendName(),
            activeHookCount = gateway.activeHookCount(),
            ruleCount = gateway.ruleCount(),
            seccompInstalled = seccomp.installed,
            seccompTrapCount = seccomp.trapCount,
            seccompRedirectCount = seccomp.redirectCount,
            seccompProcVirtualizedCount = seccomp.procVirtualizedCount,
        )
    }

    private inline fun runNativeCall(
        operation: String,
        context: Map<String, String> = emptyMap(),
        call: () -> Int,
    ): AppResult<Unit> {
        if (!gateway.isLibraryLoaded) {
            return AppResult.Failure(
                NativeIoErrorMapper.mapError(
                    operation = "loadLibrary(modlab_io)",
                    statusCode = NativeIoStatusCode.ERR_LIBRARY_NOT_LOADED,
                    cause = gateway.loadFailure,
                    context = context,
                ),
            )
        }
        val statusCode = call()
        return NativeIoErrorMapper.toUnitResult(operation, statusCode, context = context)
    }

    companion object {
        const val UNAVAILABLE_BACKEND = "UNAVAILABLE"
    }
}
