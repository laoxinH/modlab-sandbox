package com.modlab.sandbox.engine.nativeio

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError

/**
 * Deterministic status codes matching `native_io_status.h`.
 * Zero indicates success; negative values represent structured native failures.
 */
object NativeIoStatusCode {
    const val OK = 0
    const val ERR_LIBRARY_NOT_LOADED = -1000
    const val ERR_NOT_INITIALIZED = -1001
    const val ERR_INVALID_ARGUMENT = -1002
    const val ERR_HOOK_INSTALL_FAILED = -1003
    const val ERR_HOOK_UNINSTALL_FAILED = -1004
    const val ERR_RULE_SYNC_FAILED = -1005
    const val ERR_OUT_OF_MEMORY = -1006
    const val ERR_BACKEND_UNSUPPORTED = -1007
    const val ERR_POSIX_ENOSYS = -38
}

/** Maps native integer status codes at the JNI boundary into structured [EngineError.NativeIo]. */
object NativeIoErrorMapper {
    private const val CODE_LIBRARY_LOAD = "ENG_IO_LOAD"
    private const val CODE_NOT_INITIALIZED = "ENG_IO_UNINIT"
    private const val CODE_INVALID_ARG = "ENG_IO_INVALID_ARG"
    private const val CODE_HOOK_INSTALL = "ENG_IO_HOOK_INSTALL"
    private const val CODE_HOOK_UNINSTALL = "ENG_IO_HOOK_UNINSTALL"
    private const val CODE_RULE_SYNC = "ENG_IO_RULE_SYNC"
    private const val CODE_OOM = "ENG_IO_OOM"
    private const val CODE_UNSUPPORTED = "ENG_IO_UNSUPPORTED"
    private const val CODE_BACKEND_FAILURE = "ENG_IO_BACKEND"
    private const val CODE_UNKNOWN = "ENG_IO_UNKNOWN"

    private const val BYTEHOOK_MIN_NEG_CODE = -255
    private const val BYTEHOOK_MAX_NEG_CODE = -1

    fun mapError(
        operation: String,
        statusCode: Int,
        cause: Throwable? = null,
        context: Map<String, String> = emptyMap(),
    ): EngineError.NativeIo {
        val (code, detail) = classify(statusCode)
        return EngineError.NativeIo(
            operation = operation,
            nativeErrorCode = statusCode,
            code = code,
            message = "$operation failed: $detail (status=$statusCode)",
            cause = cause,
            context = context + ("statusCode" to statusCode.toString()),
        )
    }

    fun toUnitResult(
        operation: String,
        statusCode: Int,
        cause: Throwable? = null,
        context: Map<String, String> = emptyMap(),
    ): AppResult<Unit> = if (statusCode == NativeIoStatusCode.OK) {
        AppResult.Success(Unit)
    } else {
        AppResult.Failure(mapError(operation, statusCode, cause, context))
    }

    private fun classify(statusCode: Int): Pair<String, String> = when (statusCode) {
        NativeIoStatusCode.ERR_LIBRARY_NOT_LOADED ->
            CODE_LIBRARY_LOAD to "native library libmodlab_io.so is not loaded"

        NativeIoStatusCode.ERR_NOT_INITIALIZED ->
            CODE_NOT_INITIALIZED to "PLT hook backend has not been initialized"

        NativeIoStatusCode.ERR_INVALID_ARGUMENT ->
            CODE_INVALID_ARG to "invalid path or rule argument"

        NativeIoStatusCode.ERR_HOOK_INSTALL_FAILED ->
            CODE_HOOK_INSTALL to "failed to register one or more POSIX IO PLT hooks"

        NativeIoStatusCode.ERR_HOOK_UNINSTALL_FAILED ->
            CODE_HOOK_UNINSTALL to "failed to unregister one or more POSIX IO PLT hooks"

        NativeIoStatusCode.ERR_RULE_SYNC_FAILED ->
            CODE_RULE_SYNC to "failed to publish native path rule snapshot"

        NativeIoStatusCode.ERR_OUT_OF_MEMORY ->
            CODE_OOM to "native memory allocation failed"

        NativeIoStatusCode.ERR_BACKEND_UNSUPPORTED, NativeIoStatusCode.ERR_POSIX_ENOSYS ->
            CODE_UNSUPPORTED to "active PLT hook backend does not support this operation"

        in BYTEHOOK_MIN_NEG_CODE..BYTEHOOK_MAX_NEG_CODE ->
            CODE_BACKEND_FAILURE to "PLT hook backend returned error code"

        else ->
            CODE_UNKNOWN to "unexpected native IO error"
    }
}
