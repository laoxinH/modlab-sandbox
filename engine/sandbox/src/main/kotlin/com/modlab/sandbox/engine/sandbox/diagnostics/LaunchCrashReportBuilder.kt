package com.modlab.sandbox.engine.sandbox.diagnostics

import com.modlab.sandbox.core.model.ModLabVersion
import com.modlab.sandbox.core.model.XposedLogEntry

data class LaunchCrashReportInput(
    val generatedAtMs: Long,
    val targetPackageName: String?,
    val targetUserId: Int?,
    val targetAppLabel: String?,
    val targetVersionName: String?,
    val targetVersionCode: Long?,
    val reportDto: SandboxDiagnosticReportDto,
    val runtimeSnapshot: RuntimeLogSnapshot,
    val storedCrashes: List<StoredCrashRecord>,
    val storedNativeCrashes: List<StoredCrashRecord> = emptyList(),
    val launchEvents: List<String>,
    val xposedLogs: List<XposedLogEntry>,
)

/**
 * Pure JVM formatter that combines device info, engine health, captured guest crash dumps,
 * system historical exit reasons (Native/ANR), bootstrap timeline, and self-UID logcat into
 * a single human-readable `.txt` troubleshooting report with sensitive token redaction.
 */
object LaunchCrashReportBuilder {
    private const val MAX_HIGHLIGHT_LINES = 160
    private const val MAX_LOGCAT_TAIL_LINES = 600
    private const val MAX_XPOSED_TAIL_LINES = 60
    private const val MAX_REPORT_CHARS = 320_000

    private val CRITICAL_LOG_TOKENS = listOf(
        "FATAL EXCEPTION",
        "AndroidRuntime",
        "UnsatisfiedLinkError",
        "SecurityException",
        "ClassNotFoundException",
        "NoClassDefFoundError",
        "SIGSEGV",
        "SIGBUS",
        "SIGSYS",
        "SIGABRT",
        "SIGILL",
        "SIGFPE",
        "SIGTRAP",
        "Fatal signal",
        "GUEST_ABNORMAL_EXIT",
        "moduleFailures=",
        "XposedFailure:",
        "ModLabNativeCrash",
        "GuestBootstrapper",
        "GuestLaunchSplash",
        "GuestEnvBuilder",
        "ModLabNativeIo",
        "ModLabXposed",
        "nativeloader",
        "dlopen failed",
        " E/",
        " F/",
    )

    private val REDACT_PATTERNS = listOf(
        Regex("""(?i)(authorization\s*[:=]\s*bearer\s+)[^\s,;"']+"""),
        Regex("""(?i)(cookie\s*[:=]\s*)[^\r\n]+"""),
        Regex("""(?i)((?:access_token|refresh_token|id_token|session_token|password)\s*[:=]\s*)[^\s,&;"']+"""),
    )

    fun build(input: LaunchCrashReportInput): String {
        val raw = buildString {
            appendHeaderSection(input)
            appendEngineSummarySection(input.reportDto)
            appendStoredCrashesSection(input.storedCrashes)
            appendStoredNativeCrashesSection(input.storedNativeCrashes)
            appendCrashBufferSection(input.runtimeSnapshot.crashLogcatLines)
            appendProcessExitSection(input.runtimeSnapshot.processExits, input.launchEvents)
            appendLaunchTimelineSection(input.launchEvents)
            appendCriticalLogHighlights(input.runtimeSnapshot.logcatLines, input.targetPackageName)
            appendXposedLogsSection(input.xposedLogs, input.targetPackageName)
            appendRawLogcatTail(input.runtimeSnapshot.logcatLines)
        }
        val redacted = redactSensitiveValues(raw)
        return if (redacted.length > MAX_REPORT_CHARS) {
            buildString {
                append(redacted.take(MAX_REPORT_CHARS))
                appendLine()
                appendLine()
                appendLine("... [Report truncated at $MAX_REPORT_CHARS chars] ...")
            }
        } else {
            redacted
        }
    }

    internal fun redactSensitiveValues(text: String): String =
        REDACT_PATTERNS.fold(text) { acc, regex -> regex.replace(acc, "$1<REDACTED>") }

    private fun StringBuilder.appendHeaderSection(input: LaunchCrashReportInput) {
        val d = input.runtimeSnapshot.device
        appendLine("============================================================")
        appendLine("ModLab Sandbox Launch & Crash Diagnostic Report")
        appendLine("============================================================")
        appendLine("Generated(UTC): ${GuestCrashAndLaunchLogRecorder.formatUtcTimestamp(input.generatedAtMs)}")
        appendLine("ModLab Version: ${ModLabVersion.VERSION_NAME} (${ModLabVersion.VERSION_CODE})")
        appendLine("Device: ${d.manufacturer} ${d.brand} ${d.model} (${d.device})")
        appendLine("Android: ${d.androidRelease} (API ${d.sdkInt}) | ABIs: ${d.supportedAbis}")
        appendLine("Fingerprint: ${d.fingerprint}")
        appendLine(
            "PageSize: ${input.reportDto.pageAlignment.systemPageSizeBytes}B " +
                "(16KB aligned=${input.reportDto.pageAlignment.is16KbAligned})",
        )
        if (!input.targetPackageName.isNullOrBlank()) {
            val label = input.targetAppLabel?.takeIf { it.isNotBlank() } ?: input.targetPackageName
            val ver = input.targetVersionName?.let { "v$it (${input.targetVersionCode ?: 0})" } ?: "unknown"
            appendLine("Target App: $label | pkg=${input.targetPackageName} | userId=${input.targetUserId ?: 0} | $ver")
        } else {
            appendLine("Target App: ALL (global sandbox report)")
        }
        appendLine()
    }

    private fun StringBuilder.appendEngineSummarySection(dto: SandboxDiagnosticReportDto) {
        appendLine("--- 1. Engine & Sandbox Health Summary ---")
        appendLine("HiddenApiExempted: ${dto.isHiddenApiExempted}")
        appendLine(
            "NativeIO: loaded=${dto.nativeIo.libraryLoaded}, init=${dto.nativeIo.initialized}, " +
                "backend=${dto.nativeIo.backendName}, hooks=${dto.nativeIo.activeHookCount}, " +
                "rules=${dto.nativeIo.ruleCount}, seccomp=${dto.nativeIo.seccompInstalled} " +
                "(traps=${dto.nativeIo.seccompTrapCount}, redirects=${dto.nativeIo.seccompRedirectCount})",
        )
        appendLine(
            "BinderProxies: installed=${dto.binder.installedCount}/${dto.binder.totalCount}, " +
                "degraded=${dto.binder.degradedCount}, failed=${dto.binder.failedCount}, " +
                "errors=${dto.binder.totalErrors}",
        )
        appendLine(
            "Xposed: ready=${dto.xposed.isReady}, lazySkipped=${dto.xposed.lazySkipped}, " +
                "loadedModules=${dto.xposed.loadedModules.joinToString(",").ifEmpty { "(none)" }}",
        )
        if (dto.xposed.failures.isNotEmpty()) {
            dto.xposed.failures.forEach { appendLine("  XposedFailure: $it") }
        }
        appendLine("ActiveSlots (${dto.activeSlotCount}/${dto.slotCapacity}):")
        if (dto.activeSlots.isEmpty()) {
            appendLine("  (none)")
        } else {
            dto.activeSlots.forEach { slot ->
                appendLine(
                    "  :p${slot.slotIndex} [${slot.state}] pkg=${slot.packageName} " +
                        "proc=${slot.processName} u=${slot.userId} pid=${slot.pid}",
                )
            }
        }
        appendLine()
    }

    private fun StringBuilder.appendStoredCrashesSection(crashes: List<StoredCrashRecord>) {
        appendLine("--- 2. Captured Guest Java/Kotlin Crashes (${crashes.size}) ---")
        if (crashes.isEmpty()) {
            appendLine("(No uncaught Java/Kotlin crash dumps recorded in sandbox logs)")
            appendLine()
            return
        }
        crashes.forEachIndexed { idx, record ->
            appendLine("[Crash #${idx + 1}] file=${record.fileName}")
            appendLine(record.content.trimEnd())
            appendLine()
        }
    }

    private fun StringBuilder.appendStoredNativeCrashesSection(nativeCrashes: List<StoredCrashRecord>) {
        appendLine("--- 3. Captured Guest C++ Native Signal Crashes (${nativeCrashes.size}) ---")
        if (nativeCrashes.isEmpty()) {
            appendLine("(No fatal C++ native signal dumps recorded in sandbox logs)")
            appendLine()
            return
        }
        nativeCrashes.forEachIndexed { idx, record ->
            appendLine("[NativeCrash #${idx + 1}] file=${record.fileName}")
            appendLine(record.content.trimEnd())
            appendLine()
        }
    }

    private fun StringBuilder.appendCrashBufferSection(crashLogcatLines: List<String>) {
        appendLine(
            "--- 4. Android Crash Logcat Buffer (Full Lifecycle Java & Native) " +
                "(${crashLogcatLines.size} lines) ---",
        )
        if (crashLogcatLines.isEmpty()) {
            appendLine("(Android crash logcat buffer is empty for this UID)")
        } else {
            crashLogcatLines.forEach { appendLine(it) }
        }
        appendLine()
    }

    private fun StringBuilder.appendProcessExitSection(exits: List<ProcessExitSummary>, launchEvents: List<String>) {
        val abnormalExits = launchEvents.mapNotNull(GuestAbnormalExitFormatter::parseJournalLine)
        val totalCount = abnormalExits.size + exits.size
        appendLine("--- 5. System Process Exit Reasons (Native Crash / ANR / Signal) ($totalCount) ---")
        if (abnormalExits.isNotEmpty()) {
            appendLine("[沙盒进程异常退出记录 (${abnormalExits.size})]")
            abnormalExits.asReversed().forEach { entry ->
                appendLine(GuestAbnormalExitFormatter.formatReadableEntry(entry))
            }
            if (exits.isNotEmpty()) appendLine()
        }
        if (exits.isEmpty()) {
            if (abnormalExits.isEmpty()) {
                appendLine("(No historical process exit records returned by ActivityManager)")
            }
            appendLine()
            return
        }
        if (abnormalExits.isNotEmpty()) {
            appendLine("[系统历史进程退出记录 (${exits.size})]")
        }
        exits.forEach { exit ->
            val ts = GuestCrashAndLaunchLogRecorder.formatUtcTimestamp(exit.timestampMs)
            val statusDisplay = GuestAbnormalExitFormatter.formatSignalStatus(exit.reasonCode, exit.statusCode)
            val reasonCode = AndroidRuntimeLogCollector.reasonCodeName(exit.reasonCode)
            val cnCause = GuestAbnormalExitFormatter.classifyChineseCause(
                exitReason = reasonCode,
                statusField = statusDisplay,
                silentExit = false,
            )
            appendLine(
                "$ts | 【$cnCause】 ${exit.processName} (pid=${exit.pid}) | ${exit.reasonLabel} " +
                    "| status=$statusDisplay | ${exit.description}",
            )
            val snippet = exit.traceSnippet?.takeIf { it.isNotBlank() }
            if (snippet != null) {
                appendLine("  --- Exit Trace Snippet ---")
                snippet.lineSequence().take(40).forEach { appendLine("  $it") }
            }
        }
        appendLine()
    }

    private fun StringBuilder.appendLaunchTimelineSection(events: List<String>) {
        appendLine("--- 6. Sandbox Launch & Lifecycle Timeline (${events.size} entries) ---")
        if (events.isEmpty()) {
            appendLine("(No persisted launch timeline events yet)")
        } else {
            events.forEach { appendLine(it) }
        }
        appendLine()
    }

    private fun StringBuilder.appendCriticalLogHighlights(logcatLines: List<String>, targetPkg: String?) {
        val highlights = logcatLines.filter { line ->
            val matchesTarget = !targetPkg.isNullOrBlank() && line.contains(targetPkg)
            val matchesCritical = CRITICAL_LOG_TOKENS.any { token -> line.contains(token) }
            matchesTarget || matchesCritical
        }.takeLast(MAX_HIGHLIGHT_LINES)
        appendLine("--- 7. Key Crash & Error Excerpts (${highlights.size} lines) ---")
        if (highlights.isEmpty()) {
            appendLine("(No critical error lines matched in current self-UID logcat buffer)")
        } else {
            highlights.forEach { appendLine(it) }
        }
        appendLine()
    }

    private fun StringBuilder.appendXposedLogsSection(logs: List<XposedLogEntry>, targetPkg: String?) {
        val relevant = if (targetPkg.isNullOrBlank()) {
            logs
        } else {
            logs.filter { it.targetPackage == targetPkg || it.modulePackage == targetPkg }
        }.takeLast(MAX_XPOSED_TAIL_LINES)
        appendLine("--- 8. Recent Xposed Module Logs (${relevant.size} entries) ---")
        if (relevant.isEmpty()) {
            appendLine("(No Xposed module logs)")
        } else {
            relevant.forEach { entry ->
                val ts = GuestCrashAndLaunchLogRecorder.formatUtcTimestamp(entry.timestampMs)
                appendLine(
                    "$ts [${entry.level.name}] [${entry.modulePackage}->${entry.targetPackage}] " +
                        "${entry.tag}: ${entry.message}",
                )
                entry.stackTrace?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
            }
        }
        appendLine()
    }

    private fun StringBuilder.appendRawLogcatTail(logcatLines: List<String>) {
        val tail = logcatLines.takeLast(MAX_LOGCAT_TAIL_LINES)
        appendLine("--- 9. Self-UID Main Logcat Tail (${tail.size}/${logcatLines.size} lines) ---")
        if (tail.isEmpty()) {
            appendLine("(Self-UID logcat unavailable)")
        } else {
            tail.forEach { appendLine(it) }
        }
    }
}
