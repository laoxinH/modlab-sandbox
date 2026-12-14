package com.modlab.sandbox.engine.sandbox.diagnostics

import android.system.Os
import android.system.OsConstants
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.runCatchingResult
import com.modlab.sandbox.core.model.ManagedProcessSlot
import com.modlab.sandbox.core.model.ProcessSlotStatus
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.engine.api.EngineDiagnosticsProvider
import com.modlab.sandbox.engine.api.EngineHealthSnapshot
import com.modlab.sandbox.engine.binder.BinderHealthSnapshot
import com.modlab.sandbox.engine.binder.BinderInstallReport
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.bootstrap.BootstrapTelemetrySink
import com.modlab.sandbox.engine.sandbox.bootstrap.DefaultNativeIoEngineClient
import com.modlab.sandbox.engine.sandbox.bootstrap.NativeIoEngineClient
import com.modlab.sandbox.engine.sandbox.pkg.NativeLibExtractor
import com.modlab.sandbox.engine.sandbox.pkg.PageAlignmentReport
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageStore
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotState
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import com.modlab.sandbox.engine.xposed.XposedRuntimeEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class PageAlignmentProbeResult(
    val systemPageSizeBytes: Long,
    val is16KbAligned: Boolean,
    val checkedLibraryCount: Int,
    val unalignedLibraries: List<String>,
)

fun interface PageAlignmentProbe {
    fun inspect(): PageAlignmentProbeResult
}

class AndroidPageAlignmentProbe(
    private val nativeLibDirsProvider: () -> List<File>,
    private val apkFilesProvider: () -> List<File> = { emptyList() },
    private val extractor: NativeLibExtractor = NativeLibExtractor(),
    private val pageSizeProvider: () -> Long = {
        runCatchingResult { Os.sysconf(OsConstants._SC_PAGESIZE) }
            .let { result -> (result as? AppResult.Success)?.data ?: NativeLibExtractor.PAGE_SIZE_16KB }
    },
) : PageAlignmentProbe {
    override fun inspect(): PageAlignmentProbeResult {
        val pageSize = pageSizeProvider()
        val dirReport: PageAlignmentReport = extractor.inspectDirectoryAlignment(nativeLibDirsProvider())
        val report = if (dirReport.checkedLibraryCount > 0) {
            dirReport
        } else {
            extractor.inspectApkArchiveAlignment(apkFilesProvider())
        }
        val aligned = if (report.checkedLibraryCount > 0) {
            report.all16KbAligned
        } else {
            pageSize >= NativeLibExtractor.PAGE_SIZE_16KB
        }
        return PageAlignmentProbeResult(
            systemPageSizeBytes = pageSize,
            is16KbAligned = aligned,
            checkedLibraryCount = report.checkedLibraryCount,
            unalignedLibraries = report.unalignedLibraries,
        )
    }
}

/**
 * Production implementation of [EngineDiagnosticsProvider] aggregating 16KB page alignment,
 * Native IO `PltHookBackend` state, LSPlant/Xposed readiness, runtime Xposed logs, Binder proxy counts,
 * and 16-slot activity.
 */
@Singleton
class ModLabEngineDiagnosticsProvider(
    private val slotPool: ProcessSlotPool,
    private val nativeIoClient: NativeIoEngineClient = DefaultNativeIoEngineClient,
    private val xposedRuntimeEngine: XposedRuntimeEngine? = null,
    private val pageAlignmentProbe: PageAlignmentProbe = PageAlignmentProbe {
        PageAlignmentProbeResult(
            systemPageSizeBytes = NativeLibExtractor.PAGE_SIZE_16KB,
            is16KbAligned = true,
            checkedLibraryCount = 0,
            unalignedLibraries = emptyList(),
        )
    },
    private val xposedLogRingBuffer: XposedLogRingBuffer = XposedLogRingBuffer(),
    private val coreCoordinator: SandboxCoreCoordinator? = null,
    private val packageStore: VirtualPackageStore? = null,
    private val crashAndLaunchRecorder: GuestCrashAndLaunchLogRecorder? = null,
    private val runtimeLogCollector: RuntimeLogCollector? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : EngineDiagnosticsProvider,
    BootstrapTelemetrySink {
    @Inject
    constructor(
        slotPool: ProcessSlotPool,
        nativeIoClient: NativeIoEngineClient,
        xposedRuntimeEngine: XposedRuntimeEngine,
        pageAlignmentProbe: PageAlignmentProbe,
        xposedLogRingBuffer: XposedLogRingBuffer,
        coreCoordinator: SandboxCoreCoordinator,
        packageStore: VirtualPackageStore,
        crashAndLaunchRecorder: GuestCrashAndLaunchLogRecorder,
        runtimeLogCollector: RuntimeLogCollector,
    ) : this(
        slotPool = slotPool,
        nativeIoClient = nativeIoClient,
        xposedRuntimeEngine = xposedRuntimeEngine,
        pageAlignmentProbe = pageAlignmentProbe,
        xposedLogRingBuffer = xposedLogRingBuffer,
        coreCoordinator = coreCoordinator,
        packageStore = packageStore,
        crashAndLaunchRecorder = crashAndLaunchRecorder,
        runtimeLogCollector = runtimeLogCollector,
        clock = System::currentTimeMillis,
    )

    @Volatile
    private var hiddenApiExempted: Boolean = false

    @Volatile
    private var lastNativeIoStatus: NativeIoStatus? = null

    @Volatile
    private var lastBinderHealth: BinderHealthSnapshot? = null

    @Volatile
    private var lastXposedReady: Boolean = false

    @Volatile
    private var lastXposedReport: ModuleLoadReport? = null

    private val healthState = MutableStateFlow(computeSnapshot())
    private val slotsState = MutableStateFlow(computeManagedSlots())

    init {
        slotPool.addSlotChangeListener { refresh() }
    }

    override val health: StateFlow<EngineHealthSnapshot> = healthState.asStateFlow()

    override val xposedLogs: StateFlow<List<XposedLogEntry>> = xposedLogRingBuffer.logs

    override val processSlots: StateFlow<List<ManagedProcessSlot>> = slotsState.asStateFlow()

    override fun clearXposedLogs() {
        xposedLogRingBuffer.clear()
    }

    override suspend fun stopSlot(slotIndex: Int): AppResult<Unit> {
        val result = coreCoordinator?.stopSlot(slotIndex) ?: slotPool.releaseSlot(slotIndex)
        refresh()
        return result
    }

    override suspend fun stopAllActiveSlots(): AppResult<Int> {
        val result = if (coreCoordinator != null) {
            coreCoordinator.stopAllActiveSlots()
        } else {
            val active = slotPool.observeSlots().value.filter { it.isActive }
            active.forEach { slotPool.releaseSlot(it.slotIndex) }
            AppResult.Success(active.size)
        }
        refresh()
        return result
    }

    fun recordXposedLogs(entries: List<XposedLogEntry>) {
        xposedLogRingBuffer.appendBatch(entries)
    }

    fun refresh(): EngineHealthSnapshot {
        val snapshot = computeSnapshot()
        healthState.value = snapshot
        slotsState.value = computeManagedSlots()
        return snapshot
    }

    private fun computeManagedSlots(): List<ManagedProcessSlot> = slotPool.observeSlots().value.map { slot ->
        val uid = slot.userId ?: VirtualApp.DEFAULT_USER_ID
        val pkgRecord = slot.packageName?.let { pkg -> packageStore?.get(pkg, uid) }
        ManagedProcessSlot(
            slotIndex = slot.slotIndex,
            status = when (slot.state) {
                ProcessSlotState.IDLE -> ProcessSlotStatus.IDLE
                ProcessSlotState.STARTING -> ProcessSlotStatus.STARTING
                ProcessSlotState.RUNNING -> ProcessSlotStatus.RUNNING
                ProcessSlotState.STOPPING -> ProcessSlotStatus.STOPPING
            },
            packageName = slot.packageName,
            appLabel = pkgRecord?.label,
            userId = uid,
            processName = slot.effectiveProcessName,
            pid = slot.pid,
            startedAtMs = slot.allocatedAtMs,
        )
    }

    override fun onHiddenApiExempted(exempted: Boolean) {
        hiddenApiExempted = exempted
        refresh()
    }

    override fun onNativeIoUpdated(status: NativeIoStatus) {
        lastNativeIoStatus = status
        refresh()
    }

    override fun onBinderProxiesInstalled(report: BinderInstallReport) {
        lastBinderHealth = report.healthSnapshot
        refresh()
    }

    override fun onXposedReady(ready: Boolean, report: ModuleLoadReport?) {
        lastXposedReady = ready
        if (report != null) {
            lastXposedReport = report
        }
        refresh()
    }

    override suspend fun exportDiagnosticJson(): AppResult<String> = runCatchingResult(
        errorMapper = { cause ->
            AppError.Unexpected(
                cause = cause,
                code = CODE_EXPORT_JSON_FAILED,
                message = "Failed to serialize engine diagnostics JSON: ${cause.message}",
            )
        },
    ) {
        DIAGNOSTIC_JSON.encodeToString(buildDiagnosticReportDto())
    }

    override suspend fun exportLaunchCrashReport(packageName: String?, userId: Int?): AppResult<String> =
        runCatchingResult(
            errorMapper = { cause ->
                AppError.Unexpected(
                    cause = cause,
                    code = CODE_EXPORT_CRASH_LOG_FAILED,
                    message = "Failed to generate launch/crash log report: ${cause.message}",
                )
            },
        ) {
            val normalizedPkg = packageName?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedUid = userId ?: VirtualApp.DEFAULT_USER_ID
            val pkgRecord = normalizedPkg?.let { packageStore?.get(it, resolvedUid) }
            val reportDto = buildDiagnosticReportDto()
            val runtimeSnapshot = runtimeLogCollector?.collect() ?: emptyRuntimeLogSnapshot()
            val storedCrashes = crashAndLaunchRecorder?.readRecentCrashes(normalizedPkg).orEmpty()
            val storedNativeCrashes = crashAndLaunchRecorder?.readRecentNativeCrashes(normalizedPkg).orEmpty()
            val launchEvents = crashAndLaunchRecorder?.readRecentLaunchEvents(normalizedPkg).orEmpty()
            LaunchCrashReportBuilder.build(
                LaunchCrashReportInput(
                    generatedAtMs = clock(),
                    targetPackageName = normalizedPkg,
                    targetUserId = userId,
                    targetAppLabel = pkgRecord?.label,
                    targetVersionName = pkgRecord?.versionName,
                    targetVersionCode = pkgRecord?.versionCode,
                    reportDto = reportDto,
                    runtimeSnapshot = runtimeSnapshot,
                    storedCrashes = storedCrashes,
                    storedNativeCrashes = storedNativeCrashes,
                    launchEvents = launchEvents,
                    xposedLogs = xposedLogRingBuffer.snapshot(),
                ),
            )
        }

    private fun emptyRuntimeLogSnapshot(): RuntimeLogSnapshot = RuntimeLogSnapshot(
        device = DeviceEnvironmentInfo(
            manufacturer = "unknown",
            brand = "unknown",
            model = "unknown",
            device = "unknown",
            fingerprint = "unknown",
            androidRelease = "unknown",
            sdkInt = 0,
            supportedAbis = "",
        ),
        processExits = emptyList(),
        logcatLines = emptyList(),
    )

    private fun buildDiagnosticReportDto(): SandboxDiagnosticReportDto {
        val pageInfo = pageAlignmentProbe.inspect()
        val ioStatus = resolveNativeIoStatus()
        val binder = lastBinderHealth
        val activeSlots = slotPool.observeSlots().value.filter { it.isActive }.map { it.toDiagnosticDto() }
        val localLoaded = xposedRuntimeEngine?.loadedModulePackages().orEmpty()
        val remoteLoaded = lastXposedReport?.loadedModulePackages.orEmpty()
        val loadedModules = (localLoaded + remoteLoaded).distinct().sorted()
        val failureSummaries = lastXposedReport?.failures.orEmpty().map { err ->
            "[${err.modulePackage}] ${err.code}: ${err.message}"
        }

        val resolvedBackend = ioStatus.backendName.ifBlank { DEFAULT_NATIVE_IO_BACKEND }
        val xposedLazySkipped = lastXposedReport?.lazySkipped == true
        val logSnapshot = xposedLogRingBuffer.snapshot()
        val recentLogs = logSnapshot.takeLast(EXPORT_XPOSED_LOG_TAIL_LIMIT).map { it.toDiagnosticDto() }

        return SandboxDiagnosticReportDto(
            schemaVersion = SCHEMA_VERSION,
            generatedAtMs = clock(),
            isHiddenApiExempted = hiddenApiExempted,
            nativeIoBackend = resolvedBackend,
            xposedLazySkipped = xposedLazySkipped,
            pageAlignment = pageInfo.toDiagnosticDto(),
            nativeIo = ioStatus.copy(backendName = resolvedBackend).toDiagnosticDto(),
            xposed = XposedDiagnosticDto(
                isReady = lastXposedReady || (xposedRuntimeEngine?.isInitialized() == true),
                loadedModules = loadedModules,
                failureCount = failureSummaries.size,
                failures = failureSummaries,
                lazySkipped = xposedLazySkipped,
            ),
            binder = binder.toDiagnosticDto(),
            slotCapacity = StubComponentNames.SLOT_COUNT,
            activeSlotCount = activeSlots.size,
            activeSlots = activeSlots,
            xposedLogCount = logSnapshot.size,
            recentXposedLogs = recentLogs,
        )
    }

    private fun computeSnapshot(): EngineHealthSnapshot {
        val ioStatus = resolveNativeIoStatus()
        val pageInfo = pageAlignmentProbe.inspect()
        val binder = lastBinderHealth
        val activeBinderCount = if (binder != null) binder.installedCount + binder.degradedCount else 0
        val xposedReady = lastXposedReady || (xposedRuntimeEngine?.isInitialized() == true)
        val resolvedBackend = ioStatus.backendName.ifBlank { DEFAULT_NATIVE_IO_BACKEND }
        val xposedLazySkipped = lastXposedReport?.lazySkipped == true
        return EngineHealthSnapshot(
            isHiddenApiExempted = hiddenApiExempted,
            isNativeIoReady = ioStatus.libraryLoaded && ioStatus.initialized,
            isXposedReady = xposedReady,
            isPageSize16KbAligned = pageInfo.is16KbAligned,
            activeBinderProxyCount = activeBinderCount,
            activeSlotCount = slotPool.activeSlotCount(),
            nativeIoBackend = resolvedBackend,
            xposedLazySkipped = xposedLazySkipped,
            seccompRawSyscallActive = ioStatus.seccompInstalled,
            seccompTrapCount = ioStatus.seccompTrapCount,
            seccompRedirectCount = ioStatus.seccompRedirectCount,
            seccompProcVirtualizedCount = ioStatus.seccompProcVirtualizedCount,
        )
    }

    private fun resolveNativeIoStatus(): NativeIoStatus = lastNativeIoStatus ?: nativeIoClient.status()

    companion object {
        const val SCHEMA_VERSION = 1
        const val DEFAULT_NATIVE_IO_BACKEND = "LSPLT"
        const val CODE_EXPORT_JSON_FAILED = "APP_UNEXP_DIAG_EXPORT"
        const val CODE_EXPORT_CRASH_LOG_FAILED = "APP_UNEXP_CRASH_LOG_EXPORT"
        const val EXPORT_XPOSED_LOG_TAIL_LIMIT = 50
        private val DIAGNOSTIC_JSON = Json {
            prettyPrint = true
            encodeDefaults = true
        }
    }
}
