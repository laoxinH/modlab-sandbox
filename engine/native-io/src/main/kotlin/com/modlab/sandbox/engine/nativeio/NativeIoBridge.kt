package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult

/**
 * Public JNI bridge for `engine:native-io` (C++20 `PathRedirector` + `PltHookBackend`).
 * All mutating operations return [AppResult] with structured [EngineError.NativeIo] failures.
 */
object NativeIoBridge {
    private val loadResult: Result<Unit> by lazy {
        runCatching { System.loadLibrary("modlab_io") }
    }

    private val controller: NativeIoController by lazy {
        NativeIoController(JniGateway)
    }

    fun initialize(debug: Boolean = false): AppResult<Unit> = controller.initialize(debug)

    fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit> = controller.syncRules(snapshot)

    fun clearRules(): AppResult<Unit> = controller.clearRules()

    fun enableInterception(): AppResult<Unit> = controller.setInterceptionEnabled(enabled = true)

    fun disableInterception(): AppResult<Unit> = controller.setInterceptionEnabled(enabled = false)

    fun refreshLoadedLibraries(): AppResult<Unit> = controller.refreshLoadedLibraries()

    fun configureProcStealth(config: ProcStealthConfig): AppResult<Unit> = controller.configureProcStealth(config)

    fun clearProcStealth(): AppResult<Unit> = controller.clearProcStealth()

    fun setProcessShortName(name: String): AppResult<Unit> = controller.setProcessShortName(name)

    fun setProcessDumpable(dumpable: Boolean): AppResult<Unit> = controller.setProcessDumpable(dumpable)

    fun installSeccompHook(guestCmdline: String, debug: Boolean = false): AppResult<Unit> =
        controller.installSeccompHook(guestCmdline, debug)

    fun seccompStats(): SeccompSyscallStats = controller.seccompStats()

    fun dumpSeccompEvents(): String = controller.dumpSeccompEvents()

    fun activeBackendName(): String = controller.activeBackendName()

    fun status(): NativeIoStatus = controller.status()

    @Suppress("TooManyFunctions")
    private object JniGateway : NativeIoGateway {
        override val isLibraryLoaded: Boolean
            get() = loadResult.isSuccess

        override val loadFailure: Throwable?
            get() = loadResult.exceptionOrNull()

        override fun init(debug: Boolean): Int = nativeInit(debug)

        override fun syncRules(
            sourcePrefixes: Array<String>,
            targetPrefixes: Array<String>,
            sandboxRoots: Array<String>,
            exemptPrefixes: Array<String>,
        ): Int = nativeSyncRules(sourcePrefixes, targetPrefixes, sandboxRoots, exemptPrefixes)

        override fun configureIsolatedDeny(denyPrefixes: Array<String>, isolatedUid: Int): Int =
            nativeConfigureIsolatedDeny(denyPrefixes, isolatedUid)

        override fun clearRules(): Int = nativeClearRules()

        override fun setInterceptionEnabled(enabled: Boolean): Int = nativeSetInterceptionEnabled(enabled)

        override fun refreshLoadedLibraries(): Int = nativeRefreshLoadedLibraries()

        override fun configureProcStealth(config: ProcStealthConfig): Int = nativeConfigureProcStealth(
            hideTokens = config.hideTokens.toTypedArray(),
            pathRewritePairs = ProcStealthConfig.flattenPairs(config.pathRewrites),
            readlinkRewritePairs = ProcStealthConfig.flattenPairs(config.reverseReadlinkRewrites),
            processShortName = config.processShortName,
            processCmdline = config.processCmdline,
            tempFallbackDir = config.tempFallbackDir,
        )

        override fun clearProcStealth(): Int = nativeClearProcStealth()

        override fun setProcessShortName(name: String): Int = nativeSetProcessShortName(name)

        override fun setProcessDumpable(dumpable: Boolean): Int = nativeSetProcessDumpable(dumpable)

        override fun installSeccompHook(guestCmdline: String, debug: Boolean): Int =
            nativeInstallSeccompHook(guestCmdline, debug)

        override fun seccompStats(): SeccompSyscallStats {
            val raw = nativeGetSeccompStats() ?: return SeccompSyscallStats()
            if (raw.size < SECCOMP_STATS_ARRAY_LEN) return SeccompSyscallStats()
            return SeccompSyscallStats(
                installed = raw[0] != 0L,
                trapCount = raw[1],
                redirectCount = raw[2],
                procVirtualizedCount = raw[3],
                allowlistRangeCount = raw[4].toInt(),
            )
        }

        override fun dumpSeccompEvents(): String = nativeDumpSeccompEvents().orEmpty()

        override fun backendName(): String = nativeBackendName()

        override fun isInitialized(): Boolean = nativeIsInitialized()

        override fun isInterceptionEnabled(): Boolean = nativeIsInterceptionEnabled()

        override fun activeHookCount(): Int = nativeActiveHookCount()

        override fun ruleCount(): Int = nativeRuleCount()
    }

    private external fun nativeInit(debug: Boolean): Int

    private external fun nativeSyncRules(
        sourcePrefixes: Array<String>,
        targetPrefixes: Array<String>,
        sandboxRoots: Array<String>,
        exemptPrefixes: Array<String>,
    ): Int

    private external fun nativeConfigureIsolatedDeny(denyPrefixes: Array<String>, isolatedUid: Int): Int

    private external fun nativeClearRules(): Int

    private external fun nativeSetInterceptionEnabled(enabled: Boolean): Int

    private external fun nativeRefreshLoadedLibraries(): Int

    private external fun nativeConfigureProcStealth(
        hideTokens: Array<String>,
        pathRewritePairs: Array<String>,
        readlinkRewritePairs: Array<String>,
        processShortName: String,
        processCmdline: String,
        tempFallbackDir: String,
    ): Int

    private external fun nativeClearProcStealth(): Int

    private external fun nativeSetProcessShortName(name: String): Int

    private external fun nativeSetProcessDumpable(dumpable: Boolean): Int

    private external fun nativeInstallSeccompHook(guestCmdline: String, debug: Boolean): Int

    private external fun nativeGetSeccompStats(): LongArray?

    private external fun nativeDumpSeccompEvents(): String?

    private external fun nativeBackendName(): String

    private external fun nativeIsInitialized(): Boolean

    private external fun nativeIsInterceptionEnabled(): Boolean

    private external fun nativeActiveHookCount(): Int

    private external fun nativeRuleCount(): Int

    private const val SECCOMP_STATS_ARRAY_LEN = 5
}
