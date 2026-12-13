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
            title = "HiddenApi 豁免",
            supportingText = "AndroidHiddenApiBypass 6.2 隐藏接口访问权限",
            isReady = isHiddenApiExempted,
            readyLabel = "已豁免",
            failedLabel = "未豁免",
            guestIdle = guestIdle,
        ),
        guestBooleanMetric(
            id = DiagnosticMetricId.NATIVE_IO,
            title = if (seccompRawSyscallActive) {
                "Native IO ($backendLabel + Seccomp)"
            } else {
                "Native IO ($backendLabel)"
            },
            supportingText = if (seccompRawSyscallActive) {
                "PltHookBackend ($backendLabel) + 裸 svc #0 拦截（捕获 $seccompTrapCount · " +
                    "重定向 $seccompRedirectCount · /proc 虚拟化 $seccompProcVirtualizedCount）"
            } else {
                "PltHookBackend ($backendLabel) 路径重定向与文件隔离引擎"
            },
            isReady = isNativeIoReady,
            readyLabel = "已就绪",
            failedLabel = "未就绪",
            guestIdle = guestIdle,
        ),
        xposedMetric(guestIdle),
        DiagnosticMetricItem(
            id = DiagnosticMetricId.PAGE_SIZE_16KB,
            title = "APK 16KB 对齐状态",
            valueLabel = if (isPageSize16KbAligned) "已对齐" else "未对齐",
            supportingText = "校验 APK 内 arm64-v8a ELF LOAD 段对齐（设备当前系统页大小 4KB / 16KB 见诊断 JSON）",
            status = if (isPageSize16KbAligned) DiagnosticStatus.HEALTHY else DiagnosticStatus.DEGRADED,
        ),
        binderProxyMetric(guestIdle),
        processSlotsMetric(),
    )
}

private fun EngineHealthSnapshot.xposedMetric(guestIdle: Boolean): DiagnosticMetricItem = when {
    guestIdle -> DiagnosticMetricItem(
        id = DiagnosticMetricId.XPOSED,
        title = "LSPlant / Xposed 运行时",
        valueLabel = LABEL_STANDBY,
        supportingText = "LSPlant + libxposed API 102 拦截器链框架",
        status = DiagnosticStatus.STANDBY,
    )

    xposedLazySkipped -> DiagnosticMetricItem(
        id = DiagnosticMetricId.XPOSED,
        title = "LSPlant / Xposed 运行时",
        valueLabel = LABEL_XPOSED_LAZY_SKIPPED,
        supportingText = "未命中目标模块，已按需跳过加载 LSPlant / ShadowHook 原生库",
        status = DiagnosticStatus.HEALTHY,
    )

    else -> guestBooleanMetric(
        id = DiagnosticMetricId.XPOSED,
        title = "LSPlant / Xposed 运行时",
        supportingText = "LSPlant + libxposed API 102 拦截器链框架",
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
    title = "活跃 Binder Proxy 数量",
    valueLabel = if (guestIdle) LABEL_BINDER_STANDBY else "$activeBinderProxyCount 个",
    supportingText = "已挂载的系统服务透明代理实例计数",
    status = when {
        guestIdle -> DiagnosticStatus.STANDBY
        activeBinderProxyCount > 0 -> DiagnosticStatus.HEALTHY
        else -> DiagnosticStatus.DEGRADED
    },
)

private fun EngineHealthSnapshot.processSlotsMetric(): DiagnosticMetricItem = DiagnosticMetricItem(
    id = DiagnosticMetricId.PROCESS_SLOTS,
    title = "活跃进程槽数",
    valueLabel = "$activeSlotCount / ${DiagnosticsUiState.MAX_PROCESS_SLOTS}",
    supportingText = "P0–P15 沙盒客体进程槽位实时占用状态",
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
