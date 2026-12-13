package com.modlab.sandbox.engine.sandbox.bootstrap

import android.os.Handler
import android.os.Looper
import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.sandbox.process.GuestPrewarmContract
import com.modlab.sandbox.engine.sandbox.process.PrewarmOutcome
import com.modlab.sandbox.engine.sandbox.process.PrewarmOutcomeStatus
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Executes guest cold-start prewarming safely on the guest process's main looper when invoked
 * from a `StubContentProvider$PN.call()` Binder worker thread.
 */
internal class GuestPrewarmRunner(
    private val hostPackageName: String,
    private val logger: ModLabLogger = NoOpModLabLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    fun prewarm(
        slotIndex: Int,
        targetPackageName: String,
        userId: Int,
        currentReport: GuestBootstrapReport?,
        onAlreadyReady: (GuestBootstrapReport) -> Unit,
        bootstrapAction: () -> AppResult<GuestBootstrapReport>,
    ): PrewarmOutcome {
        val matchesExisting = currentReport != null &&
            (
                targetPackageName.isBlank() ||
                    (currentReport.packageName == targetPackageName && currentReport.userId == userId)
                )
        if (matchesExisting) {
            onAlreadyReady(currentReport)
            return PrewarmOutcome(status = PrewarmOutcomeStatus.ALREADY_READY, elapsedMs = 0L)
        }
        val startedMs = clockMs()
        val result = runOnMainLooper(slotIndex, bootstrapAction)
        val elapsedMs = (clockMs() - startedMs).coerceAtLeast(0L)
        return when (result) {
            is AppResult.Success -> {
                logger.i(
                    TAG,
                    "Guest slot prewarmed in background",
                    mapOf(
                        "slot" to slotIndex.toString(),
                        "packageName" to result.data.packageName,
                        "elapsedMs" to elapsedMs.toString(),
                    ),
                )
                PrewarmOutcome(status = PrewarmOutcomeStatus.PREWARMED, elapsedMs = elapsedMs)
            }

            is AppResult.Failure -> PrewarmOutcome(
                status = PrewarmOutcomeStatus.FAILED,
                elapsedMs = elapsedMs,
                error = result.error,
            )
        }
    }

    internal fun runOnMainLooper(
        slotIndex: Int,
        block: () -> AppResult<GuestBootstrapReport>,
    ): AppResult<GuestBootstrapReport> {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull() ?: return block()
        if (Looper.myLooper() === mainLooper) return block()

        val resultRef = AtomicReference<AppResult<GuestBootstrapReport>?>()
        val latch = CountDownLatch(1)
        Handler(mainLooper).post {
            try {
                resultRef.set(block())
            } finally {
                latch.countDown()
            }
        }
        val completed = try {
            latch.await(GuestPrewarmContract.MAIN_THREAD_PREWARM_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        return if (completed) {
            resultRef.get() ?: AppResult.Failure(
                EngineError.Process(
                    slotIndex = slotIndex,
                    packageName = hostPackageName,
                    code = GuestPrewarmContract.CODE_PREWARM_FAILED,
                    message = "Main-thread prewarm returned empty result",
                ),
            )
        } else {
            AppResult.Failure(
                EngineError.Process(
                    slotIndex = slotIndex,
                    packageName = hostPackageName,
                    code = GuestPrewarmContract.CODE_PREWARM_TIMEOUT,
                    message = "Guest slot prewarm timed out on main thread",
                ),
            )
        }
    }

    companion object {
        private const val TAG = "GuestPrewarmRunner"
    }
}
