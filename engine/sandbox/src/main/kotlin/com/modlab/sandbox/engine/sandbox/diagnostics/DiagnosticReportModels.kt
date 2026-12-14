package com.modlab.sandbox.engine.sandbox.diagnostics

import com.modlab.sandbox.core.model.ModLabVersion
import com.modlab.sandbox.core.model.XposedLogEntry
import com.modlab.sandbox.engine.binder.BinderHealthSnapshot
import com.modlab.sandbox.engine.nativeio.NativeIoStatus
import com.modlab.sandbox.engine.sandbox.process.ProcessSlotSnapshot
import kotlinx.serialization.Serializable

@Serializable
data class NativeIoDiagnosticDto(
    val libraryLoaded: Boolean,
    val initialized: Boolean,
    val interceptionEnabled: Boolean,
    val backendName: String,
    val activeHookCount: Int,
    val ruleCount: Int,
    val seccompInstalled: Boolean = false,
    val seccompTrapCount: Long = 0L,
    val seccompRedirectCount: Long = 0L,
    val seccompProcVirtualizedCount: Long = 0L,
)

@Serializable
data class XposedDiagnosticDto(
    val isReady: Boolean,
    val loadedModules: List<String>,
    val failureCount: Int,
    val failures: List<String> = emptyList(),
    val lazySkipped: Boolean = false,
)

@Serializable
data class XposedLogDiagnosticDto(
    val id: Long,
    val timestampMs: Long,
    val level: String,
    val modulePackage: String,
    val targetPackage: String,
    val userId: Int,
    val slotIndex: Int,
    val tag: String,
    val message: String,
    val stackTrace: String? = null,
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
    val processName: String? = null,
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
    val frameworkName: String = ModLabVersion.FRAMEWORK_NAME,
    val frameworkVersion: String = ModLabVersion.VERSION_NAME,
    val frameworkVersionCode: Long = ModLabVersion.VERSION_CODE,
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
    val xposedLogCount: Int = 0,
    val recentXposedLogs: List<XposedLogDiagnosticDto> = emptyList(),
)

internal fun XposedLogEntry.toDiagnosticDto(): XposedLogDiagnosticDto = XposedLogDiagnosticDto(
    id = id,
    timestampMs = timestampMs,
    level = level.name,
    modulePackage = modulePackage,
    targetPackage = targetPackage,
    userId = userId,
    slotIndex = slotIndex,
    tag = tag,
    message = message,
    stackTrace = stackTrace,
)

internal fun PageAlignmentProbeResult.toDiagnosticDto(): PageAlignmentDiagnosticDto = PageAlignmentDiagnosticDto(
    systemPageSizeBytes = systemPageSizeBytes,
    is16KbAligned = is16KbAligned,
    checkedLibraryCount = checkedLibraryCount,
    unalignedLibraries = unalignedLibraries,
)

internal fun NativeIoStatus.toDiagnosticDto(): NativeIoDiagnosticDto = NativeIoDiagnosticDto(
    libraryLoaded = libraryLoaded,
    initialized = initialized,
    interceptionEnabled = interceptionEnabled,
    backendName = backendName,
    activeHookCount = activeHookCount,
    ruleCount = ruleCount,
    seccompInstalled = seccompInstalled,
    seccompTrapCount = seccompTrapCount,
    seccompRedirectCount = seccompRedirectCount,
    seccompProcVirtualizedCount = seccompProcVirtualizedCount,
)

internal fun BinderHealthSnapshot?.toDiagnosticDto(): BinderDiagnosticDto = BinderDiagnosticDto(
    totalCount = this?.totalCount ?: 0,
    installedCount = this?.installedCount ?: 0,
    degradedCount = this?.degradedCount ?: 0,
    failedCount = this?.failedCount ?: 0,
    totalInvocations = this?.totalInvocations ?: 0L,
    totalErrors = this?.totalErrors ?: 0L,
)

internal fun ProcessSlotSnapshot.toDiagnosticDto(): SlotDiagnosticDto = SlotDiagnosticDto(
    slotIndex = slotIndex,
    processSuffix = processSuffix,
    state = state.name,
    packageName = packageName,
    processName = processName,
    userId = userId,
    pid = pid,
)
