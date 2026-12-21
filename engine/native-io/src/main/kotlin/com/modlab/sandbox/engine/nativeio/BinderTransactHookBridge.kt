package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult

/**
 * Snapshot of lock-free counters recorded by the native `BinderProxy.transactNative` loopback hook.
 */
data class BinderTransactHookStats(
    val installed: Boolean = false,
    val totalCalls: Long = 0L,
    val interceptedCalls: Long = 0L,
    val fallbackCalls: Long = 0L,
    val passthroughCalls: Long = 0L,
)

/**
 * Public JNI bridge for the lock-free `RegisterNatives(BinderProxy.transactNative)` hook hosted
 * inside `libmodlab_io.so`.
 *
 * `engine:native-io` stays peer-isolated from `engine:binder`; `engine:sandbox` supplies the
 * dispatcher class (`BinderLoopbackDispatcher::class.java`) and wires passthrough guards.
 */
object BinderTransactHookBridge {
    private const val STATS_ARRAY_LEN = 4

    private val loadResult: Result<Unit> by lazy {
        runCatching { System.loadLibrary("modlab_io") }
    }

    fun install(
        dispatcherClass: Class<*>,
        allowlist: Set<String> = emptySet(),
        denylist: Set<String> = emptySet(),
        interceptAllExceptDenylist: Boolean = false,
    ): AppResult<Unit> = runNativeCall(
        operation = "BinderTransactHook.Install",
        context = mapOf(
            "allowlistCount" to allowlist.size.toString(),
            "denylistCount" to denylist.size.toString(),
            "interceptAll" to interceptAllExceptDenylist.toString(),
        ),
    ) {
        nativeInstallHook(
            dispatcherClass = dispatcherClass,
            allowlist = allowlist.toTypedArray(),
            denylist = denylist.toTypedArray(),
            interceptAllExceptDenylist = interceptAllExceptDenylist,
        )
    }

    fun updateFilter(
        allowlist: Set<String> = emptySet(),
        denylist: Set<String> = emptySet(),
        interceptAllExceptDenylist: Boolean = false,
    ): AppResult<Unit> = runNativeCall(
        operation = "BinderTransactHook.UpdateFilter",
        context = mapOf(
            "allowlistCount" to allowlist.size.toString(),
            "denylistCount" to denylist.size.toString(),
            "interceptAll" to interceptAllExceptDenylist.toString(),
        ),
    ) {
        nativeUpdateFilter(
            allowlist = allowlist.toTypedArray(),
            denylist = denylist.toTypedArray(),
            interceptAllExceptDenylist = interceptAllExceptDenylist,
        )
    }

    fun setEnabled(enabled: Boolean) {
        if (loadResult.isSuccess) {
            nativeSetEnabled(enabled)
        }
    }

    fun isInstalled(): Boolean = loadResult.isSuccess && nativeIsInstalled()

    fun <T> runPassthrough(block: () -> T): T {
        if (loadResult.isFailure) return block()
        nativeEnterPassthrough()
        return try {
            block()
        } finally {
            nativeExitPassthrough()
        }
    }

    fun stats(): BinderTransactHookStats {
        if (loadResult.isFailure) {
            return BinderTransactHookStats()
        }
        val raw = nativeGetStats()
        if (raw == null || raw.size < STATS_ARRAY_LEN) {
            return BinderTransactHookStats(installed = nativeIsInstalled())
        }
        return BinderTransactHookStats(
            installed = nativeIsInstalled(),
            totalCalls = raw[0],
            interceptedCalls = raw[1],
            fallbackCalls = raw[2],
            passthroughCalls = raw[3],
        )
    }

    private inline fun runNativeCall(
        operation: String,
        context: Map<String, String> = emptyMap(),
        call: () -> Int,
    ): AppResult<Unit> {
        if (loadResult.isFailure) {
            return AppResult.Failure(
                NativeIoErrorMapper.mapError(
                    operation = "loadLibrary(modlab_io)",
                    statusCode = NativeIoStatusCode.ERR_LIBRARY_NOT_LOADED,
                    cause = loadResult.exceptionOrNull(),
                    context = context,
                ),
            )
        }
        val status = call()
        return if (status == NativeIoStatusCode.OK) {
            AppResult.Success(Unit)
        } else {
            AppResult.Failure(
                NativeIoErrorMapper.mapError(
                    operation = operation,
                    statusCode = status,
                    context = context,
                ),
            )
        }
    }

    private external fun nativeInstallHook(
        dispatcherClass: Class<*>,
        allowlist: Array<String>,
        denylist: Array<String>,
        interceptAllExceptDenylist: Boolean,
    ): Int

    private external fun nativeUpdateFilter(
        allowlist: Array<String>,
        denylist: Array<String>,
        interceptAllExceptDenylist: Boolean,
    ): Int

    private external fun nativeSetEnabled(enabled: Boolean)

    private external fun nativeIsInstalled(): Boolean

    private external fun nativeEnterPassthrough()

    private external fun nativeExitPassthrough()

    private external fun nativeGetStats(): LongArray?
}
