package com.modlab.sandbox.core.error

import kotlinx.coroutines.CancellationException

sealed interface ModLabError {
    val code: String
    val message: String
    val cause: Throwable?
    val context: Map<String, String>
}

sealed interface EngineError : ModLabError {
    data class Binder(
        val serviceName: String,
        val methodName: String,
        override val code: String = "ENG_BINDER_001",
        override val message: String,
        override val cause: Throwable? = null,
        override val context: Map<String, String> = emptyMap(),
    ) : EngineError

    data class NativeIo(
        val operation: String,
        val nativeErrorCode: Int? = null,
        override val code: String = "ENG_IO_001",
        override val message: String,
        override val cause: Throwable? = null,
        override val context: Map<String, String> = emptyMap(),
    ) : EngineError

    data class Xposed(
        val modulePackage: String,
        override val code: String = "ENG_XP_001",
        override val message: String,
        override val cause: Throwable? = null,
        override val context: Map<String, String> = emptyMap(),
    ) : EngineError

    data class Package(
        val packageName: String,
        override val code: String = "ENG_PKG_001",
        override val message: String,
        override val cause: Throwable? = null,
        override val context: Map<String, String> = emptyMap(),
    ) : EngineError

    data class Process(
        val slotIndex: Int?,
        val packageName: String,
        override val code: String = "ENG_PROC_001",
        override val message: String,
        override val cause: Throwable? = null,
        override val context: Map<String, String> = emptyMap(),
    ) : EngineError
}

sealed interface AppError : ModLabError {
    data class Permission(
        val permission: String,
        override val code: String = "APP_PERM_001",
        override val message: String,
        override val cause: Throwable? = null,
        override val context: Map<String, String> = emptyMap(),
    ) : AppError

    data class Storage(
        val location: String,
        override val code: String = "APP_STORE_001",
        override val message: String,
        override val cause: Throwable? = null,
        override val context: Map<String, String> = emptyMap(),
    ) : AppError

    data class Validation(
        val field: String,
        override val code: String = "APP_VALID_001",
        override val message: String,
        override val cause: Throwable? = null,
        override val context: Map<String, String> = emptyMap(),
    ) : AppError

    data class Unexpected(
        override val cause: Throwable,
        override val code: String = "APP_UNEXP_001",
        override val message: String = cause.message ?: "Unexpected failure",
        override val context: Map<String, String> = emptyMap(),
    ) : AppError
}

sealed interface AppResult<out T> {
    data class Success<T>(val data: T) : AppResult<T>

    data class Failure(val error: ModLabError) : AppResult<Nothing>
}

inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R> = when (this) {
    is AppResult.Success -> AppResult.Success(transform(data))
    is AppResult.Failure -> this
}

@Suppress("TooGenericExceptionCaught")
inline fun <T> runCatchingResult(
    errorMapper: (Throwable) -> ModLabError = { AppError.Unexpected(it) },
    block: () -> T,
): AppResult<T> = try {
    AppResult.Success(block())
} catch (ce: CancellationException) {
    throw ce
} catch (ex: Exception) {
    AppResult.Failure(errorMapper(ex))
}
