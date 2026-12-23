package com.modlab.sandbox.engine.sandbox.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.IBinder
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.engine.sandbox.ipc.SlotDeathMonitor
import com.modlab.sandbox.engine.sandbox.process.SandboxCoreCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Immutable context captured when [com.modlab.sandbox.engine.sandbox.ipc.SlotDeathMonitor] starts
 * watching a guest process token so death callbacks never lose package identity or emit empty logs.
 */
data class WatchedSlotContext(
    val slotIndex: Int,
    val packageName: String,
    val userId: Int,
    val processName: String,
    val reportedPid: Int,
)

/**
 * Host-side lookup abstraction for Android 15+ [ActivityManager.getHistoricalProcessExitReasons].
 */
fun interface ProcessExitReasonLookup {
    fun findExitByPid(pid: Int): ProcessExitSummary?
}

/**
 * Production lookup backed by [ActivityManager.getHistoricalProcessExitReasons] scoped to ModLab's
 * own UID (no root required).
 */
class AndroidProcessExitReasonLookup(private val context: Context) : ProcessExitReasonLookup {
    override fun findExitByPid(pid: Int): ProcessExitSummary? {
        if (pid <= 0) return null
        return runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            val direct = am.getHistoricalProcessExitReasons(context.packageName, pid, MAX_PID_RESULTS)
                .firstOrNull { it.pid == pid }
            val matched = direct ?: am.getHistoricalProcessExitReasons(
                context.packageName,
                0,
                MAX_FALLBACK_RESULTS,
            ).firstOrNull { it.pid == pid }
            matched?.let { info ->
                ProcessExitSummary(
                    timestampMs = info.timestamp,
                    processName = info.processName.orEmpty(),
                    pid = info.pid,
                    reasonCode = info.reason,
                    reasonLabel = AndroidRuntimeLogCollector.reasonLabel(info.reason),
                    statusCode = info.status,
                    description = info.description.orEmpty(),
                )
            }
        }.getOrNull()
    }

    companion object {
        private const val MAX_PID_RESULTS = 4
        private const val MAX_FALLBACK_RESULTS = 16
    }
}

data class ParsedAbnormalExit(
    val timestampUtc: String,
    val slotLabel: String,
    val packageName: String,
    val processName: String,
    val pid: String,
    val exitReason: String,
    val status: String,
    val silentExit: Boolean,
    val description: String,
)

/**
 * Shared formatter/parser for `GUEST_ABNORMAL_EXIT` journal lines and human-readable Chinese causes.
 */
object GuestAbnormalExitFormatter {
    const val EVENT_GUEST_ABNORMAL_EXIT = "GUEST_ABNORMAL_EXIT"

    private const val MAX_POSIX_SIGNAL = 64
    private const val WAIT_SIGNAL_MASK = 0x7F

    private val SIGNAL_NAMES: Map<Int, String> = mapOf(
        4 to "SIGILL",
        5 to "SIGTRAP",
        6 to "SIGABRT",
        7 to "SIGBUS",
        8 to "SIGFPE",
        9 to "SIGKILL",
        11 to "SIGSEGV",
        15 to "SIGTERM",
        31 to "SIGSYS",
    )

    private val JOURNAL_LINE_REGEX = Regex(
        """^(\S+)\s+\[pid=(-?\d+)\s+(:p\d+)]\s+\[([^\s\]]+)\s+u\d+]\s+GUEST_ABNORMAL_EXIT\s*\|\s*(.+)$""",
    )
    private val SIGNAL_PAREN_REGEX = Regex("""\((SIG[A-Z0-9]+)\)""")

    fun formatSignalStatus(reasonCode: Int, statusCode: Int): String {
        val isSignalReason = reasonCode == ApplicationExitInfo.REASON_CRASH_NATIVE ||
            reasonCode == ApplicationExitInfo.REASON_SIGNALED
        if (!isSignalReason || statusCode <= 0) {
            return statusCode.toString()
        }
        val sigNum = when {
            statusCode in 1..MAX_POSIX_SIGNAL -> statusCode
            (statusCode and WAIT_SIGNAL_MASK) in 1..MAX_POSIX_SIGNAL -> statusCode and WAIT_SIGNAL_MASK
            else -> return statusCode.toString()
        }
        val sigName = SIGNAL_NAMES[sigNum]
        return if (sigName != null) "$sigNum($sigName)" else sigNum.toString()
    }

    private val STATIC_CHINESE_CAUSES: Map<String, String> = mapOf(
        "LOW_MEMORY" to "系统低内存回收 (LMK)",
        "FREEZER" to "后台冻结终止",
        "ANR" to "应用无响应 (ANR)",
        "EXCESSIVE_RESOURCE_USAGE" to "资源占用过高被系统终止",
        "USER_REQUESTED" to "用户主动停止",
        "USER_STOPPED" to "用户主动停止",
        "CRASH" to "Java/Kotlin 未捕获崩溃",
        "EXIT_SELF" to "进程自行退出",
        "INITIALIZATION_FAILURE" to "进程初始化失败",
        "PERMISSION_CHANGE" to "权限变更导致进程重启",
        "DEPENDENCY_DIED" to "依赖进程终止导致级联退出",
    )

    fun classifyChineseCause(exitReason: String, statusField: String, silentExit: Boolean): String {
        val normalized = exitReason.uppercase()
        STATIC_CHINESE_CAUSES[normalized]?.let { return it }
        if (normalized == "CRASH_NATIVE" || normalized == "SIGNALED") {
            val signalName = SIGNAL_PAREN_REGEX.find(statusField)?.groupValues?.get(1)
            return formatSignalCause(signalName, silentExit)
        }
        return if (silentExit) "异常静默退出" else "进程异常退出"
    }

    private fun formatSignalCause(signalName: String?, silentExit: Boolean): String = when {
        signalName != null && silentExit -> "静默信号终止 ($signalName)"
        signalName != null -> "原生信号崩溃 ($signalName)"
        silentExit -> "静默信号终止"
        else -> "原生信号崩溃"
    }

    fun parseJournalLine(line: String): ParsedAbnormalExit? {
        val match = JOURNAL_LINE_REGEX.matchEntire(line.trim()) ?: return null
        val timestamp = match.groupValues[1]
        val headerPid = match.groupValues[2]
        val slotLabel = match.groupValues[3]
        val pkg = match.groupValues[4]
        val detail = match.groupValues[5]

        val descMarker = " desc="
        val descIdx = detail.indexOf(descMarker)
        val kvPart = if (descIdx >= 0) detail.substring(0, descIdx) else detail
        val desc = if (descIdx >= 0) detail.substring(descIdx + descMarker.length).trim() else ""

        val fields = kvPart.split(' ')
            .mapNotNull { token ->
                val eq = token.indexOf('=')
                if (eq > 0) token.substring(0, eq) to token.substring(eq + 1) else null
            }
            .toMap()

        return ParsedAbnormalExit(
            timestampUtc = timestamp,
            slotLabel = slotLabel,
            packageName = pkg,
            processName = fields["proc"].orEmpty().ifBlank { pkg },
            pid = fields["pid"].orEmpty().ifBlank { headerPid },
            exitReason = fields["exit_reason"].orEmpty().ifBlank { "UNKNOWN" },
            status = fields["status"].orEmpty().ifBlank { "0" },
            silentExit = fields["silent_exit"].equals("true", ignoreCase = true),
            description = desc,
        )
    }

    fun formatReadableEntry(parsed: ParsedAbnormalExit): String {
        val causeLabel = classifyChineseCause(parsed.exitReason, parsed.status, parsed.silentExit)
        val silentTag = if (parsed.silentExit) "无崩溃堆栈（静默退出）" else "已伴随崩溃转储文件"
        return buildString {
            append("【").append(causeLabel).append("】")
            append(' ').append(parsed.timestampUtc)
            append(" | ").append(parsed.processName)
            append(" (pid=").append(parsed.pid).append(", ").append(parsed.slotLabel).append(')')
            append('\n')
            append("  原因: ").append(parsed.exitReason)
            append(" | 状态/信号: ").append(parsed.status)
            append(" | ").append(silentTag)
            if (parsed.description.isNotBlank() && parsed.description != "none") {
                append('\n').append("  系统说明: ").append(parsed.description)
            }
        }
    }
}

/**
 * Host-side recorder invoked when a watched guest slot's Binder token dies unexpectedly without
 * going through a clean exit or host-initiated stop.
 */
class GuestAbnormalExitRecorder(
    private val logsDir: File,
    private val exitReasonLookup: ProcessExitReasonLookup = ProcessExitReasonLookup { null },
    private val clock: () -> Long = System::currentTimeMillis,
    private val initialDelayMs: Long = DEFAULT_INITIAL_DELAY_MS,
    private val retryDelayMs: Long = DEFAULT_RETRY_DELAY_MS,
    private val recentCrashWindowMs: Long = DEFAULT_RECENT_CRASH_WINDOW_MS,
    private val logger: ModLabLogger = NoOpModLabLogger,
) {
    fun watchSlotDeath(
        slotDeathMonitor: SlotDeathMonitor,
        deathCleanupScope: CoroutineScope,
        watched: WatchedSlotContext,
        processToken: IBinder,
        coreCoordinator: SandboxCoreCoordinator,
        onAfterRelease: () -> Unit = {},
    ) {
        slotDeathMonitor.watchSlotProcess(watched.slotIndex, processToken) {
            deathCleanupScope.launch {
                handleObservedSlotDeath(watched, coreCoordinator, onAfterRelease)
            }
        }
    }

    suspend fun handleObservedSlotDeath(
        watched: WatchedSlotContext,
        coreCoordinator: SandboxCoreCoordinator,
        onAfterRelease: () -> Unit = {},
    ): Boolean {
        val snapshot = coreCoordinator.getSlotSnapshot(watched.slotIndex)
        val sameActiveInstance = snapshot != null &&
            snapshot.packageName == watched.packageName &&
            snapshot.userId == watched.userId &&
            snapshot.pid == watched.reportedPid
        if (sameActiveInstance) {
            coreCoordinator.releaseSlot(watched.slotIndex)
            onAfterRelease()
            return recordAbnormalExit(watched)
        }
        if (snapshot != null && snapshot.pid == null && snapshot.packageName == watched.packageName) {
            coreCoordinator.releaseSlot(watched.slotIndex)
            onAfterRelease()
        }
        return false
    }

    suspend fun recordAbnormalExit(context: WatchedSlotContext): Boolean {
        if (context.packageName.isBlank() || context.reportedPid <= 0) {
            return false
        }
        val exitInfo = lookupExitReasonWithRetry(context.reportedPid)
        val nowMs = clock()
        val hasRecentCrash = hasRecentCrashDump(context.packageName, nowMs)
        val silentExit = !hasRecentCrash

        val reasonName = exitInfo?.let { AndroidRuntimeLogCollector.reasonCodeName(it.reasonCode) } ?: "UNKNOWN"
        val statusText = exitInfo?.let {
            GuestAbnormalExitFormatter.formatSignalStatus(it.reasonCode, it.statusCode)
        } ?: "0"
        val cleanDesc = exitInfo?.description
            ?.replace('\n', ' ')
            ?.replace('\r', ' ')
            ?.trim()
            ?.take(MAX_DESCRIPTION_CHARS)
            .orEmpty()
            .ifBlank { "none" }
        val effectiveProcess = context.processName.ifBlank { context.packageName }

        val detail = "proc=$effectiveProcess pid=${context.reportedPid} " +
            "exit_reason=$reasonName status=$statusText silent_exit=$silentExit desc=$cleanDesc"

        logger.w(
            TAG,
            "Guest slot binder died unexpectedly; recorded abnormal exit",
            mapOf(
                "slot" to context.slotIndex.toString(),
                "packageName" to context.packageName,
                "pid" to context.reportedPid.toString(),
                "exitReason" to reasonName,
                "status" to statusText,
                "silentExit" to silentExit.toString(),
            ),
        )
        return runCatching {
            GuestCrashAndLaunchLogRecorder(
                logsDir = logsDir,
                clock = clock,
                pidProvider = { context.reportedPid },
            ).recordLaunchEvent(
                packageName = context.packageName,
                userId = context.userId,
                slotIndex = context.slotIndex,
                event = GuestAbnormalExitFormatter.EVENT_GUEST_ABNORMAL_EXIT,
                detail = detail,
            )
            true
        }.getOrDefault(false)
    }

    private suspend fun lookupExitReasonWithRetry(pid: Int): ProcessExitSummary? {
        if (initialDelayMs > 0L) delay(initialDelayMs)
        val first = runCatching { exitReasonLookup.findExitByPid(pid) }.getOrNull()
        if (first != null) return first
        if (retryDelayMs > 0L) delay(retryDelayMs)
        return runCatching { exitReasonLookup.findExitByPid(pid) }.getOrNull()
    }

    internal fun hasRecentCrashDump(packageName: String, nowMs: Long): Boolean {
        if (!logsDir.isDirectory) return false
        val sanitizedPkg = packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val javaPrefix = "${GuestCrashAndLaunchLogRecorder.CRASH_FILE_PREFIX}${sanitizedPkg}_"
        val nativePrefix = "${GuestCrashAndLaunchLogRecorder.NATIVE_CRASH_FILE_PREFIX}${sanitizedPkg}_"
        val files = logsDir.listFiles { file ->
            file.isFile &&
                file.name.endsWith(".log") &&
                (file.name.startsWith(javaPrefix) || file.name.startsWith(nativePrefix))
        }.orEmpty()
        return files.any { file ->
            val nameTs = extractTimestampFromFileName(file.name)
            val fileTs = nameTs ?: file.lastModified()
            val delta = nowMs - fileTs
            delta in -CLOCK_SKEW_TOLERANCE_MS..recentCrashWindowMs
        }
    }

    private fun extractTimestampFromFileName(fileName: String): Long? {
        val stem = fileName.removeSuffix(".log")
        val lastUnderscore = stem.lastIndexOf('_')
        if (lastUnderscore < 0 || lastUnderscore + 1 >= stem.length) return null
        return stem.substring(lastUnderscore + 1).toLongOrNull()
    }

    companion object {
        const val DEFAULT_INITIAL_DELAY_MS = 150L
        const val DEFAULT_RETRY_DELAY_MS = 250L
        const val DEFAULT_RECENT_CRASH_WINDOW_MS = 15_000L
        private const val CLOCK_SKEW_TOLERANCE_MS = 2_000L
        private const val MAX_DESCRIPTION_CHARS = 160
        private const val TAG = "GuestAbnormalExit"
    }
}
