package com.modlab.sandbox.engine.sandbox.bootstrap

import android.content.pm.ApplicationInfo
import com.modlab.sandbox.core.common.HiddenApiBridge
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.nativeio.IoRedirectRule
import com.modlab.sandbox.engine.nativeio.IoRuleSnapshot
import com.modlab.sandbox.engine.nativeio.NativeCrashRecorderBridge
import com.modlab.sandbox.engine.nativeio.NativeCrashRecorderConfig
import com.modlab.sandbox.engine.nativeio.NativeIoBridge
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.nativeio.ProcStealthConfig
import com.modlab.sandbox.engine.nativeio.SandboxIoConfig
import com.modlab.sandbox.engine.nativeio.SandboxIoRuleBuilder
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.sandbox.path.guestDirectoriesToProvision
import com.modlab.sandbox.engine.sandbox.path.logsDir
import com.modlab.sandbox.engine.sandbox.pkg.NativeLibExtractor
import com.modlab.sandbox.engine.stealth.path.StealthVirtualCodePath
import com.modlab.sandbox.engine.stealth.path.VisibleCodePaths
import com.modlab.sandbox.engine.stealth.proc.StealthProcRuleBuilder
import java.io.File

/**
 * Thin facade over [NativeIoBridge] enabling pure JVM unit tests without loading `libmodlab_io.so`.
 */
interface NativeIoEngineClient {
    fun initialize(debug: Boolean): AppResult<Unit>

    fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit>

    fun enableInterception(): AppResult<Unit>

    fun configureProcStealth(config: ProcStealthConfig): AppResult<Unit> = AppResult.Success(Unit)

    fun clearProcStealth(): AppResult<Unit> = AppResult.Success(Unit)

    fun setProcessShortName(name: String): AppResult<Unit> = AppResult.Success(Unit)

    fun setProcessDumpable(dumpable: Boolean): AppResult<Unit> = AppResult.Success(Unit)

    fun installSeccompHook(guestCmdline: String, debug: Boolean = false): AppResult<Unit> = AppResult.Success(Unit)

    fun installNativeCrashRecorder(config: NativeCrashRecorderConfig): AppResult<Unit> = AppResult.Success(Unit)

    fun status(): NativeIoStatus
}

object DefaultNativeIoEngineClient : NativeIoEngineClient {
    override fun initialize(debug: Boolean): AppResult<Unit> = NativeIoBridge.initialize(debug)

    override fun syncRules(snapshot: IoRuleSnapshot): AppResult<Unit> = NativeIoBridge.syncRules(snapshot)

    override fun enableInterception(): AppResult<Unit> = NativeIoBridge.enableInterception()

    override fun configureProcStealth(config: ProcStealthConfig): AppResult<Unit> =
        NativeIoBridge.configureProcStealth(config)

    override fun clearProcStealth(): AppResult<Unit> = NativeIoBridge.clearProcStealth()

    override fun setProcessShortName(name: String): AppResult<Unit> = NativeIoBridge.setProcessShortName(name)

    override fun setProcessDumpable(dumpable: Boolean): AppResult<Unit> = NativeIoBridge.setProcessDumpable(dumpable)

    override fun installSeccompHook(guestCmdline: String, debug: Boolean): AppResult<Unit> =
        NativeIoBridge.installSeccompHook(guestCmdline, debug)

    override fun installNativeCrashRecorder(config: NativeCrashRecorderConfig): AppResult<Unit> =
        NativeCrashRecorderBridge.install(config)

    override fun status(): NativeIoStatus = NativeIoBridge.status()
}

/**
 * Step 1 implementation: invokes [HiddenApiBridge.exemptAllResult].
 */
class DefaultHiddenApiExemptionStep : HiddenApiExemptionStep {
    override fun exemptAll(): AppResult<Unit> = HiddenApiBridge.exemptAllResult()
}

/**
 * Step 2 implementation: builds sandbox IO rules via [SandboxIoRuleBuilder], configures `/proc`
 * stealth virtualization when enabled, and activates `PltHookBackend` via [NativeIoEngineClient].
 */
class DefaultNativeIoBootstrapStep(
    private val nativeIoClient: NativeIoEngineClient = DefaultNativeIoEngineClient,
    private val fileExists: (String) -> Boolean = { path -> File(path).isFile },
    private val dirHasNativeLibs: (String) -> Boolean = NativeLibExtractor::isSafeRealNativeLibDir,
) : NativeIoBootstrapStep {
    override fun initializeAndActivate(request: GuestBootstrapRequest): AppResult<NativeIoStatus> {
        val layout = SandboxPathLayout(request.sandboxRoot)
        ensureGuestDirectoriesExist(
            layout = layout,
            userId = request.packageRecord.userId,
            packageName = request.packageRecord.packageName,
            resolvedProcessName = request.resolvedProcessName,
            exemptPrefixes = request.exemptIoPrefixes,
        )
        val configResult = layout.toSandboxIoConfig(
            packageName = request.packageRecord.packageName,
            userId = request.packageRecord.userId,
            hostPid = request.hostPid,
            exemptPrefixes = request.exemptIoPrefixes,
        )
        return when (configResult) {
            is AppResult.Failure -> configResult

            is AppResult.Success -> {
                val extraRules = buildVirtualCodePathRules(layout, request)
                buildAndApplyRules(configResult.data.copy(extraRules = extraRules), layout, request)
            }
        }
    }

    internal fun ensureGuestDirectoriesExist(
        layout: SandboxPathLayout,
        userId: Int,
        packageName: String,
        resolvedProcessName: String = packageName,
        exemptPrefixes: Set<String> = emptySet(),
    ) {
        runCatching {
            layout.guestDirectoriesToProvision(userId, packageName).forEach { dir ->
                File(dir).mkdirs()
            }
            val cmdlineFile = File(layout.procCmdlineFile(userId, packageName))
            cmdlineFile.parentFile?.mkdirs()
            val processLabel = resolvedProcessName.ifBlank { packageName }
            cmdlineFile.writeBytes(processLabel.toByteArray(Charsets.UTF_8) + 0.toByte())
            com.modlab.sandbox.engine.sandbox.pkg.NativeLibExtractor
                .purgeAlwaysForbiddenHookLibraries(File(layout.nativeLibDir(userId, packageName)))
            val externalRoot = File(layout.externalStorageDir(userId))
            exemptPrefixes
                .mapNotNull { prefix ->
                    when {
                        prefix.startsWith(SDCARD_PREFIX) -> prefix.removePrefix(SDCARD_PREFIX)
                        prefix.startsWith(EMULATED_ZERO_PREFIX) -> prefix.removePrefix(EMULATED_ZERO_PREFIX)
                        else -> null
                    }
                }
                .filter { rel -> rel.isNotBlank() && !rel.contains("..") && !rel.startsWith("Android") }
                .distinct()
                .forEach { relativeDir -> File(externalRoot, relativeDir).mkdirs() }
        }
    }

    internal fun resolveVisibleCodePaths(request: GuestBootstrapRequest): VisibleCodePaths =
        StealthVirtualCodePath.resolveVisiblePaths(
            packageName = request.packageRecord.packageName,
            userId = request.packageRecord.userId,
            fallbackSplitApkPaths = request.packageRecord.splitApkPaths,
            realInstallSourceDir = request.realInstallSourceDir,
            realInstallSplitDirs = request.realInstallSplitDirs,
            realInstallNativeLibDir = request.realInstallNativeLibDir,
            realNativeLibDirSafe = request.realInstallNativeLibDirSafe,
            fileExists = fileExists,
            dirHasNativeLibs = dirHasNativeLibs,
        )

    internal fun buildVirtualCodePathRules(
        layout: SandboxPathLayout,
        request: GuestBootstrapRequest,
    ): List<IoRedirectRule> {
        if (!request.stealthPolicy.isCodePathSpoofingActive && !request.stealthPolicy.isProcHidingActive) {
            return emptyList()
        }
        val pkg = request.packageRecord.packageName
        val userId = request.packageRecord.userId
        val visible = resolveVisibleCodePaths(request)
        return StealthVirtualCodePath.extraIoRedirectPairs(
            visible = visible,
            sandboxAppDir = layout.appDir(userId, pkg),
            sandboxNativeLibDir = layout.nativeLibDir(userId, pkg),
        ).map { (sourcePrefix, targetPrefix) ->
            IoRedirectRule(sourcePrefix = sourcePrefix, targetPrefix = targetPrefix)
        }
    }

    private fun buildAndApplyRules(
        config: SandboxIoConfig,
        layout: SandboxPathLayout,
        request: GuestBootstrapRequest,
    ): AppResult<NativeIoStatus> = when (val snapshotResult = SandboxIoRuleBuilder.forGuestApp(config)) {
        is AppResult.Failure -> snapshotResult

        is AppResult.Success -> {
            val denyPrefixes = buildIsolatedDenyPrefixes(layout, request)
            val isolatedUid = computeIsolatedUid(request)
            activateNativeIo(
                snapshotResult.data.copy(isolatedDenyPrefixes = denyPrefixes, isolatedUid = isolatedUid),
                layout,
                request,
            )
        }
    }

    internal fun computeIsolatedUid(request: GuestBootstrapRequest): Int = if (request.isIsolatedProcess) {
        FIRST_ISOLATED_UID + (
            request.slotIndex.coerceAtLeast(
                0,
            ) % ISOLATED_UID_SPAN
            )
    } else {
        -1
    }

    internal fun buildIsolatedDenyPrefixes(layout: SandboxPathLayout, request: GuestBootstrapRequest): Set<String> {
        if (!request.isIsolatedProcess) return emptySet()
        val pkg = request.packageRecord.packageName
        val userId = request.packageRecord.userId
        val physicalDirs = listOf(
            layout.dataDir(userId, pkg),
            layout.deDataDir(userId, pkg),
            layout.cacheDir(userId, pkg),
            layout.externalDataDir(userId, pkg),
            "${layout.externalStorageDir(userId)}/Android/obb/$pkg",
        )
        return buildSet {
            add("/data/user/$userId/$pkg")
            add("/data/data/$pkg")
            add("/data/user_de/$userId/$pkg")
            add("/storage/emulated/$userId/Android/data/$pkg")
            add("/storage/emulated/$userId/Android/obb/$pkg")
            add("/sdcard/Android/data/$pkg")
            add("/sdcard/Android/obb/$pkg")
            for (dir in physicalDirs) {
                add(dir)
                if (dir.startsWith("/data/user/0/")) {
                    add("/data/data/${dir.removePrefix("/data/user/0/")}")
                }
            }
        }
    }

    private fun activateNativeIo(
        snapshot: IoRuleSnapshot,
        layout: SandboxPathLayout,
        request: GuestBootstrapRequest,
    ): AppResult<NativeIoStatus> {
        val preEnableFailure = runPreEnableSteps(snapshot, layout, request)
        if (preEnableFailure != null) return preEnableFailure
        return when (val enableResult = nativeIoClient.enableInterception()) {
            is AppResult.Failure -> enableResult

            is AppResult.Success -> {
                if ((request.packageRecord.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                    // Align Linux mm_dumpable with Android Zygote for debuggable guests so /proc/self/mem
                    // permissions match a native debuggable app process; best-effort degradation on failure.
                    nativeIoClient.setProcessDumpable(true)
                }
                if (request.stealthPolicy.isRawSyscallInterceptionActive) {
                    // Strictly opt-in per-app seccomp-bpf + SIGSYS hook; graceful degrade on failure.
                    nativeIoClient.installSeccompHook(request.resolvedProcessName, request.debugNativeIo)
                }
                AppResult.Success(nativeIoClient.status())
            }
        }
    }

    private fun runPreEnableSteps(
        snapshot: IoRuleSnapshot,
        layout: SandboxPathLayout,
        request: GuestBootstrapRequest,
    ): AppResult.Failure? {
        val initResult = nativeIoClient.initialize(request.debugNativeIo)
        if (initResult is AppResult.Success) {
            installNativeCrashRecorderBestEffort(layout, request)
        }
        val syncResult = if (initResult is AppResult.Success) {
            nativeIoClient.syncRules(snapshot)
        } else {
            initResult
        }
        val stealthResult = if (syncResult is AppResult.Success) {
            applyProcStealth(layout, request)
        } else {
            syncResult
        }
        return stealthResult as? AppResult.Failure
    }

    private fun installNativeCrashRecorderBestEffort(layout: SandboxPathLayout, request: GuestBootstrapRequest) {
        runCatching {
            val logsDir = File(layout.logsDir()).apply { mkdirs() }
            nativeIoClient.installNativeCrashRecorder(
                NativeCrashRecorderConfig(
                    logsDir = logsDir.absolutePath,
                    packageName = request.packageRecord.packageName,
                    versionName = request.packageRecord.versionName,
                    versionCode = request.packageRecord.versionCode,
                    userId = request.packageRecord.userId,
                    slotIndex = request.slotIndex,
                    processName = request.resolvedProcessName,
                ),
            )
        }
    }

    private fun applyProcStealth(layout: SandboxPathLayout, request: GuestBootstrapRequest): AppResult<Unit> {
        if (!request.stealthPolicy.isProcHidingActive) {
            return nativeIoClient.clearProcStealth()
        }
        val pkg = request.packageRecord.packageName
        val userId = request.packageRecord.userId
        val targetProcess = request.resolvedProcessName
        val visible = resolveVisibleCodePaths(request)
        val spec = StealthProcRuleBuilder.build(
            policy = request.stealthPolicy,
            guestPackageName = pkg,
            hostPackageName = request.hostPackageName,
            sandboxRoot = layout.sandboxRoot,
            userId = userId,
            hostSourceDir = request.hostInstallSourceDir,
            hostNativeLibDir = request.hostInstallNativeLibDir,
            visibleCodePaths = visible,
        )
        val processShortName = StealthProcRuleBuilder.computeProcessShortName(targetProcess)
        val procConfig = ProcStealthConfig(
            hideTokens = spec.hideTokens,
            pathRewrites = spec.pathRewrites,
            reverseReadlinkRewrites = spec.reverseReadlinkRewrites,
            processShortName = processShortName,
            processCmdline = targetProcess,
            tempFallbackDir = spec.tempFallbackDir,
        )
        val configureResult = nativeIoClient.configureProcStealth(procConfig)
        return when (configureResult) {
            is AppResult.Failure -> configureResult
            is AppResult.Success -> nativeIoClient.setProcessShortName(processShortName)
        }
    }

    companion object {
        private const val FIRST_ISOLATED_UID = 99000
        private const val ISOLATED_UID_SPAN = 1000
        private const val SDCARD_PREFIX = "/sdcard/"
        private const val EMULATED_ZERO_PREFIX = "/storage/emulated/0/"
    }
}
