package com.modlab.sandbox.engine.binder

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError

/**
 * Outcome of installing an individual Binder proxy or handler hook.
 */
sealed interface BinderHookResult {
    val serviceName: String

    data class Installed(override val serviceName: String) : BinderHookResult

    data class Degraded(override val serviceName: String, val error: EngineError.Binder) : BinderHookResult

    data class Failed(override val serviceName: String, val error: EngineError.Binder) : BinderHookResult

    fun toEngineError(): EngineError.Binder? = when (this) {
        is Installed -> null
        is Degraded -> error
        is Failed -> error
    }

    fun toAppResult(): AppResult<Unit> = when (this) {
        is Installed -> AppResult.Success(Unit)
        is Degraded -> AppResult.Success(Unit)
        is Failed -> AppResult.Failure(error)
    }
}

enum class BinderProxyState {
    PENDING,
    INSTALLED,
    DEGRADED,
    FAILED,
}

data class ServiceProxySnapshot(
    val serviceName: String,
    val state: BinderProxyState,
    val invocationCount: Long,
    val errorCount: Long,
    val lastError: EngineError.Binder? = null,
)

data class BinderHealthSnapshot(
    val totalCount: Int,
    val installedCount: Int,
    val degradedCount: Int,
    val failedCount: Int,
    val totalInvocations: Long,
    val totalErrors: Long,
    val services: List<ServiceProxySnapshot>,
) {
    val isHealthy: Boolean
        get() = failedCount == 0 && installedCount + degradedCount == totalCount
}

data class BinderInstallReport(val results: Map<String, BinderHookResult>, val healthSnapshot: BinderHealthSnapshot) {
    val errors: List<EngineError.Binder>
        get() = results.values.mapNotNull { it.toEngineError() }
}
