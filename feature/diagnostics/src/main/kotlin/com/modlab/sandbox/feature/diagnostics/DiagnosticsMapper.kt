package com.modlab.sandbox.feature.diagnostics

import com.modlab.sandbox.engine.api.EngineHealthSnapshot

internal fun EngineHealthSnapshot.toDiagnosticsUiState(previous: DiagnosticsUiState? = null): DiagnosticsUiState {
    val metrics = toDiagnosticMetrics()
    val readySubsystems = countReadyCoreSubsystems()
    return DiagnosticsUiState(
        health = this,
        isOverallHealthy = readySubsystems == DiagnosticsUiState.CORE_SUBSYSTEM_COUNT,
        readySubsystemCount = readySubsystems,
        totalSubsystemCount = DiagnosticsUiState.CORE_SUBSYSTEM_COUNT,
        metrics = metrics,
        exportedJson = previous?.exportedJson,
        isExporting = previous?.isExporting ?: false,
        isJsonPreviewExpanded = previous?.isJsonPreviewExpanded ?: true,
        bannerError = previous?.bannerError,
        snackbarMessage = previous?.snackbarMessage,
    )
}

internal fun EngineHealthSnapshot.countReadyCoreSubsystems(): Int = listOf(
    isHiddenApiExempted,
    isNativeIoReady,
    isXposedReady,
    isPageSize16KbAligned,
).count { it }

internal fun EngineHealthSnapshot.toDiagnosticMetrics(): List<DiagnosticMetricItem> = listOf(
    DiagnosticMetricItem(
        id = DiagnosticMetricId.HIDDEN_API,
        title = "HiddenApi 豁免",
        valueLabel = if (isHiddenApiExempted) "已豁免" else "未豁免",
        supportingText = "AndroidHiddenApiBypass 6.2 隐藏接口访问权限",
        isHealthy = isHiddenApiExempted,
    ),
    DiagnosticMetricItem(
        id = DiagnosticMetricId.NATIVE_IO,
        title = "ByteHook / Native IO",
        valueLabel = if (isNativeIoReady) "已就绪" else "未就绪",
        supportingText = "PltHookBackend 路径重定向与文件隔离引擎",
        isHealthy = isNativeIoReady,
    ),
    DiagnosticMetricItem(
        id = DiagnosticMetricId.XPOSED,
        title = "LSPlant / Xposed 运行时",
        valueLabel = if (isXposedReady) "已就绪" else "未就绪",
        supportingText = "LSPlant + libxposed API 102 拦截器链框架",
        isHealthy = isXposedReady,
    ),
    DiagnosticMetricItem(
        id = DiagnosticMetricId.PAGE_SIZE_16KB,
        title = "APK 16KB 对齐状态",
        valueLabel = if (isPageSize16KbAligned) "已对齐" else "未对齐",
        supportingText = "校验 APK 内 arm64-v8a ELF LOAD 段对齐（设备当前系统页大小 4KB / 16KB 见诊断 JSON）",
        isHealthy = isPageSize16KbAligned,
    ),
    DiagnosticMetricItem(
        id = DiagnosticMetricId.BINDER_PROXIES,
        title = "活跃 Binder Proxy 数量",
        valueLabel = "$activeBinderProxyCount 个",
        supportingText = "已挂载的系统服务透明代理实例计数",
        isHealthy = activeBinderProxyCount > 0,
    ),
    DiagnosticMetricItem(
        id = DiagnosticMetricId.PROCESS_SLOTS,
        title = "活跃进程槽数",
        valueLabel = "$activeSlotCount / ${DiagnosticsUiState.MAX_PROCESS_SLOTS}",
        supportingText = "P0–P15 沙盒客体进程槽位实时占用状态",
        isHealthy = activeSlotCount < DiagnosticsUiState.MAX_PROCESS_SLOTS,
    ),
)
