package com.modlab.sandbox.engine.binder

import com.modlab.sandbox.core.error.EngineError

/**
 * Runtime identity and diagnostic configuration shared across all Binder proxies in a guest process.
 */
data class BinderContext(
    val hostPackageName: String,
    val guestPackageName: String,
    val userId: Int = 0,
    val hostUid: Int = UNSET_UID,
    val authorityMappings: Map<String, String> = emptyMap(),
    val onDiagnostic: (EngineError.Binder) -> Unit = {},
    val guestProcessName: String = guestPackageName,
    val slotIndex: Int = UNSET_SLOT,
) {
    /**
     * Constructs an [EngineError.Binder], enriches it with identity metadata, and emits it to [onDiagnostic].
     */
    fun reportError(
        serviceName: String,
        methodName: String,
        code: String,
        message: String,
        cause: Throwable? = null,
        extraContext: Map<String, String> = emptyMap(),
    ): EngineError.Binder {
        val mergedContext = buildMap {
            put("hostPackage", hostPackageName)
            put("guestPackage", guestPackageName)
            put("userId", userId.toString())
            putAll(extraContext)
        }
        val error = EngineError.Binder(
            serviceName = serviceName,
            methodName = methodName,
            code = code,
            message = message,
            cause = cause,
            context = mergedContext,
        )
        onDiagnostic(error)
        return error
    }

    companion object {
        const val UNSET_UID = -1
        const val UNSET_SLOT = -1
    }
}
