package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.nativeio.NativeIoBridge
import com.modlab.sandbox.engine.nativeio.SeccompSyscallStats
import com.modlab.sandbox.engine.sandbox.ipc.GuestControlChannel
import com.modlab.sandbox.engine.sandbox.ipc.GuestTelemetryPayload
import com.modlab.sandbox.engine.sandbox.ipc.ModuleLoadFailureDto

/** Builds and dispatches guest bootstrap telemetry (including optional seccomp raw syscall counters). */
internal object GuestBootstrapTelemetryReporter {
    private const val TAG = "GuestSlotRuntime"
    private const val MAX_SECCOMP_EVENT_LOG_LEN = 512

    fun reportTelemetrySafe(report: GuestBootstrapReport, controlChannel: GuestControlChannel, logger: ModLabLogger) {
        val binderHealth = report.binderReport.healthSnapshot
        val seccompStats = captureSeccompStatsIfActive(report, logger)
        val payload = GuestTelemetryPayload(
            slotIndex = report.slotIndex,
            packageName = report.packageName,
            hiddenApiExempted = GuestBootstrapStep.HIDDEN_API_EXEMPTION in report.completedSteps,
            nativeIoReady = report.nativeIoStatus.initialized && report.nativeIoStatus.interceptionEnabled,
            nativeIoBackend = report.nativeIoStatus.backendName,
            activeHookCount = report.nativeIoStatus.activeHookCount,
            ruleCount = report.nativeIoStatus.ruleCount,
            activeBinderProxyCount = binderHealth.installedCount + binderHealth.degradedCount,
            xposedReady = GuestBootstrapStep.XPOSED_RUNTIME in report.completedSteps &&
                !report.xposedReport.lazySkipped,
            loadedModulePackages = report.xposedReport.loadedModulePackages,
            moduleLoadFailures = report.xposedReport.failures.map { err ->
                ModuleLoadFailureDto(
                    modulePackage = err.modulePackage,
                    code = err.code,
                    message = err.message,
                )
            },
            xposedLazySkipped = report.xposedReport.lazySkipped,
            seccompInstalled = seccompStats?.installed ?: report.nativeIoStatus.seccompInstalled,
            seccompTrapCount = seccompStats?.trapCount ?: report.nativeIoStatus.seccompTrapCount,
            seccompRedirectCount = seccompStats?.redirectCount ?: report.nativeIoStatus.seccompRedirectCount,
            seccompProcVirtualizedCount = seccompStats?.procVirtualizedCount
                ?: report.nativeIoStatus.seccompProcVirtualizedCount,
        )
        val result = controlChannel.reportTelemetry(payload)
        if (result is AppResult.Failure) {
            logger.w(TAG, "Failed to report guest bootstrap telemetry", mapOf("code" to result.error.code))
        }
    }

    private fun captureSeccompStatsIfActive(report: GuestBootstrapReport, logger: ModLabLogger): SeccompSyscallStats? {
        if (!report.nativeIoStatus.seccompInstalled) return null
        val live = NativeIoBridge.seccompStats()
        val events = NativeIoBridge.dumpSeccompEvents()
        logger.i(
            TAG,
            "Seccomp raw syscall stats after guest bootstrap",
            mapOf(
                "packageName" to report.packageName,
                "traps" to live.trapCount.toString(),
                "redirects" to live.redirectCount.toString(),
                "procVirt" to live.procVirtualizedCount.toString(),
                "events" to events.take(MAX_SECCOMP_EVENT_LOG_LEN),
            ),
        )
        return live
    }
}
