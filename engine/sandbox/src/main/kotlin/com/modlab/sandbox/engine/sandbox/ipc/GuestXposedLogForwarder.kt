package com.modlab.sandbox.engine.sandbox.ipc

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.core.model.XposedLogLevel
import com.modlab.sandbox.engine.sandbox.diagnostics.XposedLogRingBuffer
import com.modlab.sandbox.engine.xposed.ModuleAwareXposedLogSink
import com.modlab.sandbox.engine.xposed.XposedFaultListener
import com.modlab.sandbox.engine.xposed.XposedLogSink
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Non-blocking guest-side Xposed log forwarder running inside `:p0`..`:p15`.
 *
 * Buffers module logs and hook faults into a bounded [ArrayBlockingQueue], drops oldest entries on
 * overflow (tracking `droppedCount`), enforces per-field truncation (`2KB`/`4KB`) and per-batch
 * payload size caps (`64KB`), and flushes batches asynchronously on a daemon background thread so
 * guest main/hook threads never block on host Binder IPC.
 */
class GuestXposedLogForwarder(
    private val sendBatch: (XposedLogBatchPayload) -> AppResult<Unit>,
    private val queueCapacity: Int = QUEUE_CAPACITY,
    private val flushIntervalMs: Long = FLUSH_INTERVAL_MS,
    private val batchThreshold: Int = FLUSH_BATCH_THRESHOLD,
    private val maxBatchBytes: Int = MAX_BATCH_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val autoStart: Boolean = true,
) : ModuleAwareXposedLogSink,
    XposedLogSink,
    XposedFaultListener {
    private val queue = ArrayBlockingQueue<XposedLogBatchItem>(queueCapacity)
    private val droppedCount = AtomicInteger(0)
    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private val wakeLock = ReentrantLock()
    private val wakeCondition = wakeLock.newCondition()

    @Volatile
    private var currentSlotIndex: Int = UNASSIGNED_SLOT

    @Volatile
    private var currentTargetPackage: String = ""

    @Volatile
    private var currentUserId: Int = VirtualApp.DEFAULT_USER_ID

    @Volatile
    private var flusherThread: Thread? = null

    fun updateContext(slotIndex: Int, targetPackage: String, userId: Int) {
        currentSlotIndex = slotIndex
        currentTargetPackage = targetPackage
        currentUserId = userId
        if (autoStart) {
            ensureStarted()
        }
    }

    fun ensureStarted() {
        if (stopped.get() || !started.compareAndSet(false, true)) return
        val thread = Thread(::runFlushLoop, FLUSHER_THREAD_NAME).apply {
            isDaemon = true
        }
        flusherThread = thread
        thread.start()
    }

    override fun log(priority: Int, tag: String?, message: String, throwable: Throwable?) {
        enqueue(
            modulePackage = UNKNOWN_MODULE_PACKAGE,
            priority = priority,
            tag = tag.orEmpty(),
            message = message,
            throwable = throwable,
        )
    }

    override fun log(modulePackage: String, priority: Int, tag: String, message: String, throwable: Throwable?) {
        enqueue(
            modulePackage = modulePackage.ifBlank { UNKNOWN_MODULE_PACKAGE },
            priority = priority,
            tag = tag,
            message = message,
            throwable = throwable,
        )
    }

    override fun onFault(error: EngineError.Xposed) {
        val modulePkg = error.modulePackage.ifBlank { UNKNOWN_MODULE_PACKAGE }
        logger.e(
            TAG,
            "[$modulePkg] ${error.code}: ${error.message}",
            mapOf(
                "module" to modulePkg,
                "code" to error.code,
                "targetPackage" to currentTargetPackage,
            ),
            error.cause,
        )
        enqueue(
            modulePackage = modulePkg,
            priority = XposedLogLevel.ERROR.androidPriority,
            tag = error.code,
            message = error.message,
            throwable = error.cause,
        )
        signalFlusher()
    }

    fun enqueue(modulePackage: String, priority: Int, tag: String, message: String, throwable: Throwable? = null) {
        if (stopped.get()) return
        if (autoStart) {
            ensureStarted()
        }
        val item = XposedLogBatchItem(
            timestampMs = clock(),
            priority = priority,
            modulePackage = modulePackage.ifBlank { UNKNOWN_MODULE_PACKAGE },
            tag = tag.ifBlank { DEFAULT_TAG },
            message = XposedLogRingBuffer.truncateField(message, MAX_MESSAGE_CHARS),
            stackTrace = throwable?.stackTraceToString()?.let {
                XposedLogRingBuffer.truncateField(it, MAX_STACKTRACE_CHARS)
            },
        )
        offerDropOldest(item)
        if (queue.size >= batchThreshold || priority >= XposedLogLevel.ERROR.androidPriority) {
            signalFlusher()
        }
    }

    fun pendingCount(): Int = queue.size

    fun pendingDroppedCount(): Int = droppedCount.get()

    /**
     * Synchronously drains all currently queued items into size-capped IPC batches.
     * Safe to invoke from background threads or deterministic unit tests.
     */
    fun flushNow(): Int {
        val drained = ArrayList<XposedLogBatchItem>(queue.size.coerceAtLeast(1))
        queue.drainTo(drained)
        val dropped = droppedCount.getAndSet(0)
        if (drained.isEmpty() && dropped == 0) return 0

        val batches = chunkIntoSizedBatches(drained, dropped)
        var sentBatches = 0
        for (batch in batches) {
            val result = runCatching { sendBatch(batch) }.getOrElse { cause ->
                logger.w(TAG, "Xposed log batch send threw", emptyMap(), cause)
                null
            }
            if (result is AppResult.Success) {
                sentBatches++
            } else if (result is AppResult.Failure) {
                logger.w(TAG, "Xposed log batch send rejected", mapOf("code" to result.error.code))
            }
        }
        return sentBatches
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        signalFlusher()
        flusherThread?.interrupt()
        flusherThread = null
    }

    private fun offerDropOldest(item: XposedLogBatchItem) {
        if (queue.offer(item)) return
        if (queue.poll() != null) {
            droppedCount.incrementAndGet()
        }
        if (!queue.offer(item)) {
            droppedCount.incrementAndGet()
        }
    }

    private fun signalFlusher() {
        wakeLock.withLock {
            wakeCondition.signalAll()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun runFlushLoop() {
        while (!stopped.get()) {
            try {
                wakeLock.withLock {
                    if (queue.size < batchThreshold && !stopped.get()) {
                        wakeCondition.await(flushIntervalMs, TimeUnit.MILLISECONDS)
                    }
                }
                if (queue.isNotEmpty() || droppedCount.get() > 0) {
                    flushNow()
                }
            } catch (_: InterruptedException) {
                if (stopped.get()) break
            } catch (t: Throwable) {
                logger.w(TAG, "Unexpected error in Xposed log flusher loop", emptyMap(), t)
            }
        }
    }

    private fun chunkIntoSizedBatches(
        items: List<XposedLogBatchItem>,
        initialDropped: Int,
    ): List<XposedLogBatchPayload> {
        if (items.isEmpty()) {
            return listOf(buildPayload(emptyList(), initialDropped))
        }
        val batches = mutableListOf<XposedLogBatchPayload>()
        var currentChunk = mutableListOf<XposedLogBatchItem>()
        var pendingDropped = initialDropped
        var estimatedBytes = BASE_ENVELOPE_OVERHEAD_BYTES

        for (item in items) {
            val itemBytes = estimateItemBytes(item)
            if (currentChunk.isNotEmpty() && estimatedBytes + itemBytes > maxBatchBytes) {
                batches.add(buildPayload(currentChunk, pendingDropped))
                pendingDropped = 0
                currentChunk = mutableListOf()
                estimatedBytes = BASE_ENVELOPE_OVERHEAD_BYTES
            }
            currentChunk.add(item)
            estimatedBytes += itemBytes
        }
        if (currentChunk.isNotEmpty()) {
            batches.add(buildPayload(currentChunk, pendingDropped))
        }
        return batches
    }

    private fun buildPayload(items: List<XposedLogBatchItem>, dropped: Int): XposedLogBatchPayload =
        XposedLogBatchPayload(
            slotIndex = currentSlotIndex,
            targetPackage = currentTargetPackage,
            userId = currentUserId,
            droppedCount = dropped,
            items = items,
        )

    private fun estimateItemBytes(item: XposedLogBatchItem): Int =
        COMPACT_JSON.encodeToString(item).toByteArray(Charsets.UTF_8).size + ITEM_SEPARATOR_OVERHEAD

    companion object {
        const val QUEUE_CAPACITY = 256
        const val FLUSH_INTERVAL_MS = 300L
        const val FLUSH_BATCH_THRESHOLD = 20
        const val MAX_MESSAGE_CHARS = XposedLogRingBuffer.MAX_MESSAGE_CHARS
        const val MAX_STACKTRACE_CHARS = XposedLogRingBuffer.MAX_STACKTRACE_CHARS
        const val MAX_BATCH_BYTES = 64 * 1024
        const val UNKNOWN_MODULE_PACKAGE = "unknown.module"
        private const val DEFAULT_TAG = "Xposed"
        private const val UNASSIGNED_SLOT = -1
        private const val BASE_ENVELOPE_OVERHEAD_BYTES = 256
        private const val ITEM_SEPARATOR_OVERHEAD = 4
        private const val FLUSHER_THREAD_NAME = "modlab-xposed-log-flusher"
        private const val TAG = "GuestXposedLogFwd"
        private val COMPACT_JSON = Json { encodeDefaults = false }
    }
}
