package com.modlab.sandbox.feature.diagnostics

import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.engine.api.EngineHealthSnapshot

internal fun EngineHealthSnapshot.toDiagnosticsUiState(previous: DiagnosticsUiState? = null): DiagnosticsUiState {
    val guestIdle = isGuestIdle()
    val readySubsystems = countReadyCoreSubsystems()
    val overallStatus = resolveOverallStatus(guestIdle, readySubsystems)
    return DiagnosticsUiState(
        health = this,
        overallStatus = overallStatus,
        readySubsystemCount = readySubsystems,
        totalSubsystemCount = DiagnosticsUiState.CORE_SUBSYSTEM_COUNT,
        metrics = toDiagnosticMetrics(guestIdle),
        selectedTab = previous?.selectedTab ?: DiagnosticsTab.HEALTH,
        processSlots = previous?.processSlots.orEmpty(),
        stoppingSlotIndices = previous?.stoppingSlotIndices.orEmpty(),
        isStoppingAllSlots = previous?.isStoppingAllSlots ?: false,
        xposedLogs = previous?.xposedLogs.orEmpty(),
        filteredXposedLogs = previous?.filteredXposedLogs.orEmpty(),
        availableLogModules = previous?.availableLogModules.orEmpty(),
        selectedModuleFilter = previous?.selectedModuleFilter,
        minLogLevel = previous?.minLogLevel ?: XposedLogLevel.VERBOSE,
        logSearchQuery = previous?.logSearchQuery.orEmpty(),
        expandedLogIds = previous?.expandedLogIds.orEmpty(),
        exportedJson = previous?.exportedJson,
        isExporting = previous?.isExporting ?: false,
        isJsonPreviewExpanded = previous?.isJsonPreviewExpanded ?: true,
        bannerError = previous?.bannerError,
        snackbarMessage = previous?.snackbarMessage,
    )
}

internal fun EngineHealthSnapshot.isGuestIdle(): Boolean {
    val hasActiveSubsystems = isHiddenApiExempted ||
        isNativeIoReady ||
        isXposedReady ||
        xposedLazySkipped
    return activeSlotCount == 0 && activeBinderProxyCount == 0 && !hasActiveSubsystems
}

internal fun EngineHealthSnapshot.countReadyCoreSubsystems(): Int = listOf(
    isHiddenApiExempted,
    isNativeIoReady,
    isXposedReady || xposedLazySkipped,
    isPageSize16KbAligned,
).count { it }

internal fun EngineHealthSnapshot.toDiagnosticMetrics(guestIdle: Boolean = isGuestIdle()): List<DiagnosticMetricItem> {
    val backendLabel = nativeIoBackend.ifBlank { DEFAULT_NATIVE_IO_BACKEND }
    return listOf(
        guestBooleanMetric(
            id = DiagnosticMetricId.HIDDEN_API,
            title = "系统接口兼容性",
            supportingText = "允许沙盒应用调用受限系统接口（HiddenApiBypass）",
            isReady = isHiddenApiExempted,
            readyLabel = "已豁免",
            failedLabel = "未豁免",
            guestIdle = guestIdle,
        ),
        guestBooleanMetric(
            id = DiagnosticMetricId.NATIVE_IO,
            title = if (seccompRawSyscallActive) {
                "文件隔离引擎 ($backendLabel + Seccomp)"
            } else {
                "文件隔离引擎 ($backendLabel)"
            },
            supportingText = if (seccompRawSyscallActive) {
                "路径重定向 + 底层系统调用拦截（$backendLabel · 捕获 $seccompTrapCount · " +
                    "重定向 $seccompRedirectCount · /proc 虚拟化 $seccompProcVirtualizedCount）"
            } else {
                "负责沙盒应用数据目录隔离与路径重定向（$backendLabel）"
            },
            isReady = isNativeIoReady,
            readyLabel = "已就绪",
            failedLabel = "未就绪",
            guestIdle = guestIdle,
        ),
        xposedMetric(guestIdle),
        DiagnosticMetricItem(
            id = DiagnosticMetricId.PAGE_SIZE_16KB,
            title = "16KB 内存页兼容",
            valueLabel = if (isPageSize16KbAligned) "已对齐" else "未对齐",
            supportingText = "已校验 APK 内 64 位原生库 16KB 页对齐（详见诊断 JSON）",
            status = if (isPageSize16KbAligned) DiagnosticStatus.HEALTHY else DiagnosticStatus.DEGRADED,
        ),
        binderProxyMetric(guestIdle),
        processSlotsMetric(),
    )
}

private fun EngineHealthSnapshot.xposedMetric(guestIdle: Boolean): DiagnosticMetricItem = when {
    guestIdle -> DiagnosticMetricItem(
        id = DiagnosticMetricId.XPOSED,
        title = "Xposed 模块引擎",
        valueLabel = LABEL_STANDBY,
        supportingText = "支持 libxposed API 101–102 及旧版 API 82–93 模块运行（LSPlant）",
        status = DiagnosticStatus.STANDBY,
    )

    xposedLazySkipped -> DiagnosticMetricItem(
        id = DiagnosticMetricId.XPOSED,
        title = "Xposed 模块引擎",
        valueLabel = LABEL_XPOSED_LAZY_SKIPPED,
        supportingText = "当前应用未启用模块，已按需跳过以保持零痕迹与更快启动",
        status = DiagnosticStatus.HEALTHY,
    )

    else -> guestBooleanMetric(
        id = DiagnosticMetricId.XPOSED,
        title = "Xposed 模块引擎",
        supportingText = "支持 libxposed API 101–102 及旧版 API 82–93 模块运行（LSPlant）",
        isReady = isXposedReady,
        readyLabel = "已就绪",
        failedLabel = "未就绪",
        guestIdle = false,
    )
}

private fun EngineHealthSnapshot.resolveOverallStatus(guestIdle: Boolean, readySubsystems: Int): DiagnosticStatus =
    when {
        !isPageSize16KbAligned -> DiagnosticStatus.DEGRADED
        guestIdle -> DiagnosticStatus.STANDBY
        readySubsystems == DiagnosticsUiState.CORE_SUBSYSTEM_COUNT -> DiagnosticStatus.HEALTHY
        else -> DiagnosticStatus.DEGRADED
    }

private fun guestBooleanMetric(
    id: DiagnosticMetricId,
    title: String,
    supportingText: String,
    isReady: Boolean,
    readyLabel: String,
    failedLabel: String,
    guestIdle: Boolean,
): DiagnosticMetricItem = DiagnosticMetricItem(
    id = id,
    title = title,
    valueLabel = when {
        guestIdle -> LABEL_STANDBY
        isReady -> readyLabel
        else -> failedLabel
    },
    supportingText = supportingText,
    status = when {
        guestIdle -> DiagnosticStatus.STANDBY
        isReady -> DiagnosticStatus.HEALTHY
        else -> DiagnosticStatus.DEGRADED
    },
)

private fun EngineHealthSnapshot.binderProxyMetric(guestIdle: Boolean): DiagnosticMetricItem = DiagnosticMetricItem(
    id = DiagnosticMetricId.BINDER_PROXIES,
    title = "系统服务桥接",
    valueLabel = if (guestIdle) LABEL_BINDER_STANDBY else "$activeBinderProxyCount 个",
    supportingText = "沙盒应用与系统服务之间的通信代理计数（Binder）",
    status = when {
        guestIdle -> DiagnosticStatus.STANDBY
        activeBinderProxyCount > 0 -> DiagnosticStatus.HEALTHY
        else -> DiagnosticStatus.DEGRADED
    },
)

private fun EngineHealthSnapshot.processSlotsMetric(): DiagnosticMetricItem = DiagnosticMetricItem(
    id = DiagnosticMetricId.PROCESS_SLOTS,
    title = "运行进程",
    valueLabel = "$activeSlotCount / ${DiagnosticsUiState.MAX_PROCESS_SLOTS}",
    supportingText = "当前正在运行的沙盒应用进程数量（槽位 P0–P15）",
    status = when {
        activeSlotCount <= 0 -> DiagnosticStatus.STANDBY
        activeSlotCount < DiagnosticsUiState.MAX_PROCESS_SLOTS -> DiagnosticStatus.HEALTHY
        else -> DiagnosticStatus.DEGRADED
    },
)

private const val DEFAULT_NATIVE_IO_BACKEND = "LSPLT"
private const val LABEL_STANDBY = "待启动"
private const val LABEL_BINDER_STANDBY = "0 个 (待机)"
private const val LABEL_XPOSED_LAZY_SKIPPED = "按需跳过 (零痕迹)"
