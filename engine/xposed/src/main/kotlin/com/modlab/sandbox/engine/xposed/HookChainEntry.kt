package com.modlab.sandbox.engine.xposed

import com.modlab.sandbox.core.error.EngineError
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.util.concurrent.atomic.AtomicReference

/**
 * Receives structured error diagnostics when a module hooker fails in isolated mode.
 */
fun interface XposedFaultListener {
    fun onFault(error: EngineError.Xposed)
}

/**
 * Receives log events emitted through [XposedInterface.log].
 */
fun interface XposedLogSink {
    fun log(priority: Int, tag: String?, message: String, throwable: Throwable?)
}

internal data class HookRegistrationSpec(
    val modulePackage: String,
    val priority: Int,
    val exceptionMode: XposedInterface.ExceptionMode,
    val id: String?,
)

internal class HookChainEntry(
    val id: String?,
    val modulePackage: String,
    val priority: Int,
    val exceptionMode: XposedInterface.ExceptionMode,
    val sequence: Long,
    initialHooker: XposedInterface.Hooker,
) : Comparable<HookChainEntry> {
    val hookerRef: AtomicReference<XposedInterface.Hooker?> = AtomicReference(initialHooker)

    override fun compareTo(other: HookChainEntry): Int {
        val priorityOrder = other.priority.compareTo(priority)
        return if (priorityOrder != 0) priorityOrder else sequence.compareTo(other.sequence)
    }
}
