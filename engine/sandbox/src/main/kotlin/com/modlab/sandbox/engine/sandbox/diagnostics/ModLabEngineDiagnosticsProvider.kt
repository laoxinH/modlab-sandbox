package com.modlab.sandbox.engine.sandbox.diagnostics

import android.system.Os
import android.system.OsConstants
import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.runCatchingResult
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
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotPool
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotSnapshot
import com.modlab.sandbox.engine.sandbox.process.StubComponentNames
import com.modlab.sandbox.engine.xposed.ModuleLoadReport
import com.modlab.sandbox.engine.xposed.XposedRuntimeEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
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

@Serializable
data class NativeIoDiagnosticDto(
    val libraryLoaded: Boolean,
    val initialized: Boolean,
    val interceptionEnabled: Boolean,
    val backendName: String,
    val activeHookCount: Int,
    val ruleCount: Int,
)

@Serializable
data class XposedDiagnosticDto(
    val isReady: Boolean,
    val loadedModules: List<String>,
    val failureCount: Int,
    val lazySkipped: Boolean = false,
)

@Serializable
data class BinderDiagnosticDto(
    val totalCount: Int,
    val installedCount: Int,
    val degradedCount: Int,
    val failedCount: Int,
    val totalInvocations: Long,
    val totalErrors: Long,
)

@Serializable
data class SlotDiagnosticDto(
    val slotIndex: Int,
    val processSuffix: String,
    val state: String,
    val packageName: String? = null,
    val userId: Int? = null,
    val pid: Int? = null,
)

@Serializable
data class PageAlignmentDiagnosticDto(
    val systemPageSizeBytes: Long,
    val is16KbAligned: Boolean,
    val checkedLibraryCount: Int,
    val unalignedLibraries: List<String>,
)

@Serializable
data class SandboxDiagnosticReportDto(
    val schemaVersion: Int,
    val generatedAtMs: Long,
    val isHiddenApiExempted: Boolean,
    val nativeIoBackend: String = ModLabEngineDiagnosticsProvider.DEFAULT_NATIVE_IO_BACKEND,
    val xposedLazySkipped: Boolean = false,
    val pageAlignment: PageAlignmentDiagnosticDto,
    val nativeIo: NativeIoDiagnosticDto,
    val xposed: XposedDiagnosticDto,
    val binder: BinderDiagnosticDto,
    val slotCapacity: Int,
    val activeSlotCount: Int,
    val activeSlots: List<SlotDiagnosticDto>,
)

/**
 * Production implementation of [EngineDiagnosticsProvider] aggregating 16KB page alignment,
 * Native IO `PltHookBackend` state, LSPlant/Xposed readiness, Binder proxy counts, and 16-slot activity.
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
    private val clock: () -> Long = System::currentTimeMillis,
) : EngineDiagnosticsProvider,
    BootstrapTelemetrySink {
    @Inject
    constructor(
        slotPool: ProcessSlotPool,
        nativeIoClient: NativeIoEngineClient,
        xposedRuntimeEngine: XposedRuntimeEngine,
        pageAlignmentProbe: PageAlignmentProbe,
    ) : this(
        slotPool = slotPool,
        nativeIoClient = nativeIoClient,
        xposedRuntimeEngine = xposedRuntimeEngine,
        pageAlignmentProbe = pageAlignmentProbe,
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

    init {
        slotPool.addSlotChangeListener { refresh() }
    }

    override val health: StateFlow<EngineHealthSnapshot> = healthState.asStateFlow()

    fun refresh(): EngineHealthSnapshot {
        val snapshot = computeSnapshot()
        healthState.value = snapshot
        return snapshot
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

    private fun buildDiagnosticReportDto(): SandboxDiagnosticReportDto {
        val pageInfo = pageAlignmentProbe.inspect()
        val ioStatus = resolveNativeIoStatus()
        val binder = lastBinderHealth
        val activeSlots = slotPool.observeSlots().value.filter { it.isActive }.map { it.toDto() }
        val loadedModules = xposedRuntimeEngine?.loadedModulePackages()?.sorted()
            ?: lastXposedReport?.loadedModulePackages.orEmpty().sorted()

        val resolvedBackend = ioStatus.backendName.ifBlank { DEFAULT_NATIVE_IO_BACKEND }
        val xposedLazySkipped = lastXposedReport?.lazySkipped == true

        return SandboxDiagnosticReportDto(
            schemaVersion = SCHEMA_VERSION,
            generatedAtMs = clock(),
            isHiddenApiExempted = hiddenApiExempted,
            nativeIoBackend = resolvedBackend,
            xposedLazySkipped = xposedLazySkipped,
            pageAlignment = pageInfo.toDto(),
            nativeIo = ioStatus.copy(backendName = resolvedBackend).toDto(),
            xposed = XposedDiagnosticDto(
                isReady = lastXposedReady || (xposedRuntimeEngine?.isInitialized() == true),
                loadedModules = loadedModules,
                failureCount = lastXposedReport?.failures?.size ?: 0,
                lazySkipped = xposedLazySkipped,
            ),
            binder = binder.toDto(),
            slotCapacity = StubComponentNames.SLOT_COUNT,
            activeSlotCount = activeSlots.size,
            activeSlots = activeSlots,
        )
    }

    private fun PageAlignmentProbeResult.toDto(): PageAlignmentDiagnosticDto = PageAlignmentDiagnosticDto(
        systemPageSizeBytes = systemPageSizeBytes,
        is16KbAligned = is16KbAligned,
        checkedLibraryCount = checkedLibraryCount,
        unalignedLibraries = unalignedLibraries,
    )

    private fun NativeIoStatus.toDto(): NativeIoDiagnosticDto = NativeIoDiagnosticDto(
        libraryLoaded = libraryLoaded,
        initialized = initialized,
        interceptionEnabled = interceptionEnabled,
        backendName = backendName,
        activeHookCount = activeHookCount,
        ruleCount = ruleCount,
    )

    private fun BinderHealthSnapshot?.toDto(): BinderDiagnosticDto = BinderDiagnosticDto(
        totalCount = this?.totalCount ?: 0,
        installedCount = this?.installedCount ?: 0,
        degradedCount = this?.degradedCount ?: 0,
        failedCount = this?.failedCount ?: 0,
        totalInvocations = this?.totalInvocations ?: 0L,
        totalErrors = this?.totalErrors ?: 0L,
    )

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
        )
    }

    private fun resolveNativeIoStatus(): NativeIoStatus = lastNativeIoStatus ?: nativeIoClient.status()

    private fun ProcessSlotSnapshot.toDto(): SlotDiagnosticDto = SlotDiagnosticDto(
        slotIndex = slotIndex,
        processSuffix = processSuffix,
        state = state.name,
        packageName = packageName,
        userId = userId,
        pid = pid,
    )

    companion object {
        const val SCHEMA_VERSION = 1
        const val DEFAULT_NATIVE_IO_BACKEND = "LSPLT"
        const val CODE_EXPORT_JSON_FAILED = "APP_UNEXP_DIAG_EXPORT"
        private val DIAGNOSTIC_JSON = Json {
            prettyPrint = true
            encodeDefaults = true
        }
    }
}
