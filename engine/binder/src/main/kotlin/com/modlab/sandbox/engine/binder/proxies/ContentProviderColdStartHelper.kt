package com.modlab.sandbox.engine.binder.proxies

import android.os.IBinder
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.InvocationContext

/**
 * Configuration for polling AMS when Android 12-17 returns a cold-start `ContentProviderHolder`
 * whose `provider` field is still `null` while the target `:pM` slot publishes its stub provider.
 */
data class ContentProviderColdStartConfig(
    val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    val maxWaitMs: Long = DEFAULT_MAX_WAIT_MS,
    val maxRetryAttempts: Int = DEFAULT_MAX_RETRY_ATTEMPTS,
    val sleepMs: (Long) -> Unit = { durationMs -> Thread.sleep(durationMs) },
    val clockMs: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
) {
    companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 25L
        const val DEFAULT_MAX_WAIT_MS = 5_000L
        const val DEFAULT_MAX_RETRY_ATTEMPTS = 200
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}

/**
 * Handles Android 12-17 cold-start `getContentProvider` retries for rewritten cross-slot stub providers.
 *
 * When AMS cold-starts `:pM` for `stubAuthority`, it returns immediately with `holder.provider == null`
 * and later delivers `notifyContentProviderPublishStatus(holder, stubAuthority)` — which misses the
 * client-side `ActivityThread` wait lock keyed on `guestAuthority` (causing a 20s timeout).
 * Polling AMS briefly until `holder.provider != null` avoids the key mismatch and lets
 * [ActivityManagerProxy] wrap the published provider immediately.
 */
internal class ContentProviderColdStartHelper(
    private val serviceName: String,
    private val config: ContentProviderColdStartConfig = ContentProviderColdStartConfig(),
) {
    private enum class ProviderFieldState {
        READY,
        PENDING,
        UNAVAILABLE,
    }

    fun awaitPublishedHolder(
        invocation: InvocationContext,
        initialHolder: Any,
        resolved: ResolvedStubProvider,
        onDiagnostic: (methodName: String, code: String, message: String, cause: Throwable?) -> Unit,
    ): Any? {
        if (inspectProviderField(initialHolder) != ProviderFieldState.PENDING) {
            return initialHolder
        }
        return pollUntilPublished(invocation, initialHolder, resolved, onDiagnostic)
    }

    private fun pollUntilPublished(
        invocation: InvocationContext,
        initialHolder: Any,
        resolved: ResolvedStubProvider,
        onDiagnostic: (methodName: String, code: String, message: String, cause: Throwable?) -> Unit,
    ): Any? {
        val startMs = config.clockMs()
        var currentHolder: Any = initialHolder
        var attempts = 0
        var interruptedCause: InterruptedException? = null

        while (attempts < config.maxRetryAttempts && interruptedCause == null) {
            val elapsedMs = (config.clockMs() - startMs).coerceAtLeast(0L)
            val remainingMs = config.maxWaitMs - elapsedMs
            if (remainingMs <= 0L) break

            val delayMs = minOf(config.pollIntervalMs, remainingMs).coerceAtLeast(0L)
            interruptedCause = sleepInterruptSafely(delayMs)
            if (interruptedCause == null) {
                releasePendingConnection(invocation, currentHolder)
                attempts++
                val nextHolder = invocation.proceed() ?: return null
                currentHolder = nextHolder
                if (inspectProviderField(currentHolder) != ProviderFieldState.PENDING) {
                    return currentHolder
                }
            }
        }

        recordTimeoutDiagnostic(invocation, resolved, attempts, startMs, interruptedCause, onDiagnostic)
        return currentHolder
    }

    private fun inspectProviderField(holder: Any): ProviderFieldState =
        when (val result = BinderReflection.getFieldValue(holder, holder.javaClass, PROVIDER_FIELD, serviceName)) {
            is AppResult.Failure -> ProviderFieldState.UNAVAILABLE

            is AppResult.Success -> when {
                result.data != null -> ProviderFieldState.READY
                isLocalInProcessHolder(holder) -> ProviderFieldState.READY
                else -> ProviderFieldState.PENDING
            }
        }

    /**
     * Android AMS intentionally returns `provider == null` with `noReleaseNeeded == true` and
     * `connection == null` when the requested provider belongs to the caller's own process so
     * `ActivityThread.installProvider` can instantiate it locally. Do not block-poll for those.
     */
    private fun isLocalInProcessHolder(holder: Any): Boolean {
        val noRelease = BinderReflection.getFieldValue(holder, holder.javaClass, NO_RELEASE_FIELD, serviceName)
        if ((noRelease as? AppResult.Success)?.data == true) return true
        val conn = BinderReflection.getFieldValue(holder, holder.javaClass, CONNECTION_FIELD, serviceName)
        return conn is AppResult.Success && conn.data == null
    }

    private fun sleepInterruptSafely(durationMs: Long): InterruptedException? = try {
        config.sleepMs(durationMs)
        null
    } catch (ex: InterruptedException) {
        Thread.currentThread().interrupt()
        ex
    }

    private fun releasePendingConnection(invocation: InvocationContext, holder: Any) {
        val connectionResult = BinderReflection.getFieldValue(
            target = holder,
            clazz = holder.javaClass,
            fieldName = CONNECTION_FIELD,
            serviceName = serviceName,
        )
        val connection = (connectionResult as? AppResult.Success)?.data as? IBinder ?: return
        val methodResult = BinderReflection.findMethod(
            clazz = invocation.target.javaClass,
            methodName = REMOVE_CONTENT_PROVIDER_METHOD,
            paramTypes = REMOVE_CONTENT_PROVIDER_PARAMS,
            serviceName = serviceName,
        )
        val removeMethod = (methodResult as? AppResult.Success)?.data ?: return
        val stable = extractStableFlag(invocation)
        BinderReflection.invokeResolvedMethod(
            method = removeMethod,
            target = invocation.target,
            args = arrayOf(connection, stable),
            serviceName = serviceName,
        )
    }

    private fun extractStableFlag(invocation: InvocationContext): Boolean =
        invocation.args.firstOrNull { it is Boolean } as? Boolean ?: false

    private fun recordTimeoutDiagnostic(
        invocation: InvocationContext,
        resolved: ResolvedStubProvider,
        attempts: Int,
        startMs: Long,
        interruptedCause: InterruptedException?,
        onDiagnostic: (methodName: String, code: String, message: String, cause: Throwable?) -> Unit,
    ) {
        val totalElapsedMs = (config.clockMs() - startMs).coerceAtLeast(0L)
        val reason = if (interruptedCause != null) "interrupted" else "timed out"
        onDiagnostic(
            invocation.method.name,
            BinderErrorCodes.PROVIDER_COLD_START_TIMEOUT,
            "Cold-start provider ${resolved.guestAuthority} (stub=${resolved.stubAuthority}) " +
                "$reason after $attempts retries (${totalElapsedMs}ms)",
            interruptedCause,
        )
    }

    companion object {
        private const val PROVIDER_FIELD = "provider"
        private const val CONNECTION_FIELD = "connection"
        private const val NO_RELEASE_FIELD = "noReleaseNeeded"
        private const val REMOVE_CONTENT_PROVIDER_METHOD = "removeContentProvider"
        private val REMOVE_CONTENT_PROVIDER_PARAMS: Array<Class<*>> = arrayOf(
            IBinder::class.java,
            java.lang.Boolean.TYPE,
        )
    }
}
