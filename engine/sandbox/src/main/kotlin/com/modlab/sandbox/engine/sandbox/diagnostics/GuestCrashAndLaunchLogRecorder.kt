package com.modlab.sandbox.engine.sandbox.diagnostics

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque

data class GuestCrashMetadata(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val userId: Int,
    val slotIndex: Int,
    val processName: String,
)

data class StoredCrashRecord(val fileName: String, val timestampMs: Long, val content: String)

/**
 * Lightweight, bounded disk recorder under `<sandboxRoot>/logs/` for guest bootstrap timelines
 * and uncaught Java/Kotlin crash stack traces.
 *
 * Safe to invoke from both host and `:p0`..`:p15` guest processes sharing host UID.
 */
class GuestCrashAndLaunchLogRecorder(
    private val logsDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pidProvider: () -> Int = { android.os.Process.myPid() },
) {
    private val writeLock = Any()
    private val breadcrumbLock = Any()
    private val breadcrumbs = ArrayDeque<String>(MAX_BREADCRUMBS)
    private val recordedThrowables = java.util.Collections.newSetFromMap(
        java.util.IdentityHashMap<Throwable, Boolean>(),
    )

    internal fun tryMarkThrowableRecorded(throwable: Throwable): Boolean =
        synchronized(recordedThrowables) { recordedThrowables.add(throwable) }

    fun recordBreadcrumb(activityName: String, lifecycleEvent: String) {
        val entry = "${formatUtcTimestamp(clock())} $lifecycleEvent $activityName"
        synchronized(breadcrumbLock) {
            if (breadcrumbs.size >= MAX_BREADCRUMBS) {
                breadcrumbs.removeFirst()
            }
            breadcrumbs.addLast(entry)
        }
    }

    fun snapshotBreadcrumbs(): List<String> = synchronized(breadcrumbLock) { breadcrumbs.toList() }

    fun ensureOutermostUncaughtExceptionHandler(metadata: GuestCrashMetadata) {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current is ModLabUncaughtExceptionHandler && current.metadata == metadata) return
        Thread.setDefaultUncaughtExceptionHandler(
            ModLabUncaughtExceptionHandler(
                metadata = metadata,
                recorder = this,
                delegate = current,
            ),
        )
    }

    fun installUncaughtExceptionHandler(metadata: GuestCrashMetadata) {
        ensureOutermostUncaughtExceptionHandler(metadata)
    }

    fun recordLaunchEvent(
        packageName: String,
        userId: Int,
        slotIndex: Int,
        event: String,
        detail: String = "",
        throwable: Throwable? = null,
    ) {
        val ts = formatUtcTimestamp(clock())
        val pid = runCatching(pidProvider).getOrDefault(-1)
        val line = buildString {
            append(ts)
            append(" [pid=").append(pid).append(" :p").append(slotIndex).append(']')
            append(" [").append(packageName).append(" u").append(userId).append(']')
            append(' ').append(event)
            if (detail.isNotBlank()) {
                append(" | ").append(detail.replace('\n', ' '))
            }
            if (throwable != null) {
                append(" | cause=")
                    .append(throwable.javaClass.name)
                    .append(": ")
                    .append(throwable.message.orEmpty().replace('\n', ' '))
            }
            append('\n')
        }
        synchronized(writeLock) {
            runCatching {
                logsDir.mkdirs()
                val journal = File(logsDir, LAUNCH_JOURNAL_FILE)
                rotateJournalIfNeeded(journal)
                journal.appendText(line, Charsets.UTF_8)
            }
        }
    }

    fun recordUncaughtCrash(metadata: GuestCrashMetadata, threadName: String, throwable: Throwable): File? {
        val nowMs = clock()
        val stack = formatThrowable(throwable)
        val trail = snapshotBreadcrumbs()
        val body = buildString {
            appendLine("=== ModLab Guest Uncaught Crash ===")
            appendLine("Timestamp(UTC): ${formatUtcTimestamp(nowMs)}")
            appendLine("Package: ${metadata.packageName} (v${metadata.versionName}, code=${metadata.versionCode})")
            appendLine("UserId: ${metadata.userId} | Slot: :p${metadata.slotIndex} | Process: ${metadata.processName}")
            appendLine("PID: ${runCatching(pidProvider).getOrDefault(-1)} | Thread: $threadName")
            appendLine("Exception: ${throwable.javaClass.name}: ${throwable.message.orEmpty()}")
            if (trail.isNotEmpty()) {
                appendLine("--- Recent Activity Breadcrumbs (${trail.size}) ---")
                trail.forEach { appendLine("  $it") }
            }
            appendLine("--- StackTrace ---")
            appendLine(stack)
        }
        recordLaunchEvent(
            packageName = metadata.packageName,
            userId = metadata.userId,
            slotIndex = metadata.slotIndex,
            event = "UNCAUGHT_CRASH",
            detail = "thread=$threadName",
            throwable = throwable,
        )
        return synchronized(writeLock) {
            runCatching {
                logsDir.mkdirs()
                val sanitizedPkg = metadata.packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val file = File(logsDir, "$CRASH_FILE_PREFIX${sanitizedPkg}_$nowMs.log")
                file.writeText(body, Charsets.UTF_8)
                pruneOldCrashFiles()
                file
            }.getOrNull()
        }
    }

    fun readRecentLaunchEvents(packageName: String? = null, maxLines: Int = DEFAULT_MAX_EVENT_LINES): List<String> =
        synchronized(writeLock) {
            val prevFile = File(logsDir, LAUNCH_JOURNAL_PREV_FILE)
            val currFile = File(logsDir, LAUNCH_JOURNAL_FILE)
            val allLines = buildList {
                if (prevFile.isFile) {
                    addAll(
                        runCatching {
                            prevFile.readLines(Charsets.UTF_8)
                        }.getOrDefault(emptyList()),
                    )
                }
                if (currFile.isFile) {
                    addAll(
                        runCatching {
                            currFile.readLines(Charsets.UTF_8)
                        }.getOrDefault(emptyList()),
                    )
                }
            }
            val filtered = if (packageName.isNullOrBlank()) {
                allLines
            } else {
                val token = "[$packageName "
                allLines.filter { it.contains(token) }
            }
            filtered.takeLast(maxLines)
        }

    fun readRecentCrashes(
        packageName: String? = null,
        maxFiles: Int = DEFAULT_MAX_CRASH_RECORDS,
    ): List<StoredCrashRecord> = synchronized(writeLock) {
        readCrashFiles(CRASH_FILE_PREFIX, packageName, maxFiles)
    }

    fun readRecentNativeCrashes(
        packageName: String? = null,
        maxFiles: Int = DEFAULT_MAX_CRASH_RECORDS,
    ): List<StoredCrashRecord> = synchronized(writeLock) {
        pruneCrashFiles(NATIVE_CRASH_FILE_PREFIX)
        readCrashFiles(NATIVE_CRASH_FILE_PREFIX, packageName, maxFiles)
    }

    private fun readCrashFiles(prefix: String, packageName: String?, maxFiles: Int): List<StoredCrashRecord> {
        val sanitizedFilter = packageName?.takeIf { it.isNotBlank() }?.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val candidates = logsDir.listFiles { f ->
            f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".log")
        }.orEmpty()
            .sortedByDescending { it.lastModified() }
        val matching = if (sanitizedFilter != null) {
            candidates.filter { it.name.contains("$prefix${sanitizedFilter}_") }
        } else {
            candidates
        }
        return matching.take(maxFiles).mapNotNull { file ->
            runCatching {
                StoredCrashRecord(
                    fileName = file.name,
                    timestampMs = file.lastModified(),
                    content = file.readText(Charsets.UTF_8),
                )
            }.getOrNull()
        }
    }

    private fun rotateJournalIfNeeded(journal: File) {
        if (!journal.isFile || journal.length() < MAX_JOURNAL_BYTES) return
        val prev = File(logsDir, LAUNCH_JOURNAL_PREV_FILE)
        if (prev.exists()) prev.delete()
        journal.renameTo(prev)
    }

    private fun pruneOldCrashFiles() {
        pruneCrashFiles(CRASH_FILE_PREFIX)
        pruneCrashFiles(NATIVE_CRASH_FILE_PREFIX)
    }

    private fun pruneCrashFiles(prefix: String) {
        val crashFiles = logsDir.listFiles { f ->
            f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".log")
        }.orEmpty().sortedByDescending { it.lastModified() }
        crashFiles.drop(MAX_RETAINED_CRASH_FILES).forEach { it.delete() }
    }

    private fun formatThrowable(throwable: Throwable): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        return sw.toString().trimEnd()
    }

    companion object {
        const val LAUNCH_JOURNAL_FILE = "launch_events.log"
        const val LAUNCH_JOURNAL_PREV_FILE = "launch_events.log.prev"
        const val CRASH_FILE_PREFIX = "crash_"
        const val NATIVE_CRASH_FILE_PREFIX = "native_crash_"
        const val MAX_JOURNAL_BYTES = 256L * 1024L
        const val MAX_RETAINED_CRASH_FILES = 20
        const val MAX_BREADCRUMBS = 30
        const val DEFAULT_MAX_EVENT_LINES = 150
        const val DEFAULT_MAX_CRASH_RECORDS = 5

        private val UTC_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

        internal fun formatUtcTimestamp(epochMs: Long): String = UTC_FORMATTER.format(Instant.ofEpochMilli(epochMs))
    }
}

internal class ModLabUncaughtExceptionHandler(
    val metadata: GuestCrashMetadata,
    private val recorder: GuestCrashAndLaunchLogRecorder,
    private val delegate: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        if (recorder.tryMarkThrowableRecorded(throwable)) {
            runCatching { recorder.recordUncaughtCrash(metadata, thread.name, throwable) }
        }
        delegate?.uncaughtException(thread, throwable)
    }
}
