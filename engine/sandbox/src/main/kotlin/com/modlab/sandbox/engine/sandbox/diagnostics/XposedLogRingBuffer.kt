package com.modlab.sandbox.engine.sandbox.diagnostics

import com.modlab.sandbox.core.model.XposedLogEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thread-safe bounded ring buffer storing live Xposed module runtime logs on the host process.
 *
 * Assigns monotonically increasing IDs across guest slots, enforces per-field truncation bounds
 * (`2KB` message, `4KB` stackTrace), and exposes reactive snapshots via [logs].
 */
@Singleton
class XposedLogRingBuffer(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val maxMessageChars: Int = MAX_MESSAGE_CHARS,
    private val maxStackTraceChars: Int = MAX_STACKTRACE_CHARS,
) {
    @Inject
    constructor() : this(
        capacity = DEFAULT_CAPACITY,
        maxMessageChars = MAX_MESSAGE_CHARS,
        maxStackTraceChars = MAX_STACKTRACE_CHARS,
    )

    init {
        require(capacity > 0) { "capacity must be positive, got $capacity" }
        require(maxMessageChars > 0) { "maxMessageChars must be positive, got $maxMessageChars" }
        require(maxStackTraceChars > 0) { "maxStackTraceChars must be positive, got $maxStackTraceChars" }
    }

    private val lock = Any()
    private val deque = ArrayDeque<XposedLogEntry>(capacity)
    private val nextId = AtomicLong(0L)
    private val logsFlow = MutableStateFlow<List<XposedLogEntry>>(emptyList())

    val logs: StateFlow<List<XposedLogEntry>> = logsFlow.asStateFlow()

    fun append(entry: XposedLogEntry) {
        appendBatch(listOf(entry))
    }

    fun appendBatch(entries: List<XposedLogEntry>) {
        if (entries.isEmpty()) return
        val updated = synchronized(lock) {
            for (raw in entries) {
                val sanitized = raw.copy(
                    id = nextId.incrementAndGet(),
                    message = truncateField(raw.message, maxMessageChars),
                    stackTrace = raw.stackTrace?.let { truncateField(it, maxStackTraceChars) },
                )
                while (deque.size >= capacity) {
                    deque.removeFirst()
                }
                deque.addLast(sanitized)
            }
            deque.toList()
        }
        logsFlow.value = updated
    }

    fun clear() {
        synchronized(lock) {
            deque.clear()
        }
        logsFlow.value = emptyList()
    }

    fun snapshot(): List<XposedLogEntry> = logsFlow.value

    companion object {
        const val DEFAULT_CAPACITY = 500
        const val MAX_MESSAGE_CHARS = 2048
        const val MAX_STACKTRACE_CHARS = 4096
        private const val TRUNCATION_SUFFIX = "...[truncated]"

        internal fun truncateField(value: String, maxChars: Int): String {
            if (value.length <= maxChars) return value
            if (maxChars <= TRUNCATION_SUFFIX.length) {
                return value.take(maxChars)
            }
            return value.take(maxChars - TRUNCATION_SUFFIX.length) + TRUNCATION_SUFFIX
        }
    }
}
